using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class KaikkiAdapterTests
{
    [Fact]
    public async Task Definitions_mode_reads_senses_examples_and_ipa_of_the_source_language_only()
    {
        var (entries, report) = await ReadAsync("kaikki-vi.jsonl", "vi", "en", new() { ["mode"] = "definitions", ["glossLang"] = "en" });

        var entry = entries.Single();
        entry.Headword.Should().Be("đường");
        entry.Groups.Single().Pos.Should().Be("noun");
        entry.Groups.Single().Senses.Select(sense => (sense.Meaning, sense.Lang)).Should().Equal(("sugar", "en"), ("street", "en"));
        entry.Groups.Single().Senses[0].Examples.Should().Equal(new BuildExample("Đường ngọt.", "Sugar is sweet."));
        entry.Pronunciations.Should().Equal(new BuildPronunciation("ipa", "/ɗɨəŋ˨˩/"));
        report.Read.Should().Be(1);
        report.Skipped.Should().Be(0);
    }

    [Fact]
    public async Task Translations_mode_joins_the_target_language_words_per_sense()
    {
        var (entries, report) = await ReadAsync("kaikki-en.jsonl", "en", "vi", new() { ["mode"] = "translations", ["glossLang"] = "en" });

        var run = entries.Single();
        run.Headword.Should().Be("run");
        run.Groups.Single().Senses.Select(sense => (sense.Meaning, sense.Lang)).Should().Equal(("chạy", "vi"), ("điều hành", "vi"));
        report.Skipped.Should().Be(1);
        report.Reasons.Should().ContainSingle();
    }

    [Fact]
    public async Task Forms_skip_romanization_and_romanized_sounds_use_the_configured_system()
    {
        var (entries, _) = await ReadAsync(
            "kaikki-ko.jsonl", "ko", "vi", new() { ["mode"] = "definitions", ["glossLang"] = "en", ["romanSystem"] = "romaja" });

        var entry = entries.Single();
        entry.Forms.Should().Equal(new BuildForm("먹어요", "inflection"));
        entry.Pronunciations.Should().Equal(new BuildPronunciation("romaja", "meokda"));
    }

    [Fact]
    public async Task Forms_skip_classifiers_and_canonical_entries()
    {
        var line = """{"word":"thám tử","lang_code":"vi","pos":"noun","senses":[{"glosses":["detective"]}],"forms":[{"form":"vị","tags":["classifier"]},{"form":"thám-tử","tags":["alternative"]},{"form":"thám tử","tags":["canonical"]}]}""" + "\n";
        using var stream = new MemoryStream(System.Text.Encoding.UTF8.GetBytes(line));
        var report = new SourceReport();
        var settings = new SourceSettings("vi", "en", new Dictionary<string, string> { ["mode"] = "definitions", ["glossLang"] = "en" });
        var entries = new List<BuildEntry>();

        await foreach (var entry in new KaikkiAdapter().ReadAsync(stream, settings, report, CancellationToken.None))
            entries.Add(entry);

        entries.Single().Forms.Should().Equal(new BuildForm("thám-tử", "variant"));
    }

    [Fact]
    public async Task Senses_tagged_no_gloss_are_omitted_without_counting_as_parse_skips()
    {
        var line = """{"word":"馬","lang_code":"vi","pos":"character","senses":[{"tags":["no-gloss"]}]}""" + "\n"
            + """{"word":"ngựa","lang_code":"vi","pos":"noun","senses":[{"glosses":["horse"]}]}""" + "\n";
        using var stream = new MemoryStream(System.Text.Encoding.UTF8.GetBytes(line));
        var report = new SourceReport();
        var settings = new SourceSettings("vi", "en", new Dictionary<string, string> { ["mode"] = "definitions", ["glossLang"] = "en" });
        var entries = new List<BuildEntry>();

        await foreach (var entry in new KaikkiAdapter().ReadAsync(stream, settings, report, CancellationToken.None))
            entries.Add(entry);

        entries.Select(entry => entry.Headword).Should().Equal("ngựa");
        report.Read.Should().Be(2);
        report.Skipped.Should().Be(0);
    }

    [Fact]
    public async Task A_gloss_that_is_not_text_is_a_skipped_record_not_a_crash()
    {
        var line = """{"word":"đường","lang_code":"vi","pos":"noun","senses":[{"glosses":[123]},{"glosses":["sugar"]}]}""" + "\n"
            + """{"word":"nhà","lang_code":"vi","pos":"noun","senses":[{"glosses":[123]}]}""" + "\n";
        using var stream = new MemoryStream(System.Text.Encoding.UTF8.GetBytes(line));
        var report = new SourceReport();
        var settings = new SourceSettings("vi", "en", new Dictionary<string, string> { ["mode"] = "definitions", ["glossLang"] = "en" });
        var entries = new List<BuildEntry>();

        await foreach (var entry in new KaikkiAdapter().ReadAsync(stream, settings, report, CancellationToken.None))
            entries.Add(entry);

        entries.Select(entry => entry.Headword).Should().Equal("đường");
        report.Skipped.Should().Be(1);
    }

    private static async Task<(List<BuildEntry> Entries, SourceReport Report)> ReadAsync(
        string file, string from, string to, Dictionary<string, string> options)
    {
        await using var stream = File.OpenRead(Path.Combine(AppContext.BaseDirectory, "Fixtures", "Dictionary", file));
        var report = new SourceReport();
        var entries = new List<BuildEntry>();
        await foreach (var entry in new KaikkiAdapter().ReadAsync(stream, new SourceSettings(from, to, options), report, CancellationToken.None))
            entries.Add(entry);
        return (entries, report);
    }
}
