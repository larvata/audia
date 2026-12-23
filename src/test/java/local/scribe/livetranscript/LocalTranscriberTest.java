package local.scribe.livetranscript;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class LocalTranscriberTest {
    @Test public void progressUsesTheProcessedPortionOfTheRequestedRange() {
        assertEquals(25, LocalTranscriber.progressPercent(0, 8_000, 2_000));
        assertEquals(50, LocalTranscriber.progressPercent(80_000, 84_000, 82_000));
        assertEquals(0, LocalTranscriber.progressPercent(80_000, 84_000, 79_000));
        assertEquals(99, LocalTranscriber.progressPercent(80_000, 84_000, 85_000));
        assertEquals(-1, LocalTranscriber.progressPercent(0, 0, 0));
    }

    @Test public void rejectsDifferentPlaybackAndDownloadDurations() {
        EpisodeAudio.Failure failure = assertThrows(EpisodeAudio.Failure.class,
                () -> LocalTranscriber.verifyDuration(3_654_632, 3_504_032));
        assertTrue(failure.getMessage().contains("58:24"));
        assertTrue(failure.getMessage().contains("60:54"));
    }

    @Test public void allowsRoundingAndAnUnknownDuration() throws EpisodeAudio.Failure {
        LocalTranscriber.verifyDuration(3_655_000, 3_654_632);
        LocalTranscriber.verifyDuration(0, 3_654_632);
        LocalTranscriber.verifyDuration(3_654_632, 0);
    }

    @Test public void leavesActiveMissingPassagesOpenWithoutFlaggingSilenceOrShortPauses() {
        List<EpisodeTranscript.Word> words = List.of(
                new EpisodeTranscript.Word(0, 400, "First"),
                new EpisodeTranscript.Word(900, 1_300, "sentence."),
                new EpisodeTranscript.Word(7_000, 7_300, "Next."));
        List<EpisodeTranscript.Range> gaps = LocalTranscriber.missingPassages(0, 12_000, words,
                gap -> gap.startMs < 7_000);
        assertEquals(1, gaps.size());
        assertEquals(1_300, gaps.get(0).startMs);
        assertEquals(7_000, gaps.get(0).endMs);
        assertTrue(LocalTranscriber.missingPassages(0, 8_000, words, gap -> false).isEmpty());
    }

    @Test public void reopenedCoverageAllowsRecoveryWithoutChangingAdjacentWords() {
        EpisodeTranscript transcript = new EpisodeTranscript("episode");
        transcript.merge(0, 10_000, List.of(
                new EpisodeTranscript.Word(1_000, "First."),
                new EpisodeTranscript.Word(8_000, "Last.")));
        assertTrue(transcript.reopenGap(new EpisodeTranscript.Range(2_000, 8_000)));
        assertEquals(1, transcript.gaps(10_000).size());
        assertEquals(2_000, transcript.gaps(10_000).get(0).startMs);
        assertEquals(8_000, transcript.gaps(10_000).get(0).endMs);
        transcript.merge(2_000, 8_000, List.of(
                new EpisodeTranscript.Word(1_900, "First."),
                new EpisodeTranscript.Word(3_000, "Recovered."),
                new EpisodeTranscript.Word(8_100, "Last.")));
        assertEquals("First.\nRecovered.\nLast.", transcript.display(10_000).text);
        assertTrue(transcript.gaps(10_000).isEmpty());
    }

    @Test public void retryWindowsCoverTheGapWithoutATinyFinalWindow() {
        List<EpisodeTranscript.Range> windows =
                LocalTranscriber.retryWindows(new EpisodeTranscript.Range(90_000, 106_001));
        assertEquals(3, windows.size());
        assertEquals(90_000, windows.get(0).startMs);
        assertEquals(106_001, windows.get(2).endMs);
        for (int i = 1; i < windows.size(); i++) {
            assertEquals(windows.get(i - 1).endMs, windows.get(i).startMs);
            assertTrue(windows.get(i).endMs - windows.get(i).startMs <= 8_000);
        }
    }
}
