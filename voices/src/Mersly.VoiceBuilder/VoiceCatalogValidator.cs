using System.IO.Compression;
using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using Microsoft.ML.OnnxRuntime;

namespace Mersly.VoiceBuilder;

internal sealed record TargetAsset(
    string Label,
    string ModelId,
    string Path,
    string Url,
    long SizeBytes,
    string Sha256,
    bool IsArchive);

internal sealed record ValidationOutcome(
    int ModelCount,
    IReadOnlyList<string> Warnings,
    IReadOnlyList<string> Errors);

internal static partial class VoiceCatalogValidator
{
    public const int MaxModels = 50;
    public const int MaxOptionalVoicesPerModel = 100;
    public const int MaxUrlLength = 2048;
    public const int MaxPathLength = 260;
    public const int MaxSummaryLength = 200;
    public const int MaxDescriptionLength = 1000;
    public const int MaxSegmentLength = 128;

    private const string UserAgent = "mersly-resources-validator/1.0";

    private static readonly HashSet<string> AllowedSourceTypes = new(["direct", "github", "huggingface"], StringComparer.Ordinal);
    private static readonly HashSet<string> AllowedRegions = new(["bac", "trung", "nam"], StringComparer.OrdinalIgnoreCase);

    internal static readonly HashSet<string> KnownFamilies = new(
        ["piper", "kokoro", "piper-en", "kokoro-en", "vieneu", "vieneu-turbo", "zerotts", "supertonic", "viettiny", "chotu-en"],
        StringComparer.Ordinal);

    internal static readonly HashSet<string> AllowedLicenses = new(
        ["MIT", "Apache-2.0", "BSD-2-Clause", "BSD-3-Clause", "ISC", "MPL-2.0", "CC0-1.0", "Unlicense", "CC-BY-4.0"],
        StringComparer.OrdinalIgnoreCase);

    private static readonly HashSet<string> AllowedVoiceHosts = new(
        [
            "api.github.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "raw.githubusercontent.com",
            "huggingface.co",
            "cdn-lfs.huggingface.co",
            "cas-bridge.xethub.hf.co"
        ],
        StringComparer.OrdinalIgnoreCase);

    private static readonly string[] AllowedHostSuffixes = ["mersly.com", "truyengo.com", "bantool.net"];

    [GeneratedRegex("^[A-Za-z0-9._-]+$")]
    private static partial Regex SafeSegmentRegex();

    [GeneratedRegex("^[0-9a-fA-F]{64}$")]
    private static partial Regex Sha256HexRegex();

    [GeneratedRegex("^[a-z]{2,3}(-[a-z0-9]{2,8})*$")]
    private static partial Regex LangCodeRegex();

    public static bool HasControlChars(string value)
        => value.Any(char.IsControl);

    public static bool IsSafeSegment(string? value, int maxLen = MaxSegmentLength)
    {
        if (string.IsNullOrWhiteSpace(value) || HasControlChars(value))
            return false;
        var trimmed = value.Trim();
        return trimmed.Length > 0
            && trimmed.Length <= maxLen
            && trimmed is not "." and not ".."
            && !trimmed.Contains("..", StringComparison.Ordinal)
            && SafeSegmentRegex().IsMatch(trimmed);
    }

    public static bool IsSafeRepository(string? value)
    {
        if (string.IsNullOrWhiteSpace(value) || HasControlChars(value))
            return false;
        var parts = value.Trim().Split('/');
        return parts.Length == 2 && parts.All(p => IsSafeSegment(p));
    }

    public static bool IsSafeRelativePath(string? value)
    {
        if (string.IsNullOrWhiteSpace(value) || HasControlChars(value))
            return false;
        var path = value.Trim();
        if (path.Length == 0
            || path.Length > MaxPathLength
            || path.StartsWith('/')
            || path.EndsWith('/')
            || path.Contains('\\', StringComparison.Ordinal)
            || path.Contains(':', StringComparison.Ordinal))
        {
            return false;
        }

        return path.Split('/').All(seg => seg.Length > 0 && seg is not "." and not "..");
    }

    public static bool IsValidSha256(string? value)
        => !string.IsNullOrWhiteSpace(value)
            && !HasControlChars(value)
            && Sha256HexRegex().IsMatch(value.Trim());

