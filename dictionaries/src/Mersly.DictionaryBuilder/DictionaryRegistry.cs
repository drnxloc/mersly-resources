using System.Text.Json.Nodes;

namespace Mersly.DictionaryBuilder;

internal sealed class DictionaryRegistryException(string message) : Exception(message);

internal sealed record RegistryLanguage(
    string Code,
    string Segmentation,
    int MaxWindow,
    bool FoldDiacritics,
    IReadOnlyList<string> Aliases,
    string Inflection);

internal sealed record RegistrySource(
    string Key,
    string Adapter,
    string Name,
    string Url,
    string Licence,
    string LicenceUrl,
    string Attribution,
    IReadOnlyDictionary<string, string> Options);

internal sealed record RegistryPair(
    string From,
    string To,
    IReadOnlyList<string> Sources,
    string Licence,
    string LicenceUrl,
    int MaxExamplesPerSense);

/// <summary>Languages, sources, and pairs the build knows, read from <c>dictionary-registry.json</c>.</summary>
internal sealed class DictionaryRegistry
{
    private const string ResourceSuffix = "dictionary-registry.json";
    private static readonly string[] Segmentations = ["words", "chars", "prefix"];
    private static readonly string[] Inflections = ["none", "ja", "ko"];

    private DictionaryRegistry(
        IReadOnlyList<RegistryLanguage> languages,
        IReadOnlyList<RegistrySource> sources,
        IReadOnlyList<RegistryPair> pairs)
    {
        Languages = languages;
        Sources = sources;
        Pairs = pairs;
    }

    public IReadOnlyList<RegistryLanguage> Languages { get; }

    public IReadOnlyList<RegistrySource> Sources { get; }

    public IReadOnlyList<RegistryPair> Pairs { get; }

    public RegistryLanguage Language(string code) => Languages.Single(language => language.Code == code);

    public RegistrySource Source(string key) => Sources.Single(source => source.Key == key);

    public RegistryPair? Pair(string from, string to) =>
        Pairs.SingleOrDefault(pair => pair.From == from && pair.To == to);

    public static DictionaryRegistry LoadEmbedded()
    {
        var assembly = typeof(DictionaryRegistry).Assembly;
        var name = assembly.GetManifestResourceNames().Single(item => item.EndsWith(ResourceSuffix, StringComparison.Ordinal));
        using var stream = assembly.GetManifestResourceStream(name)!;
        return Load(stream);
    }

