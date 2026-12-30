using System.IO.Compression;
using System.Text;
using System.Text.Json;
using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class ImportDocumentWriterTests
{
    [Fact]
    public void The_document_starts_with_the_header_and_omits_empty_values()
    {
        var lines = ReadLines(Write());

        using var header = JsonDocument.Parse(lines[0]);
        var root = header.RootElement;
        root.GetProperty("format").GetString().Should().Be("mersly-dictionary-import-v1");
        root.GetProperty("from").GetString().Should().Be("zh");
        root.GetProperty("to").GetString().Should().Be("vi");
        root.GetProperty("licence").GetString().Should().Be("CC BY-SA 4.0");
        root.GetProperty("options").GetProperty("segmentation").GetString().Should().Be("chars");
        root.GetProperty("options").GetProperty("maxWindow").GetInt32().Should().Be(8);
        root.GetProperty("options").GetProperty("fromAliases").EnumerateArray().Select(item => item.GetString())
            .Should().Equal("zh", "zh-hk");
        var source = root.GetProperty("sources")[0];
        source.GetProperty("id").GetInt32().Should().Be(1);
        source.GetProperty("snapshot").GetString().Should().Be("2026-11-01");
        source.GetProperty("fileSha256").GetString().Should().Be(new string('a', 64));
        root.GetProperty("entryCount").GetInt32().Should().Be(1);

        using var entry = JsonDocument.Parse(lines[1]);
        entry.RootElement.GetProperty("headword").GetString().Should().Be("学生");
        entry.RootElement.GetProperty("source").GetInt32().Should().Be(1);
        entry.RootElement.TryGetProperty("pronunciations", out _).Should().BeFalse();
        entry.RootElement.TryGetProperty("variants", out _).Should().BeFalse();
        entry.RootElement.TryGetProperty("forms", out _).Should().BeFalse();
        entry.RootElement.GetProperty("groups")[0].GetProperty("senses")[0].TryGetProperty("examples", out _).Should().BeFalse();
    }

    [Fact]
    public void Writing_twice_gives_identical_bytes()
        => Write().Should().Equal(Write());

    [Fact]
    public void The_output_reads_back_line_by_line_and_keeps_non_ascii_text()
    {
        var lines = ReadLines(Write());

        lines.Should().HaveCount(2);
        lines[1].Should().Contain("学生").And.Contain("học sinh");
    }

    private static byte[] Write()
    {
        var registry = DictionaryRegistry.LoadEmbedded();
        var language = registry.Language("zh");
        var entry = new BuildEntry("学生", [], [new BuildGroup("noun", [new BuildSense("học sinh", "vi", [])])], [], [], []);
        var header = new ImportHeader(
            "zh",
            "vi",
            "CC BY-SA 4.0",
            "https://creativecommons.org/licenses/by-sa/4.0/",
            language,
            [new ImportSource(1, "cc-cedict", "CC-CEDICT", "https://x", "CC BY-SA 4.0", "https://x", "attribution", "2026-11-01", new string('a', 64))]);
        using var output = new MemoryStream();
        ImportDocumentWriter.Write(output, header, [new BuiltEntry(entry, 1)]);
        return output.ToArray();
    }

    private static List<string> ReadLines(byte[] compressed)
    {
        using var gzip = new GZipStream(new MemoryStream(compressed), CompressionMode.Decompress);
        using var reader = new StreamReader(gzip, new UTF8Encoding(false));
        var lines = new List<string>();
        while (reader.ReadLine() is { } line)
            lines.Add(line);
        return lines;
    }
}
