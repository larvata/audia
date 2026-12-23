package local.scribe.livetranscript;

import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveSpaceTest {
    private static TranscriptStore.SpaceChoice live(String group, String title) {
        return new TranscriptStore.SpaceChoice(group, null, 1, 0, title, "", SpeechLanguage.JAPANESE);
    }

    @Test public void liveSpacesAreStoredWithoutADuration() {
        assertTrue(LiveSpace.stored("space", 0));
        assertTrue(LiveSpace.stored("space", -1));
        assertTrue(LiveSpace.stored("youtube:4:HostVideo", 1000));
        assertFalse(LiveSpace.stored("youtube:4:HostVideo", 0));
    }

    @Test public void liveTextNeverFollowsARecording() {
        assertTrue(LiveSpace.detached(0, 1_267_093));
        assertTrue(LiveSpace.detached(1_267_093, 0));
        assertFalse(LiveSpace.detached(1_267_093, 1_267_093));
    }

    @Test public void ignoresTitlesThatDoNotNameTheSpace() {
        assertEquals("S.LEAP! Circuit 001いよいよ明日！", LiveSpace.title("(3) S.LEAP! Circuit 001いよいよ明日！ / X"));
        for (String title : new String[]{null, "", "X audio", "Space / X", "History / X", "X"}) {
            assertNull(title, LiveSpace.title(title));
        }
    }

    @Test public void offersTheSameTitleFirst() {
        var same = live("same", "Launch night / X");
        var unnamed = live("unnamed", null);
        var other = live("other", "Another Space");
        var saved = List.of(other, unnamed, same);
        assertEquals(List.of(same), LiveSpace.offers("launch night", saved));
        assertEquals(List.of(unnamed), LiveSpace.offers("Something new", saved));
        assertEquals(saved, LiveSpace.offers("History / X", saved));
        assertTrue(LiveSpace.offers("Something new", List.of(other)).isEmpty());
    }

    private static TranscriptStore.SpaceChoice recorded(String group, String title) {
        return new TranscriptStore.SpaceChoice(group, null, 1, 1_267_093, title, "", SpeechLanguage.JAPANESE);
    }

    @Test public void identifiesARecordingByTitleAndDuration() {
        var first = recorded("first", "First Space");
        var second = recorded("second", "Second Space");
        var match = LiveSpace.recording("(2) second space / X", List.of(first, second));
        assertTrue(match.certain);
        assertEquals(List.of(second), match.choices);
    }

    @Test public void asksWhenOnlyTheDurationMatches() {
        var saved = List.of(recorded("first", "First Space"));
        var match = LiveSpace.recording("Another Space", saved);
        assertFalse(match.certain);
        assertEquals(saved, match.choices);
        assertTrue(LiveSpace.recording("Home / X", saved).certain);
    }

    @Test public void browsingXDoesNotEndTheSpace() {
        assertTrue(LiveSpace.sameSpace("Launch night", "(1) Launch night / X", true));
        assertTrue(LiveSpace.sameSpace("Launch night", "Home / X", true));
        assertFalse(LiveSpace.sameSpace("Launch night", "Another Space", true));
        // Look again once a title appears, unless that would discard a transcript.
        assertFalse(LiveSpace.sameSpace("Home / X", "Launch night", false));
        assertTrue(LiveSpace.sameSpace("Home / X", "Launch night", true));
    }

    @Test public void endedSpaceStaysSelectedUntilAnotherSourcePlays() {
        SourcePager pages = new SourcePager();
        pages.update(true, false, Set.of(SourcePager.CHROME), SourcePager.CHROME);
        pages.update(true, false, Set.of(SourcePager.CHROME), null);
        assertEquals(SourcePager.CHROME, pages.current());
        pages.update(true, true, Set.of(SourcePager.CHROME), null);
        assertEquals(SourcePager.PODCAST, pages.current());
    }
}
