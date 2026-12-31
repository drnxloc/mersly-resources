namespace Mersly.DictionaryBuilder;

internal sealed record DictionaryLookupKey(string Norm, int Kind);

/// <summary>The normalized strings under which one entry can be found, each with its kind.</summary>
internal static class DictionaryLookupKeys
{
    public const int Headword = 0;
    public const int VariantOrReading = 1;
    public const int Inflection = 2;
    public const int Folded = 3;
    public const int MaxKeyLength = 200;

    public static IReadOnlyList<DictionaryLookupKey> For(BuildEntry entry, bool foldDiacritics)
    {
        var kept = new Dictionary<string, int>(StringComparer.Ordinal);

        void Add(string text, int kind)
        {
            var norm = HeadwordKey.Of(text);
            if (norm.Length == 0 || norm.Length > MaxKeyLength)
                return;
            if (!kept.TryGetValue(norm, out var existing) || kind < existing)
                kept[norm] = kind;
        }

        Add(entry.Headword, Headword);
        foreach (var variant in entry.Variants ?? [])
            Add(variant, VariantOrReading);
        foreach (var form in entry.Forms ?? [])
        {
            switch (form.Kind)
            {
                case "variant":
                case "reading":
                    Add(form.Text, VariantOrReading);
                    break;
                case "inflection":
                    Add(form.Text, Inflection);
                    break;
            }
        }

        if (foldDiacritics)
        {
            foreach (var norm in kept.Keys.ToArray())
            {
                var folded = HeadwordKey.Fold(norm);
                if (folded != norm && !kept.ContainsKey(folded))
                    kept[folded] = Folded;
            }
        }

        return kept
            .Select(pair => new DictionaryLookupKey(pair.Key, pair.Value))
            .OrderBy(key => key.Kind)
            .ThenBy(key => key.Norm, StringComparer.Ordinal)
            .ToArray();
    }
}
