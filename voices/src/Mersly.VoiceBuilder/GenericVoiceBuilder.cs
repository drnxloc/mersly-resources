using System.Diagnostics;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.ML.OnnxRuntime;

namespace Mersly.VoiceBuilder;

/// <summary>Schema-driven generic voice model pack builder. Contains zero hardcoded model IDs.</summary>
internal static class GenericVoiceBuilder
{
    private const string UserAgent = "mersly-voice-builder/1.0";

    public static string ResolveAssetUrl(
        UpstreamSource upstream,
        string? sourceType,
        string? repository,
        string? revision,
        string? sourcePath,
        string? explicitUrl)
    {
        if (!string.IsNullOrWhiteSpace(explicitUrl))
            return explicitUrl.Trim();

        var st = (sourceType ?? upstream.SourceType).Trim();
        var repo = (repository ?? upstream.Repository ?? string.Empty).Trim();
        var rev = (revision ?? upstream.Revision ?? "main").Trim();
        var path = (sourcePath ?? string.Empty).Trim().TrimStart('/');

        if (string.IsNullOrWhiteSpace(path))
            throw new InvalidOperationException("Asset must specify either 'url' or 'sourcePath'.");

        return st switch
        {
            "huggingface" => $"https://huggingface.co/{repo}/resolve/{rev}/{path}",
            "github" => $"https://github.com/{repo}/releases/download/{rev}/{path}",
            _ => throw new InvalidOperationException($"Cannot construct URL for sourceType='{st}' without explicit 'url'.")
        };
    }

    public static string MergeCsvContents(IEnumerable<string> csvTexts, string header)
    {
        var merged = new Dictionary<string, (string Key, string Value)>(StringComparer.OrdinalIgnoreCase);
        foreach (var text in csvTexts)
        {
            var lines = text.Split(["\r\n", "\n"], StringSplitOptions.None);
            for (var i = 0; i < lines.Length; i++)
            {
                var line = lines[i].Trim();
                if (line.Length == 0)
                    continue;
                if (i == 0 && (line.StartsWith("acronym,", StringComparison.OrdinalIgnoreCase)
                    || line.StartsWith("original,", StringComparison.OrdinalIgnoreCase)
                    || line.StartsWith("word,", StringComparison.OrdinalIgnoreCase)))
                {
                    continue;
                }

                var comma = line.IndexOf(',');
                if (comma <= 0)
                    continue;
                var key = line[..comma].Trim().Trim('"');
                var val = line[(comma + 1)..].Trim().Trim('"');
                if (key.Length > 0 && val.Length > 0)
                    merged[key] = (key, val);
            }
        }

        var sb = new StringBuilder();
        sb.Append(header).Append('\n');
        foreach (var (_, pair) in merged)
            sb.Append(pair.Key).Append(',').Append(pair.Value).Append('\n');
        return sb.ToString();
    }

    public static void CreateDeterministicZip(string sourceDir, string zipPath)
    {
        var dir = Path.GetDirectoryName(zipPath);
        if (!string.IsNullOrEmpty(dir))
            Directory.CreateDirectory(dir);
        if (File.Exists(zipPath))
            File.Delete(zipPath);

        var files = Directory.GetFiles(sourceDir, "*", SearchOption.AllDirectories)
            .Select(full => (Full: full, Entry: Path.GetRelativePath(sourceDir, full).Replace('\\', '/')))
            .OrderBy(item => item.Entry, StringComparer.Ordinal)
            .ToArray();

        using var archive = ZipFile.Open(zipPath, ZipArchiveMode.Create);
        foreach (var (full, entryName) in files)
            archive.CreateEntryFromFile(full, entryName, CompressionLevel.Optimal);
    }

