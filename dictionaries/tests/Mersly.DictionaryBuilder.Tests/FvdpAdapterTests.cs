using System.Text;
using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class FvdpAdapterTests
{
    [Fact]
    public async Task Reads_headwords_ipa_variants_pos_senses_examples_notes_and_idioms()
    {
        const string input = """
            @00-database-info
            - Free Vietnamese Dictionary Project
            @hello /hə'lou/ (halloa) /hə'lou/ (hello) /'he'lou/
            *  thán từ
            - chào anh!, chào chị!
            *  danh từ
            - tiếng chào
            @book /buk/
            *  danh từ
            - sách
            =old_book+ sách cũ
            =book of stamps+ một tập tem
            - (Econ) sổ sách
            + Giải thích chi tiết hơn.
            !to be in someone's good books
            - được ai yêu mến
            """;

        var (entries, report) = await ReadAsync(input, "en", "vi", new() { ["glossLang"] = "vi" });

        entries.Select(entry => entry.Headword).Should().Equal("hello", "book");
        report.Read.Should().Be(2);
        report.Skipped.Should().Be(0);

        var hello = entries[0];
        hello.Pronunciations.Select(p => (p.System, p.Text)).Should().Equal(("ipa", "/hə'lou/"), ("ipa", "/'he'lou/"));
        hello.Variants.Should().Equal("halloa");
        hello.Groups.Select(group => group.Pos).Should().Equal("intj", "noun");

        var book = entries[1];
        book.Pronunciations.Single().Text.Should().Be("/buk/");
        book.Groups.Select(group => group.Pos).Should().Equal("noun", "idiom");
        book.Groups[0].Senses[0].Meaning.Should().Be("sách");
        book.Groups[0].Senses[0].Lang.Should().Be("vi");
        book.Groups[0].Senses[0].Examples.Should().Equal(
            new BuildExample("old book", "sách cũ"),
            new BuildExample("book of stamps", "một tập tem"));
        book.Groups[0].Senses[1].Meaning.Should().Be("(Econ) sổ sách — Giải thích chi tiết hơn.");
        book.Groups[1].Senses.Single().Meaning.Should().Be("to be in someone's good books: được ai yêu mến");
    }

    [Fact]
    public async Task Reads_vietanh_entries_with_bom_and_skips_database_metadata_and_syn_markers()
    {
        const string input = "\uFEFF@00-database-short\n- FVDP Vietnamese-English\n@chạy\n* verb\n- To run\n=chạy nhanh như bay+to run as fast as a rabbit\n#Syn\n";

        var (entries, report) = await ReadAsync(input, "vi", "en", new() { ["glossLang"] = "en" });

        var entry = entries.Single();
        entry.Headword.Should().Be("chạy");
        entry.Groups.Single().Pos.Should().Be("verb");
        entry.Groups.Single().Senses.Single().Meaning.Should().Be("To run");
        entry.Groups.Single().Senses.Single().Lang.Should().Be("en");
        entry.Groups.Single().Senses.Single().Examples.Should().Equal(
            new BuildExample("chạy nhanh như bay", "to run as fast as a rabbit"));
        report.Read.Should().Be(1);
        report.Skipped.Should().Be(0);
    }

    [Fact]
    public async Task Skips_entries_without_senses_and_counts_them()
    {
        const string input = "@empty /'empti/\n* danh từ\n@water /'wɔ:tə/\n* danh từ\n- nước\n";

        var (entries, report) = await ReadAsync(input, "en", "vi", new() { ["glossLang"] = "vi" });

        entries.Select(entry => entry.Headword).Should().Equal("water");
        report.Read.Should().Be(2);
        report.Skipped.Should().Be(1);
    }

    [Fact]
    public async Task Preserves_transitive_and_intransitive_verb_labels_from_fvdp()
    {
        const string input = "@run /rʌn/\n* ngoại động từ\n- điều hành\n* nội động từ\n- chạy\n";

        var (entries, _) = await ReadAsync(input, "en", "vi", new() { ["glossLang"] = "vi" });

        var run = entries.Single();
        run.Groups.Select(g => g.Pos).Should().Equal("verb", "verb");
        run.Groups[0].Senses.Single().Meaning.Should().Be("[transitive] điều hành");
        run.Groups[1].Senses.Single().Meaning.Should().Be("[intransitive] chạy");
    }

    private static async Task<(List<BuildEntry> Entries, SourceReport Report)> ReadAsync(
        string content, string from, string to, Dictionary<string, string> options)
    {
        await using var stream = new MemoryStream(Encoding.UTF8.GetBytes(content));
        var report = new SourceReport();
        var entries = new List<BuildEntry>();
        await foreach (var entry in new FvdpAdapter().ReadAsync(stream, new SourceSettings(from, to, options), report, CancellationToken.None))
            entries.Add(entry);
        return (entries, report);
    }
}