    public static DictionaryRegistry Load(Stream stream)
    {
        JsonNode? root;
        try
        {
            root = JsonNode.Parse(stream);
        }
        catch (System.Text.Json.JsonException exception)
        {
            throw new DictionaryRegistryException($"$: not valid JSON: {exception.Message}");
        }

        if (root is not JsonObject document)
            throw new DictionaryRegistryException("$: the registry must be a JSON object.");

        var defaults = Object(document, "$", "defaults");
        var defaultLicence = Text(defaults, "$.defaults", "licence", 200);
        var defaultLicenceUrl = Text(defaults, "$.defaults", "licenceUrl", 500);
        var defaultExamples = Number(defaults, "$.defaults", "maxExamplesPerSense", 0, 3);

        var languages = new List<RegistryLanguage>();
        foreach (var (node, path) in Items(document, "$", "languages"))
        {
            var language = AsObject(node, path);
            var code = Text(language, path, "code", 20);
            if (!SupportedLanguages.IsValid(code))
                throw Fail($"{path}.code", $"'{code}' is not an active language code");
            if (languages.Any(item => item.Code == code))
                throw Fail($"{path}.code", $"'{code}' is listed twice");

            var segmentation = Text(language, path, "segmentation", 20);
            if (!Segmentations.Contains(segmentation))
                throw Fail($"{path}.segmentation", $"must be one of {string.Join(", ", Segmentations)}");
            var inflection = Text(language, path, "inflection", 20);
            if (!Inflections.Contains(inflection))
                throw Fail($"{path}.inflection", $"must be one of {string.Join(", ", Inflections)}");

            var aliases = Strings(language, path, "aliases");
            for (var index = 0; index < aliases.Count; index++)
            {
                if (!SupportedLanguages.IsValid(aliases[index]))
                    throw Fail($"{path}.aliases[{index}]", $"'{aliases[index]}' is not an active language code");
            }

            if (aliases.Count is < 1 or > 8 || !aliases.Contains(code))
                throw Fail($"{path}.aliases", $"must hold 1 to 8 codes and include '{code}'");

            languages.Add(new RegistryLanguage(
                code,
                segmentation,
                Number(language, path, "maxWindow", 1, 16),
                Boolean(language, path, "foldDiacritics"),
                aliases,
                inflection));
        }

        var sources = new List<RegistrySource>();
        foreach (var (node, path) in Items(document, "$", "sources"))
        {
            var source = AsObject(node, path);
            var key = Text(source, path, "key", 40);
            if (sources.Any(item => item.Key == key))
                throw Fail($"{path}.key", $"'{key}' is listed twice");
            var adapter = Text(source, path, "adapter", 40);
            if (!SourceAdapters.Names.Contains(adapter))
                throw Fail($"{path}.adapter", $"unknown adapter '{adapter}'");

            var options = new Dictionary<string, string>(StringComparer.Ordinal);
            if (source["options"] is JsonObject optionObject)
            {
                foreach (var (name, value) in optionObject)
                    options[name] = value?.GetValue<string>() ?? string.Empty;
            }

            sources.Add(new RegistrySource(
                key,
                adapter,
                Text(source, path, "name", 200),
                Text(source, path, "url", 500),
                Text(source, path, "licence", 200),
                Text(source, path, "licenceUrl", 500),
                Text(source, path, "attribution", 1000),
                options));
        }

        var pairs = new List<RegistryPair>();
        foreach (var (node, path) in Items(document, "$", "pairs"))
        {
            var pair = AsObject(node, path);
            var from = Text(pair, path, "from", 20);
            var to = Text(pair, path, "to", 20);
            if (!languages.Any(item => item.Code == from))
                throw Fail($"{path}.from", $"'{from}' is not a registry language");
            if (!languages.Any(item => item.Code == to))
                throw Fail($"{path}.to", $"'{to}' is not a registry language");
            if (pairs.Any(item => item.From == from && item.To == to))
                throw Fail(path, $"the pair {from}-{to} is listed twice");

            var pairSources = Strings(pair, path, "sources");
            if (pairSources.Count == 0)
                throw Fail($"{path}.sources", "must name at least one source");
            for (var index = 0; index < pairSources.Count; index++)
            {
                if (!sources.Any(item => item.Key == pairSources[index]))
                    throw Fail($"{path}.sources[{index}]", $"unknown source '{pairSources[index]}'");
            }

            pairs.Add(new RegistryPair(
                from,
                to,
                pairSources,
                pair["licence"] is null ? defaultLicence : Text(pair, path, "licence", 200),
                pair["licenceUrl"] is null ? defaultLicenceUrl : Text(pair, path, "licenceUrl", 500),
                pair["maxExamplesPerSense"] is null ? defaultExamples : Number(pair, path, "maxExamplesPerSense", 0, 3)));
        }

        return new DictionaryRegistry(languages, sources, pairs);
    }

    private static DictionaryRegistryException Fail(string path, string message) => new($"{path}: {message}");

    private static JsonObject AsObject(JsonNode? node, string path)
        => node as JsonObject ?? throw Fail(path, "must be an object");

    private static JsonObject Object(JsonObject parent, string parentPath, string name)
        => parent[name] as JsonObject ?? throw Fail($"{parentPath}.{name}", "is required");

    private static IEnumerable<(JsonNode? Node, string Path)> Items(JsonObject parent, string parentPath, string name)
    {
        if (parent[name] is not JsonArray array)
            throw Fail($"{parentPath}.{name}", "must be an array");
        for (var index = 0; index < array.Count; index++)
            yield return (array[index], $"{parentPath}.{name}[{index}]");
    }

    private static string Text(JsonObject parent, string parentPath, string name, int maxLength)
    {
        var value = parent[name] is JsonValue json && json.TryGetValue<string>(out var text) ? text : null;
        if (string.IsNullOrWhiteSpace(value))
            throw Fail($"{parentPath}.{name}", "must not be blank");
        if (value.Length > maxLength)
            throw Fail($"{parentPath}.{name}", $"must be at most {maxLength} characters");
        return value;
    }

    private static int Number(JsonObject parent, string parentPath, string name, int min, int max)
    {
        var value = parent[name] is JsonValue json && json.TryGetValue<int>(out var number) ? number : (int?)null;
        if (value is null || value < min || value > max)
            throw Fail($"{parentPath}.{name}", $"must be a number from {min} to {max}");
        return value.Value;
    }

    private static bool Boolean(JsonObject parent, string parentPath, string name)
        => parent[name] is JsonValue json && json.TryGetValue<bool>(out var value)
            ? value
            : throw Fail($"{parentPath}.{name}", "must be true or false");

    private static List<string> Strings(JsonObject parent, string parentPath, string name)
    {
        if (parent[name] is not JsonArray array)
            throw Fail($"{parentPath}.{name}", "must be an array");
        var values = new List<string>();
        for (var index = 0; index < array.Count; index++)
        {
            if (array[index] is JsonValue json && json.TryGetValue<string>(out var text) && !string.IsNullOrWhiteSpace(text))
                values.Add(text);
            else
                throw Fail($"{parentPath}.{name}[{index}]", "must be a non-blank string");
        }

        return values;
    }
}
