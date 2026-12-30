using System.Runtime.CompilerServices;
using System.Text.RegularExpressions;

namespace Mersly.DictionaryBuilder;

/// <summary>CC-CEDICT lines: <c>Trad Simp [pin1 yin1] /gloss 1/gloss 2/</c>.</summary>
internal sealed partial class CedictAdapter : IDictionarySourceAdapter
{
    public string Name => "cedict";

    [GeneratedRegex(@"^(\S+) (\S+) \[([^\]]*)\] /(.+)/\s*$")]
    private static partial Regex Line();

    public async IAsyncEnumerable<BuildEntry> ReadAsync(
        Stream input,
        SourceSettings settings,
        SourceReport report,
        [EnumeratorCancellation] CancellationToken cancellationToken)
    {
        var glossLang = settings.Option("glossLang");
        using var reader = new StreamReader(input, System.Text.Encoding.UTF8);
        while (await reader.ReadLineAsync(cancellationToken) is { } line)
        {
            if (line.Length == 0 || line[0] == '#')
                continue;

            report.Read++;
            var match = Line().Match(line);
            if (!match.Success)
            {
                report.Skip($"Not a CC-CEDICT line: {Shorten(line)}");
                continue;
            }

            var traditional = match.Groups[1].Value;
            var simplified = match.Groups[2].Value;
            var entry = BuildEntry.Create(simplified);
            if (traditional != simplified)
            {
                entry.Variants.Add(traditional);
                entry.Forms.Add(new BuildForm(traditional, "variant"));
            }

            entry.Pronunciations.Add(new BuildPronunciation("pinyin", Pinyin.ToToneMarks(match.Groups[3].Value)));
            var senses = new List<BuildSense>();
            foreach (var gloss in match.Groups[4].Value.Split('/', StringSplitOptions.RemoveEmptyEntries))
            {
                var meaning = gloss.StartsWith("CL:", StringComparison.Ordinal) ? "classifier: " + gloss[3..] : gloss;
                senses.Add(new BuildSense(meaning, glossLang, []));
            }

            entry.Groups.Add(new BuildGroup(null, senses));
            yield return entry;
        }
    }

    private static string Shorten(string line) => line.Length <= 60 ? line : line[..60];
}
