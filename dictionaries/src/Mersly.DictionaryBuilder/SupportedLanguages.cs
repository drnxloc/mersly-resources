namespace Mersly.DictionaryBuilder;

/// <summary>Active language codes supported by Mersly dictionary packs.</summary>
internal static class SupportedLanguages
{
    private static readonly HashSet<string> ActiveCodes = new(StringComparer.Ordinal)
    {
        "en",
        "ja",
        "ja-ro",
        "ko",
        "vi",
        "zh",
        "zh-hk",
        "zh-ro"
    };

    public static bool IsValid(string? code)
        => !string.IsNullOrWhiteSpace(code)
            && ActiveCodes.Contains(code.Trim().ToLowerInvariant());
}
