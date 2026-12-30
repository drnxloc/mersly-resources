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
}
