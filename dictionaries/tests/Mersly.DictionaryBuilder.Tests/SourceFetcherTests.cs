using System.IO.Compression;
using FluentAssertions;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class SourceFetcherTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory("dict-fetch-tests-").FullName;

    public void Dispose() => Directory.Delete(_dir, recursive: true);

    [Fact]
    public void ParseOverrides_supports_comma_newline_and_multiple_values()
    {
        var parsed = SourceFetcher.ParseOverrides([
            "krdict=https://example.com/kr.xml,jmdict=https://example.com/jm.gz",
            "cvdict=https://example.com/cv.u8\ncc-cedict=https://example.com/ce.gz"
        ]);

        parsed.Should().BeEquivalentTo(new Dictionary<string, string>
        {
            ["krdict"] = "https://example.com/kr.xml",
            ["jmdict"] = "https://example.com/jm.gz",
            ["cvdict"] = "https://example.com/cv.u8",
            ["cc-cedict"] = "https://example.com/ce.gz"
        });
    }

    [Theory]
    [InlineData("missing-equals")]
    [InlineData("=https://example.com/a")]
    [InlineData("krdict=")]
    public void ParseOverrides_rejects_malformed_items(string bad)
    {
        var act = () => SourceFetcher.ParseOverrides([bad]);
        act.Should().Throw<ArgumentException>();
    }

    [Fact]
    public void ExtractZipMember_extracts_matching_hint_or_first_dump_extension()
    {
        var zipPath = Path.Combine(_dir, "sample.zip");
        using (var zip = ZipFile.Open(zipPath, ZipArchiveMode.Create))
        {
            var readme = zip.CreateEntry("docs/README.md");
            using (var sw = new StreamWriter(readme.Open()))
                sw.Write("ignore me");

            var target = zip.CreateEntry("nested/anhviet109K.txt");
            using (var sw = new StreamWriter(target.Open()))
                sw.Write("@hello\n* xin chao");
        }

        var outPath = Path.Combine(_dir, "anhviet109K.txt");
        SourceFetcher.ExtractZipMember(zipPath, "anhviet109K.txt", outPath);
        File.ReadAllText(outPath).Should().Contain("xin chao");
    }

    [Fact]
    public async Task LoadSourcesAsync_loads_repository_sources_json()
    {
        var root = FindRepoRoot();
        var sourcesPath = Path.Combine(root, "dictionaries", "sources.json");
        var cfg = await SourceFetcher.LoadSourcesAsync(sourcesPath, CancellationToken.None);

        cfg.Sources.Should().ContainKeys("cc-cedict", "cvdict", "jmdict", "krdict", "fvdp-en-vi", "fvdp-vi-en");
        cfg.Sources["krdict"].Url.Should().Be("https://krdict.korean.go.kr/dicBatchDownload?seq=225");
    }

    private static string FindRepoRoot()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null && !File.Exists(Path.Combine(dir.FullName, "Mersly.Resources.slnx")))
            dir = dir.Parent;
        return dir?.FullName ?? throw new DirectoryNotFoundException("Could not find Mersly.Resources.slnx");
    }
}
