using FluentAssertions;

namespace Mersly.VoiceBuilder.Tests;

public sealed class VoiceCatalogValidatorTests
{
    private static VoiceCatalogModel ValidModel() => new(
        Id: "piper-vi",
        Family: "piper",
        Name: "NghiTTS",
        Summary: new Dictionary<string, string> { ["en"] = "Fast & lightweight" },
        Description: new Dictionary<string, string> { ["en"] = "Full description with upstream source." },
        Version: "models-v6",
        Languages: ["vi"],
        License: "MIT",
        SourceType: "github",
        Repository: "drnxloc/mersly-resources",
        BaseUrl: null,
        Enabled: true,
        Files: [new VoiceModelFile("piper-vi.zip", 1000, new string('a', 64), "github", "https://github.com/drnxloc/mersly-resources/releases/download/models-v6/piper-vi.zip", Archive: true)],
        OptionalVoices: null,
        Upstream: new UpstreamSource("github", "https://github.com/nghimestudio/nghitts", "nghimestudio/nghitts"));

    [Fact]
    public void ValidateModel_accepts_valid_model_with_summary_description_and_upstream()
    {
        var errors = new List<string>();
        var warnings = new List<string>();

        VoiceCatalogValidator.ValidateModel(ValidModel(), new HashSet<string> { "piper-vi" }, errors, warnings, allowNewFamily: false);

        errors.Should().BeEmpty();
        warnings.Should().BeEmpty();
    }

    [Fact]
    public void ValidateModel_rejects_oversized_summary_and_untrusted_urls()
    {
        var bad = ValidModel() with
        {
            Summary = new Dictionary<string, string> { ["en"] = new string('x', 201) },
            Description = new Dictionary<string, string> { ["en"] = new string('y', 1001) },
            Files = [new VoiceModelFile("../bad.zip", 1000, "not-hex", "github", "https://evil.example/bad.zip")]
        };
        var errors = new List<string>();
        var warnings = new List<string>();

        VoiceCatalogValidator.ValidateModel(bad, new HashSet<string> { "piper-vi" }, errors, warnings, allowNewFamily: false);

        errors.Should().Contain(e => e.Contains(".summary['en']"));
        errors.Should().Contain(e => e.Contains(".description['en']"));
        errors.Should().Contain(e => e.Contains("invalid relative file path"));
        errors.Should().Contain(e => e.Contains("sha256"));
        errors.Should().Contain(e => e.Contains("url must be an allowed"));
    }

    [Fact]
    public void ValidateModel_rejects_unknown_optionalSourcesFromModel_and_missing_upstream_repo()
    {
        var bad = ValidModel() with
        {
            Upstream = new UpstreamSource("huggingface", "https://huggingface.co/org/repo", Repository: null),
            Build = new VoiceBuildRecipe("piper-vi.zip", OptionalSourcesFromModel: "nonexistent")
        };
        var errors = new List<string>();
        var warnings = new List<string>();

        VoiceCatalogValidator.ValidateModel(bad, new HashSet<string> { "piper-vi" }, errors, warnings, allowNewFamily: false);

        errors.Should().Contain(e => e.Contains(".upstream: repository"));
        errors.Should().Contain(e => e.Contains("optionalSourcesFromModel"));
    }

    [Theory]
    [InlineData("MIT")]
    [InlineData("Apache-2.0")]
    [InlineData("apache-2.0")]
    [InlineData("BSD-2-Clause")]
    [InlineData("BSD-3-Clause")]
    [InlineData("ISC")]
    [InlineData("MPL-2.0")]
    [InlineData("CC0-1.0")]
    [InlineData("Unlicense")]
    [InlineData("CC-BY-4.0")]
    public void ValidateModel_accepts_closed_source_compatible_licenses(string license)
    {
        var errors = new List<string>();
        var warnings = new List<string>();

        VoiceCatalogValidator.ValidateModel(ValidModel() with { License = license }, new HashSet<string> { "piper-vi" }, errors, warnings, allowNewFamily: false);

        errors.Should().BeEmpty();
    }

    [Theory]
    [InlineData("CC-BY-NC-4.0")]
    [InlineData("CC-BY-NC-SA-4.0")]
    [InlineData("OpenRAIL-M")]
    [InlineData("GPL-3.0")]
    [InlineData("AGPL-3.0")]
    [InlineData("LGPL-2.1")]
    [InlineData("Custom-Research")]
    public void ValidateModel_rejects_disallowed_licenses(string license)
    {
        var errors = new List<string>();
        var warnings = new List<string>();

        VoiceCatalogValidator.ValidateModel(ValidModel() with { License = license }, new HashSet<string> { "piper-vi" }, errors, warnings, allowNewFamily: false);

        errors.Should().Contain(e => e.Contains("allowlist"));
    }

    [Fact]
    public void Validator_exposes_max_models_50_and_updated_known_families()
    {
        VoiceCatalogValidator.MaxModels.Should().Be(50);
        VoiceCatalogValidator.KnownFamilies.Should().Contain("viettiny");
        VoiceCatalogValidator.KnownFamilies.Should().Contain("chotu-en");
        VoiceCatalogValidator.KnownFamilies.Should().NotContain("vifasttts");
    }
}
