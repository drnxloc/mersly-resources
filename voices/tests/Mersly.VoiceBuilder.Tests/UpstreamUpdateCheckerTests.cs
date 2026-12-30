using FluentAssertions;

namespace Mersly.VoiceBuilder.Tests;

public sealed class UpstreamUpdateCheckerTests
{
    [Fact]
    public void ComputeUpstreamDiff_detects_new_commit_and_new_live_voices()
    {
        var previous = new UpstreamSnapshotDocument(
            1,
            [
                new UpstreamSnapshotEntry("github", "nghimestudio/nghitts", "main", "1111111111111111111111111111111111111111", null, false, ["Ban Mai"], ["piper-vi"])
            ]);
        var current = new List<UpstreamSnapshotEntry>
        {
            new("github", "nghimestudio/nghitts", "main", "2222222222222222222222222222222222222222", null, true, ["Ban Mai", "New Voice"], ["piper-vi"])
        };

        var diff = UpstreamUpdateChecker.ComputeUpstreamDiff(previous, current, []);

        diff.UpdatedEntries.Should().ContainSingle(e => e.Repository == "nghimestudio/nghitts");
        diff.NewLiveVoicesByRepo["nghimestudio/nghitts"].Should().Equal("New Voice");
        diff.RemovedLiveVoicesByRepo.Should().BeEmpty();
    }
}
