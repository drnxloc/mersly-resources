using System.Runtime.CompilerServices;
using System.Text;

namespace Mersly.DictionaryBuilder;

/// <summary>
/// Free Vietnamese Dictionary Project (FVDP / Ho Ngoc Duc) dictd text dumps: entries start with <c>@headword</c>,
/// optional <c>/ipa/</c>, <c>* pos</c>, <c>- meaning</c>, <c>+ note</c>, <c>=example+translation</c>, and <c>!idiom</c>.
/// </summary>
internal sealed class FvdpAdapter : IDictionarySourceAdapter
{
    public string Name => "fvdp";

    public async IAsyncEnumerable<BuildEntry> ReadAsync(
        Stream input,
        SourceSettings settings,
        SourceReport report,
        [EnumeratorCancellation] CancellationToken cancellationToken)
    {
        var glossLang = settings.Option("glossLang") ?? settings.To;
        using var reader = new StreamReader(input, Encoding.UTF8, detectEncodingFromByteOrderMarks: true);

        string? currentHead = null;
        var currentLines = new List<string>();

        while (await reader.ReadLineAsync(cancellationToken) is { } rawLine)
        {
            var line = rawLine.TrimEnd('\r').TrimStart('\uFEFF');
            if (line.Length == 0)
                continue;

            if (line[0] == '@')
            {
                if (currentHead is not null && TryParseEntry(currentHead, currentLines, glossLang, report) is { } built)
                    yield return built;

                currentHead = line;
                currentLines.Clear();
            }
            else if (currentHead is not null)
            {
                currentLines.Add(line);
            }
        }

        if (currentHead is not null && TryParseEntry(currentHead, currentLines, glossLang, report) is { } last)
            yield return last;
    }

    private static BuildEntry? TryParseEntry(
        string headLine,
        List<string> bodyLines,
        string glossLang,
        SourceReport report)
    {
        var rawHead = headLine[1..].Trim();
        if (rawHead.StartsWith("00-database-", StringComparison.OrdinalIgnoreCase))
            return null;

        report.Read++;
        var (headword, pronunciations, variants) = ParseHeader(rawHead);
        if (string.IsNullOrWhiteSpace(headword))
        {
            report.Skip("An FVDP record has no headword.");
            return null;
        }

        var entry = BuildEntry.Create(headword);
        entry.Pronunciations.AddRange(pronunciations);
        entry.Variants.AddRange(variants);

        BuildGroup? activeGroup = null;
        BuildGroup? idiomGroup = null;
        BuildSense? lastSense = null;
        string? activeIdiom = null;
        string? activeVerbLabel = null;

        foreach (var rawLine in bodyLines)
        {
            var line = rawLine.Trim();
            if (line.Length == 0)
                continue;

            var prefix = line[0];
            var rest = line[1..].Trim();

            switch (prefix)
            {
                case '*':
                    activeIdiom = null;
                    lastSense = null;
                    activeVerbLabel = ExtractVerbTransitivity(rest);
                    activeGroup = new BuildGroup(NormalizePos(rest), []);
                    entry.Groups.Add(activeGroup);
                    break;

                case '!':
                    activeIdiom = rest.Length > 0 ? rest : null;
                    lastSense = null;
                    break;

                case '-':
                    if (rest.Length == 0)
                        break;

                    if (activeIdiom is not null)
                    {
                        idiomGroup ??= new BuildGroup("idiom", []);
                        lastSense = new BuildSense($"{activeIdiom}: {rest}", glossLang, []);
                        idiomGroup.Senses.Add(lastSense);
                    }
                    else
                    {
                        if (activeGroup is null)
                        {
                            activeGroup = new BuildGroup(null, []);
                            entry.Groups.Add(activeGroup);
                        }

                        var meaning = activeVerbLabel is not null && !rest.StartsWith('[')
                            ? $"[{activeVerbLabel}] {rest}"
                            : rest;
                        lastSense = new BuildSense(meaning, glossLang, []);
                        activeGroup.Senses.Add(lastSense);
                    }

                    break;

                case '+':
                    if (rest.Length > 0 && lastSense is not null)
                    {
                        var merged = $"{lastSense.Meaning} — {rest}";
                        if (merged.Length <= 2000)
                            ReplaceLastSense(activeIdiom is not null ? idiomGroup : activeGroup, lastSense, merged, out lastSense);
                    }

                    break;

                case '=':
                    if (rest.Length == 0 || lastSense is null)
                        break;

                    var example = ParseExample(rest);
                    if (example is not null)
                        lastSense.Examples.Add(example);
                    break;

                case '/':
                    if (entry.Pronunciations.Count == 0 && line.Length > 2 && line[^1] == '/')
                    {
                        var ipa = line[1..^1].Trim();
                        if (ipa.Length > 0)
                            entry.Pronunciations.Add(new BuildPronunciation("ipa", $"/{ipa}/"));
                    }

                    break;
            }
        }

        if (idiomGroup is { Senses.Count: > 0 })
            entry.Groups.Add(idiomGroup);

        entry.Groups.RemoveAll(group => group.Senses.Count == 0);
        if (entry.Groups.Count == 0)
        {
            report.Skip($"'{headword}' has no usable senses.");
            return null;
        }

        return entry;
    }

