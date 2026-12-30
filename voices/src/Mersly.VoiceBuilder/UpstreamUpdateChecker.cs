using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Mersly.VoiceBuilder;

internal sealed record UpstreamSnapshotEntry(
    string SourceType,
    string Repository,
    string Branch,
    string LatestRevision,
    string? PinnedRevision,
    bool HasUpdate,
    IReadOnlyList<string>? LiveVoices,
    IReadOnlyList<string> AffectedModels);

internal sealed record UpstreamSnapshotDocument(
    int SchemaVersion,
    IReadOnlyList<UpstreamSnapshotEntry> Upstreams);

internal sealed record UpstreamUpdateDiff(
    IReadOnlyList<UpstreamSnapshotEntry> UpdatedEntries,
    IReadOnlyDictionary<string, IReadOnlyList<string>> NewLiveVoicesByRepo,
    IReadOnlyDictionary<string, IReadOnlyList<string>> RemovedLiveVoicesByRepo,
    IReadOnlyList<string> Warnings);

internal static partial class UpstreamUpdateChecker
{
    private const string UserAgent = "mersly-resources-check/1.0";
    private const string NghiTtsRepo = "nghimestudio/nghitts";
    private const string NghiTtsLiveModelsUrl = "https://nghitts.app/api/models";

    [GeneratedRegex("^[0-9a-fA-F]{40}$")]
    private static partial Regex CommitShaRegex();

    [GeneratedRegex("\\s+")]
    private static partial Regex MultiSpaceRegex();

    private static string KeyOf(string sourceType, string repository, string branch)
        => $"{sourceType}\u0000{repository}\u0000{branch}";

    internal static UpstreamUpdateDiff ComputeUpstreamDiff(
        UpstreamSnapshotDocument? previous,
        IReadOnlyList<UpstreamSnapshotEntry> current,
        IReadOnlyList<string> warnings)
    {
        var prevByKey = (previous?.Upstreams ?? [])
            .ToDictionary(u => KeyOf(u.SourceType, u.Repository, u.Branch), StringComparer.OrdinalIgnoreCase);

        var updated = new List<UpstreamSnapshotEntry>();
        var newLiveByRepo = new Dictionary<string, IReadOnlyList<string>>(StringComparer.OrdinalIgnoreCase);
        var removedLiveByRepo = new Dictionary<string, IReadOnlyList<string>>(StringComparer.OrdinalIgnoreCase);

        foreach (var entry in current)
        {
            var hasPrev = prevByKey.TryGetValue(KeyOf(entry.SourceType, entry.Repository, entry.Branch), out var prev);
            if (entry.HasUpdate || (hasPrev && !string.Equals(prev!.LatestRevision, entry.LatestRevision, StringComparison.OrdinalIgnoreCase)))
                updated.Add(entry);

            if (entry.LiveVoices is not null && prev?.LiveVoices is { } prevLive)
            {
                var prevSet = prevLive.ToHashSet(StringComparer.OrdinalIgnoreCase);
                var currSet = entry.LiveVoices.ToHashSet(StringComparer.OrdinalIgnoreCase);
                var added = entry.LiveVoices.Where(v => !prevSet.Contains(v)).OrderBy(v => v, StringComparer.OrdinalIgnoreCase).ToList();
                var removed = prevLive.Where(v => !currSet.Contains(v)).OrderBy(v => v, StringComparer.OrdinalIgnoreCase).ToList();
                if (added.Count > 0)
                    newLiveByRepo[entry.Repository] = added;
                if (removed.Count > 0)
                    removedLiveByRepo[entry.Repository] = removed;
            }
        }

        return new UpstreamUpdateDiff(updated, newLiveByRepo, removedLiveByRepo, warnings);
    }

