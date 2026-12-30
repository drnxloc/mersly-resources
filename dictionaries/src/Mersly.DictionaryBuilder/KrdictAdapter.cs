using System.Runtime.CompilerServices;
using System.Text.RegularExpressions;
using System.Xml;
using System.Xml.Linq;

namespace Mersly.DictionaryBuilder;

/// <summary>한국어기초사전 (KRDict) LMF XML export.</summary>
internal sealed partial class KrdictAdapter : IDictionarySourceAdapter
{
    private static readonly Dictionary<string, string> PartsOfSpeech = new(StringComparer.Ordinal)
    {
        ["명사"] = "noun", ["동사"] = "verb", ["형용사"] = "adjective", ["부사"] = "adverb", ["대명사"] = "pronoun",
        ["수사"] = "numeral", ["관형사"] = "determiner", ["조사"] = "particle", ["감탄사"] = "interjection",
        ["의존 명사"] = "dependent noun", ["보조 동사"] = "auxiliary verb", ["보조 형용사"] = "auxiliary adjective",
        ["어미"] = "ending", ["접사"] = "affix"
    };

    public string Name => "krdict";

    [GeneratedRegex(@"\d+$")]
    private static partial Regex TrailingDigits();

    public async IAsyncEnumerable<BuildEntry> ReadAsync(
        Stream input,
        SourceSettings settings,
        SourceReport report,
        [EnumeratorCancellation] CancellationToken cancellationToken)
    {
        var equivalentLanguage = settings.Option("equivalentLanguage");
        var xmlSettings = new XmlReaderSettings { Async = true, DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null };
        using var reader = XmlReader.Create(input, xmlSettings);
        while (true)
        {
            cancellationToken.ThrowIfCancellationRequested();
            BuildEntry? produced = null;
            var more = true;
            try
            {
                if (reader.NodeType == XmlNodeType.Element && reader.Name == "LexicalEntry")
                {
                    var element = (XElement)await XNode.ReadFromAsync(reader, cancellationToken);
                    report.Read++;
                    produced = ReadEntry(element, equivalentLanguage, settings.To, report);
                }
                else
                {
                    more = await reader.ReadAsync();
                }
            }
            catch (XmlException exception)
            {
                throw new InvalidDataException($"The KRDict file is not readable XML: {exception.Message}", exception);
            }

            if (produced is not null)
                yield return produced;
            if (!more)
                yield break;
        }
    }

    private static BuildEntry? ReadEntry(XElement element, string? equivalentLanguage, string targetLanguage, SourceReport report)
    {
        var written = Feat(element.Element("Lemma"), "writtenForm");
        if (string.IsNullOrWhiteSpace(written))
        {
            report.Skip("An entry has no written form.");
            return null;
        }

        var headword = TrailingDigits().Replace(written, string.Empty);
        var senses = new List<BuildSense>();
        foreach (var sense in element.Elements("Sense"))
        {
            var equivalent = sense.Elements("Equivalent").FirstOrDefault(item => Feat(item, "language") == equivalentLanguage);
            var lemma = Feat(equivalent, "lemma");
            if (string.IsNullOrWhiteSpace(lemma))
                continue;

            var definition = Feat(equivalent, "definition");
            var meaning = string.IsNullOrWhiteSpace(definition) ? lemma : $"{lemma} — {definition}";
            var examples = sense.Elements("SenseExample")
                .Select(item => Feat(item, "example"))
                .Where(text => !string.IsNullOrWhiteSpace(text))
                .Select(text => new BuildExample(text!, null))
                .ToList();
            senses.Add(new BuildSense(meaning, targetLanguage, examples));
        }

        if (senses.Count == 0)
        {
            report.Skip($"'{headword}' has no {equivalentLanguage} equivalent.");
            return null;
        }

        var rawPos = Feat(element, "partOfSpeech");
        var entry = BuildEntry.Create(headword);
        entry.Groups.Add(new BuildGroup(rawPos is null ? null : PartsOfSpeech.GetValueOrDefault(rawPos, rawPos), senses));
        if (rawPos is not null)
            entry.Tags.Add(rawPos);

        foreach (var form in element.Elements("WordForm"))
        {
            if (Feat(form, "type") == "발음" && Feat(form, "pronunciation") is { Length: > 0 } pronunciation)
                entry.Pronunciations.Add(new BuildPronunciation("hangul", pronunciation));
        }

        return entry;
    }

    private static string? Feat(XElement? parent, string attribute)
        => parent?.Elements("feat").FirstOrDefault(item => item.Attribute("att")?.Value == attribute)?.Attribute("val")?.Value;
}
