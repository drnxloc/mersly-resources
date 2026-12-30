using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class KrdictAdapterTests
{
    [Fact]
    public async Task A_verb_carries_pos_pronunciation_senses_examples_and_raw_tags()
    {
        var (entries, _) = await ReadAsync();

        var eat = entries.Single(entry => entry.Headword == "먹다");
        eat.Groups.Single().Pos.Should().Be("verb");
        eat.Pronunciations.Should().Equal(new BuildPronunciation("hangul", "먹따"));
        eat.Tags.Should().Contain("동사");
        var senses = eat.Groups.Single().Senses;
        senses.Select(sense => (sense.Meaning, sense.Lang)).Should().Equal(
            ("ăn — đưa thức ăn vào miệng", "vi"), ("hút", "vi"));
        senses[0].Examples.Should().Equal(new BuildExample("밥을 먹다.", null));
        senses[1].Examples.Should().Equal(new BuildExample("담배를 먹다.", null));
    }

    [Fact]
    public async Task A_noun_is_read_and_an_entry_without_a_vietnamese_equivalent_is_skipped_and_counted()
    {
        var (entries, report) = await ReadAsync();

        entries.Select(entry => entry.Headword).Should().Equal("먹다", "학교");
        entries.Single(entry => entry.Headword == "학교").Groups.Single().Pos.Should().Be("noun");
        report.Read.Should().Be(3);
        report.Skipped.Should().Be(1);
        report.Reasons.Should().ContainSingle().Which.Should().Contain("사과");
    }

    private static async Task<(List<BuildEntry> Entries, SourceReport Report)> ReadAsync()
    {
        await using var stream = File.OpenRead(Path.Combine(AppContext.BaseDirectory, "Fixtures", "Dictionary", "krdict.xml"));
        var settings = new SourceSettings("ko", "vi", new Dictionary<string, string> { ["equivalentLanguage"] = "베트남어" });
        var report = new SourceReport();
        var entries = new List<BuildEntry>();
        await foreach (var entry in new KrdictAdapter().ReadAsync(stream, settings, report, CancellationToken.None))
            entries.Add(entry);
        return (entries, report);
    }
}
