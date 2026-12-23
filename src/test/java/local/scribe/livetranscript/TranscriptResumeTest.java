package local.scribe.livetranscript;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class TranscriptResumeTest {
    @Test public void resumingPreservesEarlierTextAndTimingFromRetiredEngine() {
        var episode = new EpisodeTranscript("episode");
        episode.merge(0, 1200, List.of(new EpisodeTranscript.Word(10, -1, "First.", 0, 4)));
        episode.merge(0, 2600, List.of(new EpisodeTranscript.Word(10, "Replacement."),
                new EpisodeTranscript.Word(1600, "Second.")));
        var display = episode.display(2600);
        assertEquals("First.", display.sections.get(0).text);
        assertEquals(10, display.sections.get(0).replayPositionMs);
        assertEquals("Second.", display.sections.get(1).text);
        assertEquals(1600, display.sections.get(1).replayPositionMs);
    }

    @Test public void stoppedPodcastOnlyOffersResumeUntilTheEndIsProcessed() {
        var episode = new EpisodeTranscript("partial");
        episode.merge(0, 22000, List.of(new EpisodeTranscript.Word(10, "First.")));
        episode.recordCapturedAudio(0, 22000);
        assertNotNull(episode.display(617000).remainingAudio());
        assertFalse(episode.needsSoundScan(617000));
        assertFalse(episode.needsSoundScan(0));
        episode.recordCapturedAudio(22000, 617000);
        assertNull(episode.display(617000).remainingAudio());
        assertTrue(episode.needsSoundScan(617000));
    }

    @Test public void retryingAnInteriorGapDoesNotFinishThePodcast() {
        var episode = new EpisodeTranscript("gap");
        episode.merge(0, 8000, List.of(new EpisodeTranscript.Word(10, "First.")));
        episode.merge(12000, 22000, List.of(new EpisodeTranscript.Word(13000, "Next.")));
        episode.recordCapturedAudio(0, 22000);
        episode.recordCapturedAudio(8000, 12000);
        assertFalse(episode.transcriptionFinished(60000));
        assertFalse(episode.needsSoundScan(60000));
        assertTrue(episode.needsSoundScan(22000));
        assertTrue(episode.needsSoundScan(23000));
    }
}
