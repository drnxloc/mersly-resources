using System.Text;
using System.Text.RegularExpressions;

namespace Mersly.DictionaryBuilder;

internal static partial class Pinyin
{
    private static readonly Dictionary<char, string> Marks = new()
    {
        ['a'] = "āáǎà", ['e'] = "ēéěè", ['i'] = "īíǐì", ['o'] = "ōóǒò", ['u'] = "ūúǔù", ['ü'] = "ǖǘǚǜ",
        ['A'] = "ĀÁǍÀ", ['E'] = "ĒÉĚÈ", ['I'] = "ĪÍǏÌ", ['O'] = "ŌÓǑÒ", ['U'] = "ŪÚǓÙ", ['Ü'] = "ǕǗǙǛ"
    };

    [GeneratedRegex("^([A-Za-züÜ:]+)([1-5]?)$")]
    private static partial Regex Syllable();

    /// <summary>"xue2 sheng5" becomes "xué sheng". Tokens that are not syllables are kept as they are.</summary>
    public static string ToToneMarks(string numbered)
        => string.Join(' ', numbered.Split(' ', StringSplitOptions.RemoveEmptyEntries).Select(Convert));

    private static string Convert(string token)
    {
        var match = Syllable().Match(token);
        if (!match.Success)
            return token;

        var letters = match.Groups[1].Value
            .Replace("u:", "ü", StringComparison.Ordinal)
            .Replace("U:", "Ü", StringComparison.Ordinal)
            .Replace('v', 'ü')
            .Replace('V', 'Ü');
        if (match.Groups[2].Length == 0 || match.Groups[2].Value == "5")
            return letters;

        var tone = match.Groups[2].Value[0] - '1';
        var index = MarkedVowel(letters);
        if (index < 0)
            return letters;

        var builder = new StringBuilder(letters);
        builder[index] = Marks[letters[index]][tone];
        return builder.ToString();
    }

    private static int MarkedVowel(string letters)
    {
        var lower = letters.ToLowerInvariant();
        var index = lower.IndexOfAny(['a', 'e']);
        if (index >= 0)
            return index;
        var ou = lower.IndexOf("ou", StringComparison.Ordinal);
        if (ou >= 0)
            return ou;
        return lower.LastIndexOfAny(['a', 'e', 'i', 'o', 'u', 'ü']);
    }
}
