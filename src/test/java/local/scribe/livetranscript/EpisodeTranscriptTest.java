package local.scribe.livetranscript;

import org.junit.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class EpisodeTranscriptTest {
    @Test public void liveGapRepairFollowsPlaybackUntilTheUnfinishedTail() {
        EpisodeTranscript episode = new EpisodeTranscript("space");
        episode.merge(0, 4000, List.of(word(1000, "First.")));
        episode.merge(12000, 16000, List.of(word(12000, "Later.")));
        var display = episode.display(30000, true);
        var repair = new EpisodeTranscript.Draft("Filling a gap", 6000);
        assertFalse(display.atBottom(6500, repair));
        assertFalse(display.atBottom(13000, null));
        assertTrue(display.atBottom(16000, null));
        assertTrue(display.atBottom(19000, new EpisodeTranscript.Draft("New speech", 18000)));
        assertFalse(display.atBottom(6500, new EpisodeTranscript.Draft("Stale draft", 18000)));
    }

    @Test public void lastSentenceAndDraftUseTheirOwnStartTimes() {
        var draft = new EpisodeTranscript.Draft("New speech", 9000);
        assertFalse(EpisodeTranscript.Display.EMPTY.atBottom(-1, draft));
        assertFalse(EpisodeTranscript.Display.EMPTY.atBottom(9000, null));
        assertTrue(EpisodeTranscript.Display.EMPTY.atBottom(9000, draft));
        EpisodeTranscript episode = new EpisodeTranscript("space");
        episode.merge(0, 8000, List.of(word(1000, "One."), word(5000, "Two.")));
        var display = episode.display(8000, true);
        assertFalse(display.atBottom(4999, null));
        assertTrue(display.atBottom(5000, null));
        assertFalse(display.atBottom(8000, draft));
        assertTrue(display.atBottom(9000, draft));
    }

    @Test public void spaceCompletionChecksCapturedAudioIncludingSkippedSections() {
        EpisodeTranscript space = new EpisodeTranscript("space");
        space.merge(1000, 3000, List.of(word(1100, "Hello.")));
        assertTrue(space.needsSpaceCapture(0));
        space.recordCapturedAudio(1000, 4000);
        assertTrue(space.needsSpaceCapture(4000));
        space.recordCapturedAudio(0, 1000);
        assertTrue(space.needsSpaceCapture(10000));
        space.recordCapturedAudio(6000, 9900);
        assertTrue(space.needsSpaceCapture(10000));
        space.recordCapturedAudio(4000, 6000);
        assertFalse(space.needsSpaceCapture(10000));
    }

    @Test public void draftAndSavedSpeechSuppressEmptyPromptEvenWithAnUnfinishedFooter() {
        EpisodeTranscript episode = new EpisodeTranscript("podcast");
        assertFalse(episode.display(10000).hasText(null));
        assertTrue(episode.display(10000).hasText(new EpisodeTranscript.Draft("Hello", 1000)));
        episode.merge(0, 4000, List.of(word(1000, "Hello.")));
        assertTrue(episode.display(10000).sections.get(1).unfinished);
        assertTrue(episode.display(10000).hasText(null));
        episode.recordCapturedAudio(0, 10000);
        assertTrue(episode.display(10000).hasText(null));
    }

    @Test public void resumeUsesSavedProcessingBoundaryEvenWhenLastWordsEndEarlier() {
        var episode = EpisodeTranscript.restored("podcast", List.of(new EpisodeTranscript.Range(0, 4845000)),
                List.of(new EpisodeTranscript.Range(0, 4863000)), List.of(word(4844260, "Hello.")), List.of());
        var tail = episode.display(8364000).remainingAudio();
        assertEquals(4863000, tail.startMs);
        assertEquals(8364000, tail.endMs);
        episode.merge(tail.startMs, tail.endMs, List.of(word(4862000, "Duplicate."), word(4864000, "Next.")));
        assertNull(episode.display(8364000).remainingAudio());
        assertEquals("Hello.", episode.display(8364000).sections.get(0).text);
        assertFalse(episode.display(8364000).text.contains("Duplicate."));
    }

    @Test public void noResumeForEmptyAttemptedOrRoundingOnlyTails() {
        EpisodeTranscript episode = new EpisodeTranscript("id");
        assertNull(episode.display(80000).remainingAudio());
        episode.merge(0, 10000, List.of(word(500, "Start.")));
        assertNull(episode.display(11000).remainingAudio());
        episode.recordCapturedAudio(0, 80000);
        assertNull(episode.display(80000).remainingAudio());
    }

    @Test public void unfinishedFooterUsesTheSameHighlightThresholdAsOtherGaps() {
        EpisodeTranscript episode = new EpisodeTranscript("footer");
        episode.merge(0, 4000, List.of(word(1000, "Hello.")));
        var footer = episode.display(5000, true).sections.get(1);
        assertTrue(footer.unfinished);
        assertTrue(footer.highlightGap());
        assertFalse(episode.display(4999, true).sections.get(1).highlightGap());
    }

    @Test public void scrollbarSkipsBriefPausesWithoutChangingRowHighlightOrReplay() {
        var pause = new EpisodeTranscript.Section("", -1, new EpisodeTranscript.Range(1000, 5999), List.of());
        assertFalse(pause.showScrollbarMarker());
        assertTrue(pause.highlightGap());
        assertEquals(1000, pause.playbackPositionMs());
        var gap = new EpisodeTranscript.Section("", -1, new EpisodeTranscript.Range(1000, 6000), List.of());
        assertTrue(gap.showScrollbarMarker());
        EpisodeTranscript episode = new EpisodeTranscript("footer");
        episode.merge(0, 4000, List.of(word(1000, "Hello.")));
        assertTrue(episode.display(9000, true).sections.get(1).showScrollbarMarker());
        assertFalse(episode.display(8999, true).sections.get(1).showScrollbarMarker());
    }

    @Test public void tinyGapsRemainTappableWithoutHighlighting() {
        var tiny = new EpisodeTranscript.Section("", -1, new EpisodeTranscript.Range(2000, 2999), List.of());
        assertFalse(tiny.highlightGap());
        assertEquals(2000, tiny.playbackPositionMs());
        assertTrue(new EpisodeTranscript.Section("", -1, new EpisodeTranscript.Range(2000, 3000), List.of()).highlightGap());
    }

    @Test public void gapLabelsKeepShortIntervalsAndRoundAtUnitBoundaries() {
        assertEquals("0.5 s gap", EpisodeTranscript.gapLabel(new EpisodeTranscript.Range(85200, 85700)));
        assertEquals("3 s gap", EpisodeTranscript.gapLabel(new EpisodeTranscript.Range(0, 3000)));
        assertEquals("1 min gap", EpisodeTranscript.gapLabel(new EpisodeTranscript.Range(0, 59999)));
        assertEquals("15 min 20 s gap", EpisodeTranscript.gapLabel(new EpisodeTranscript.Range(276800, 1196400)));
        assertEquals("1 h 2 min gap", EpisodeTranscript.gapLabel(new EpisodeTranscript.Range(0, 3720000)));
    }

    @Test public void liveDraftDoesNotTurnPendingAudioIntoAGap() {
        EpisodeTranscript episode = new EpisodeTranscript("x-live");
        episode.merge(1000, 5000, List.of(word(1100, "First.")));
        episode.recordCapturedAudio(1000, 6000);
        var live = episode.display(60000, true);
        assertEquals(3, live.sections.size());
        assertTrue(live.sections.get(2).unfinished);
        assertEquals(2, live.draftIndex(5100));
        episode.recordCapturedAudio(1000, 6500);
        assertTrue(live == episode.display(60000, true));
        episode.merge(5000, 6400, List.of(word(5200, "Second.")));
        assertEquals("Second.", episode.display(60000, true).sections.get(2).text);
        assertEquals(5, episode.display(60000).sections.size());
    }

    @Test
    public void unfinishedTailFollowsRealGapsAndDisappearsWhenProcessed() {
        EpisodeTranscript episode = new EpisodeTranscript("test");
        episode.merge(0, 5000, List.of(word(1000, "First.")));
        episode.merge(7000, 12000, List.of(word(8000, "Second.")));
        episode.recordCapturedAudio(0, 15000);
        var rows = episode.display(75000).sections;
        assertFalse(rows.get(1).unfinished);
        assertEquals("Untranscribed 0:12.0–0:15.0", rows.get(3).text);
        assertTrue(rows.get(4).unfinished);
        assertEquals(15000, rows.get(4).playbackPositionMs());
        assertEquals("1:00 left to transcribe", rows.get(4).text);
        episode.recordCapturedAudio(15000, 75000);
        assertFalse(episode.display(75000).sections.stream().anyMatch(row -> row.unfinished));
        episode.merge(12000, 75000, List.of(word(20000, "Last.")));
        assertEquals("Last.", episode.display(75000).sections.get(3).text);
    }

    @Test
    public void fillingGapKeepsBothSavedRowsAndDropsShiftedDuplicate() {
        EpisodeTranscript episode = EpisodeTranscript.restored("test",
                List.of(new EpisodeTranscript.Range(96_594, 101_644), new EpisodeTranscript.Range(101_995, 106_045)),
                List.of(), List.of(word(98_154, "It"), word(100_554, "actually"),
                        word(101_995, "Really"), word(102_655, "fell.")), List.of());

        EpisodeTranscript.Change fill = episode.merge(101_610, 103_000,
                List.of(word(101_660, "did."), word(101_760, "really,"), word(102_500, "fell.")));

        assertEquals(List.of(101_644L, 101_995L), fill.sentenceBreaks);
        assertEquals(List.of("It actually", "did.", "Really fell."), sentences(episode));
        assertEquals(101_995L, episode.display(120_000).sections.get(3).playbackPositionMs());
    }

    @Test
    public void savedBoundariesSurviveReloadAndAnAdditionalResult() {
        EpisodeTranscript episode = EpisodeTranscript.restored("test",
                List.of(new EpisodeTranscript.Range(0, 5000), new EpisodeTranscript.Range(7000, 10000)),
                List.of(), List.of(word(4000, "Earlier"), word(7000, "Later.")), List.of());

        EpisodeTranscript.Change first = episode.merge(5000, 5500, List.of(word(5200, "New")));
        EpisodeTranscript.Change second = episode.merge(5500, 7000, List.of(word(5600, "words.")));
        assertEquals(List.of(), second.sentenceBreaks);
        EpisodeTranscript restored = EpisodeTranscript.restored("test",
                List.of(new EpisodeTranscript.Range(0, 10000)), List.of(),
                List.of(word(4000, "Earlier"), first.words.get(0), second.words.get(0), word(7000, "Later.")),
                first.sentenceBreaks);

        assertEquals(List.of("Earlier", "New words.", "Later."), sentences(restored));
    }

    @Test
    public void continuousRecognitionKeepsLegitimateRepeatedWords() {
        EpisodeTranscript episode = new EpisodeTranscript("test");
        EpisodeTranscript.FinalizedAudio audio = episode.new FinalizedAudio(0);
        audio.append(List.of(word(200, "very")));
        audio.append(List.of(word(370, "very"), word(650, "good.")));

        assertEquals(List.of("very very good."), sentences(episode));
    }

    @Test
    public void tappingSmallGapKeepsRowsEvenWhenContinuousCaptureHidesTheLabel() {
        EpisodeTranscript episode = EpisodeTranscript.restored("test",
                List.of(new EpisodeTranscript.Range(0, 1000), new EpisodeTranscript.Range(1200, 2000)),
                List.of(), List.of(word(800, "Before"), word(1350, "After.")), List.of());

        episode.preserveTappedGap(new EpisodeTranscript.Range(1000, 1200));
        episode.recordCapturedAudio(0, 2000);

        assertEquals(List.of("Before", "After."), sentences(episode));
        assertFalse(episode.display(2000).text.contains("Untranscribed"));
    }

    @Test
    public void recoverySeekAllowsPlaybackToSettleBeforeTheGap() {
        assertEquals(99_644, AudioAlignment.gapRecoveryPosition(101_644, 1f));
        assertEquals(98_644, AudioAlignment.gapRecoveryPosition(101_644, 1.5f));
        assertEquals(0, AudioAlignment.gapRecoveryPosition(100, 1f));
    }

    @Test
    public void selectsCurrentSentenceAndWordByPlayhead() {
        EpisodeTranscript episode = new EpisodeTranscript("test");
        episode.merge(0, 2500, List.of(
                new EpisodeTranscript.Word(200, 450, "First"),
                new EpisodeTranscript.Word(650, 950, "sentence."),
                new EpisodeTranscript.Word(1700, 1950, "Next.")));
        EpisodeTranscript.Display display = episode.display(4000);
        assertEquals(-1, display.sectionAt(100));
        EpisodeTranscript.Section first = display.sections.get(display.sectionAt(700));
        EpisodeTranscript.WordSpan active = first.wordAt(700);
        assertEquals("sentence.", first.text.substring(active.start, active.end));
        assertNull(first.wordAt(500));
        assertNull(first.wordAt(950));
        assertEquals("Next.", display.sections.get(display.sectionAt(1750)).text);
        assertEquals(2500, display.sections.get(display.sectionAt(2700)).gap.startMs);
        assertEquals(first, display.sections.get(display.sectionAt(250)));
    }

    @Test
    public void gapOnlyDisplayDoesNotCountAsATranscript() {
        EpisodeTranscript episode = new EpisodeTranscript("test");
        EpisodeTranscript.Display empty = episode.display(10_000);
        assertFalse(empty.hasSpeech);
        assertEquals(1, empty.sections.size());
        assertEquals(10_000, empty.sections.get(0).gap.endMs);

        episode.merge(2000, 5000, List.of(word(2300, "First words.")));
        assertTrue(episode.display(10_000).hasSpeech);
    }

    @Test
    public void estimatesLegacyWordEndsAndStopsHighlightingDuringSilence() {
        EpisodeTranscript episode = new EpisodeTranscript("test");
        episode.merge(0, 3000, List.of(word(0, "First"), word(300, "second.")));
        EpisodeTranscript.Section sentence = episode.display(4000).sections.get(0);
        assertEquals(300, sentence.wordAt(299).endMs);
        assertEquals("second.", sentence.text.substring(sentence.wordAt(301).start));
        assertNull(sentence.wordAt(1500));
    }

    private static List<String> sentences(EpisodeTranscript episode) {
        return episode.display(120_000).sections.stream()
                .filter(section -> section.gap == null)
                .map(section -> section.text)
                .collect(Collectors.toList());
    }

    private static EpisodeTranscript.Word word(long positionMs, String text) {
        return new EpisodeTranscript.Word(positionMs, text);
    }
}
