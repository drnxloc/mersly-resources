using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Mersly.VoiceBuilder;

internal static class ManifestCompiler
{
    public static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web)
    {
        WriteIndented = true,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull
    };

    public static (VoiceCatalogConfig Config, IReadOnlyList<VoiceCatalogModel> Models) LoadCatalog(string voicesRoot)
    {
        var configPath = VoicePaths.ConfigPath(voicesRoot);
        var modelsDir = VoicePaths.ModelsDir(voicesRoot);

        if (!File.Exists(configPath))
            throw new IOException($"Catalog config not found: {configPath}");
        if (!Directory.Exists(modelsDir))
            throw new IOException($"Catalog models directory not found: {modelsDir}");

        var config = JsonSerializer.Deserialize<VoiceCatalogConfig>(File.ReadAllText(configPath), JsonOptions)
            ?? throw new InvalidDataException($"Invalid catalog config: {configPath}");

        var byId = new Dictionary<string, VoiceCatalogModel>(StringComparer.Ordinal);
        var seenLower = new HashSet<string>(StringComparer.Ordinal);

        foreach (var file in Directory.GetFiles(modelsDir, "*.json").OrderBy(p => Path.GetFileName(p), StringComparer.Ordinal))
        {
            var model = JsonSerializer.Deserialize<VoiceCatalogModel>(File.ReadAllText(file), JsonOptions)
                ?? throw new InvalidDataException($"Invalid model JSON: {file}");

            var stem = Path.GetFileNameWithoutExtension(file);
            if (string.IsNullOrWhiteSpace(model.Id))
                throw new InvalidDataException($"{Path.GetFileName(file)} is missing a valid string 'id'.");

            var id = model.Id.Trim();
            if (!string.Equals(stem, id, StringComparison.Ordinal))
                throw new InvalidDataException($"{Path.GetFileName(file)} stem '{stem}' does not match model id '{id}'.");

            if (!seenLower.Add(id.ToLowerInvariant()))
                throw new InvalidDataException($"Duplicate model id '{id}' (case-insensitive).");

            byId[id] = model;
        }

        var ordered = new List<VoiceCatalogModel>();
        var added = new HashSet<string>(StringComparer.Ordinal);

        foreach (var id in config.ModelOrder ?? [])
        {
            if (byId.TryGetValue(id, out var model) && added.Add(id))
                ordered.Add(model);
        }

        foreach (var id in byId.Keys.OrderBy(k => k, StringComparer.Ordinal))
        {
            if (added.Add(id))
                ordered.Add(byId[id]);
        }

        return (config, ordered);
    }

    public static CompiledManifest BuildCompiledManifest(VoiceCatalogConfig config, IReadOnlyList<VoiceCatalogModel> models)
    {
        var manifestModels = models.Select(m => new ManifestModel(
            Id: m.Id,
            Family: m.Family,
            Name: m.Name,
            Summary: m.Summary,
            Description: m.Description,
            Version: m.Version,
            Languages: m.Languages,
            License: m.License,
            SourceType: m.SourceType,
            Repository: m.Repository,
            BaseUrl: m.BaseUrl,
            Enabled: m.Enabled,
            Files: m.Files,
            OptionalVoices: m.OptionalVoices?
                .Where(opt => opt.Enabled != false)
                .Select(opt => opt with { Enabled = null })
                .ToArray())).ToArray();

        return new CompiledManifest(
            config.SchemaVersion,
            config.Tag,
            config.Repository,
            manifestModels);
    }

    public static string SerializeJson<T>(T value)
        => JsonSerializer.Serialize(value, JsonOptions).Replace("\r\n", "\n", StringComparison.Ordinal) + "\n";

    public static string RenderManifest(VoiceCatalogConfig config, IReadOnlyList<VoiceCatalogModel> models)
        => SerializeJson(BuildCompiledManifest(config, models));

    public static string WriteManifest(string voicesRoot)
    {
        var (config, models) = LoadCatalog(voicesRoot);
        var rendered = RenderManifest(config, models);
        var output = VoicePaths.ManifestPath(voicesRoot);
        File.WriteAllText(output, rendered);
        return output;
    }

    public static bool CheckSync(string voicesRoot, out string message)
    {
        var (config, models) = LoadCatalog(voicesRoot);
        var rendered = RenderManifest(config, models);
        var manifestPath = VoicePaths.ManifestPath(voicesRoot);

        if (!File.Exists(manifestPath))
        {
            message = $"{manifestPath} does not exist. Run: dotnet run --project voices/src/Mersly.VoiceBuilder -- build-manifest";
            return false;
        }

        var current = File.ReadAllText(manifestPath).Replace("\r\n", "\n", StringComparison.Ordinal);
        if (!string.Equals(current, rendered, StringComparison.Ordinal))
        {
            message = $"{manifestPath} is out of date with voices/catalog/models/*.json. Run: dotnet run --project voices/src/Mersly.VoiceBuilder -- build-manifest";
            return false;
        }

        message = $"OK: manifest.json is in sync with {models.Count} model(s).";
        return true;
    }

    public static IReadOnlyList<string> UpdateFromSummary(string voicesRoot, string summaryPath, string tag)
    {
        if (!File.Exists(summaryPath))
            throw new IOException($"Summary file not found: {summaryPath}");
        if (string.IsNullOrWhiteSpace(tag))
            throw new ArgumentException("Tag must not be blank.", nameof(tag));

        var (config, _) = LoadCatalog(voicesRoot);
        var repository = config.Repository;
        var summary = JsonSerializer.Deserialize<Dictionary<string, BuildSummaryItem>>(File.ReadAllText(summaryPath), JsonOptions)
            ?? throw new InvalidDataException($"Summary file is invalid: {summaryPath}");

        var updatedIds = new List<string>();
        var modelsDir = VoicePaths.ModelsDir(voicesRoot);

        foreach (var (modelId, item) in summary)
        {
            var modelPath = Path.Combine(modelsDir, $"{modelId}.json");
            if (!File.Exists(modelPath))
                continue;

            var model = JsonSerializer.Deserialize<VoiceCatalogModel>(File.ReadAllText(modelPath), JsonOptions)
                ?? throw new InvalidDataException($"Invalid model JSON: {modelPath}");

            var files = model.Files.ToList();
            if (!string.IsNullOrWhiteSpace(item.Zip) && files.Count > 0)
            {
                var assetName = Path.GetFileName(item.Zip);
                files[0] = files[0] with
                {
                    Path = assetName,
                    SizeBytes = item.SizeBytes,
                    Sha256 = item.Sha256.ToLowerInvariant(),
                    SourceType = "github",
                    Url = $"https://github.com/{repository}/releases/download/{tag}/{assetName}"
                };
            }

            IReadOnlyList<VoiceOptionalVoice>? updatedOptionals = model.OptionalVoices;
            if (item.Optional is not null && model.OptionalVoices is not null)
            {
                updatedOptionals = model.OptionalVoices.Select(opt =>
                {
                    if (!item.Optional.TryGetValue(opt.Id, out var optUpdate) || opt.Files.Count == 0)
                        return opt;

                    var optFiles = opt.Files.ToList();
                    optFiles[0] = optFiles[0] with
                    {
                        Path = optUpdate.Path,
                        SizeBytes = optUpdate.SizeBytes,
                        Sha256 = optUpdate.Sha256.ToLowerInvariant(),
                        SourceType = "github",
                        Url = $"https://github.com/{repository}/releases/download/{tag}/{optUpdate.Path}"
                    };
                    return opt with { Files = optFiles };
                }).ToArray();
            }

            var updatedModel = model with
            {
                Version = tag,
                Repository = repository,
                Files = files,
                OptionalVoices = updatedOptionals
            };
            File.WriteAllText(modelPath, SerializeJson(updatedModel));
            updatedIds.Add(modelId);
        }

        if (updatedIds.Count > 0)
        {
            var updatedConfig = config with { Tag = tag };
            File.WriteAllText(VoicePaths.ConfigPath(voicesRoot), SerializeJson(updatedConfig));
            WriteManifest(voicesRoot);
        }

        return updatedIds;
    }
}
