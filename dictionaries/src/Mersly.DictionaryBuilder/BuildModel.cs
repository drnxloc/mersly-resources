namespace Mersly.DictionaryBuilder;

/// <summary>One dictionary entry as an adapter reads it, before merging, caps, and inflection forms.</summary>
/// <param name="Tags">Raw part-of-speech codes for the inflectors. Never written to the document.</param>
internal sealed record BuildEntry(
    string Headword,
    List<BuildPronunciation> Pronunciations,
    List<BuildGroup> Groups,
    List<string> Variants,
    List<BuildForm> Forms,
    List<string> Tags)
{
    public static BuildEntry Create(string headword) => new(headword, [], [], [], [], []);
}

internal sealed record BuildPronunciation(string? System, string Text);

internal sealed record BuildGroup(string? Pos, List<BuildSense> Senses);

internal sealed record BuildSense(string Meaning, string? Lang, List<BuildExample> Examples);

internal sealed record BuildExample(string Text, string? Translation);

internal sealed record BuildForm(string Text, string Kind);

/// <summary>What an adapter did with one source: records considered, records it could not read, and why.</summary>
internal sealed class SourceReport
{
    public const int MaxReasons = 5;

    public int Read { get; set; }

    public int Skipped { get; set; }

    public List<string> Reasons { get; } = [];

    public void Skip(string reason)
    {
        Skipped++;
        if (Reasons.Count < MaxReasons)
            Reasons.Add(reason);
    }
}
