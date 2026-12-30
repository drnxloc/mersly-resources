using System.Text;
using System.Text.Json.Nodes;
using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class DictionaryRegistryTests
{
    [Fact]
    public void The_embedded_registry_holds_the_five_first_pairs()
    {
        var registry = DictionaryRegistry.LoadEmbedded();

        registry.Pairs.Select(pair => $"{pair.From}-{pair.To}").Should().BeEquivalentTo("en-vi", "vi-en", "en-en", "vi-vi", "zh-vi", "ja-vi", "ko-vi");
        var zh = registry.Language("zh");
        zh.Segmentation.Should().Be("chars");
        zh.MaxWindow.Should().Be(8);
        zh.Aliases.Should().Equal("zh", "zh-hk");
        registry.Language("vi").FoldDiacritics.Should().BeTrue();
        registry.Pair("en", "vi")!.Sources.Should().Equal("fvdp-en-vi", "kaikki-viwikt-en-vi");
        registry.Pair("en", "vi")!.Licence.Should().Be("GPL-3.0-or-later");
        registry.Pair("en", "vi")!.MaxExamplesPerSense.Should().Be(3);
        registry.Pair("vi", "en")!.Sources.Should().Equal("fvdp-vi-en", "kaikki-vi-en");
        registry.Pair("vi", "en")!.Licence.Should().Be("GPL-3.0-or-later");
        registry.Pair("vi", "en")!.MaxExamplesPerSense.Should().Be(3);
        registry.Pair("en", "en")!.Sources.Should().Equal("kaikki-simple-en-en");
        registry.Pair("vi", "vi")!.Sources.Should().Equal("kaikki-viwikt-vi-vi");
        registry.Pair("zh", "vi")!.Sources.Should().Equal("cvdict", "cc-cedict");
    }

    [Theory]
    [InlineData("$.languages[0].code", "xx")]
    [InlineData("$.languages[0].segmentation", "lines")]
    [InlineData("$.languages[0].maxWindow", 0)]
    [InlineData("$.languages[0].aliases", null)]
    [InlineData("$.sources[0].adapter", "nothing")]
    [InlineData("$.sources[0].licence", " ")]
    [InlineData("$.pairs[0].sources", null)]
    public void A_rule_violation_names_the_json_path(string path, object? value)
    {
        var json = ValidRegistry();
        Set(json, path, value switch
        {
            null when path.EndsWith("aliases") => new JsonArray("zz"),
            null => new JsonArray("missing-source"),
            string text => JsonValue.Create(text),
            int number => JsonValue.Create(number),
            _ => throw new InvalidOperationException()
        });

        var act = () => Load(json);

        act.Should().Throw<DictionaryRegistryException>().Which.Message.Should().Contain(path);
    }

    [Fact]
    public void A_duplicate_pair_is_rejected()
    {
        var json = ValidRegistry();
        var pairs = json["pairs"]!.AsArray();
        pairs.Add(JsonNode.Parse(pairs[0]!.ToJsonString()));

        var act = () => Load(json);

        act.Should().Throw<DictionaryRegistryException>().Which.Message.Should().Contain("$.pairs[7]");
    }

    [Fact]
    public void A_registry_from_a_file_with_an_added_pair_loads()
    {
        var json = ValidRegistry();
        json["pairs"]!.AsArray().Add(JsonNode.Parse("""{"from":"vi","to":"ja","sources":["kaikki-vi-en"]}"""));
        var path = Path.Combine(Path.GetTempPath(), $"registry-{Guid.NewGuid():N}.json");
        File.WriteAllText(path, json.ToJsonString());
        try
        {
            using var stream = File.OpenRead(path);
            var registry = DictionaryRegistry.Load(stream);

            registry.Pair("vi", "ja")!.Sources.Should().Equal("kaikki-vi-en");
        }
        finally
        {
            File.Delete(path);
        }
    }

    private static DictionaryRegistry Load(JsonNode json)
        => DictionaryRegistry.Load(new MemoryStream(Encoding.UTF8.GetBytes(json.ToJsonString())));

    private static JsonNode ValidRegistry()
    {
        var assembly = typeof(DictionaryRegistry).Assembly;
        var name = assembly.GetManifestResourceNames().Single(item => item.EndsWith("dictionary-registry.json"));
        using var stream = assembly.GetManifestResourceStream(name)!;
        return JsonNode.Parse(stream)!;
    }

    private static void Set(JsonNode root, string path, JsonNode value)
    {
        // Paths used here are "$.<array>[<index>].<property>".
        var parts = path.TrimStart('$', '.').Split('.');
        var arrayPart = parts[0];
        var open = arrayPart.IndexOf('[');
        var array = root[arrayPart[..open]]!.AsArray();
        var index = int.Parse(arrayPart[(open + 1)..^1]);
        array[index]![parts[1]] = value;
    }
}
