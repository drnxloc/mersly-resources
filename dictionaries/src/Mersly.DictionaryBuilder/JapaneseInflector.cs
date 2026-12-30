namespace Mersly.DictionaryBuilder;

/// <summary>Regular Japanese conjugations, written as extra lookup keys that point back to the lemma.</summary>
internal static class JapaneseInflector
{
    private static readonly Dictionary<char, char> IRow = new()
    {
        ['う'] = 'い', ['く'] = 'き', ['ぐ'] = 'ぎ', ['す'] = 'し', ['つ'] = 'ち', ['ぬ'] = 'に', ['ぶ'] = 'び', ['む'] = 'み', ['る'] = 'り'
    };

    private static readonly Dictionary<char, char> ARow = new()
    {
        ['う'] = 'わ', ['く'] = 'か', ['ぐ'] = 'が', ['す'] = 'さ', ['つ'] = 'た', ['ぬ'] = 'な', ['ぶ'] = 'ば', ['む'] = 'ま', ['る'] = 'ら'
    };

    private static readonly string[] GodanTags = ["v5u", "v5k", "v5g", "v5s", "v5t", "v5n", "v5b", "v5m", "v5r", "v5k-s"];

    /// <summary>Forms of the written headword and, when it differs, of the first reading.</summary>
    public static IReadOnlyList<string> Forms(string written, string? reading, IReadOnlyList<string> posTags)
    {
        var forms = new List<string>();
        foreach (var word in new[] { written, reading }.Where(item => !string.IsNullOrWhiteSpace(item)).Distinct())
        {
            foreach (var form in ConjugateAny(word!, posTags))
            {
                if (form != written && !forms.Contains(form))
                    forms.Add(form);
            }
        }

        return forms;
    }

    private static IEnumerable<string> ConjugateAny(string word, IReadOnlyList<string> tags)
    {
        if (tags.Contains("v1"))
            return Ichidan(word);
        if (tags.Contains("vs-i"))
            return SuruVerb(word);
        if (tags.Contains("vk"))
            return Kuru(word);
        if (tags.Contains("adj-i"))
            return IAdjective(word);
        var godan = tags.FirstOrDefault(tag => GodanTags.Contains(tag));
        return godan is null ? [] : Godan(word, godan == "v5k-s");
    }

    private static IEnumerable<string> Ichidan(string word)
    {
        if (!word.EndsWith('る') || word.Length < 2)
            return [];
        var stem = word[..^1];
        return new[] { "ます", "ました", "ません", "ない", "なかった", "た", "て", "たい" }.Select(suffix => stem + suffix);
    }

    private static IEnumerable<string> Godan(string word, bool irregularIku)
    {
        if (word.Length < 2 || !IRow.TryGetValue(word[^1], out var iRow))
            return [];

        var last = word[^1];
        var prefix = word[..^1];
        var aRow = ARow[last];
        var (te, ta) = last switch
        {
            'く' when irregularIku => ("って", "った"),
            'く' => ("いて", "いた"),
            'ぐ' => ("いで", "いだ"),
            'す' => ("して", "した"),
            'つ' or 'る' or 'う' => ("って", "った"),
            _ => ("んで", "んだ")
        };

        return new[]
        {
            prefix + iRow + "ます",
            prefix + iRow + "ました",
            prefix + iRow + "ません",
            prefix + iRow + "たい",
            prefix + aRow + "ない",
            prefix + aRow + "なかった",
            prefix + te,
            prefix + ta
        };
    }

    private static IEnumerable<string> SuruVerb(string word)
    {
        if (!word.EndsWith("する", StringComparison.Ordinal))
            return [];
        var prefix = word[..^2];
        return new[] { "します", "しました", "しません", "しない", "しなかった", "した", "して", "したい" }.Select(suffix => prefix + suffix);
    }

    private static IEnumerable<string> Kuru(string word)
    {
        if (word.EndsWith("来る", StringComparison.Ordinal))
        {
            var kanji = word[..^1];
            return new[] { kanji + "ます", kanji + "ない", kanji + "た", kanji + "て" };
        }

        if (word.EndsWith("くる", StringComparison.Ordinal))
        {
            var prefix = word[..^2];
            return new[] { prefix + "きます", prefix + "こない", prefix + "きた", prefix + "きて" };
        }

        return [];
    }

    private static IEnumerable<string> IAdjective(string word)
    {
        string stem;
        if (word.EndsWith("いい", StringComparison.Ordinal))
            stem = word[..^2] + "よ";
        else if (word.EndsWith('い') && word.Length >= 2)
            stem = word[..^1];
        else
            return [];

        var suffixes = word.EndsWith("いい", StringComparison.Ordinal)
            ? new[] { "く", "かった", "くない", "くなかった", "くて" }
            : new[] { "く", "かった", "くない", "くなかった", "くて", "ければ" };
        return suffixes.Select(suffix => stem + suffix);
    }
}
