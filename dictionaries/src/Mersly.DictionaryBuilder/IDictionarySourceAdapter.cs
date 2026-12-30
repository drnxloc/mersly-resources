namespace Mersly.DictionaryBuilder;

internal sealed record SourceSettings(string From, string To, IReadOnlyDictionary<string, string> Options)
{
    public string? Option(string name) => Options.TryGetValue(name, out var value) ? value : null;
}

internal interface IDictionarySourceAdapter
{
    string Name { get; }

    /// <summary>
    /// Streams the entries of one source. A malformed record is counted on <paramref name="report"/> and skipped;
    /// an unreadable container throws <see cref="InvalidDataException"/>.
    /// </summary>
    IAsyncEnumerable<BuildEntry> ReadAsync(
        Stream input,
        SourceSettings settings,
        SourceReport report,
        CancellationToken cancellationToken);
}

internal static class SourceAdapters
{
    public static readonly IReadOnlyList<string> Names = ["cedict", "fvdp", "kaikki", "jmdict", "krdict"];

    public static IReadOnlyDictionary<string, IDictionarySourceAdapter> All { get; } =
        new IDictionarySourceAdapter[]
        {
            new CedictAdapter(),
            new FvdpAdapter(),
            new KaikkiAdapter(),
            new JmdictAdapter(),
            new KrdictAdapter()
        }.ToDictionary(adapter => adapter.Name, StringComparer.Ordinal);
}
