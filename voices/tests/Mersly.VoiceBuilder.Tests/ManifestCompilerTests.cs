using FluentAssertions;

namespace Mersly.VoiceBuilder.Tests;

public sealed class ManifestCompilerTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory("voice-manifest-tests-").FullName;

    public void Dispose() => Directory.Delete(_dir, recursive: true);

    [Fact]
    public void BuildCompiledManifest_strips_upstream_and_build_while_keeping_summary_and_description()
    {
        var voicesRoot = SeedCatalog();

        var manifestPath = ManifestCompiler.WriteManifest(voicesRoot);
        var json = File.ReadAllText(manifestPath);

        json.Should().Contain("\"summary\"");
        json.Should().Contain("\"description\"");
        json.Should().Contain("\"name\": \"NghiTTS\"");
        json.Should().NotContain("\"upstream\"");
        json.Should().NotContain("\"build\"");
        ManifestCompiler.CheckSync(voicesRoot, out var msg).Should().BeTrue(msg);
    }

    [Fact]
    public void UpdateFromSummary_updates_hashes_and_preserves_metadata_and_build_recipe()
    {
        var voicesRoot = SeedCatalog();
        var newSha = new string('b', 64);
        var summaryPath = Path.Combine(_dir, "summary.json");
        var summary = new Dictionary<string, BuildSummaryItem>
        {
            ["piper-vi"] = new(
                Zip: "/tmp/out/piper-vi.zip",
                SizeBytes: 55_000_000,
                Sha256: newSha,
                Optional: new Dictionary<string, BuildSummaryOptionalItem>
                {
                    ["v1"] = new("v1.onnx", "/tmp/out/piper-vi_optional/v1.onnx", 12_000_000, new string('c', 64))
                })
        };
        File.WriteAllText(summaryPath, ManifestCompiler.SerializeJson(summary));

        var updated = ManifestCompiler.UpdateFromSummary(voicesRoot, summaryPath, "models-v99");

        updated.Should().Equal("piper-vi");
        var (config, models) = ManifestCompiler.LoadCatalog(voicesRoot);
        config.Tag.Should().Be("models-v99");
        var model = models.Single();
        model.Version.Should().Be("models-v99");
        model.Files[0].SizeBytes.Should().Be(55_000_000);
        model.Files[0].Sha256.Should().Be(newSha);
        model.Files[0].Url.Should().Be("https://github.com/drnxloc/mersly-resources/releases/download/models-v99/piper-vi.zip");
        model.OptionalVoices![0].Files[0].Sha256.Should().Be(new string('c', 64));
        model.Upstream.Repository.Should().Be("nghimestudio/nghitts");
        model.Build.Should().NotBeNull();
        model.Summary!["en"].Should().Be("Fast & lightweight");
        ManifestCompiler.CheckSync(voicesRoot, out _).Should().BeTrue();
    }

    [Fact]
    public void BuildCompiledManifest_omits_disabled_optional_voices_and_strips_enabled_flag()
    {
        var voicesRoot = SeedCatalog();
        var modelPath = Path.Combine(voicesRoot, "catalog", "models", "piper-vi.json");
        var (_, models) = ManifestCompiler.LoadCatalog(voicesRoot);
        var sha = new string('a', 64);
        var updated = models.Single() with
        {
            OptionalVoices =
            [
                new VoiceOptionalVoice("active-voice", "Active", [new VoiceModelFile("active.onnx", 500, sha, "github", "https://github.com/drnxloc/mersly-resources/releases/download/models-v6/active.onnx")], Enabled: true),
                new VoiceOptionalVoice("disabled-voice", "Disabled", [new VoiceModelFile("disabled.onnx", 500, sha, "github", "https://github.com/drnxloc/mersly-resources/releases/download/models-v6/disabled.onnx")], Enabled: false)
            ]
        };
        File.WriteAllText(modelPath, ManifestCompiler.SerializeJson(updated));

        var manifestPath = ManifestCompiler.WriteManifest(voicesRoot);
        var manifestJson = File.ReadAllText(manifestPath);

        manifestJson.Should().Contain("\"active-voice\"");
        manifestJson.Should().NotContain("\"disabled-voice\"");
        // Model-level "enabled": true stays, while optionalVoices entries must not carry an "enabled" flag.
        var compiled = System.Text.Json.JsonDocument.Parse(manifestJson).RootElement;
        var optVoice = compiled.GetProperty("models")[0].GetProperty("optionalVoices")[0];
        optVoice.TryGetProperty("enabled", out _).Should().BeFalse();
        // Verify disabled voice stays in catalog JSON for reference
        File.ReadAllText(modelPath).Should().Contain("\"disabled-voice\"");
    }

    private string SeedCatalog()
    {
        var root = Path.Combine(_dir, "voices");
        var modelsDir = Path.Combine(root, "catalog", "models");
        Directory.CreateDirectory(modelsDir);

        var config = new VoiceCatalogConfig(2, "models-v6", "drnxloc/mersly-resources", ["piper-vi"]);
        File.WriteAllText(Path.Combine(root, "catalog", "config.json"), ManifestCompiler.SerializeJson(config));

        var sha = new string('a', 64);
        var model = new VoiceCatalogModel(
            Id: "piper-vi",
            Family: "piper",
            Name: "NghiTTS",
            Summary: new Dictionary<string, string> { ["en"] = "Fast & lightweight", ["vi"] = "Nhanh & siêu nhẹ" },
            Description: new Dictionary<string, string> { ["en"] = "Vietnamese VITS ONNX from nghimestudio/nghitts." },
            Version: "models-v6",
            Languages: ["vi"],
            License: "MIT",
            SourceType: "github",
            Repository: "drnxloc/mersly-resources",
            BaseUrl: null,
            Enabled: true,
            Files: [new VoiceModelFile("piper-vi.zip", 1000, sha, "github", "https://github.com/drnxloc/mersly-resources/releases/download/models-v6/piper-vi.zip", Archive: true)],
            OptionalVoices: [new VoiceOptionalVoice("v1", "Voice 1", [new VoiceModelFile("v1.onnx", 500, sha, "github", "https://github.com/drnxloc/mersly-resources/releases/download/models-v6/v1.onnx")])],
            Upstream: new UpstreamSource("github", "https://github.com/nghimestudio/nghitts", "nghimestudio/nghitts"),
            Build: new VoiceBuildRecipe("piper-vi.zip"));

        File.WriteAllText(Path.Combine(modelsDir, "piper-vi.json"), ManifestCompiler.SerializeJson(model));
        return root;
    }
}
