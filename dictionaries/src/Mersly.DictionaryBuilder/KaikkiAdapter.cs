using System.Runtime.CompilerServices;
using System.Text.Json;

namespace Mersly.DictionaryBuilder;

/// <summary>Wiktionary extracts from kaikki.org (wiktextract): one JSON object per line.</summary>
internal sealed class KaikkiAdapter : IDictionarySourceAdapter
{
    private static readonly string[] IgnoredFormTags = ["romanization", "table-tags", "inflection-template", "class", "classifier", "canonical"];
    private static readonly string[] VariantFormTags = ["alternative", "traditional", "simplified"];

    public string Name => "kaikki";

    public async IAsyncEnumerable<BuildEntry> ReadAsync(
        Stream input,
        SourceSettings settings,
        SourceReport report,
        [EnumeratorCancellation] CancellationToken cancellationToken)
    {
        var translations = settings.Option("mode") == "translations";
        using var reader = new StreamReader(input, System.Text.Encoding.UTF8);
        while (await reader.ReadLineAsync(cancellationToken) is { } line)
        {
            if (string.IsNullOrWhiteSpace(line))
                continue;

            JsonDocument document;
            try
            {
                document = JsonDocument.Parse(line);
            }
            catch (JsonException)
            {
                report.Read++;
                report.Skip("A line is not valid JSON.");
                continue;
            }

            using (document)
            {
                var root = document.RootElement;
                if (root.ValueKind != JsonValueKind.Object || Text(root, "lang_code") != settings.From)
                    continue;

                report.Read++;
                var word = Text(root, "word");
                if (string.IsNullOrWhiteSpace(word))
                {
                    report.Skip("A record has no word.");
                    continue;
                }

                var entry = translations ? ReadTranslations(root, word, settings) : ReadDefinitions(root, word, settings);
                if (entry is null)
                {
                    if (!translations && !HasOnlyNoGlossSenses(root))
                        report.Skip($"'{word}' has no usable senses.");
                    continue;
                }

                yield return entry;
            }
        }
    }

    private static BuildEntry? ReadTranslations(JsonElement root, string word, SourceSettings settings)
    {
        if (!root.TryGetProperty("translations", out var items) || items.ValueKind != JsonValueKind.Array)
            return null;

        var groups = new List<(string Sense, List<string> Words)>();
        foreach (var item in items.EnumerateArray())
        {
            if (Text(item, "lang_code") != settings.To || Text(item, "word") is not { Length: > 0 } translated)
                continue;
            var sense = Text(item, "sense") ?? string.Empty;
            var group = groups.FirstOrDefault(candidate => candidate.Sense == sense);
            if (group.Words is null)
            {
                group = (sense, []);
                groups.Add(group);
            }

            if (!group.Words.Contains(translated))
                group.Words.Add(translated);
        }

        if (groups.Count == 0)
            return null;

        var entry = BuildEntry.Create(word);
        entry.Groups.Add(new BuildGroup(
            Text(root, "pos"),
            groups.Select(group => new BuildSense(string.Join(", ", group.Words), settings.To, [])).ToList()));
        ReadSounds(root, settings, entry);
        ReadForms(root, word, entry);
        return entry;
    }

    private static BuildEntry? ReadDefinitions(JsonElement root, string word, SourceSettings settings)
    {
        var senses = new List<BuildSense>();
        if (root.TryGetProperty("senses", out var items) && items.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in items.EnumerateArray())
            {
                if (!item.TryGetProperty("glosses", out var glosses) || glosses.ValueKind != JsonValueKind.Array
                    || glosses.GetArrayLength() == 0)
                    continue;

                var last = glosses[glosses.GetArrayLength() - 1];
                var meaning = last.ValueKind == JsonValueKind.String ? last.GetString() : null;
                if (string.IsNullOrWhiteSpace(meaning))
                    continue;
                senses.Add(new BuildSense(meaning, settings.Option("glossLang"), ReadExamples(item)));
            }
        }

        if (senses.Count == 0)
            return null;

        var entry = BuildEntry.Create(word);
        entry.Groups.Add(new BuildGroup(Text(root, "pos"), senses));
        ReadSounds(root, settings, entry);
        ReadForms(root, word, entry);
        return entry;
    }

    private static List<BuildExample> ReadExamples(JsonElement sense)
    {
        var examples = new List<BuildExample>();
        if (!sense.TryGetProperty("examples", out var items) || items.ValueKind != JsonValueKind.Array)
            return examples;

        foreach (var item in items.EnumerateArray())
        {
            if (Text(item, "text") is { Length: > 0 } text)
                examples.Add(new BuildExample(text, Text(item, "english") ?? Text(item, "translation")));
        }

        return examples;
    }

    private static void ReadSounds(JsonElement root, SourceSettings settings, BuildEntry entry)
    {
        if (!root.TryGetProperty("sounds", out var sounds) || sounds.ValueKind != JsonValueKind.Array)
            return;

        var romanSystem = settings.Option("romanSystem");
        foreach (var sound in sounds.EnumerateArray())
        {
            if (Text(sound, "ipa") is { Length: > 0 } ipa)
                entry.Pronunciations.Add(new BuildPronunciation("ipa", ipa));
            if (romanSystem is not null && Text(sound, "roman") is { Length: > 0 } roman)
                entry.Pronunciations.Add(new BuildPronunciation(romanSystem, roman));
        }
    }

    private static void ReadForms(JsonElement root, string word, BuildEntry entry)
    {
        if (!root.TryGetProperty("forms", out var forms) || forms.ValueKind != JsonValueKind.Array)
            return;

        foreach (var form in forms.EnumerateArray())
        {
            var text = Text(form, "form");
            if (string.IsNullOrWhiteSpace(text) || text == word)
                continue;

            var tags = new List<string>();
            if (form.TryGetProperty("tags", out var tagItems) && tagItems.ValueKind == JsonValueKind.Array)
                tags.AddRange(tagItems.EnumerateArray().Select(tag => tag.GetString() ?? string.Empty));
            if (tags.Any(tag => IgnoredFormTags.Contains(tag)))
                continue;

            entry.Forms.Add(new BuildForm(text, tags.Any(tag => VariantFormTags.Contains(tag)) ? "variant" : "inflection"));
        }
    }

    private static bool HasOnlyNoGlossSenses(JsonElement root)
    {
        if (!root.TryGetProperty("senses", out var items) || items.ValueKind != JsonValueKind.Array || items.GetArrayLength() == 0)
            return false;

        foreach (var item in items.EnumerateArray())
        {
            if (!item.TryGetProperty("tags", out var tags) || tags.ValueKind != JsonValueKind.Array)
                return false;
            var hasNoGloss = false;
            foreach (var tag in tags.EnumerateArray())
            {
                if (tag.ValueKind == JsonValueKind.String && tag.GetString() == "no-gloss")
                {
                    hasNoGloss = true;
                    break;
                }
            }

            if (!hasNoGloss)
                return false;
        }

        return true;
    }

    private static string? Text(JsonElement element, string name)
        => element.ValueKind == JsonValueKind.Object
            && element.TryGetProperty(name, out var value)
            && value.ValueKind == JsonValueKind.String
                ? value.GetString()
                : null;
}
