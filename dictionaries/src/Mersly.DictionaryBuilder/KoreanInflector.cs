namespace Mersly.DictionaryBuilder;

/// <summary>Regular Korean verb and adjective conjugations, written as extra lookup keys that point back to the lemma.</summary>
internal static class KoreanInflector
{
    private const int FirstSyllable = 0xAC00;
    private const int LastSyllable = 0xD7A3;
    private const int FinalPieup = 17;
    private const int FinalSsangSiot = 20;
    private static readonly int[] IrregularFinals = [7, 8, 17, 19]; // ㄷ ㄹ ㅂ ㅅ
    private static readonly string[] Predicates = ["verb", "adjective", "auxiliary verb", "auxiliary adjective"];

    public static IReadOnlyList<string> Forms(string lemma, string? pos)
    {
        if (pos is null || !Predicates.Contains(pos) || lemma.Length < 2 || !lemma.EndsWith('다') || !IsSyllable(lemma[^2]))
            return [];

        var stem = lemma[..^1];
        var last = stem[^1];
        var safe = new List<string> { stem + "고", stem + "지", stem + "게", stem + "습니다" };
        var (_, _, final) = Decompose(last);
        if (final != 0 && IrregularFinals.Contains(final) || last == '르')
            return safe;

        var forms = new List<string> { stem + "고", stem + "지", stem + "게" };
        forms.Add(final == 0 ? stem + "면" : stem + "으면");
        forms.Add(final == 0 ? stem + "니까" : stem + "으니까");
        forms.Add(final == 0 ? stem[..^1] + WithFinal(last, FinalPieup) + "니다" : stem + "습니다");
        if (pos is "verb" or "auxiliary verb")
            forms.Add(stem + "는");

        forms.AddRange(Contracted(stem, last, final));
        return forms.Distinct().ToList();
    }

    private static IEnumerable<string> Contracted(string stem, char last, int final)
    {
        var prefix = stem[..^1];
        if (last == '하')
        {
            yield return prefix + "해요";
            yield return prefix + "했다";
            yield return prefix + "했어요";
            yield return prefix + "해서";
            yield break;
        }

        var (initial, medial, _) = Decompose(last);
        var bright = medial is 0 or 8;
        if (final != 0)
        {
            var vowel = bright ? "아" : "어";
            var past = bright ? "았" : "었";
            yield return stem + vowel + "요";
            yield return stem + past + "다";
            yield return stem + past + "어요";
            yield return stem + vowel + "서";
            yield break;
        }

        var contractedMedial = medial switch
        {
            0 => 0,
            4 => 4,
            8 => 9,
            13 => 14,
            20 => 6,
            18 => PreviousIsBright(stem) ? 0 : 4,
            1 or 5 => medial,
            _ => -1
        };
        if (contractedMedial < 0)
        {
            var vowel = bright ? "아" : "어";
            var past = bright ? "았" : "었";
            yield return stem + vowel + "요";
            yield return stem + past + "다";
            yield return stem + past + "어요";
            yield return stem + vowel + "서";
            yield break;
        }

        var contracted = Compose(initial, contractedMedial, 0);
        var contractedPast = Compose(initial, contractedMedial, FinalSsangSiot);
        yield return prefix + contracted + "요";
        yield return prefix + contractedPast + "다";
        yield return prefix + contractedPast + "어요";
        yield return prefix + contracted + "서";
    }

    private static bool PreviousIsBright(string stem)
    {
        if (stem.Length < 2 || !IsSyllable(stem[^2]))
            return false;
        var (_, medial, _) = Decompose(stem[^2]);
        return medial is 0 or 8;
    }

    private static bool IsSyllable(char character) => character is >= (char)FirstSyllable and <= (char)LastSyllable;

    private static (int Initial, int Medial, int Final) Decompose(char syllable)
    {
        var code = syllable - FirstSyllable;
        return (code / 28 / 21, code / 28 % 21, code % 28);
    }

    private static char Compose(int initial, int medial, int final)
        => (char)(FirstSyllable + (initial * 21 + medial) * 28 + final);

    private static char WithFinal(char syllable, int final)
    {
        var (initial, medial, _) = Decompose(syllable);
        return Compose(initial, medial, final);
    }
}
