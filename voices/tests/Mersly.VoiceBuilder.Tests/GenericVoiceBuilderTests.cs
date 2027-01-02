using System.IO.Compression;
using FluentAssertions;

namespace Mersly.VoiceBuilder.Tests;

public sealed class GenericVoiceBuilderTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory("voice-builder-tests-").FullName;

    public void Dispose() => Directory.Delete(_dir, recursive: true);

    [Fact]
    public void ResolveAssetUrl_inherits_huggingface_and_github_from_upstream()
    {
        var hf = new UpstreamSource("huggingface", "https://huggingface.co/rhasspy/piper-voices", "rhasspy/piper-voices", "rev123");
        GenericVoiceBuilder.ResolveAssetUrl(hf, null, null, null, "en/model.onnx", null)
            .Should().Be("https://huggingface.co/rhasspy/piper-voices/resolve/rev123/en/model.onnx");

        var gh = new UpstreamSource("github", "https://github.com/org/repo", "org/repo", "v1");
        GenericVoiceBuilder.ResolveAssetUrl(gh, null, null, null, "pack.zip", null)
            .Should().Be("https://github.com/org/repo/releases/download/v1/pack.zip");

        GenericVoiceBuilder.ResolveAssetUrl(hf, null, null, null, null, "https://raw.githubusercontent.com/hexgrad/misaki/main/us_gold.json")
            .Should().Be("https://raw.githubusercontent.com/hexgrad/misaki/main/us_gold.json");
    }

    [Fact]
    public void MergeCsvContents_deduplicates_case_insensitively_and_skips_headers()
    {
        var csv1 = "acronym,transliteration\nAPI,a pi ai\nAI,a i\n";
        var csv2 = "acronym,transliteration\nai,ay ai\nCPU,ci pi u\n";

        var merged = GenericVoiceBuilder.MergeCsvContents([csv1, csv2], "acronym,transliteration");

        merged.Should().Be("acronym,transliteration\nAPI,a pi ai\nai,ay ai\nCPU,ci pi u\n");
    }

    [Fact]
    public void CreateDeterministicZip_writes_sorted_posix_entries()
    {
        var stage = Path.Combine(_dir, "stage");
        Directory.CreateDirectory(Path.Combine(stage, "b"));
        Directory.CreateDirectory(Path.Combine(stage, "a"));
        File.WriteAllText(Path.Combine(stage, "b", "two.txt"), "2");
        File.WriteAllText(Path.Combine(stage, "a", "one.txt"), "1");

        var zipPath = Path.Combine(_dir, "out.zip");
        GenericVoiceBuilder.CreateDeterministicZip(stage, zipPath);

        using var zip = ZipFile.OpenRead(zipPath);
        zip.Entries.Select(e => e.FullName).Should().Equal("a/one.txt", "b/two.txt");
    }

    [Fact]
    public void CopyAsset_decompresses_gzip_when_requested()
    {
        var gzPath = Path.Combine(_dir, "lexicon.txt.gz");
        var dstPath = Path.Combine(_dir, "out", "lexicon.txt");
        using (var fs = File.Create(gzPath))
        using (var gz = new GZipStream(fs, CompressionLevel.Optimal))
        using (var writer = new StreamWriter(gz, System.Text.Encoding.UTF8))
        {
            writer.Write("xin chào\ts i n tʃ aː2 w\n");
        }

        GenericVoiceBuilder.CopyAsset(gzPath, dstPath, decompressGzip: true);

        File.ReadAllText(dstPath, System.Text.Encoding.UTF8).Should().Be("xin chào\ts i n tʃ aː2 w\n");
    }
}