    public static bool IsAllowedHost(string host)
    {
        var lower = host.ToLowerInvariant();
        if (AllowedVoiceHosts.Contains(lower))
            return true;
        return AllowedHostSuffixes.Any(suffix =>
            lower == suffix || lower.EndsWith($".{suffix}", StringComparison.Ordinal));
    }

    public static bool IsValidHttpsUrl(string? value, bool requireAllowlistedHost = true)
    {
        if (string.IsNullOrWhiteSpace(value) || HasControlChars(value))
            return false;
        var trimmed = value.Trim();
        if (trimmed.Length == 0 || trimmed.Length > MaxUrlLength)
            return false;
        if (!Uri.TryCreate(trimmed, UriKind.Absolute, out var uri)
            || !string.Equals(uri.Scheme, Uri.UriSchemeHttps, StringComparison.OrdinalIgnoreCase)
            || !string.IsNullOrEmpty(uri.UserInfo)
            || string.IsNullOrWhiteSpace(uri.Host))
        {
            return false;
        }

        return !requireAllowlistedHost || IsAllowedHost(uri.Host);
    }

    public static string ResolveFileUrl(VoiceCatalogModel model, VoiceModelFile file, string? revisionOverride = null)
    {
        if (!string.IsNullOrWhiteSpace(file.Url))
            return file.Url.Trim();

        var sourceType = file.SourceType ?? model.SourceType;
        var repository = (file.Repository ?? model.Repository ?? string.Empty).Trim();
        var revision = (file.Revision ?? revisionOverride ?? model.Version).Trim();
        var path = file.Path.Trim();

        return sourceType switch
        {
            "direct" => string.IsNullOrWhiteSpace(model.BaseUrl)
                ? path.TrimStart('/')
                : $"{model.BaseUrl.Trim().TrimEnd('/')}/{path.TrimStart('/')}",
            "github" => $"https://github.com/{repository}/releases/download/{revision}/{path}",
            "huggingface" => $"https://huggingface.co/{repository}/resolve/{revision}/{path}",
            _ => string.Empty
        };
    }

    public static async Task<ValidationOutcome> ValidateCatalogAsync(
        string voicesRoot,
        bool checkSync,
        bool verifyUrls,
        bool verifyOnnx,
        int maxDownloadMb,
        IReadOnlyCollection<string>? targetModels,
        IReadOnlyCollection<string>? changedFiles,
        bool allowNewFamily,
        string? summaryFilePath,
        HttpClient httpClient,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        var errors = new List<string>();
        var warnings = new List<string>();
        var summaryLines = new List<string>();

        var (config, models) = ManifestCompiler.LoadCatalog(voicesRoot);

        if (config.SchemaVersion is not (1 or 2))
            errors.Add($"config: schemaVersion must be 1 or 2 (got {config.SchemaVersion}).");
        if (!IsSafeSegment(config.Tag))
            errors.Add($"config: invalid tag '{config.Tag}'.");
        if (!IsSafeRepository(config.Repository))
            errors.Add($"config: invalid repository '{config.Repository}'.");

        if (models.Count == 0)
            errors.Add("catalog: must contain at least 1 model.");
        else if (models.Count > MaxModels)
            errors.Add($"catalog: exceeds maximum of {MaxModels} models (got {models.Count}).");

        var modelIds = models.Select(m => m.Id).ToHashSet(StringComparer.OrdinalIgnoreCase);
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        foreach (var model in models)
        {
            if (!seen.Add(model.Id.Trim()))
                errors.Add($"catalog: duplicate model id '{model.Id}'.");

            ValidateModel(model, modelIds, errors, warnings, allowNewFamily);
        }

        if (checkSync && !ManifestCompiler.CheckSync(voicesRoot, out var syncMessage))
            errors.Add($"sync: {syncMessage}");

        summaryLines.Add($"### Catalog validation ({models.Count} model(s))");
        foreach (var w in warnings)
            summaryLines.Add($"- WARN: {w}");

        var targetIds = ParseTargetIds(targetModels, changedFiles);
        if ((verifyUrls || verifyOnnx) && errors.Count == 0)
        {
            var targets = CollectTargetAssets(models, targetIds);
            if (targetIds is not null && targets.Count == 0)
            {
                summaryLines.Add("No matching model files selected for remote checks.");
            }
            else
            {
                if (verifyUrls)
                {
                    await output.WriteLineAsync($"Checking {targets.Count} asset URL(s)...");
                    var (okCount, urlErrors) = await VerifyUrlsParallelAsync(targets, httpClient, cancellationToken);
                    errors.AddRange(urlErrors);
                    summaryLines.Add($"#### URL & Content-Length check ({okCount}/{targets.Count} OK)");
                    foreach (var err in urlErrors)
                        summaryLines.Add($"- FAIL: {err}");
                }

                if (verifyOnnx && errors.Count == 0)
                {
                    await output.WriteLineAsync($"Verifying ONNX integrity for {targets.Count} asset(s) (limit {maxDownloadMb} MB)...");
                    var (onnxOk, onnxSkip, onnxErrors) = await VerifyOnnxAssetsAsync(targets, maxDownloadMb, httpClient, cancellationToken);
                    errors.AddRange(onnxErrors);
                    summaryLines.Add($"#### ONNX integrity check ({onnxOk.Count} OK, {onnxSkip.Count} skipped, {onnxErrors.Count} failed)");
                    summaryLines.AddRange(onnxOk);
                    summaryLines.AddRange(onnxSkip);
                    foreach (var err in onnxErrors)
                        summaryLines.Add($"- FAIL: {err}");
                }
            }
        }

        if (errors.Count == 0)
            summaryLines.Add("Status: PASS");
        else
        {
            summaryLines.Add($"#### Failures ({errors.Count})");
            foreach (var err in errors)
                summaryLines.Add($"- {err}");
        }

        if (!string.IsNullOrWhiteSpace(summaryFilePath))
        {
            var dir = Path.GetDirectoryName(summaryFilePath);
            if (!string.IsNullOrEmpty(dir))
                Directory.CreateDirectory(dir);
            await File.AppendAllTextAsync(summaryFilePath, string.Join('\n', summaryLines) + "\n", cancellationToken);
        }

        return new ValidationOutcome(models.Count, warnings, errors);
    }