    public static async Task<string> BuildAsync(
        string voicesRoot,
        string workDir,
        IReadOnlyCollection<string>? onlyIds,
        HttpClient httpClient,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        var (_, allModels) = ManifestCompiler.LoadCatalog(voicesRoot);
        var byId = allModels.ToDictionary(m => m.Id, StringComparer.Ordinal);
        var targets = onlyIds is { Count: > 0 }
            ? allModels.Where(m => onlyIds.Contains(m.Id, StringComparer.Ordinal)).ToArray()
            : allModels.Where(m => m.Build is not null).ToArray();

        if (targets.Length == 0)
            throw new InvalidOperationException("No matching models with a 'build' recipe found.");

        var outDir = Path.Combine(workDir, "out");
        var cacheDir = Path.Combine(workDir, "cache");
        Directory.CreateDirectory(outDir);
        Directory.CreateDirectory(cacheDir);

        var quantizeScript = VoicePaths.QuantizeScriptPath(voicesRoot);
        var summary = new Dictionary<string, BuildSummaryItem>(StringComparer.Ordinal);

        foreach (var model in targets)
        {
            var recipe = model.Build
                ?? throw new InvalidOperationException($"Model '{model.Id}' has no 'build' recipe defined in its JSON file.");

            await output.WriteLineAsync($"\n=== Building {model.Id} ({model.Name}) ===");
            var stageDir = Path.Combine(workDir, $"stage_{model.Id}");
            if (Directory.Exists(stageDir))
                Directory.Delete(stageDir, recursive: true);
            Directory.CreateDirectory(stageDir);

            // 1. Base archive (optional)
            if (recipe.BaseArchive is not null)
            {
                var baseUrl = ResolveAssetUrl(
                    model.Upstream,
                    recipe.BaseArchive.SourceType,
                    recipe.BaseArchive.Repository,
                    recipe.BaseArchive.Revision,
                    recipe.BaseArchive.Path,
                    recipe.BaseArchive.Url);
                var cachedZip = Path.Combine(cacheDir, $"{model.Id}_base_{Path.GetFileName(baseUrl.Split('?', 2)[0])}");
                await DownloadCachedAsync(httpClient, baseUrl, cachedZip, output, cancellationToken);

                var excluded = new HashSet<string>(recipe.BaseArchive.ExcludePatterns ?? [], StringComparer.OrdinalIgnoreCase);
                using var zip = ZipFile.OpenRead(cachedZip);
                foreach (var entry in zip.Entries)
                {
                    if (string.IsNullOrEmpty(entry.Name))
                        continue;
                    var rel = entry.FullName.Replace('\\', '/').TrimStart('/');
                    if (!VoiceCatalogValidator.IsSafeRelativePath(rel))
                        throw new InvalidDataException($"Unsafe zip entry '{entry.FullName}' in {cachedZip}");
                    if (excluded.Contains(rel) || excluded.Contains(Path.GetFileName(rel)))
                        continue;

                    var dst = Path.Combine(stageDir, rel);
                    Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
                    entry.ExtractToFile(dst, overwrite: true);
                }
            }

            // 2. Direct assets (optional)
            foreach (var asset in recipe.Assets ?? [])
            {
                var url = ResolveAssetUrl(
                    model.Upstream,
                    asset.SourceType,
                    asset.Repository,
                    asset.Revision,
                    asset.SourcePath,
                    asset.Url);
                var dst = Path.Combine(stageDir, asset.TargetPath.Replace('/', Path.DirectorySeparatorChar));
                var urlHash = Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(url)))[..16];
                var urlFileName = Path.GetFileName(url.Split('?', 2)[0]);
                if (string.IsNullOrWhiteSpace(urlFileName))
                    urlFileName = Path.GetFileName(asset.TargetPath);
                var cached = Path.Combine(cacheDir, $"{urlHash}_{urlFileName}");
                await DownloadCachedAsync(httpClient, url, cached, output, cancellationToken);
                Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
                CopyAsset(cached, dst, asset.DecompressGzip);
            }

            // 3. CSV merges (optional)
            foreach (var merge in recipe.CsvMerges ?? [])
            {
                var texts = new List<string>();
                for (var i = 0; i < merge.Sources.Count; i++)
                {
                    var csvUrl = merge.Sources[i];
                    var cachedCsv = Path.Combine(cacheDir, $"{model.Id}_csv_{Path.GetFileNameWithoutExtension(merge.TargetPath)}_{i}.csv");
                    await DownloadCachedAsync(httpClient, csvUrl, cachedCsv, output, cancellationToken);
                    texts.Add(await File.ReadAllTextAsync(cachedCsv, cancellationToken));
                }

                var merged = MergeCsvContents(texts, merge.Header);
                var dst = Path.Combine(stageDir, merge.TargetPath.Replace('/', Path.DirectorySeparatorChar));
                Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
                await File.WriteAllTextAsync(dst, merged, new UTF8Encoding(false), cancellationToken);
            }

