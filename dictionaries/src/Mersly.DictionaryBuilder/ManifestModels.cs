namespace Mersly.DictionaryBuilder;

internal sealed record PackMetadata(Guid Id, string From, string To, int Entries, int Version, string Format,
    bool Archive, long SizeBytes, long UncompressedSizeBytes, string Sha256, string Url, DateTimeOffset UpdatedAt, bool Enabled);

internal sealed record Manifest(int SchemaVersion, string Tag, string Repository, PackMetadata[] Packs)
{
    public const string Repo = "drnxloc/mersly-resources";
}