    internal static void ValidateModel(
        VoiceCatalogModel model,
        IReadOnlySet<string> allModelIds,
        List<string> errors,
        List<string> warnings,
        bool allowNewFamily)
    {
        var ctx = $"model[{model.Id}]";

        if (!IsSafeSegment(model.Id, 64))
            errors.Add($"{ctx}: id must be 1..64 chars matching [A-Za-z0-9._-] without '..'.");

        if (string.IsNullOrWhiteSpace(model.Family) || model.Family.Trim().Length > 64)
            errors.Add($"{ctx}: family must be a non-empty string (<= 64 chars).");
        else if (!KnownFamilies.Contains(model.Family.Trim()))
        {
            var msg = $"{ctx}: family '{model.Family}' is not one of the known mobile families ({string.Join(", ", KnownFamilies.Order())}).";
            warnings.Add(allowNewFamily ? msg : msg + " (Requires mobile app engine support before enabling.)");
        }

        if (string.IsNullOrWhiteSpace(model.Name) || model.Name.Trim().Length > 120)
            errors.Add($"{ctx}: name must be a non-empty string (<= 120 chars).");

        if (!IsSafeSegment(model.Version))
            errors.Add($"{ctx}: version must be 1..128 chars matching [A-Za-z0-9._-] without '..'.");

        if (string.IsNullOrWhiteSpace(model.License) || model.License.Trim().Length > 120)
            errors.Add($"{ctx}: license must be a non-empty string (<= 120 chars).");
        else if (!AllowedLicenses.Contains(model.License.Trim()))
            errors.Add($"{ctx}: license '{model.License}' is not in the closed-source-compatible allowlist ({string.Join(", ", AllowedLicenses.Order())}).");

        if (model.Languages is null || model.Languages.Count == 0)
            errors.Add($"{ctx}: languages must be a non-empty list.");
        else
        {
            foreach (var lang in model.Languages)
            {
                if (string.IsNullOrWhiteSpace(lang) || !LangCodeRegex().IsMatch(lang.Trim().ToLowerInvariant()))
                    errors.Add($"{ctx}: invalid language code '{lang}'.");
            }
        }

        if (!AllowedSourceTypes.Contains(model.SourceType))
            errors.Add($"{ctx}: sourceType must be one of {string.Join(", ", AllowedSourceTypes.Order())}.");

        if (model.Repository is not null && !IsSafeRepository(model.Repository))
            errors.Add($"{ctx}: repository must be 'owner/repo' with safe segments.");

        if (model.BaseUrl is not null && !IsValidHttpsUrl(model.BaseUrl))
            errors.Add($"{ctx}: baseUrl must be an allowed absolute https:// URL without credentials.");

        ValidateLocalizedMap($"{ctx}.summary", model.Summary, MaxSummaryLength, errors);
        ValidateLocalizedMap($"{ctx}.description", model.Description, MaxDescriptionLength, errors);

        if (model.Upstream is null)
            errors.Add($"{ctx}: upstream is required.");
        else
        {
            if (!AllowedSourceTypes.Contains(model.Upstream.SourceType))
                errors.Add($"{ctx}.upstream: sourceType must be one of direct, github, huggingface.");
            if (!IsValidHttpsUrl(model.Upstream.Url))
                errors.Add($"{ctx}.upstream: url must be an allowed absolute https:// URL without credentials.");
            if (model.Upstream.SourceType is "github" or "huggingface" && !IsSafeRepository(model.Upstream.Repository))
                errors.Add($"{ctx}.upstream: repository 'owner/repo' is required for {model.Upstream.SourceType}.");
            if (model.Upstream.Revision is not null && !IsSafeSegment(model.Upstream.Revision))
                errors.Add($"{ctx}.upstream: invalid revision '{model.Upstream.Revision}'.");
            if (model.Upstream.ProjectUrl is not null && !IsValidHttpsUrl(model.Upstream.ProjectUrl, requireAllowlistedHost: false))
                errors.Add($"{ctx}.upstream: projectUrl must be a valid absolute https:// URL without credentials.");
        }

        if (model.Build is not null)
        {
            var bctx = $"{ctx}.build";
            if (!IsSafeRelativePath(model.Build.OutputArchive))
                errors.Add($"{bctx}: outputArchive must be a safe relative path.");

            if (model.Build.Assets is not null)
            {
                for (var i = 0; i < model.Build.Assets.Count; i++)
                {
                    var asset = model.Build.Assets[i];
                    if (!IsSafeRelativePath(asset.TargetPath))
                        errors.Add($"{bctx}.assets[{i}]: invalid targetPath '{asset.TargetPath}'.");
                    if (asset.Url is not null && !IsValidHttpsUrl(asset.Url))
                        errors.Add($"{bctx}.assets[{i}]: url must be an allowed absolute https:// URL.");
                }
            }

            if (model.Build.Quantize is not null && (model.Build.Quantize.OpTypes is null || model.Build.Quantize.OpTypes.Count == 0))
                errors.Add($"{bctx}.quantize: opTypes must be non-empty.");

            if (model.Build.OptionalSourcesFromModel is not null && !allModelIds.Contains(model.Build.OptionalSourcesFromModel))
                errors.Add($"{bctx}: optionalSourcesFromModel '{model.Build.OptionalSourcesFromModel}' does not match any catalog model id.");
        }

        if (model.Files is null || model.Files.Count == 0)
            errors.Add($"{ctx}: files must be a non-empty list.");
        else
        {
            for (var i = 0; i < model.Files.Count; i++)
                ValidateFileEntry($"{ctx}.files[{i}]", model, model.Files[i], errors);
        }

        if (model.OptionalVoices is not null)
        {
            if (model.OptionalVoices.Count > MaxOptionalVoicesPerModel)
                errors.Add($"{ctx}: optionalVoices exceeds limit ({model.OptionalVoices.Count} > {MaxOptionalVoicesPerModel}).");

            var seenOpt = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            for (var i = 0; i < model.OptionalVoices.Count; i++)
            {
                var voice = model.OptionalVoices[i];
                var vctx = $"{ctx}.optionalVoices[{i}]";

                if (!IsSafeSegment(voice.Id, 64))
                    errors.Add($"{vctx}: id must be 1..64 chars matching [A-Za-z0-9._-] without '..'.");
                else if (!seenOpt.Add(voice.Id.Trim()))
                    errors.Add($"{vctx}: duplicate optional voice id '{voice.Id}'.");

                if (string.IsNullOrWhiteSpace(voice.Name) || voice.Name.Trim().Length > 120)
                    errors.Add($"{vctx}: name must be a non-empty string (<= 120 chars).");

                if (voice.Version is not null && !IsSafeSegment(voice.Version))
                    errors.Add($"{vctx}: invalid version '{voice.Version}'.");

                if (voice.Region is not null && !AllowedRegions.Contains(voice.Region.Trim()))
                    errors.Add($"{vctx}: region must be one of: bac, trung, nam.");

                if (voice.Files is null || voice.Files.Count == 0)
                    errors.Add($"{vctx}: files must be a non-empty list.");
                else
                {
                    for (var j = 0; j < voice.Files.Count; j++)
                        ValidateFileEntry($"{vctx}.files[{j}]", model, voice.Files[j], errors, voice.Version);
                }
            }
        }
    }

