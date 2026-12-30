using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class CedictAdapterTests
{
    [Theory]
    [InlineData("xue2 sheng5", "xué sheng")]
    [InlineData("dian4 nao3", "diàn nǎo")]
    [InlineData("Bei3 jing1", "Běi jīng")]
    [InlineData("nu:3", "nǚ")]
    [InlineData("lv4", "lǜ")]
    [InlineData("hao3 , ma5", "hǎo , ma")]
    public void Pinyin_numbers_become_tone_marks(string numbered, string expected)
        => Pinyin.ToToneMarks(numbered).Should().Be(expected);

    [Fact]
    public async Task The_fixture_yields_four_entries_and_counts_the_broken_line()
    {
        var report = new SourceReport();
        var entries = await ReadAsync(report);

        entries.Select(entry => entry.Headword).Should().Equal("学生", "电脑", "北京", "女");
        var student = entries[0];
        student.Variants.Should().Equal("學生");
        student.Forms.Should().Equal(new BuildForm("學生", "variant"));
        student.Pronunciations.Should().Equal(new BuildPronunciation("pinyin", "xué sheng"));
        student.Groups.Single().Pos.Should().BeNull();
        student.Groups.Single().Senses.Select(sense => (sense.Meaning, sense.Lang))
            .Should().Equal(("student", "en"), ("schoolchild", "en"));
        entries[2].Variants.Should().BeEmpty();
        entries[2].Forms.Should().BeEmpty();
        report.Read.Should().Be(5);
        report.Skipped.Should().Be(1);
        report.Reasons.Should().ContainSingle().Which.Should().Contain("nonsense");
    }

    private static async Task<List<BuildEntry>> ReadAsync(SourceReport report)
    {
        await using var stream = File.OpenRead(Path.Combine(AppContext.BaseDirectory, "Fixtures", "Dictionary", "cedict.u8"));
        var settings = new SourceSettings("zh", "vi", new Dictionary<string, string> { ["glossLang"] = "en" });
        var entries = new List<BuildEntry>();
        await foreach (var entry in new CedictAdapter().ReadAsync(stream, settings, report, CancellationToken.None))
            entries.Add(entry);
        return entries;
    }
}
