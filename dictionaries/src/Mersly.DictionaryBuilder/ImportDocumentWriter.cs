using System.IO.Compression;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Mersly.DictionaryBuilder;

internal sealed record ImportSource(
    int Id,
    string Key,
    string Name,
    string Url,
    string Licence,
    string LicenceUrl,
    string Attribution,
    string Snapshot,
    string FileSha256);

internal sealed record ImportHeader(
    string From,
    string To,
    string Licence,
    string LicenceUrl,
    RegistryLanguage FromLanguage,
    IReadOnlyList<ImportSource> Sources);

/// <summary>Writes the <c>mersly-dictionary-import-v1</c> document: gzip JSON Lines, header first.</summary>
internal static class ImportDocumentWriter
{
    public const string Format = "mersly-dictionary-import-v1";

    private static readonly JsonSerializerOptions Options = new(JsonSerializerDefaults.Web)
    {
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        WriteIndented = false
    };

    private sealed record WireOptions(string Segmentation, int MaxWindow, bool FoldDiacritics, IReadOnlyList<string> FromAliases);

    private sealed record WireHeader(
        string Format,
        string From,
        string To,
        string Licence,
        string LicenceUrl,
        WireOptions Options,
        IReadOnlyList<ImportSource> Sources,
        int EntryCount);

    private sealed record WireExample(string Text, string? Translation);

    private sealed record WireSense(string Meaning, string? Lang, IReadOnlyList<WireExample>? Examples);

    private sealed record WireGroup(string? Pos, IReadOnlyList<WireSense> Senses);

    private sealed record WireEntry(
        string Headword,
        int Source,
        IReadOnlyList<BuildPronunciation>? Pronunciations,
        IReadOnlyList<WireGroup> Groups,
        IReadOnlyList<string>? Variants,
        IReadOnlyList<BuildForm>? Forms);

    public static void Write(Stream output, ImportHeader header, IReadOnlyList<BuiltEntry> entries)
    {
        using var gzip = new GZipStream(output, CompressionLevel.Optimal, leaveOpen: true);
        using var writer = new StreamWriter(gzip, new UTF8Encoding(false)) { NewLine = "\n" };
        var wireHeader = new WireHeader(
            Format,
            header.From,
            header.To,
            header.Licence,
            header.LicenceUrl,
            new WireOptions(
                header.FromLanguage.Segmentation,
                header.FromLanguage.MaxWindow,
                header.FromLanguage.FoldDiacritics,
                header.FromLanguage.Aliases),
            header.Sources,
            entries.Count);
        writer.Write(JsonSerializer.Serialize(wireHeader, Options));
        writer.Write('\n');
        foreach (var built in entries)
        {
            writer.Write(JsonSerializer.Serialize(ToWire(built), Options));
            writer.Write('\n');
        }
    }

    internal static string Body(BuiltEntry built)
    {
        var wire = ToWire(built);
        return JsonSerializer.Serialize(new { wire.Pronunciations, wire.Groups, wire.Variants }, Options);
    }

    private static WireEntry ToWire(BuiltEntry built)
    {
        var entry = built.Entry;
        return new WireEntry(
            entry.Headword,
            built.Source,
            NullIfEmpty(entry.Pronunciations),
            entry.Groups
                .Select(group => new WireGroup(
                    group.Pos,
                    group.Senses
                        .Select(sense => new WireSense(
                            sense.Meaning,
                            sense.Lang,
                            NullIfEmpty(sense.Examples.Select(example => new WireExample(example.Text, example.Translation)).ToList())))
                        .ToList()))
                .ToList(),
            NullIfEmpty(entry.Variants),
            NullIfEmpty(entry.Forms));
    }

    private static IReadOnlyList<T>? NullIfEmpty<T>(IReadOnlyList<T> items) => items.Count > 0 ? items : null;
}