    private static void ValidateLocalizedMap(
        string ctx,
        IReadOnlyDictionary<string, string>? map,
        int maxLen,
        List<string> errors)
    {
        if (map is null)
            return;

        foreach (var (key, value) in map)
        {
            if (string.IsNullOrWhiteSpace(key) || !LangCodeRegex().IsMatch(key.Trim().ToLowerInvariant()))
                errors.Add($"{ctx}: key '{key}' is not a valid language code.");
            if (string.IsNullOrWhiteSpace(value) || value.Trim().Length > maxLen)
                errors.Add($"{ctx}['{key}']: must be a non-empty string (<= {maxLen} chars).");
        }
    }

    private static void ValidateFileEntry(
        string ctx,
        VoiceCatalogModel model,
        VoiceModelFile file,
        List<string> errors,
        string? revisionOverride = null)
    {
        if (!IsSafeRelativePath(file.Path))
            errors.Add($"{ctx}: invalid relative file path '{file.Path}'.");
        if (file.SizeBytes <= 0)
            errors.Add($"{ctx}: sizeBytes must be > 0 (got {file.SizeBytes}).");
        if (!IsValidSha256(file.Sha256))
            errors.Add($"{ctx}: sha256 must be a 64-character ASCII hex digest.");
        if (file.SourceType is not null && !AllowedSourceTypes.Contains(file.SourceType))
            errors.Add($"{ctx}: invalid sourceType '{file.SourceType}'.");
        if (file.Repository is not null && !IsSafeRepository(file.Repository))
            errors.Add($"{ctx}: invalid repository '{file.Repository}'.");
        if (file.Revision is not null && !IsSafeSegment(file.Revision))
            errors.Add($"{ctx}: invalid revision '{file.Revision}'.");
        if (file.Url is not null && !IsValidHttpsUrl(file.Url))
            errors.Add($"{ctx}: url must be an allowed absolute https:// URL without credentials.");

        var resolved = ResolveFileUrl(model, file, revisionOverride);
        if (!IsValidHttpsUrl(resolved))
            errors.Add($"{ctx}: resolved download URL is invalid or host is not allowlisted: '{resolved}'.");
    }

