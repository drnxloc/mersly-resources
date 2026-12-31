using System.Runtime.CompilerServices;
using System.Text.RegularExpressions;
using System.Xml;
using System.Xml.Linq;

namespace Mersly.DictionaryBuilder;

/// <summary>JMdict XML. Internal entities such as <c>&amp;v1;</c> resolve to their text; external ones never do.</summary>
internal sealed partial class JmdictAdapter : IDictionarySourceAdapter
{
    private const int MaxKanaPronunciations = 3;

    public string Name => "jmdict";

    [GeneratedRegex("""<!ENTITY\s+(\S+)\s+"([^"]*)"\s*>""")]
    private static partial Regex EntityDeclaration();

    public async IAsyncEnumerable<BuildEntry> ReadAsync(
        Stream input,
        SourceSettings settings,
        SourceReport report,
        [EnumeratorCancellation] CancellationToken cancellationToken)
    {
        var glossLang = settings.Option("glossLang");
        var codesByText = new Dictionary<string, string>(StringComparer.Ordinal);
        var settingsXml = new XmlReaderSettings
        {
            Async = true,
            DtdProcessing = DtdProcessing.Parse,
            XmlResolver = null,
            MaxCharactersInDocument = 536_870_912,
            MaxCharactersFromEntities = 64_000_000
        };
        using var reader = XmlReader.Create(input, settingsXml);
        while (true)
        {
            cancellationToken.ThrowIfCancellationRequested();
            BuildEntry? produced = null;
            var more = true;
            try
            {
                if (reader.NodeType == XmlNodeType.Element && reader.Name == "entry")
                {
                    var element = (XElement)await XNode.ReadFromAsync(reader, cancellationToken);
                    report.Read++;
                    produced = ReadEntry(element, glossLang, codesByText, report);
                }
                else
                {
                    if (reader.NodeType == XmlNodeType.DocumentType)
                    {
                        foreach (Match match in EntityDeclaration().Matches(reader.Value))
                            codesByText.TryAdd(match.Groups[2].Value, match.Groups[1].Value);
                    }

                    more = await reader.ReadAsync();
                }
            }
            catch (XmlException exception)
            {
                throw new InvalidDataException($"The JMdict file is not readable XML: {exception.Message}", exception);
            }

            if (produced is not null)
                yield return produced;
            if (!more)
                yield break;
        }
    }

    private static BuildEntry? ReadEntry(
        XElement element,
        string? glossLang,
        Dictionary<string, string> codesByText,
        SourceReport report)
    {
        var kanji = element.Elements("k_ele").Select(item => item.Element("keb")?.Value).OfType<string>()
            .Where(text => text.Length > 0).ToList();
        var readings = element.Elements("r_ele").Select(item => item.Element("reb")?.Value).OfType<string>()
            .Where(text => text.Length > 0).ToList();
        var headword = kanji.FirstOrDefault() ?? readings.FirstOrDefault();
        if (headword is null)
        {
            report.Skip("An entry has neither a kanji nor a reading form.");
            return null;
        }

        var entry = BuildEntry.Create(headword);
        foreach (var variant in kanji.Skip(1))
        {
            entry.Variants.Add(variant);
            entry.Forms.Add(new BuildForm(variant, "variant"));
        }

        foreach (var reading in readings)
        {
            if (reading != headword)
                entry.Forms.Add(new BuildForm(reading, "reading"));
        }

        foreach (var reading in readings.Take(MaxKanaPronunciations))
            entry.Pronunciations.Add(new BuildPronunciation("kana", reading));
        if (readings.Count > 0)
            entry.Pronunciations.Add(new BuildPronunciation("romaji", KanaRomaji.ToRomaji(readings[0])));

        BuildGroup? group = null;
        string? currentPos = null;
        foreach (var sense in element.Elements("sense"))
        {
            var meaning = string.Join("; ", sense.Elements("gloss").Select(item => item.Value.Trim()).Where(text => text.Length > 0));
            var posTexts = sense.Elements("pos").Select(item => item.Value.Trim()).Where(text => text.Length > 0).ToList();
            foreach (var posText in posTexts)
            {
                var code = codesByText.GetValueOrDefault(posText, posText);
                if (!entry.Tags.Contains(code))
                    entry.Tags.Add(code);
            }

            if (posTexts.Count > 0)
                currentPos = Label(posTexts[0]);
            if (meaning.Length == 0)
                continue;

            if (group is null || (posTexts.Count > 0 && group.Pos != currentPos))
            {
                group = new BuildGroup(currentPos, []);
                entry.Groups.Add(group);
            }

            group.Senses.Add(new BuildSense(meaning, glossLang, []));
        }

        return entry;
    }

    private static string Label(string posText)
    {
        var index = posText.IndexOf(" (", StringComparison.Ordinal);
        return (index >= 0 ? posText[..index] : posText).ToLowerInvariant();
    }
}
