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

    [Fact]
    public async Task Doctype_declaration_is_ignored_without_network_resolution()
    {
        const string xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE LexicalResource SYSTEM "https://krdict.korean.go.kr/dtd/DTD_LMF_REV_16.dtd">
            <LexicalResource dtdVersion="16">
              <Lexicon>
                <LexicalEntry att="id" val="1">
                  <feat att="partOfSpeech" val="명사" />
                  <Lemma><feat att="writtenForm" val="물" /></Lemma>
                  <Sense att="id" val="1">
                    <Equivalent>
                      <feat att="language" val="베트남어" />
                      <feat att="lemma" val="nước" />
                    </Equivalent>
                  </Sense>
                </LexicalEntry>
              </Lexicon>
            </LexicalResource>
            """;
        using var stream = new MemoryStream(System.Text.Encoding.UTF8.GetBytes(xml));
        var settings = new SourceSettings("ko", "vi", new Dictionary<string, string> { ["equivalentLanguage"] = "베트남어" });
        var report = new SourceReport();
        var entries = new List<BuildEntry>();
        await foreach (var entry in new KrdictAdapter().ReadAsync(stream, settings, report, CancellationToken.None))
            entries.Add(entry);

        entries.Should().ContainSingle();
        entries[0].Headword.Should().Be("물");
        entries[0].Groups.Single().Senses.Single().Meaning.Should().Be("nước");
    }

    [Fact]
    public async Task ReadSourceFileAsync_reads_multiple_xml_entries_from_zip_in_order()
    {
        var dir = Directory.CreateTempSubdirectory("krdict-zip-test-").FullName;
        try
        {
            var zipPath = Path.Combine(dir, "krdict.zip");
            using (var zip = System.IO.Compression.ZipFile.Open(zipPath, System.IO.Compression.ZipArchiveMode.Create))
            {
                var entriesToWrite = new[]
                {
                    ("2_second.xml", "불", "lửa"),
                    ("1_first.xml", "물", "nước"),
                    ("README.md", "", "")
                };
                foreach (var (name, ko, vi) in entriesToWrite)
                {
                    var e = zip.CreateEntry(name);
                    using var sw = new StreamWriter(e.Open());
                    if (name.EndsWith(".xml", StringComparison.Ordinal))
                    {
                        sw.Write($"""
                            <?xml version="1.0" encoding="UTF-8"?>
                            <!DOCTYPE LexicalResource SYSTEM "https://krdict.korean.go.kr/dtd/DTD_LMF_REV_16.dtd">
                            <LexicalResource><Lexicon><LexicalEntry att="id" val="1">
                              <feat att="partOfSpeech" val="명사" />
                              <Lemma><feat att="writtenForm" val="{ko}" /></Lemma>
                              <Sense att="id" val="1"><Equivalent>
                                <feat att="language" val="베트남어" />
                                <feat att="lemma" val="{vi}" />
                              </Equivalent></Sense>
                            </LexicalEntry></Lexicon></LexicalResource>
                            """);
                    }
                    else
                    {
                        sw.Write("ignore");
                    }
                }
            }

            var settings = new SourceSettings("ko", "vi", new Dictionary<string, string> { ["equivalentLanguage"] = "베트남어" });
            var report = new SourceReport();
            var built = new List<BuildEntry>();
            await DictionaryBuildCommand.ReadSourceFileAsync(zipPath, new KrdictAdapter(), settings, report, built, CancellationToken.None);

            built.Select(b => b.Headword).Should().Equal("물", "불");
            report.Read.Should().Be(2);
            report.Skipped.Should().Be(0);
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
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