    public static async Task<UpstreamUpdateDiff> CheckAsync(
        string voicesRoot,
        bool writeSnapshot,
        string? summaryFilePath,
        string? jsonOutPath,
        HttpClient httpClient,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        var (_, models) = ManifestCompiler.LoadCatalog(voicesRoot);
        var snapshotPath = VoicePaths.UpstreamSnapshotPath(voicesRoot);
        UpstreamSnapshotDocument? previous = null;
        if (File.Exists(snapshotPath))
        {
            previous = JsonSerializer.Deserialize<UpstreamSnapshotDocument>(
                await File.ReadAllTextAsync(snapshotPath, cancellationToken),
                ManifestCompiler.JsonOptions);
        }

        var prevByKey = (previous?.Upstreams ?? [])
            .ToDictionary(u => KeyOf(u.SourceType, u.Repository, u.Branch), StringComparer.OrdinalIgnoreCase);

        var groups = models
            .Where(m => !string.IsNullOrWhiteSpace(m.Upstream.Repository))
            .GroupBy(m => (
                SourceType: m.Upstream.SourceType.Trim().ToLowerInvariant(),
                Repository: m.Upstream.Repository!.Trim(),
                Revision: string.IsNullOrWhiteSpace(m.Upstream.Revision) ? "main" : m.Upstream.Revision.Trim()))
            .OrderBy(g => g.Key.SourceType, StringComparer.Ordinal)
            .ThenBy(g => g.Key.Repository, StringComparer.OrdinalIgnoreCase)
            .ThenBy(g => g.Key.Revision, StringComparer.Ordinal)
            .ToList();

        var ghToken = Environment.GetEnvironmentVariable("GH_TOKEN")
            ?? Environment.GetEnvironmentVariable("GITHUB_TOKEN");
        var hfToken = Environment.GetEnvironmentVariable("HF_TOKEN");

        var warnings = new List<string>();
        var currentEntries = new List<UpstreamSnapshotEntry>();

        foreach (var group in groups)
        {
            var (sourceType, repo, rawRevision) = group.Key;
            var isPinnedSha = CommitShaRegex().IsMatch(rawRevision);
            var branch = isPinnedSha ? "main" : rawRevision;
            var pinned = isPinnedSha ? rawRevision.ToLowerInvariant() : null;
            var affected = group.Select(m => m.Id).OrderBy(id => id, StringComparer.Ordinal).ToArray();

            prevByKey.TryGetValue(KeyOf(sourceType, repo, branch), out var prevEntry);
            string latestRevision = prevEntry?.LatestRevision ?? rawRevision;
            IReadOnlyList<string>? liveVoices = prevEntry?.LiveVoices;

            try
            {
                if (sourceType == "huggingface")
                {
                    var url = $"https://huggingface.co/api/models/{repo}";
                    var json = await GetStringWithRetryAsync(httpClient, url, hfToken, cancellationToken);
                    using var doc = JsonDocument.Parse(json);
                    if (doc.RootElement.TryGetProperty("sha", out var shaEl) && shaEl.GetString() is { Length: > 0 } sha)
                        latestRevision = sha.ToLowerInvariant();
                }
                else if (sourceType == "github")
                {
                    var url = $"https://api.github.com/repos/{repo}/commits/{Uri.EscapeDataString(branch)}";
                    var json = await GetStringWithRetryAsync(
                        httpClient, url, ghToken, cancellationToken, accept: "application/vnd.github+json");
                    using var doc = JsonDocument.Parse(json);
                    if (doc.RootElement.TryGetProperty("sha", out var shaEl) && shaEl.GetString() is { Length: > 0 } sha)
                        latestRevision = sha.ToLowerInvariant();

                    if (string.Equals(repo, NghiTtsRepo, StringComparison.OrdinalIgnoreCase))
                        liveVoices = await FetchNghiTtsLiveVoicesAsync(httpClient, warnings, cancellationToken);
                }
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception ex)
            {
                warnings.Add($"Failed checking upstream {sourceType}:{repo}: {ex.Message}");
            }

            var hasUpdate = pinned is not null
                ? !string.Equals(pinned, latestRevision, StringComparison.OrdinalIgnoreCase)
                : prevEntry is not null && !string.Equals(prevEntry.LatestRevision, latestRevision, StringComparison.OrdinalIgnoreCase);

            var entry = new UpstreamSnapshotEntry(
                SourceType: sourceType,
                Repository: repo,
                Branch: branch,
                LatestRevision: latestRevision,
                PinnedRevision: pinned,
                HasUpdate: hasUpdate,
                LiveVoices: liveVoices,
                AffectedModels: affected);

            currentEntries.Add(entry);
            await output.WriteLineAsync($"  {sourceType}:{repo} ({branch}) latest={ShortSha(latestRevision)} pinned={ShortSha(pinned)} update={hasUpdate}");
        }

        var diff = ComputeUpstreamDiff(previous, currentEntries, warnings);
        var document = new UpstreamSnapshotDocument(SchemaVersion: 1, Upstreams: currentEntries);

        if (writeSnapshot)
        {
            var dir = Path.GetDirectoryName(snapshotPath);
            if (!string.IsNullOrEmpty(dir))
                Directory.CreateDirectory(dir);
            await File.WriteAllTextAsync(snapshotPath, ManifestCompiler.SerializeJson(document), cancellationToken);
            await output.WriteLineAsync($"Wrote {snapshotPath} with {currentEntries.Count} upstream(s).");
        }

        if (!string.IsNullOrWhiteSpace(jsonOutPath))
        {
            var dir = Path.GetDirectoryName(jsonOutPath);
            if (!string.IsNullOrEmpty(dir))
                Directory.CreateDirectory(dir);
            await File.WriteAllTextAsync(jsonOutPath, ManifestCompiler.SerializeJson(document), cancellationToken);
        }

        if (!string.IsNullOrWhiteSpace(summaryFilePath))
        {
            var dir = Path.GetDirectoryName(summaryFilePath);
            if (!string.IsNullOrEmpty(dir))
                Directory.CreateDirectory(dir);
            await File.WriteAllTextAsync(summaryFilePath, BuildMarkdownSummary(currentEntries, diff), cancellationToken);
        }

        return diff;
    }