            // 4. Split base + optional voices (optional)
            Dictionary<string, BuildSummaryOptionalItem>? optionalSummary = null;
            if (recipe.SplitVoices is not null)
            {
                optionalSummary = await SplitVoicesAsync(
                    model.Id,
                    recipe.SplitVoices,
                    recipe.Quantize,
                    stageDir,
                    outDir,
                    quantizeScript,
                    output,
                    cancellationToken);
            }

            // 5. Selective INT8 quantization for staged ONNX files (optional)
            if (recipe.Quantize is not null)
            {
                await QuantizeStagedModelsAsync(stageDir, recipe.Quantize, quantizeScript, output, cancellationToken);
            }

            // 6. Optional voices pulled from another catalog model (for example quantized piper-vi from piper-vi-original)
            if (!string.IsNullOrWhiteSpace(recipe.OptionalSourcesFromModel))
            {
                if (!byId.TryGetValue(recipe.OptionalSourcesFromModel, out var sourceModel))
                    throw new InvalidOperationException($"optionalSourcesFromModel '{recipe.OptionalSourcesFromModel}' not found.");

                optionalSummary ??= new Dictionary<string, BuildSummaryOptionalItem>(StringComparer.Ordinal);
                var optOutDir = Path.Combine(outDir, $"{model.Id}_optional");
                Directory.CreateDirectory(optOutDir);

                foreach (var opt in sourceModel.OptionalVoices ?? [])
                {
                    if (opt.Enabled == false || opt.Files.Count == 0)
                        continue;
                    var srcFile = opt.Files[0];
                    var srcUrl = VoiceCatalogValidator.ResolveFileUrl(sourceModel, srcFile, opt.Version);
                    var rawOpt = Path.Combine(cacheDir, $"{sourceModel.Id}_opt_{srcFile.Path}");
                    await DownloadCachedAsync(httpClient, srcUrl, rawOpt, output, cancellationToken);

                    var dstName = $"{opt.Id}.onnx";
                    var dstOpt = Path.Combine(optOutDir, dstName);
                    if (recipe.Quantize is not null)
                        await RunQuantizerAsync(quantizeScript, rawOpt, dstOpt, recipe.Quantize, output, cancellationToken);
                    else
                        File.Copy(rawOpt, dstOpt, overwrite: true);

                    using (var _ = new InferenceSession(dstOpt)) { }

                    optionalSummary[opt.Id] = new BuildSummaryOptionalItem(
                        dstName,
                        dstOpt,
                        new FileInfo(dstOpt).Length,
                        await VoiceCatalogValidator.Sha256FileAsync(dstOpt, cancellationToken));
                }
            }

            // 7. Verify all staged ONNX files load cleanly in native C# ONNX Runtime
            var onnxIoModels = new SortedDictionary<string, object>(StringComparer.Ordinal);
            foreach (var onnxFile in Directory.GetFiles(stageDir, "*.onnx", SearchOption.AllDirectories).Order(StringComparer.Ordinal))
            {
                using var session = new InferenceSession(onnxFile);
                if (recipe.EmitOnnxIoSchema)
                {
                    var relPath = Path.GetRelativePath(stageDir, onnxFile).Replace('\\', '/');
                    onnxIoModels[relPath] = ExtractOnnxIoSchema(session);
                }
            }

            if (recipe.EmitOnnxIoSchema && onnxIoModels.Count > 0)
            {
                var schemaPath = Path.Combine(stageDir, "onnx_io_schema.json");
                var schemaPayload = new { models = onnxIoModels };
                await File.WriteAllTextAsync(
                    schemaPath,
                    ManifestCompiler.SerializeJson(schemaPayload),
                    new UTF8Encoding(false),
                    cancellationToken);
                await output.WriteLineAsync($"  emitted onnx_io_schema.json ({onnxIoModels.Count} model(s))");
            }

            // 8. Create deterministic zip and record SHA-256
            var zipPath = Path.Combine(outDir, recipe.OutputArchive);
            CreateDeterministicZip(stageDir, zipPath);
            var zipSize = new FileInfo(zipPath).Length;
            var zipSha = await VoiceCatalogValidator.Sha256FileAsync(zipPath, cancellationToken);
            await output.WriteLineAsync($"  -> {Path.GetFileName(zipPath)}: {zipSize / 1e6:F2} MB (sha256={zipSha[..16]}...)");