    private static HashSet<string>? ParseTargetIds(
        IReadOnlyCollection<string>? modelsArg,
        IReadOnlyCollection<string>? filesArg)
    {
        if ((modelsArg is null || modelsArg.Count == 0) && (filesArg is null || filesArg.Count == 0))
            return null;

        var ids = new HashSet<string>(StringComparer.Ordinal);
        foreach (var id in modelsArg ?? [])
        {
            if (!string.IsNullOrWhiteSpace(id))
                ids.Add(id.Trim());
        }

        foreach (var raw in filesArg ?? [])
        {
            if (string.IsNullOrWhiteSpace(raw))
                continue;
            var normalized = raw.Replace('\\', '/');
            if (normalized.EndsWith(".json", StringComparison.OrdinalIgnoreCase)
                && normalized.Contains("catalog/models/", StringComparison.OrdinalIgnoreCase))
            {
                ids.Add(Path.GetFileNameWithoutExtension(normalized));
            }
        }

        return ids;
    }

    private static List<TargetAsset> CollectTargetAssets(
        IReadOnlyList<VoiceCatalogModel> models,
        HashSet<string>? targetIds)
    {
        var list = new List<TargetAsset>();
        foreach (var model in models)
        {
            if (targetIds is not null && !targetIds.Contains(model.Id))
                continue;

            foreach (var f in model.Files)
            {
                list.Add(new TargetAsset(
                    $"{model.Id}/{f.Path}",
                    model.Id,
                    f.Path,
                    ResolveFileUrl(model, f),
                    f.SizeBytes,
                    f.Sha256.ToLowerInvariant(),
                    (f.Archive == true) || f.Path.EndsWith(".zip", StringComparison.OrdinalIgnoreCase)));
            }

            foreach (var opt in (model.OptionalVoices ?? []).Where(o => o.Enabled != false))
            {
                foreach (var f in opt.Files)
                {
                    list.Add(new TargetAsset(
                        $"{model.Id}:opt:{opt.Id}/{f.Path}",
                        model.Id,
                        f.Path,
                        ResolveFileUrl(model, f, opt.Version),
                        f.SizeBytes,
                        f.Sha256.ToLowerInvariant(),
                        (f.Archive == true) || f.Path.EndsWith(".zip", StringComparison.OrdinalIgnoreCase)));
                }
            }
        }

        return list;
    }

