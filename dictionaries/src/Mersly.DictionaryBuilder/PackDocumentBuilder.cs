using System.Text;

namespace Mersly.DictionaryBuilder;

internal sealed class DictionaryBuildException(string message) : Exception(message);

/// <summary>One source's entries with the facts the document header records about it.</summary>
internal sealed record BuilderSource(
    RegistrySource Source,
    string Snapshot,
    string FileSha256,
    IReadOnlyList<BuildEntry> Entries,
    SourceReport Report);

internal sealed record BuiltEntry(BuildEntry Entry, int Source);

internal sealed record BuiltPack(IReadOnlyList<ImportSource> Sources, IReadOnlyList<BuiltEntry> Entries);

/// <summary>Cleans, caps, and merges the entries of a pair's sources into the entries of one import document.</summary>
internal static class PackDocumentBuilder
{
    public const int MaxEntries = 500_000;
    public const int MaxHeadwordLength = 100;
    private const int MaxSenses = 50;
    private const int MaxGroups = 20;
    private const int MaxPronunciations = 5;
    private const int MaxVariants = 16;
    private const int MaxForms = 128;
    private const int MaxMeaning = 2000;
    private const int MaxExampleText = 1000;
    private const int MaxPos = 50;
    private const int MaxFormText = 100;

    public static BuiltPack Build(RegistryPair pair, RegistryLanguage fromLanguage, IReadOnlyList<BuilderSource> sources)
    {
        var covered = new Dictionary<string, List<BuildEntry>>(StringComparer.Ordinal);
        var kept = new List<(string Key, int Source, int Order, BuildEntry Entry)>();

        for (var index = 0; index < sources.Count; index++)
        {
            var source = sources[index];
            var sourceId = index + 1;
            var fresh = new List<(string Key, BuildEntry Entry)>();
            var order = 0;
            foreach (var raw in source.Entries)
            {
                var entry = Clean(raw, pair.MaxExamplesPerSense, fromLanguage);
                if (entry is null)
                    continue;
                if (entry.Headword.Length > MaxHeadwordLength)
                {
                    source.Report.Skip($"Headword longer than {MaxHeadwordLength} characters.");
                    continue;
                }

                var key = HeadwordKey.Of(entry.Headword);
                if (index > 0 && covered.TryGetValue(key, out var existingEntries))
                {
                    EnrichCoveredEntries(existingEntries, entry);
                    continue;
                }

                kept.Add((key, sourceId, order++, entry));
                if (entry.Groups.Any(group => group.Senses.Any(sense => sense.Lang == pair.To)))
                    fresh.Add((key, entry));
            }

            foreach (var (key, entry) in fresh)
            {
                if (!covered.TryGetValue(key, out var list))
                {
                    list = [];
                    covered[key] = list;
                }

                list.Add(entry);
            }
        }

        if (kept.Count == 0)
            throw new DictionaryBuildException("The sources produced no entries.");
        if (kept.Count > MaxEntries)
            throw new DictionaryBuildException($"The sources produced {kept.Count} entries; the limit is {MaxEntries}.");

        var entries = kept
            .OrderBy(item => item.Key, StringComparer.Ordinal)
            .ThenBy(item => item.Source)
            .ThenBy(item => item.Order)
            .Select(item => new BuiltEntry(item.Entry, item.Source))
            .ToList();
        var documentSources = sources
            .Select((source, index) => new ImportSource(
                index + 1,
                source.Source.Key,
                source.Source.Name,
                source.Source.Url,
                source.Source.Licence,
                source.Source.LicenceUrl,
                source.Source.Attribution,
                source.Snapshot,
                source.FileSha256))
            .ToList();
        return new BuiltPack(documentSources, entries);
    }

