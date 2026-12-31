using System.Globalization;
using System.Text;

namespace Mersly.DictionaryBuilder;

/// <summary>The lookup key of a headword. Same rule as the server's <c>DictionaryNormalizer.Normalize</c>.</summary>
internal static class HeadwordKey
{
    public static string Of(string headword)
    {
        var words = headword.Normalize(NormalizationForm.FormC)
            .Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
        return string.Join(' ', words).ToLowerInvariant();
    }

    /// <summary>
    /// The diacritic-free form of an already normalized key: combining marks are dropped and the stroked d becomes d.
    /// </summary>
    public static string Fold(string normalized)
    {
        var decomposed = normalized.Normalize(NormalizationForm.FormD);
        var builder = new StringBuilder(decomposed.Length);
        foreach (var character in decomposed)
        {
            if (CharUnicodeInfo.GetUnicodeCategory(character) == UnicodeCategory.NonSpacingMark)
                continue;
            builder.Append(character is 'đ' or 'Đ' ? 'd' : character);
        }

        return builder.ToString().Normalize(NormalizationForm.FormC);
    }
}