            summary[model.Id] = new BuildSummaryItem(zipPath, zipSize, zipSha, optionalSummary);
            Directory.Delete(stageDir, recursive: true);
        }

        var summaryPath = Path.Combine(outDir, "summary.json");
        await File.WriteAllTextAsync(summaryPath, ManifestCompiler.SerializeJson(summary), cancellationToken);
        await output.WriteLineAsync($"\nWrote build summary: {summaryPath}");
        return summaryPath;
    }

    internal static void CopyAsset(string cachedPath, string dstPath, bool decompressGzip)
    {
        var dir = Path.GetDirectoryName(dstPath);
        if (!string.IsNullOrEmpty(dir))
            Directory.CreateDirectory(dir);

        if (!decompressGzip)
        {
            File.Copy(cachedPath, dstPath, overwrite: true);
            return;
        }

        using var input = File.OpenRead(cachedPath);
        using var gzip = new GZipStream(input, CompressionMode.Decompress);
        using var output = File.Create(dstPath);
        gzip.CopyTo(output);
    }

    internal static object ExtractOnnxIoSchema(InferenceSession session)
    {
        static object MapMeta(string name, NodeMetadata meta)
        {
            var type = meta.ElementType == typeof(float) ? "float"
                : meta.ElementType == typeof(long) ? "int64"
                : meta.ElementType == typeof(int) ? "int32"
                : meta.ElementType == typeof(bool) ? "bool"
                : meta.ElementType.Name.ToLowerInvariant();
            var shape = meta.Dimensions.Select(d => d > 0 ? (int?)d : null).ToArray();
            return new { name, type, shape };
        }

        return new
        {
            inputs = session.InputMetadata.Select(kv => MapMeta(kv.Key, kv.Value)).ToArray(),
            outputs = session.OutputMetadata.Select(kv => MapMeta(kv.Key, kv.Value)).ToArray()
        };
    }

    private static async Task<Dictionary<string, BuildSummaryOptionalItem>> SplitVoicesAsync(
        string modelId,
        SplitVoicesSpec split,
        QuantizeSpec? quantize,
        string stageDir,
        string outDir,
        string quantizeScript,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        var voicesJsonPath = Path.Combine(stageDir, split.VoicesJsonPath.Replace('/', Path.DirectorySeparatorChar));
        var rootNode = JsonNode.Parse(await File.ReadAllTextAsync(voicesJsonPath, cancellationToken))?.AsObject()
            ?? throw new InvalidDataException($"Invalid voices JSON: {voicesJsonPath}");
        var voicesArr = rootNode["voices"]?.AsArray()
            ?? throw new InvalidDataException($"Missing 'voices' array in {voicesJsonPath}");

        var defaults = new HashSet<string>(split.DefaultVoiceIds, StringComparer.Ordinal);
        var kept = new JsonArray();
        var optOutDir = Path.Combine(outDir, $"{modelId}_optional");
        Directory.CreateDirectory(optOutDir);
        var summary = new Dictionary<string, BuildSummaryOptionalItem>(StringComparer.Ordinal);

        foreach (var node in voicesArr)
        {
            if (node is not JsonObject obj)
                continue;
            var id = obj["id"]?.GetValue<string>() ?? string.Empty;
            var fileRel = obj["file"]?.GetValue<string>() ?? string.Empty;

            if (defaults.Contains(id))
            {
                kept.Add(obj.DeepClone());
                continue;
            }

            var srcOnnx = Path.Combine(stageDir, fileRel.Replace('/', Path.DirectorySeparatorChar));
            if (!File.Exists(srcOnnx))
                continue;

            var assetName = $"{split.OptionalAssetPrefix}{Path.GetFileName(fileRel)}";
            var dstOnnx = Path.Combine(optOutDir, assetName);
            if (split.QuantizeOptional && quantize is not null)
                await RunQuantizerAsync(quantizeScript, srcOnnx, dstOnnx, quantize, output, cancellationToken);
            else
                File.Move(srcOnnx, dstOnnx, overwrite: true);

            if (File.Exists(srcOnnx))
                File.Delete(srcOnnx);

            summary[id] = new BuildSummaryOptionalItem(
                assetName,
                dstOnnx,
                new FileInfo(dstOnnx).Length,
                await VoiceCatalogValidator.Sha256FileAsync(dstOnnx, cancellationToken));
        }

        rootNode["voices"] = kept;
        await File.WriteAllTextAsync(
            voicesJsonPath,
            rootNode.ToJsonString(ManifestCompiler.JsonOptions) + "\n",
            new UTF8Encoding(false),
            cancellationToken);

        await output.WriteLineAsync($"  split voices: {kept.Count} default, {summary.Count} optional");
        return summary;
    }

    private static async Task QuantizeStagedModelsAsync(
        string stageDir,
        QuantizeSpec spec,
        string quantizeScript,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        var keepSet = new HashSet<string>(spec.KeepFp32Files ?? [], StringComparer.OrdinalIgnoreCase);
        var explicitTargets = spec.TargetFiles is { Count: > 0 }
            ? new HashSet<string>(spec.TargetFiles, StringComparer.OrdinalIgnoreCase)
            : null;

        var onnxFiles = Directory.GetFiles(stageDir, "*.onnx", SearchOption.AllDirectories)
            .OrderBy(p => p, StringComparer.Ordinal)
            .ToArray();

        foreach (var file in onnxFiles)
        {
            var rel = Path.GetRelativePath(stageDir, file).Replace('\\', '/');
            var name = Path.GetFileName(file);
            if (keepSet.Contains(rel) || keepSet.Contains(name))
            {
                await output.WriteLineAsync($"  keeping FP32: {rel}");
                continue;
            }

            if (explicitTargets is not null && !explicitTargets.Contains(rel) && !explicitTargets.Contains(name))
                continue;

            var tmpOut = file + ".q8.tmp";
            await RunQuantizerAsync(quantizeScript, file, tmpOut, spec, output, cancellationToken);
            File.Move(tmpOut, file, overwrite: true);

            // Verify quantized graph loads cleanly in native C# ONNX Runtime
            using var _ = new InferenceSession(file);
        }
    }

    private static async Task RunQuantizerAsync(
        string quantizeScript,
        string inputPath,
        string outputPath,
        QuantizeSpec spec,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        if (!File.Exists(quantizeScript))
            throw new FileNotFoundException($"Generic quantizer script not found: {quantizeScript}");

        var psi = new ProcessStartInfo("uv")
        {
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false
        };
        psi.ArgumentList.Add("run");
        psi.ArgumentList.Add(quantizeScript);
        psi.ArgumentList.Add("--input");
        psi.ArgumentList.Add(inputPath);
        psi.ArgumentList.Add("--output");
        psi.ArgumentList.Add(outputPath);
        psi.ArgumentList.Add("--ops");
        psi.ArgumentList.Add(string.Join(",", spec.OpTypes));
        if (spec.ExcludePrefixes is { Count: > 0 })
        {
            psi.ArgumentList.Add("--exclude-prefixes");
            psi.ArgumentList.Add(string.Join(",", spec.ExcludePrefixes));
        }
        if (spec.FoldBasic)
            psi.ArgumentList.Add("--fold-basic");
        if (spec.VerifySimilarity)
            psi.ArgumentList.Add("--verify-similarity");

        using var proc = Process.Start(psi) ?? throw new InvalidOperationException("Failed to start 'uv run'.");
        var stdoutTask = proc.StandardOutput.ReadToEndAsync(cancellationToken);
        var stderrTask = proc.StandardError.ReadToEndAsync(cancellationToken);
        await proc.WaitForExitAsync(cancellationToken);
        var stdout = await stdoutTask;
        var stderr = await stderrTask;

        if (!string.IsNullOrWhiteSpace(stdout))
            await output.WriteLineAsync("  " + stdout.TrimEnd().Replace("\n", "\n  ", StringComparison.Ordinal));
        if (proc.ExitCode != 0)
            throw new InvalidOperationException($"quantize_onnx.py failed (exit {proc.ExitCode}): {stderr.Trim()}");
    }

    private static async Task DownloadCachedAsync(
        HttpClient httpClient,
        string url,
        string dstPath,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        if (File.Exists(dstPath) && new FileInfo(dstPath).Length > 0)
            return;

        Directory.CreateDirectory(Path.GetDirectoryName(dstPath)!);
        var partPath = dstPath + ".part";
        await output.WriteLineAsync($"  downloading {url}");

        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.UserAgent.ParseAdd(UserAgent);
        using var resp = await httpClient.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
        resp.EnsureSuccessStatusCode();

        await using (var remote = await resp.Content.ReadAsStreamAsync(cancellationToken))
        await using (var local = File.Create(partPath))
        {
            await remote.CopyToAsync(local, cancellationToken);
        }

        File.Move(partPath, dstPath, overwrite: true);
    }
}