    private static BuildEntry? Clean(BuildEntry raw, int maxExamples, RegistryLanguage fromLanguage)
    {
        var headword = Text(raw.Headword);
        if (headword.Length == 0)
            return null;

        var groups = new List<BuildGroup>();
        var senseCount = 0;
        foreach (var group in raw.Groups)
        {
            if (groups.Count == MaxGroups || senseCount == MaxSenses)
                break;
            var senses = new List<BuildSense>();
            foreach (var sense in group.Senses)
            {
                if (senseCount == MaxSenses)
                    break;
                var meaning = Text(sense.Meaning);
                if (meaning.Length == 0 || meaning.Length > MaxMeaning)
                    continue;

                var examples = sense.Examples
                    .Select(example => new BuildExample(Text(example.Text), NullIfBlank(example.Translation)))
                    .Where(example => example.Text.Length is > 0 and <= MaxExampleText
                        && (example.Translation is null || example.Translation.Length <= MaxExampleText))
                    .Take(maxExamples)
                    .ToList();
                senses.Add(new BuildSense(meaning, NullIfBlank(sense.Lang), examples));
                senseCount++;
            }

            if (senses.Count == 0)
                continue;
            var pos = NullIfBlank(group.Pos);
            groups.Add(new BuildGroup(pos is { Length: > MaxPos } ? null : pos, senses));
        }

        if (groups.Count == 0)
            return null;

        var pronunciations = raw.Pronunciations
            .Select(item =>
            {
                var system = NullIfBlank(item.System);
                var text = NormalizePronunciation(system, Text(item.Text));
                return new BuildPronunciation(system, text);
            })
            .Where(item => item.Text.Length > 0)
            .DistinctBy(item => (item.System, item.Text))
            .Take(MaxPronunciations)
            .ToList();
        var variants = raw.Variants
            .Select(Text)
            .Where(item => item.Length is > 0 and <= MaxHeadwordLength && item != headword)
            .Distinct(StringComparer.Ordinal)
            .Take(MaxVariants)
            .ToList();
        var forms = raw.Forms.Concat(InflectionForms(raw, headword, groups, fromLanguage))
            .Select(item => new BuildForm(Text(item.Text), item.Kind))
            .Where(item => item.Text.Length is > 0 and <= MaxFormText && item.Text != headword)
            .DistinctBy(item => item.Text)
            .OrderBy(item => FormRank(item.Kind))
            .Take(MaxForms)
            .ToList();
        return new BuildEntry(headword, pronunciations, groups, variants, forms, raw.Tags);
    }

    private static IEnumerable<BuildForm> InflectionForms(
        BuildEntry raw,
        string headword,
        IReadOnlyList<BuildGroup> groups,
        RegistryLanguage fromLanguage)
    {
        IEnumerable<string> texts = fromLanguage.Inflection switch
        {
            "ja" => JapaneseInflector.Forms(
                headword,
                raw.Forms.FirstOrDefault(form => form.Kind == "reading")?.Text,
                raw.Tags),
            "ko" => KoreanInflector.Forms(headword, groups[0].Pos),
            _ => []
        };
        return texts.Select(text => new BuildForm(text, "inflection"));
    }

    private static void EnrichCoveredEntries(List<BuildEntry> existingEntries, BuildEntry supplement)
    {
        foreach (var existing in existingEntries)
        {
            if (existing.Pronunciations.Count == 0 && supplement.Pronunciations.Count > 0)
                existing.Pronunciations.AddRange(supplement.Pronunciations.Take(MaxPronunciations));

            if (supplement.Forms.Count > 0 && existing.Forms.Count < MaxForms)
            {
                var knownForms = existing.Forms.Select(form => form.Text).ToHashSet(StringComparer.Ordinal);
                knownForms.Add(existing.Headword);
                foreach (var form in supplement.Forms)
                {
                    if (existing.Forms.Count == MaxForms)
                        break;
                    if (knownForms.Add(form.Text))
                        existing.Forms.Add(form);
                }
            }
        }
    }

    private static int FormRank(string kind) => kind switch { "variant" => 0, "reading" => 1, _ => 2 };

    private static string NormalizePronunciation(string? system, string text)
    {
        if (text.Length == 0)
            return text;
        var isIpa = system is not null
            && (string.Equals(system, "ipa", StringComparison.OrdinalIgnoreCase)
                || string.Equals(system, "gb", StringComparison.OrdinalIgnoreCase)
                || string.Equals(system, "us", StringComparison.OrdinalIgnoreCase));
        if (!isIpa)
            return text;
        var alreadyWrapped = text.Length >= 2
            && ((text[0] == '/' && text[^1] == '/') || (text[0] == '[' && text[^1] == ']'));
        return alreadyWrapped ? text : $"/{text}/";
    }

    private static string Text(string? value) => (value ?? string.Empty).Normalize(NormalizationForm.FormC).Trim();

    private static string? NullIfBlank(string? value)
    {
        var text = Text(value);
        return text.Length == 0 ? null : text;
    }
}
