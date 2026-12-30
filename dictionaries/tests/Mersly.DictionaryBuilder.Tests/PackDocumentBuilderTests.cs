using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class PackDocumentBuilderTests
{
    [Theory]
    [InlineData(" Run ", "run")]
    [InlineData("chai  sạn", "chai sạn")]
    [InlineData("CHAI SẠN", "chai sạn")]
    [InlineData("sạn", "sạn")]
    public void The_headword_key_matches_the_server_normalizer(string headword, string expected)
        => HeadwordKey.Of(headword).Should().Be(expected);

    [Fact]
    public void A_decomposed_headword_comes_out_precomposed()
    {
        var result = Build([Source("a", Entry("sạn".Normalize(System.Text.NormalizationForm.FormD), Sense("grit", "en")))], "vi", "en");

        result.Entries.Single().Entry.Headword.Should().Be("sạn");
    }

    [Fact]
    public void Examples_are_capped_per_sense()
    {
        var sense = new BuildSense("m", "vi", [new("a", null), new("b", null), new("c", null)]);

        var result = Build([Source("a", Entry("x", sense))], "en", "vi");

        result.Entries.Single().Entry.Groups[0].Senses[0].Examples.Should().HaveCount(2);
    }

    [Fact]
    public void Senses_are_capped_at_fifty_in_order()
    {
        var senses = Enumerable.Range(1, 60).Select(index => new BuildSense($"m{index}", "vi", [])).ToList();

        var result = Build([Source("a", new BuildEntry("x", [], [new BuildGroup("noun", senses)], [], [], []))], "en", "vi");

        var kept = result.Entries.Single().Entry.Groups.SelectMany(group => group.Senses).ToList();
        kept.Should().HaveCount(50);
        kept[0].Meaning.Should().Be("m1");
        kept[49].Meaning.Should().Be("m50");
    }

    [Fact]
    public void A_headword_over_one_hundred_characters_is_dropped_and_counted()
    {
        var source = Source("a", Entry(new string('x', 101), Sense("m", "vi")), Entry("ok", Sense("m", "vi")));

        var result = Build([source], "en", "vi");

        result.Entries.Select(item => item.Entry.Headword).Should().Equal("ok");
        source.Report.Skipped.Should().Be(1);
    }

    [Fact]
    public void An_entry_with_only_blank_meanings_is_dropped()
    {
        var result = Build([Source("a", Entry("x", Sense("  ", "vi")), Entry("y", Sense("m", "vi")))], "en", "vi");

        result.Entries.Select(item => item.Entry.Headword).Should().Equal("y");
    }

    [Fact]
    public void A_later_source_only_fills_headwords_the_first_does_not_cover()
    {
        var vietnamese = Source("cvdict", Entry("学生", Sense("học sinh", "vi")));
        var english = Source("cc-cedict", Entry("学生", Sense("student", "en")), Entry("电脑", Sense("computer", "en")));

        var result = Build([vietnamese, english], "zh", "vi");

        result.Entries.Select(item => (item.Entry.Headword, item.Source)).Should().Equal(("学生", 1), ("电脑", 2));
        result.Entries[1].Entry.Groups[0].Senses[0].Lang.Should().Be("en");
        result.Sources.Select(item => item.Id).Should().Equal(1, 2);
    }

    [Fact]
    public void Entries_are_ordered_by_key_then_source_priority()
    {
        var first = Source("a", Entry("banana", Sense("m", "vi")), Entry("Apple", Sense("m", "vi")));
        var second = Source("b", Entry("apple", Sense("m", "en")));

        var result = Build([first, second], "en", "vi");

        // "apple" from the second source is dropped because the first covers it with a target-language sense.
        result.Entries.Select(item => item.Entry.Headword).Should().Equal("Apple", "banana");
    }

    [Fact]
    public void A_source_without_target_language_senses_does_not_cover_a_headword()
    {
        var first = Source("a", Entry("run", Sense("to run", "en")));
        var second = Source("b", Entry("run", Sense("chạy", "vi")));

        var result = Build([first, second], "en", "vi");

        result.Entries.Select(item => item.Source).Should().Equal(1, 2);
    }

    [Fact]
    public void A_later_source_enriches_missing_pronunciations_and_forms_on_covered_headwords()
    {
        var primary = Source("fvdp", new BuildEntry("nhà", [], [new BuildGroup("noun", [Sense("house", "en")])], [], [], []));
        var supplement = Source(
            "wikt",
            new BuildEntry(
                "nhà",
                [new BuildPronunciation("ipa", "[ɲaː˨˩]")],
                [new BuildGroup("noun", [Sense("home", "en")])],
                [],
                [new BuildForm("nhà cửa", "variant")],
                []));

        var result = Build([primary, supplement], "vi", "en");

        var entry = result.Entries.Single();
        entry.Source.Should().Be(1);
        entry.Entry.Groups[0].Senses.Single().Meaning.Should().Be("house");
        entry.Entry.Pronunciations.Should().Equal(new BuildPronunciation("ipa", "[ɲaː˨˩]"));
        entry.Entry.Forms.Should().Equal(new BuildForm("nhà cửa", "variant"));
    }

    [Fact]
    public void Wraps_bare_ipa_pronunciations_without_touching_wrapped_or_non_ipa_systems()
    {
        var source = Source(
            "a",
            new BuildEntry(
                "test",
                [
                    new BuildPronunciation("ipa", "tɛst"),
                    new BuildPronunciation("gb", "/test/"),
                    new BuildPronunciation("us", "[tɛst]"),
                    new BuildPronunciation("pinyin", "cèshì"),
                    new BuildPronunciation("hangul", "테스트")
                ],
                [new BuildGroup("noun", [Sense("check", "en")])],
                [],
                [],
                []));

        var result = Build([source], "en", "vi");

        result.Entries.Single().Entry.Pronunciations.Should().Equal(
            new BuildPronunciation("ipa", "/tɛst/"),
            new BuildPronunciation("gb", "/test/"),
            new BuildPronunciation("us", "[tɛst]"),
            new BuildPronunciation("pinyin", "cèshì"),
            new BuildPronunciation("hangul", "테스트"));
    }

    [Fact]
    public void An_empty_result_fails()
    {
        var act = () => Build([Source("a", Entry("x", Sense(" ", "vi")))], "en", "vi");

        act.Should().Throw<DictionaryBuildException>();
    }

    private static BuiltPack Build(IReadOnlyList<BuilderSource> sources, string from, string to)
    {
        var registry = DictionaryRegistry.LoadEmbedded();
        var pair = new RegistryPair(from, to, sources.Select(item => item.Source.Key).ToList(), "CC BY-SA 4.0", "https://x", 2);
        return PackDocumentBuilder.Build(pair, registry.Language(from), sources);
    }

    private static BuilderSource Source(string key, params BuildEntry[] entries)
        => new(
            new RegistrySource(key, "cedict", key, "https://x", "CC BY-SA 4.0", "https://x", "attribution", new Dictionary<string, string>()),
            "snapshot",
            new string('a', 64),
            entries,
            new SourceReport());

    private static BuildEntry Entry(string headword, BuildSense sense)
        => new(headword, [], [new BuildGroup("noun", [sense])], [], [], []);

    private static BuildSense Sense(string meaning, string lang) => new(meaning, lang, []);
}