    private static void ReplaceLastSense(BuildGroup? group, BuildSense previous, string mergedMeaning, out BuildSense updated)
    {
        updated = previous with { Meaning = mergedMeaning };
        if (group is null || group.Senses.Count == 0)
            return;

        group.Senses[^1] = updated;
    }

    private static (string Headword, List<BuildPronunciation> Pronunciations, List<string> Variants) ParseHeader(string raw)
    {
        var pronunciations = new List<BuildPronunciation>();
        var variants = new List<string>();

        var firstSlash = raw.IndexOf('/');
        var headSegment = firstSlash >= 0 ? raw[..firstSlash].Trim() : raw;
        var headword = StripTrailingParen(headSegment);

        if (firstSlash >= 0)
        {
            var cursor = firstSlash;
            while (cursor < raw.Length)
            {
                var openSlash = raw.IndexOf('/', cursor);
                if (openSlash < 0)
                    break;
                var closeSlash = raw.IndexOf('/', openSlash + 1);
                if (closeSlash < 0)
                    break;

                var ipa = raw[(openSlash + 1)..closeSlash].Trim();
                if (ipa.Length > 0)
                {
                    var wrapped = $"/{ipa}/";
                    if (pronunciations.All(existing => existing.Text != wrapped))
                        pronunciations.Add(new BuildPronunciation("ipa", wrapped));
                }

                cursor = closeSlash + 1;
            }
        }

        var parenCursor = Math.Max(headword.Length, 0);
        while (parenCursor < raw.Length)
        {
            var openParen = raw.IndexOf('(', parenCursor);
            if (openParen < 0)
                break;
            var closeParen = raw.IndexOf(')', openParen + 1);
            if (closeParen < 0)
                break;

            var candidate = raw[(openParen + 1)..closeParen].Trim();
            if (candidate.Length is > 0 and <= 40
                && !candidate.Contains(',')
                && !string.Equals(candidate, headword, StringComparison.OrdinalIgnoreCase)
                && !variants.Contains(candidate, StringComparer.OrdinalIgnoreCase))
            {
                variants.Add(candidate);
            }

            parenCursor = closeParen + 1;
        }

        return (headword, pronunciations, variants);
    }

    private static string StripTrailingParen(string text)
    {
        var openParen = text.IndexOf('(');
        if (openParen <= 0)
            return text.Trim();

        return text[..openParen].Trim();
    }

    private static BuildExample? ParseExample(string raw)
    {
        var plus = raw.IndexOf('+');
        if (plus < 0)
        {
            var single = CleanExampleText(raw);
            return single.Length > 0 ? new BuildExample(single, null) : null;
        }

        var text = CleanExampleText(raw[..plus]);
        if (text.Length == 0)
            return null;

        var translation = raw[(plus + 1)..].Trim();
        return new BuildExample(text, translation.Length > 0 ? translation : null);
    }

    private static string CleanExampleText(string text)
        => text.Trim().Replace('_', ' ');

    private static string? ExtractVerbTransitivity(string rawPos)
    {
        var lower = rawPos.Trim().ToLowerInvariant();
        if (lower.StartsWith("ngoại động từ", StringComparison.Ordinal))
            return "transitive";
        if (lower.StartsWith("nội động từ", StringComparison.Ordinal))
            return "intransitive";
        return null;
    }

    private static string? NormalizePos(string raw)
    {
        var value = raw.Trim();
        if (value.Length == 0)
            return null;

        var lower = value.ToLowerInvariant();
        if (lower.StartsWith("danh từ", StringComparison.Ordinal) || lower == "noun")
            return "noun";
        if (lower.StartsWith("ngoại động từ", StringComparison.Ordinal)
            || lower.StartsWith("nội động từ", StringComparison.Ordinal)
            || lower.StartsWith("động từ", StringComparison.Ordinal)
            || lower == "verb")
            return "verb";
        if (lower.StartsWith("tính từ", StringComparison.Ordinal) || lower is "adj" or "adjective")
            return "adj";
        if (lower.StartsWith("phó từ", StringComparison.Ordinal) || lower is "adv" or "adverb")
            return "adv";
        if (lower.StartsWith("thán từ", StringComparison.Ordinal) || lower is "excl" or "intj")
            return "intj";
        if (lower.StartsWith("giới từ", StringComparison.Ordinal) || lower is "prep" or "preposition")
            return "prep";
        if (lower.StartsWith("liên từ", StringComparison.Ordinal) || lower is "conj" or "conjunction" or "từ nối")
            return "conj";
        if (lower.StartsWith("đại từ", StringComparison.Ordinal) || lower is "pron" or "pronoun")
            return "pron";
        if (lower.StartsWith("mạo từ", StringComparison.Ordinal) || lower == "article")
            return "article";
        if (lower.StartsWith("số từ", StringComparison.Ordinal) || lower is "num" or "number")
            return "num";
        if (lower == "(viết tắt)")
            return "abbr";

        return value;
    }
}