    private static async Task<IReadOnlyList<string>?> FetchNghiTtsLiveVoicesAsync(
        HttpClient httpClient,
        List<string> warnings,
        CancellationToken cancellationToken)
    {
        try
        {
            var json = await GetStringWithRetryAsync(httpClient, NghiTtsLiveModelsUrl, bearerToken: null, cancellationToken);
            using var doc = JsonDocument.Parse(json);
            if (!doc.RootElement.TryGetProperty("models", out var modelsEl) || modelsEl.ValueKind != JsonValueKind.Array)
                return null;

            return modelsEl.EnumerateArray()
                .Select(el => el.GetString()?.Trim())
                .Where(s => !string.IsNullOrEmpty(s))
                .Select(s => SanitizeDisplayName(s!))
                .Distinct(StringComparer.OrdinalIgnoreCase)
                .OrderBy(s => s, StringComparer.OrdinalIgnoreCase)
                .ToArray();
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception ex)
        {
            warnings.Add($"Could not fetch NghiTTS live voice list ({NghiTtsLiveModelsUrl}): {ex.Message}");
            return null;
        }
    }

    private static async Task<string> GetStringWithRetryAsync(
        HttpClient httpClient,
        string url,
        string? bearerToken,
        CancellationToken cancellationToken,
        string? accept = null)
    {
        for (var attempt = 0; attempt < 3; attempt++)
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            req.Headers.UserAgent.ParseAdd(UserAgent);
            if (!string.IsNullOrWhiteSpace(accept))
                req.Headers.Accept.ParseAdd(accept);
            if (!string.IsNullOrWhiteSpace(bearerToken))
                req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", bearerToken);

            using var resp = await httpClient.SendAsync(req, cancellationToken);
            if ((resp.StatusCode is HttpStatusCode.TooManyRequests || (int)resp.StatusCode >= 500) && attempt < 2)
            {
                await Task.Delay(TimeSpan.FromSeconds(1 << attempt), cancellationToken);
                continue;
            }

            resp.EnsureSuccessStatusCode();
            return await resp.Content.ReadAsStringAsync(cancellationToken);
        }

        throw new HttpRequestException($"Failed to fetch {url} after retries.");
    }

    private static string SanitizeDisplayName(string raw)
    {
        var cleaned = raw
            .Replace('\u2014', '-')
            .Replace('\u2013', '-')
            .Replace('\u00B7', ',')
            .Replace("\r", " ", StringComparison.Ordinal)
            .Replace("\n", " ", StringComparison.Ordinal)
            .Replace("\t", " ", StringComparison.Ordinal);

        return MultiSpaceRegex().Replace(cleaned, " ").Trim();
    }

    private static string ShortSha(string? value)
        => string.IsNullOrWhiteSpace(value) ? "branch" : (value.Length > 12 ? value[..12] : value);

    private static string BuildMarkdownSummary(
        IReadOnlyList<UpstreamSnapshotEntry> all,
        UpstreamUpdateDiff diff)
    {
        var sb = new StringBuilder();
        sb.AppendLine("### Curated Upstream Update Check");
        sb.AppendLine();
        sb.AppendLine($"- Checked upstreams: **{all.Count}**");
        sb.AppendLine($"- Upstreams with newer revisions: **{diff.UpdatedEntries.Count}**");

        if (diff.UpdatedEntries.Count > 0)
        {
            sb.AppendLine();
            sb.AppendLine("| Upstream | Pinned | Latest | Affected models |");
            sb.AppendLine("| --- | --- | --- | --- |");
            foreach (var entry in diff.UpdatedEntries)
            {
                sb.AppendLine($"| `{entry.SourceType}:{entry.Repository}` | `{ShortSha(entry.PinnedRevision)}` | `{ShortSha(entry.LatestRevision)}` | {string.Join(", ", entry.AffectedModels.Select(m => $"`{m}`"))} |");
            }

            var targets = diff.UpdatedEntries
                .SelectMany(e => e.AffectedModels)
                .Distinct(StringComparer.Ordinal)
                .OrderBy(id => id, StringComparer.Ordinal)
                .ToArray();
            if (targets.Length > 0)
            {
                sb.AppendLine();
                sb.AppendLine("To rebuild updated curated packs:");
                sb.AppendLine("```bash");
                sb.AppendLine($"gh workflow run build-voices.yml -f targets={string.Join(",", targets)} -f tag=models-vNext -f publish_release=true -f update_catalog=true");
                sb.AppendLine("```");
            }
        }

        foreach (var (repo, added) in diff.NewLiveVoicesByRepo)
        {
            sb.AppendLine();
            sb.AppendLine($"- New live voices detected on `{repo}`: {string.Join(", ", added)}");
        }

        foreach (var (repo, removed) in diff.RemovedLiveVoicesByRepo)
            sb.AppendLine($"- Removed live voices detected on `{repo}`: {string.Join(", ", removed)}");

        if (diff.Warnings.Count > 0)
        {
            sb.AppendLine();
            sb.AppendLine("Warnings:");
            foreach (var w in diff.Warnings)
                sb.AppendLine($"- {w}");
        }

        return sb.ToString();
    }
}
