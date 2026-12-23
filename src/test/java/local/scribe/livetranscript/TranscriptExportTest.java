package local.scribe.livetranscript;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class TranscriptExportTest {
    @Test public void usesReadableSafeAttachmentNames() {
        assertEquals("No Small Games - Ep. 70 Road 96.txt",
                TranscriptExport.filename("No Small Games", "Ep. 70: Road 96?"));
        assertEquals("日本語 - 第1回 春.txt", TranscriptExport.filename("日本語", "第1回 / 春"));
        assertEquals("Episode.txt", TranscriptExport.filename("", "Episode"));
        assertEquals("Podcast transcript.txt", TranscriptExport.filename("", ""));
    }

    @Test public void includesAllSavedTextAndDistinguishesUnfinishedAudio() {
        EpisodeTranscript episode = new EpisodeTranscript("id");
        episode.merge(0, 10000, List.of(new EpisodeTranscript.Word(1500, "こんにちは。")));
        episode.merge(3600000, 3605000, List.of(new EpisodeTranscript.Word(3601000, "Last.")));
        String text = TranscriptExport.format("Podcast A", "Episode 12", 3700000, episode.display(3700000));
        assertTrue(text.startsWith("Use this podcast transcript"));
        assertTrue(text.contains("include relevant timestamps"));
        assertTrue(text.contains("recognition errors or missing passages.\n\nPodcast: Podcast A"));
        assertTrue(text.contains("Podcast A"));
        assertTrue(text.contains("Episode 12"));
        assertTrue(text.contains("Duration: 01:01:40"));
        assertTrue(text.contains("[00:00:01] こんにちは。"));
        assertTrue(text.contains("[00:00:10 – 01:00:00 untranscribed]"));
        assertTrue(text.contains("[01:00:01] Last."));
        assertTrue(text.contains("[01:00:05 – 01:01:40 not yet transcribed]"));
    }

    @Test public void sharesPartialCapturesWithSourceAndTitle() {
        for (String source : List.of("X Spaces", "YouTube · Channel", "NotebookLM")) {
            var capture = new EpisodeTranscript("x-live");
            capture.merge(0, 5000, List.of(new EpisodeTranscript.Word(2000, "こんにちは。")));
            String text = TranscriptExport.format(source, "Talk", 12000, capture.display(12000, true), true);
            assertTrue(text.contains("Source: " + source + "\nTitle: Talk"));
            assertFalse(text.contains("Podcast:"));
            assertTrue(text.contains("[00:00:02] こんにちは。"));
            assertTrue(text.contains("not yet transcribed"));
        }
    }

    @Test public void longTranscriptIsNotTruncated() {
        var rows = new java.util.ArrayList<EpisodeTranscript.Section>();
        for (int i = 0; i < 20000; i++) {
            rows.add(new EpisodeTranscript.Section("Sentence " + i, i * 1000L, null, List.of()));
        }
        String text = TranscriptExport.format("", "", 0, new EpisodeTranscript.Display("id", rows));
        assertFalse(text.contains("Duration:"));
        assertTrue(text.endsWith("[05:33:19] Sentence 19999\n"));
    }
}
