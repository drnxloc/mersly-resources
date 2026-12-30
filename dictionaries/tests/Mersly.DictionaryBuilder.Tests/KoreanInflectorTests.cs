using FluentAssertions;
using Mersly.DictionaryBuilder;

namespace Mersly.DictionaryBuilder.Tests;

public sealed class KoreanInflectorTests
{
    [Theory]
    [InlineData("먹다", "verb", new[] { "먹고", "먹지", "먹게", "먹으면", "먹습니다", "먹는", "먹어요", "먹었다", "먹었어요", "먹어서" })]
    [InlineData("가다", "verb", new[] { "가고", "가면", "갑니다", "가는", "가요", "갔다", "갔어요", "가서" })]
    [InlineData("공부하다", "verb", new[] { "공부해요", "공부했다", "공부합니다", "공부해서" })]
    [InlineData("오다", "verb", new[] { "와요", "왔다" })]
    [InlineData("마시다", "verb", new[] { "마셔요", "마셨다" })]
    [InlineData("쓰다", "verb", new[] { "써요", "썼다" })]
    [InlineData("좋다", "adjective", new[] { "좋아요", "좋았다", "좋습니다" })]
    [InlineData("바쁘다", "adjective", new[] { "바빠요", "바빴다" })]
    public void Regular_lemmas_get_the_expected_forms(string lemma, string pos, string[] expected)
        => KoreanInflector.Forms(lemma, pos).Should().Contain(expected);

    [Fact]
    public void An_adjective_gets_no_present_modifier_form()
        => KoreanInflector.Forms("좋다", "adjective").Should().NotContain("좋는");

    [Fact]
    public void A_stem_ending_in_a_labial_gets_only_the_four_safe_forms()
        => KoreanInflector.Forms("돕다", "verb").Should().BeEquivalentTo("돕고", "돕지", "돕게", "돕습니다");

    [Theory]
    [InlineData("학교", "noun")]
    [InlineData("먹다", "noun")]
    [InlineData("먹어", "verb")]
    [InlineData("다", "verb")]
    [InlineData("먹다", null)]
    public void Other_words_get_nothing(string lemma, string? pos)
        => KoreanInflector.Forms(lemma, pos).Should().BeEmpty();

    [Fact]
    public void The_builder_adds_the_forms_as_inflection_kind_for_korean()
    {
        var entry = new BuildEntry("먹다", [], [new BuildGroup("verb", [new BuildSense("ăn", "vi", [])])], [], [], []);
        var source = new BuilderSource(
            new RegistrySource("krdict", "krdict", "KRDict", "https://x", "l", "https://x", "a", new Dictionary<string, string>()),
            "s",
            new string('a', 64),
            [entry],
            new SourceReport());
        var registry = DictionaryRegistry.LoadEmbedded();
        var pair = new RegistryPair("ko", "vi", ["krdict"], "l", "https://x", 2);

        var result = PackDocumentBuilder.Build(pair, registry.Language("ko"), [source]);

        result.Entries.Single().Entry.Forms.Should().Contain(new BuildForm("먹어요", "inflection"));
    }
}
