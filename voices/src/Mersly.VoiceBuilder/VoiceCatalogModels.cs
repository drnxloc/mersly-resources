using System.Text.Json.Serialization;

namespace Mersly.VoiceBuilder;

internal sealed record VoiceCatalogConfig(
    int SchemaVersion,
    string Tag,
    string Repository,
    IReadOnlyList<string> ModelOrder);

internal sealed record VoiceModelFile(
    string Path,
    long SizeBytes,
    string Sha256,
    string? SourceType = null,
    string? Url = null,
    string? Repository = null,
    string? Revision = null,
    bool? Archive = null);

internal sealed record VoiceOptionalVoice(
    string Id,
    string Name,
    IReadOnlyList<VoiceModelFile> Files,
    string? Version = null,
    string? Region = null,
    bool? Enabled = null);

internal sealed record UpstreamSource(
    string SourceType,
    string Url,
    string? Repository = null,
    string? Revision = null,
    string? ProjectUrl = null);

internal sealed record ArchiveSourceSpec(
    string? SourceType = null,
    string? Repository = null,
    string? Revision = null,
    string? Path = null,
    string? Url = null,
    IReadOnlyList<string>? ExcludePatterns = null);

internal sealed record BuildAssetSpec(
    string TargetPath,
    string? SourceType = null,
    string? Repository = null,
    string? Revision = null,
    string? SourcePath = null,
    string? Url = null,
    bool DecompressGzip = false);

internal sealed record CsvMergeSpec(
    string TargetPath,
    string Header,
    IReadOnlyList<string> Sources);

internal sealed record SplitVoicesSpec(
    string VoicesJsonPath,
    IReadOnlyList<string> DefaultVoiceIds,
    string OptionalAssetPrefix = "",
    bool QuantizeOptional = false);

internal sealed record QuantizeSpec(
    IReadOnlyList<string> OpTypes,
    IReadOnlyList<string>? ExcludePrefixes = null,
    bool FoldBasic = false,
    IReadOnlyList<string>? TargetFiles = null,
    IReadOnlyList<string>? KeepFp32Files = null,
    bool VerifySimilarity = false);

internal sealed record VoiceBuildRecipe(
    string OutputArchive,
    ArchiveSourceSpec? BaseArchive = null,
    IReadOnlyList<BuildAssetSpec>? Assets = null,
    IReadOnlyList<CsvMergeSpec>? CsvMerges = null,
    SplitVoicesSpec? SplitVoices = null,
    QuantizeSpec? Quantize = null,
    string? OptionalSourcesFromModel = null,
    bool EmitOnnxIoSchema = false);

internal sealed record VoiceCatalogModel(
    string Id,
    string Family,
    string Name,
    IReadOnlyDictionary<string, string>? Summary,
    IReadOnlyDictionary<string, string>? Description,
    string Version,
    IReadOnlyList<string> Languages,
    string License,
    string SourceType,
    string? Repository,
    string? BaseUrl,
    bool Enabled,
    IReadOnlyList<VoiceModelFile> Files,
    IReadOnlyList<VoiceOptionalVoice>? OptionalVoices,
    UpstreamSource Upstream,
    VoiceBuildRecipe? Build = null);

internal sealed record ManifestModel(
    string Id,
    string Family,
    string Name,
    IReadOnlyDictionary<string, string>? Summary,
    IReadOnlyDictionary<string, string>? Description,
    string Version,
    IReadOnlyList<string> Languages,
    string License,
    string SourceType,
    string? Repository,
    string? BaseUrl,
    bool Enabled,
    IReadOnlyList<VoiceModelFile> Files,
    IReadOnlyList<VoiceOptionalVoice>? OptionalVoices);

internal sealed record CompiledManifest(
    int SchemaVersion,
    string Tag,
    string Repository,
    IReadOnlyList<ManifestModel> Models);

internal sealed record BuildSummaryOptionalItem(
    string Path,
    string File,
    long SizeBytes,
    string Sha256);

internal sealed record BuildSummaryItem(
    string Zip,
    long SizeBytes,
    string Sha256,
    IReadOnlyDictionary<string, BuildSummaryOptionalItem>? Optional = null);

internal static class VoicePaths
{
    public static string ResolveVoicesRoot(string? explicitRoot = null)
    {
        if (!string.IsNullOrWhiteSpace(explicitRoot))
            return Path.GetFullPath(explicitRoot);

        var dir = new DirectoryInfo(Directory.GetCurrentDirectory());
        while (dir is not null)
        {
            var nested = Path.Combine(dir.FullName, "voices", "catalog", "config.json");
            if (File.Exists(nested))
                return Path.Combine(dir.FullName, "voices");

            var direct = Path.Combine(dir.FullName, "catalog", "config.json");
            if (File.Exists(direct))
                return dir.FullName;

            dir = dir.Parent;
        }

        return Path.Combine(Directory.GetCurrentDirectory(), "voices");
    }

    public static string ConfigPath(string voicesRoot) => Path.Combine(voicesRoot, "catalog", "config.json");
    public static string ModelsDir(string voicesRoot) => Path.Combine(voicesRoot, "catalog", "models");
    public static string ManifestPath(string voicesRoot) => Path.Combine(voicesRoot, "manifest.json");
    public static string UpstreamSnapshotPath(string voicesRoot) => Path.Combine(voicesRoot, "catalog", "upstream-snapshot.json");
    public static string QuantizeScriptPath(string voicesRoot) => Path.Combine(voicesRoot, "scripts", "quantize_onnx.py");
}
