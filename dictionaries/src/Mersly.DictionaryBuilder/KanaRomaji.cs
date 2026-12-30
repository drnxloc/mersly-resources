using System.Text;

namespace Mersly.DictionaryBuilder;

/// <summary>Hepburn romanization of hiragana and katakana. Characters it does not know are kept.</summary>
internal static class KanaRomaji
{
    private static readonly Dictionary<char, string> Single = Build(
        "あ a い i う u え e お o か ka き ki く ku け ke こ ko さ sa し shi す su せ se そ so " +
        "た ta ち chi つ tsu て te と to な na に ni ぬ nu ね ne の no は ha ひ hi ふ fu へ he ほ ho " +
        "ま ma み mi む mu め me も mo や ya ゆ yu よ yo ら ra り ri る ru れ re ろ ro " +
        "わ wa ゐ i ゑ e を o ん n が ga ぎ gi ぐ gu げ ge ご go ざ za じ ji ず zu ぜ ze ぞ zo " +
        "だ da ぢ ji づ zu で de ど do ば ba び bi ぶ bu べ be ぼ bo ぱ pa ぴ pi ぷ pu ぺ pe ぽ po " +
        "ぁ a ぃ i ぅ u ぇ e ぉ o ゃ ya ゅ yu ょ yo");

    // Consonant part of a digraph; the small ゃ ゅ ょ then add a, u, o.
    private static readonly Dictionary<char, string> DigraphBase = Build(
        "き ky ぎ gy し sh じ j ち ch ぢ j に ny ひ hy び by ぴ py み my り ry");

    private static Dictionary<char, string> Build(string pairs)
    {
        var parts = pairs.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        var map = new Dictionary<char, string>();
        for (var index = 0; index < parts.Length; index += 2)
            map[parts[index][0]] = parts[index + 1];
        return map;
    }

    public static string ToRomaji(string kana)
    {
        var text = ToHiragana(kana);
        var output = new StringBuilder();
        var doubleNext = false;
        for (var index = 0; index < text.Length; index++)
        {
            var character = text[index];
            if (character == 'っ')
            {
                doubleNext = true;
                continue;
            }

            if (character == 'ー')
            {
                if (output.Length > 0 && "aiueo".Contains(output[^1]))
                    output.Append(output[^1]);
                continue;
            }

            string romaji;
            if (DigraphBase.TryGetValue(character, out var consonant)
                && index + 1 < text.Length
                && text[index + 1] is 'ゃ' or 'ゅ' or 'ょ')
            {
                var vowel = text[index + 1] switch { 'ゃ' => 'a', 'ゅ' => 'u', _ => 'o' };
                romaji = consonant + vowel;
                index++;
            }
            else if (Single.TryGetValue(character, out var known))
            {
                romaji = known;
            }
            else
            {
                romaji = character.ToString();
            }

            if (doubleNext && romaji.Length > 0 && char.IsAsciiLetter(romaji[0]) && !"aiueo".Contains(romaji[0]))
                output.Append(romaji.StartsWith("ch", StringComparison.Ordinal) ? 't' : romaji[0]);
            doubleNext = false;
            output.Append(romaji);
        }

        return output.ToString();
    }

    private static string ToHiragana(string kana)
    {
        var builder = new StringBuilder(kana.Length);
        foreach (var character in kana)
            builder.Append(character is >= 'ァ' and <= 'ヶ' ? (char)(character - 0x60) : character);
        return builder.ToString();
    }
}
