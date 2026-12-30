using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class JapaneseInflectorTests
{
    [Fact]
    public void An_ichidan_verb_gets_eight_forms_on_the_written_and_the_kana_form()
    {
        var forms = JapaneseInflector.Forms("食べる", "たべる", ["v1"]);

        forms.Should().BeEquivalentTo(
            "食べます", "食べました", "食べません", "食べない", "食べなかった", "食べた", "食べて", "食べたい",
            "たべます", "たべました", "たべません", "たべない", "たべなかった", "たべた", "たべて", "たべたい");
    }

    [Theory]
    [InlineData("書く", "v5k", new[] { "書きます", "書かない", "書いて", "書いた" })]
    [InlineData("行く", "v5k-s", new[] { "行って", "行った" })]
    [InlineData("泳ぐ", "v5g", new[] { "泳いで", "泳いだ" })]
    [InlineData("話す", "v5s", new[] { "話して", "話した" })]
    [InlineData("待つ", "v5t", new[] { "待って", "待った" })]
    [InlineData("死ぬ", "v5n", new[] { "死んで", "死んだ" })]
    [InlineData("遊ぶ", "v5b", new[] { "遊んで", "遊んだ" })]
    [InlineData("読む", "v5m", new[] { "読んで", "読んだ" })]
    [InlineData("帰る", "v5r", new[] { "帰って", "帰った" })]
    [InlineData("買う", "v5u", new[] { "買わない", "買って", "買います", "買いたい" })]
    [InlineData("勉強する", "vs-i", new[] { "勉強します", "勉強した", "勉強して", "勉強しない" })]
    [InlineData("来る", "vk", new[] { "来ます", "来ない", "来た", "来て" })]
    [InlineData("高い", "adj-i", new[] { "高く", "高かった", "高くない", "高くなかった", "高くて", "高ければ" })]
    [InlineData("いい", "adj-i", new[] { "よく", "よかった", "よくない", "よくなかった", "よくて" })]
    public void Regular_patterns_produce_the_expected_forms(string word, string tag, string[] expected)
        => JapaneseInflector.Forms(word, null, [tag]).Should().Contain(expected);

    [Fact]
    public void The_kana_form_of_kuru_uses_the_kana_stems()
        => JapaneseInflector.Forms("来る", "くる", ["vk"]).Should().Contain(["きます", "こない", "きた", "きて"]);

    [Fact]
    public void A_noun_gets_nothing()
        => JapaneseInflector.Forms("学校", "がっこう", ["n"]).Should().BeEmpty();

    [Fact]
    public void The_builder_adds_the_forms_as_inflection_kind_for_japanese()
    {
        var entry = new BuildEntry(
            "食べる",
            [],
            [new BuildGroup("ichidan verb", [new BuildSense("to eat", "vi", [])])],
            [],
            [new BuildForm("たべる", "reading")],
            ["v1"]);
        var source = new BuilderSource(
            new RegistrySource("jmdict", "jmdict", "JMdict", "https://x", "l", "https://x", "a", new Dictionary<string, string>()),
            "s",
            new string('a', 64),
            [entry],
            new SourceReport());
        var registry = DictionaryRegistry.LoadEmbedded();
        var pair = new RegistryPair("ja", "vi", ["jmdict"], "l", "https://x", 2);

        var result = PackDocumentBuilder.Build(pair, registry.Language("ja"), [source]);

        var forms = result.Entries.Single().Entry.Forms;
        forms.Should().Contain(new BuildForm("食べます", "inflection"));
        forms.Should().Contain(new BuildForm("たべる", "reading"));
        forms.Select(form => form.Kind).Should().BeInAscendingOrder(Comparer<string>.Create((a, b) => Rank(a).CompareTo(Rank(b))));
    }

    private static int Rank(string kind) => kind switch { "variant" => 0, "reading" => 1, _ => 2 };
}
