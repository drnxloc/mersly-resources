using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class JmdictAdapterTests
{
    [Theory]
    [InlineData("たべる", "taberu")]
    [InlineData("がっこう", "gakkou")]
    [InlineData("きょう", "kyou")]
    [InlineData("シャツ", "shatsu")]
    [InlineData("ラーメン", "raamen")]
    [InlineData("しんぶん", "shinbun")]
    [InlineData("まっちゃ", "matcha")]
    [InlineData("ちゅうごく", "chuugoku")]
    [InlineData("じょうず", "jouzu")]
    [InlineData("を", "o")]
    public void Kana_becomes_hepburn_romaji(string kana, string expected)
        => KanaRomaji.ToRomaji(kana).Should().Be(expected);

    [Fact]
    public async Task A_kanji_entry_carries_readings_romaji_group_label_and_pos_tags()
    {
        var (entries, _) = await ReadAsync();

        var eat = entries.Single(entry => entry.Headword == "食べる");
        eat.Forms.Should().Contain(new BuildForm("たべる", "reading"));
        eat.Pronunciations.Should().Equal(new BuildPronunciation("kana", "たべる"), new BuildPronunciation("romaji", "taberu"));
        eat.Groups.Should().ContainSingle();
        eat.Groups[0].Pos.Should().Be("ichidan verb");
        eat.Groups[0].Senses.Select(sense => (sense.Meaning, sense.Lang)).Should().Equal(("to eat", "en"), ("to live on; to subsist", "en"));
        eat.Tags.Should().Contain("v1");
        entries.Single(entry => entry.Headword == "学校").Groups[0].Pos.Should().Be("noun");
    }

    [Fact]
    public async Task A_kana_only_entry_uses_the_kana_as_headword_and_an_empty_entry_is_counted()
    {
        var (entries, report) = await ReadAsync();

        entries.Select(entry => entry.Headword).Should().Equal("食べる", "学校", "ラーメン", "高い");
        report.Read.Should().Be(5);
        report.Skipped.Should().Be(1);
    }

    [Fact]
    public async Task External_entities_are_never_resolved()
    {
        var secretFile = Path.Combine(Path.GetTempPath(), $"secret-{Guid.NewGuid():N}.txt");
        await File.WriteAllTextAsync(secretFile, "TOP-SECRET-MARKER");
        try
        {
            var xml = $"""
                <?xml version="1.0"?>
                <!DOCTYPE JMdict [<!ENTITY leak SYSTEM "{new Uri(secretFile).AbsoluteUri}">]>
                <JMdict><entry><ent_seq>1</ent_seq><k_ele><keb>漏</keb></k_ele><r_ele><reb>もれ</reb></r_ele><sense><gloss>&leak;</gloss></sense></entry></JMdict>
                """;
            var entries = new List<BuildEntry>();
            var read = async () =>
            {
                await using var stream = new MemoryStream(System.Text.Encoding.UTF8.GetBytes(xml));
                await foreach (var entry in new JmdictAdapter().ReadAsync(stream, Settings(), new SourceReport(), CancellationToken.None))
                    entries.Add(entry);
            };

            try
            {
                await read();
            }
            catch (InvalidDataException)
            {
            }

            entries.SelectMany(entry => entry.Groups).SelectMany(group => group.Senses)
                .Should().NotContain(sense => sense.Meaning.Contains("TOP-SECRET-MARKER"));
        }
        finally
        {
            File.Delete(secretFile);
        }
    }

    private static SourceSettings Settings()
        => new("ja", "vi", new Dictionary<string, string> { ["glossLang"] = "en" });

    private static async Task<(List<BuildEntry> Entries, SourceReport Report)> ReadAsync()
    {
        await using var stream = File.OpenRead(Path.Combine(AppContext.BaseDirectory, "Fixtures", "Dictionary", "jmdict.xml"));
        var report = new SourceReport();
        var entries = new List<BuildEntry>();
        await foreach (var entry in new JmdictAdapter().ReadAsync(stream, Settings(), report, CancellationToken.None))
            entries.Add(entry);
        return (entries, report);
    }
}