    private static async Task<(int OkCount, List<string> Errors)> VerifyUrlsParallelAsync(
        IReadOnlyList<TargetAsset> targets,
        HttpClient httpClient,
        CancellationToken cancellationToken)
    {
        using var gate = new SemaphoreSlim(8);
        var tasks = targets.Select(async asset =>
        {
            await gate.WaitAsync(cancellationToken);
            try
            {
                return await CheckRemoteUrlAsync(httpClient, asset, cancellationToken);
            }
            finally
            {
                gate.Release();
            }
        });

        var results = await Task.WhenAll(tasks);
        var errors = results.Where(r => !r.Ok).Select(r => $"URL check failed [{r.Label}]: {r.Detail}").Order().ToList();
        return (results.Count(r => r.Ok), errors);
    }

    private static async Task<(string Label, bool Ok, string Detail)> CheckRemoteUrlAsync(
        HttpClient httpClient,
        TargetAsset asset,
        CancellationToken cancellationToken)
    {
        try
        {
            using var head = new HttpRequestMessage(HttpMethod.Head, asset.Url);
            head.Headers.UserAgent.ParseAdd(UserAgent);
            using var headResp = await httpClient.SendAsync(head, HttpCompletionOption.ResponseHeadersRead, cancellationToken);

            HttpResponseMessage? activeResp = headResp;
            HttpResponseMessage? rangeResp = null;
            try
            {
                if (headResp.StatusCode is HttpStatusCode.Forbidden or HttpStatusCode.MethodNotAllowed or HttpStatusCode.NotImplemented
                    || (headResp.IsSuccessStatusCode && TryGetTotalLength(headResp) is null))
                {
                    using var get = new HttpRequestMessage(HttpMethod.Get, asset.Url);
                    get.Headers.UserAgent.ParseAdd(UserAgent);
                    get.Headers.Range = new RangeHeaderValue(0, 0);
                    rangeResp = await httpClient.SendAsync(get, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
                    activeResp = rangeResp;
                }

                var code = (int)activeResp.StatusCode;
                if (code is not (200 or 206))
                    return (asset.Label, false, $"HTTP {code} for {asset.Url}");

                var total = TryGetTotalLength(activeResp);
                if (total is null)
                    return (asset.Label, false, $"Missing Content-Length/Content-Range for {asset.Url}");
                if (total.Value != asset.SizeBytes)
                    return (asset.Label, false, $"Size mismatch: remote={total.Value} != manifest={asset.SizeBytes} for {asset.Url}");

                return (asset.Label, true, $"HTTP {code}, {total.Value} bytes");
            }
            finally
            {
                rangeResp?.Dispose();
            }
        }
        catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException)
        {
            return (asset.Label, false, $"{ex.GetType().Name}: {ex.Message} ({asset.Url})");
        }
    }

    private static long? TryGetTotalLength(HttpResponseMessage response)
    {
        if (response.StatusCode == HttpStatusCode.PartialContent && response.Content.Headers.ContentRange?.Length is { } rangeLen)
            return rangeLen;
        return response.Content.Headers.ContentLength;
    }

