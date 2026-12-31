using System.CommandLine;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json;
using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class DictionaryBuildCommandTests : IDisposable
{
    private readonly string _directory = Directory.CreateTempSubdirectory("dictionary-build-").FullName;

    public void Dispose() => Directory.Delete(_directory, recursive: true);

    [Fact]
    public async Task ReleaseManifestIsVerifiedAgainstPackBytes()
    {
        var output = Path.Combine(_directory, "zh-vi.zip");
        var manifest = Path.Combine(_directory, "manifest.json");
        var cvdict = CleanCopy("cvdict.u8");
        var cedict = CleanCopy("cc-cedict.u8");
        var result = await Program.Main(["build-pack", "--pair", "zh-vi", "--tag", "dict-v1",
            "--source", $"cvdict={cvdict}", "--source", $"cc-cedict={cedict}",
            "--snapshot", "cvdict=t1", "--snapshot", "cc-cedict=t1", "--out", output]);
        Assert.Equal(0, result);
        Assert.Equal(0, await Program.Main(["build-manifest", "--dir", _directory, "--tag", "dict-v1", "--out", manifest]));
        Assert.Equal(0, await Program.Main(["validate", "--file", manifest, "--dir", _directory]));
        File.AppendAllText(output, "damage");
        Assert.NotEqual(0, await Program.Main(["validate", "--file", manifest, "--dir", _directory]));
    }

    [Fact]
    public async Task A_two_source_build_writes_the_document_and_prints_a_line_per_source()
    {
        var cvdict = CleanCopy("cvdict.u8");
        var cedict = CleanCopy("cc-cedict.u8");
        var output = Path.Combine(_directory, "zh-vi.jsonl.gz");

        var (exit, stdout, _) = await RunAsync(
            "--pair", "zh-vi", "--source", $"cvdict={cvdict}", "--source", $"cc-cedict={cedict}",
            "--snapshot", "cvdict=t1", "--snapshot", "cc-cedict=2026-11-01", "--out", output);

        exit.Should().Be(0);
        var lines = stdout.Split('\n', StringSplitOptions.RemoveEmptyEntries);
        lines.Should().HaveCount(3);
        lines[0].Should().Be("dictionary build: source=cvdict read=4 kept=4 skipped=0");
        lines[1].Should().Be("dictionary build: source=cc-cedict read=4 kept=4 skipped=0");
        lines[2].Should().StartWith("dictionary build: pair=zh-vi entries=4 out=").And.EndWith($"sha256={Sha256(output)}");

        var document = ReadLines(output);
        using var header = JsonDocument.Parse(document[0]);
        var sources = header.RootElement.GetProperty("sources").EnumerateArray().ToList();
        sources.Select(item => item.GetProperty("key").GetString()).Should().Equal("cvdict", "cc-cedict");
        sources.Select(item => item.GetProperty("snapshot").GetString()).Should().Equal("t1", "2026-11-01");
        sources[0].GetProperty("fileSha256").GetString().Should().Be(Sha256(cvdict));
        sources[1].GetProperty("fileSha256").GetString().Should().Be(Sha256(cedict));
        header.RootElement.GetProperty("entryCount").GetInt32().Should().Be(4);
        document.Should().HaveCount(5);
    }

    [Fact]
    public async Task A_gzip_compressed_source_gives_the_same_entries()
    {
        var plain = CleanCopy("plain.u8");
        var gzipped = Path.Combine(_directory, "plain.u8.gz");
        await using (var target = File.Create(gzipped))
        await using (var gzip = new GZipStream(target, CompressionLevel.Fastest))
            await gzip.WriteAsync(await File.ReadAllBytesAsync(plain));
        var fromPlain = Path.Combine(_directory, "a.jsonl.gz");
        var fromGzip = Path.Combine(_directory, "b.jsonl.gz");

        await RunAsync("--pair", "zh-vi", "--source", $"cvdict={plain}", "--source", $"cc-cedict={plain}",
            "--snapshot", "cvdict=t1", "--snapshot", "cc-cedict=t2", "--out", fromPlain);
        await RunAsync("--pair", "zh-vi", "--source", $"cvdict={gzipped}", "--source", $"cc-cedict={gzipped}",
            "--snapshot", "cvdict=t1", "--snapshot", "cc-cedict=t2", "--out", fromGzip);

        ReadLines(fromGzip).Skip(1).Should().Equal(ReadLines(fromPlain).Skip(1));
    }

    [Fact]
    public async Task Running_twice_gives_the_same_output_hash()
    {
        var source = CleanCopy("same.u8");
        var first = Path.Combine(_directory, "one.jsonl.gz");
        var second = Path.Combine(_directory, "two.jsonl.gz");
        string[] Args(string output) =>
        [
            "--pair", "zh-vi", "--source", $"cvdict={source}", "--source", $"cc-cedict={source}",
            "--snapshot", "cvdict=t1", "--snapshot", "cc-cedict=t2", "--out", output
        ];

        await RunAsync(Args(first));
        await RunAsync(Args(second));

        Sha256(first).Should().Be(Sha256(second));
    }

    [Theory]
    [InlineData("missing-source")]
    [InlineData("unknown-key")]
    [InlineData("missing-snapshot")]
    [InlineData("bad-label")]
    [InlineData("unknown-pair")]
    [InlineData("missing-file")]
    [InlineData("bad-extension")]
    public async Task Invalid_input_exits_with_one_and_leaves_no_output(string problem)
    {
        var source = CleanCopy("input.u8");
        var output = Path.Combine(_directory, "out.jsonl.gz");
        var args = new List<string>
        {
            "--pair", "zh-vi", "--source", $"cvdict={source}", "--source", $"cc-cedict={source}",
            "--snapshot", "cvdict=t1", "--snapshot", "cc-cedict=t2", "--out", output
        };
        switch (problem)
        {
            case "missing-source": Remove(args, "--source", $"cc-cedict={source}"); break;
            case "unknown-key": args.AddRange(["--source", $"nope={source}", "--snapshot", "nope=t3"]); break;
            case "missing-snapshot": Remove(args, "--snapshot", "cc-cedict=t2"); break;
            case "bad-label": args[args.IndexOf("cvdict=t1")] = "cvdict=a b"; break;
            case "unknown-pair": args[1] = "zh-ko"; break;
            case "missing-file": args[args.IndexOf($"cvdict={source}")] = $"cvdict={Path.Combine(_directory, "nowhere.u8")}"; break;
            case "bad-extension": args[args.IndexOf(output)] = Path.Combine(_directory, "out.json"); break;
        }

        var (exit, _, stderr) = await RunAsync(args.ToArray());

        exit.Should().Be(1);
        stderr.Should().StartWith("dictionary build:");
        Directory.GetFiles(_directory, "out.*").Should().BeEmpty();
    }

    [Fact]
    public async Task A_source_of_only_broken_lines_fails_naming_the_source()
    {
        var good = CleanCopy("good.u8");
        var broken = Path.Combine(_directory, "broken.u8");
        await File.WriteAllTextAsync(broken, "nonsense\nmore nonsense\n");
        var output = Path.Combine(_directory, "out.jsonl.gz");

        var (exit, _, stderr) = await RunAsync(
            "--pair", "zh-vi", "--source", $"cvdict={good}", "--source", $"cc-cedict={broken}",
            "--snapshot", "cvdict=t1", "--snapshot", "cc-cedict=t2", "--out", output);

        exit.Should().Be(1);
        stderr.Should().Contain("cc-cedict");
        File.Exists(output).Should().BeFalse();
    }

    private async Task<(int Exit, string Stdout, string Stderr)> RunAsync(params string[] args)
    {
        var stdout = new StringWriter();
        var stderr = new StringWriter();
        var exit = await DictionaryBuildCommand.Create()
            .Parse(args)
            .InvokeAsync(new InvocationConfiguration { Output = stdout, Error = stderr });
        return (exit, stdout.ToString(), stderr.ToString());
    }

    /// <summary>The cedict fixture without its deliberately broken line, so no source trips the skip tolerance.</summary>
    private string CleanCopy(string name)
    {
        var lines = File.ReadAllLines(Path.Combine(AppContext.BaseDirectory, "Fixtures", "Dictionary", "cedict.u8"))
            .Where(line => line != "nonsense");
        var path = Path.Combine(_directory, name);
        File.WriteAllLines(path, lines);
        return path;
    }

    private static void Remove(List<string> args, string option, string value)
    {
        var index = args.IndexOf(value);
        args.RemoveRange(index - 1, 2);
        args.Should().NotContain(value);
        _ = option;
    }

    private static string Sha256(string path) => Convert.ToHexStringLower(SHA256.HashData(File.ReadAllBytes(path)));

    private static List<string> ReadLines(string path)
    {
        using var gzip = new GZipStream(File.OpenRead(path), CompressionMode.Decompress);
        using var reader = new StreamReader(gzip);
        var lines = new List<string>();
        while (reader.ReadLine() is { } line)
            lines.Add(line);
        return lines;
    }
}
