using System.IO.Compression;
using System.Net;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Mersly.DictionaryBuilder;

internal sealed record SourceRecipeFile(
    IReadOnlyDictionary<string, SourceRecipe> Sources);

internal sealed record SourceRecipe(
    string? Url,
    string? Filename = null,
    string? Archive = null,
    string? ExtractMember = null,
    string? Notes = null);

internal sealed record UrlCheckResult(string Key, string Url, bool Ok, bool Skipped, string Detail);

internal static class SourceFetcher
{
    private const string UserAgent = "mersly-resources-dict-fetch/1.0";

    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web)
    {
        WriteIndented = true,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull
    };

    private static readonly string[] DumpExtensions = [".txt", ".u8", ".xml", ".jsonl", ".dict"];

    public static async Task<SourceRecipeFile> LoadSourcesAsync(string path, CancellationToken cancellationToken)
    {
        if (!File.Exists(path))
            throw new IOException($"Sources file not found: {path}");

        await using var stream = File.OpenRead(path);
        return await JsonSerializer.DeserializeAsync<SourceRecipeFile>(stream, JsonOptions, cancellationToken)
            ?? throw new InvalidDataException($"Sources file is empty or invalid: {path}");
    }

    public static Dictionary<string, string> ParseOverrides(IEnumerable<string>? rawItems)
    {
        var overrides = new Dictionary<string, string>(StringComparer.Ordinal);
        if (rawItems is null)
            return overrides;

        foreach (var raw in rawItems)
        {
            if (string.IsNullOrWhiteSpace(raw))
                continue;

            var normalized = raw.Replace(",", "\n", StringComparison.Ordinal);
            foreach (var line in normalized.Split(['\r', '\n'], StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
            {
                var idx = line.IndexOf('=');
                if (idx <= 0 || idx == line.Length - 1)
                    throw new ArgumentException($"Override must be <key>=<url>, got '{line}'.");

                var key = line[..idx].Trim();
                var url = line[(idx + 1)..].Trim();
                if (key.Length == 0 || url.Length == 0)
                    throw new ArgumentException($"Override must be <key>=<url>, got '{line}'.");

                overrides[key] = url;
            }
        }

        return overrides;
    }

    public static async Task<IReadOnlyDictionary<string, string>> FetchPairAsync(
        DictionaryRegistry registry,
        SourceRecipeFile sourcesConfig,
        string pairName,
        string outDir,
        string? mapOutPath,
        IReadOnlyDictionary<string, string> overrides,
        HttpClient httpClient,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        var normalized = pairName.Trim().ToLowerInvariant();
        var pair = registry.Pairs.FirstOrDefault(p => $"{p.From}-{p.To}" == normalized)
            ?? throw new InvalidOperationException(
                $"Unknown pair '{pairName}'. Known pairs: {string.Join(", ", registry.Pairs.Select(p => $"{p.From}-{p.To}"))}.");

        Directory.CreateDirectory(outDir);
        var urlCache = new Dictionary<string, string>(StringComparer.Ordinal);
        var resolved = new Dictionary<string, string>(StringComparer.Ordinal);

        foreach (var key in pair.Sources)
        {
            sourcesConfig.Sources.TryGetValue(key, out var recipe);
            if (recipe is null && !overrides.ContainsKey(key))
                throw new InvalidOperationException($"Source '{key}' is missing from sources.json.");

            var url = overrides.TryGetValue(key, out var overrideUrl)
                ? overrideUrl
                : recipe?.Url;

            if (string.IsNullOrWhiteSpace(url))
            {
                var notes = recipe?.Notes ?? "no URL configured";
                throw new InvalidOperationException(
                    $"Source '{key}' has no automated download URL ({notes}). Provide --url-override {key}=<https-url>.");
            }

            var urlNoQuery = url.Split('?', 2)[0];
            var filename = !string.IsNullOrWhiteSpace(recipe?.Filename)
                ? recipe.Filename!
                : Path.GetFileName(urlNoQuery);
            if (string.IsNullOrWhiteSpace(filename))
                filename = $"{key}.dump";

            var dst = Path.Combine(outDir, filename);
            var isZip = string.Equals(recipe?.Archive, "zip", StringComparison.OrdinalIgnoreCase)
                || urlNoQuery.EndsWith(".zip", StringComparison.OrdinalIgnoreCase);

            if (isZip)
            {
                var rawZip = Path.Combine(outDir, $"{key}.zip");
                if (urlCache.TryGetValue(url, out var cachedZip) && File.Exists(cachedZip))
                    File.Copy(cachedZip, rawZip, overwrite: true);
                else
                {
                    await DownloadFileAsync(httpClient, url, rawZip, output, cancellationToken);
                    urlCache[url] = rawZip;
                }

                ExtractZipMember(rawZip, recipe?.ExtractMember, dst, output);
                if (File.Exists(rawZip))
                    File.Delete(rawZip);
            }
            else if (!File.Exists(dst) || new FileInfo(dst).Length == 0)
            {
                if (urlCache.TryGetValue(url, out var cachedFile) && File.Exists(cachedFile))
                    File.Copy(cachedFile, dst, overwrite: true);
                else
                {
                    await DownloadFileAsync(httpClient, url, dst, output, cancellationToken);
                    urlCache[url] = dst;
                }
            }

            resolved[key] = dst;
        }

        var json = JsonSerializer.Serialize(resolved, JsonOptions) + "\n";
        await output.WriteLineAsync(json.TrimEnd());

        if (!string.IsNullOrWhiteSpace(mapOutPath))
        {
            var mapDir = Path.GetDirectoryName(mapOutPath);
            if (!string.IsNullOrEmpty(mapDir))
                Directory.CreateDirectory(mapDir);
            await File.WriteAllTextAsync(mapOutPath, json, cancellationToken);
        }

        return resolved;
    }

    public static void ExtractZipMember(string zipPath, string? memberHint, string dstPath, TextWriter? output = null)
    {
        using var archive = ZipFile.OpenRead(zipPath);
        var entries = archive.Entries
            .Where(e => !string.IsNullOrEmpty(e.Name))
            .ToArray();

        ZipArchiveEntry? target = null;
        if (!string.IsNullOrWhiteSpace(memberHint))
        {
            var hintName = Path.GetFileName(memberHint);
            target = entries.FirstOrDefault(e =>
                string.Equals(Path.GetFileName(e.FullName), hintName, StringComparison.OrdinalIgnoreCase));
        }

        target ??= entries.FirstOrDefault(e =>
            DumpExtensions.Any(ext => e.Name.EndsWith(ext, StringComparison.OrdinalIgnoreCase)));

        if (target is null)
        {
            var sample = string.Join(", ", entries.Take(10).Select(e => e.FullName));
            throw new InvalidDataException($"Could not find target dump file inside {Path.GetFileName(zipPath)}: {sample}");
        }

        output?.WriteLine($"Extracting {target.FullName} from {Path.GetFileName(zipPath)} -> {Path.GetFileName(dstPath)}");
        var dstDir = Path.GetDirectoryName(dstPath);
        if (!string.IsNullOrEmpty(dstDir))
            Directory.CreateDirectory(dstDir);
        target.ExtractToFile(dstPath, overwrite: true);
    }

    public static async Task<IReadOnlyList<UrlCheckResult>> CheckUrlsAsync(
        SourceRecipeFile sourcesConfig,
        HttpClient httpClient,
        string? summaryFilePath,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        var results = new List<UrlCheckResult>();
        var toCheck = new List<(string Key, string Url)>();

        foreach (var (key, info) in sourcesConfig.Sources.OrderBy(kv => kv.Key, StringComparer.Ordinal))
        {
            if (string.IsNullOrWhiteSpace(info.Url))
                results.Add(new UrlCheckResult(key, string.Empty, true, true, "manual download required"));
            else
                toCheck.Add((key, info.Url!));
        }

        using var gate = new SemaphoreSlim(6);
        var tasks = toCheck.Select(async item =>
        {
            await gate.WaitAsync(cancellationToken);
            try
            {
                return await CheckSingleUrlAsync(httpClient, item.Key, item.Url, cancellationToken);
            }
            finally
            {
                gate.Release();
            }
        });

        results.AddRange(await Task.WhenAll(tasks));
        var ordered = results.OrderBy(r => r.Key, StringComparer.Ordinal).ToArray();
        var checkedCount = ordered.Count(r => !r.Skipped);
        var okCount = ordered.Count(r => !r.Skipped && r.Ok);

        var lines = new List<string>
        {
            $"### Dictionary source URL check ({okCount}/{checkedCount} reachable)"
        };
        foreach (var r in ordered.Where(r => !r.Skipped && r.Ok))
            lines.Add($"- OK `{r.Key}` ({r.Detail})");
        foreach (var r in ordered.Where(r => r.Skipped))
            lines.Add($"- SKIP `{r.Key}` ({r.Detail})");
        foreach (var r in ordered.Where(r => !r.Skipped && !r.Ok))
            lines.Add($"- WARN `{r.Key}` ({r.Detail}, {r.Url})");

        foreach (var line in lines)
            await output.WriteLineAsync(line);

        if (!string.IsNullOrWhiteSpace(summaryFilePath))
        {
            var dir = Path.GetDirectoryName(summaryFilePath);
            if (!string.IsNullOrEmpty(dir))
                Directory.CreateDirectory(dir);
            await File.AppendAllTextAsync(summaryFilePath, string.Join('\n', lines) + "\n", cancellationToken);
        }

        return ordered;
    }

    private static async Task<UrlCheckResult> CheckSingleUrlAsync(
        HttpClient httpClient,
        string key,
        string url,
        CancellationToken cancellationToken)
    {
        try
        {
            using var headReq = new HttpRequestMessage(HttpMethod.Head, url);
            headReq.Headers.UserAgent.ParseAdd(UserAgent);
            using var headResp = await httpClient.SendAsync(headReq, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
            if ((int)headResp.StatusCode is >= 200 and < 400)
                return new UrlCheckResult(key, url, true, false, $"HTTP {(int)headResp.StatusCode}");

            if (headResp.StatusCode is HttpStatusCode.Forbidden or HttpStatusCode.MethodNotAllowed or HttpStatusCode.NotImplemented)
            {
                using var getReq = new HttpRequestMessage(HttpMethod.Get, url);
                getReq.Headers.UserAgent.ParseAdd(UserAgent);
                getReq.Headers.Range = new System.Net.Http.Headers.RangeHeaderValue(0, 0);
                using var getResp = await httpClient.SendAsync(getReq, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
                var ok = (int)getResp.StatusCode is >= 200 and < 400;
                return new UrlCheckResult(key, url, ok, false, $"HTTP {(int)getResp.StatusCode}");
            }

            return new UrlCheckResult(key, url, false, false, $"HTTP {(int)headResp.StatusCode}");
        }
        catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException)
        {
            return new UrlCheckResult(key, url, false, false, $"{ex.GetType().Name}: {ex.Message}");
        }
    }

    private static async Task DownloadFileAsync(
        HttpClient httpClient,
        string url,
        string dstPath,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        await output.WriteLineAsync($"Downloading {url} -> {Path.GetFileName(dstPath)}");
        var partPath = dstPath + ".part";
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.UserAgent.ParseAdd(UserAgent);
        using var resp = await httpClient.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
        resp.EnsureSuccessStatusCode();

        await using (var remote = await resp.Content.ReadAsStreamAsync(cancellationToken))
        await using (var local = File.Create(partPath))
        {
            await remote.CopyToAsync(local, cancellationToken);
        }

        if (new FileInfo(partPath).Length == 0)
        {
            File.Delete(partPath);
            throw new InvalidDataException($"Downloaded file is empty: {url}");
        }

        File.Move(partPath, dstPath, overwrite: true);
    }
}