    private static async Task<(List<string> Ok, List<string> Skipped, List<string> Errors)> VerifyOnnxAssetsAsync(
        IReadOnlyList<TargetAsset> targets,
        int maxDownloadMb,
        HttpClient httpClient,
        CancellationToken cancellationToken)
    {
        var maxBytes = maxDownloadMb * 1024L * 1024L;
        var ok = new List<string>();
        var skipped = new List<string>();
        var errors = new List<string>();
        var tmpDir = Directory.CreateTempSubdirectory("mersly-voice-validate-").FullName;

        try
        {
            foreach (var asset in targets)
            {
                if (asset.SizeBytes > maxBytes)
                {
                    skipped.Add($"- SKIP `{asset.Label}` ({asset.SizeBytes / (1024d * 1024d):F1} MB > {maxDownloadMb} MB limit)");
                    continue;
                }

                var dst = Path.Combine(tmpDir, Path.GetFileName(asset.Path));
                var extractDir = Path.Combine(tmpDir, $"extract_{Path.GetFileNameWithoutExtension(dst)}");
                try
                {
                    using var req = new HttpRequestMessage(HttpMethod.Get, asset.Url);
                    req.Headers.UserAgent.ParseAdd(UserAgent);
                    using var resp = await httpClient.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
                    resp.EnsureSuccessStatusCode();

                    await using (var remote = await resp.Content.ReadAsStreamAsync(cancellationToken))
                    await using (var local = File.Create(dst))
                    {
                        await remote.CopyToAsync(local, cancellationToken);
                    }

                    var actualSize = new FileInfo(dst).Length;
                    if (actualSize != asset.SizeBytes)
                    {
                        errors.Add($"ONNX check failed [{asset.Label}]: size {actualSize} != expected {asset.SizeBytes}");
                        continue;
                    }

                    var actualSha = await Sha256FileAsync(dst, cancellationToken);
                    if (!string.Equals(actualSha, asset.Sha256, StringComparison.OrdinalIgnoreCase))
                    {
                        errors.Add($"ONNX check failed [{asset.Label}]: sha256 {actualSha} != expected {asset.Sha256}");
                        continue;
                    }

                    var onnxFiles = new List<string>();
                    if (asset.IsArchive)
                    {
                        if (Directory.Exists(extractDir))
                            Directory.Delete(extractDir, recursive: true);
                        Directory.CreateDirectory(extractDir);

                        using var zip = ZipFile.OpenRead(dst);
                        var bad = zip.Entries
                            .Select(e => e.FullName.TrimEnd('/'))
                            .Where(name => !string.IsNullOrEmpty(name) && !IsSafeRelativePath(name))
                            .Take(5)
                            .ToArray();
                        if (bad.Length > 0)
                        {
                            errors.Add($"ONNX check failed [{asset.Label}]: unsafe zip entries [{string.Join(", ", bad)}]");
                            continue;
                        }

                        zip.ExtractToDirectory(extractDir, overwriteFiles: true);
                        onnxFiles.AddRange(Directory.GetFiles(extractDir, "*.onnx", SearchOption.AllDirectories).Order());
                        if (onnxFiles.Count == 0)
                        {
                            errors.Add($"ONNX check failed [{asset.Label}]: zip archive contains no .onnx files");
                            continue;
                        }
                    }
                    else if (dst.EndsWith(".onnx", StringComparison.OrdinalIgnoreCase))
                    {
                        onnxFiles.Add(dst);
                    }

                    foreach (var onnxFile in onnxFiles)
                    {
                        using var session = new InferenceSession(onnxFile);
                    }

                    ok.Add($"- OK `{asset.Label}` (sha256 verified, {asset.SizeBytes / (1024d * 1024d):F1} MB, loaded {onnxFiles.Count} onnx graph(s))");
                }
                catch (Exception ex)
                {
                    errors.Add($"ONNX check failed [{asset.Label}]: {ex.GetType().Name}: {ex.Message}");
                }
                finally
                {
                    if (File.Exists(dst))
                        File.Delete(dst);
                    if (Directory.Exists(extractDir))
                        Directory.Delete(extractDir, recursive: true);
                }
            }
        }
        finally
        {
            if (Directory.Exists(tmpDir))
                Directory.Delete(tmpDir, recursive: true);
        }

        return (ok, skipped, errors);
    }

    public static async Task<string> Sha256FileAsync(string path, CancellationToken cancellationToken)
    {
        await using var stream = File.OpenRead(path);
        return Convert.ToHexStringLower(await SHA256.HashDataAsync(stream, cancellationToken));
    }
}
