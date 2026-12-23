package local.scribe.livetranscript;

import org.junit.Test;
import static org.junit.Assert.*;

public class XPlaybackTest {
    @Test public void notebookUsesMediaIdAndSeparatesTitleFallbackFromOtherSources() {
        String key = XPlayback.notebookIdentity("a", "Episode");
        assertEquals(key, XPlayback.notebookIdentity("a", "Renamed"));
        assertNotEquals(key, XPlayback.notebookIdentity("b", "Episode"));
        assertNotEquals(key, XPlayback.notebookIdentity(null, "a"));
        assertNotEquals(key, XPlayback.identity(true, "Episode", "Notebook"));
        assertNotEquals(key, XPlayback.identity(false, "Episode", ""));
        assertEquals(XPlayback.notebookIdentity(null, "Episode"), XPlayback.notebookIdentity(" ", "Episode"));
    }

    @Test public void separatesVideosAndSpacesWithEqualDuration() {
        String video = XPlayback.identity(true, "Episode", "Host");
        assertNotEquals(video, XPlayback.identity(false, "Episode", "Host"));
        assertNotEquals(video, XPlayback.identity(true, "Episode", "Other"));
        assertNotEquals(video, XPlayback.identity(true, "Next", "Host"));
        assertNotEquals(video, XPlayback.identity(true, "ostEpisode", "H"));
        assertEquals("space", XPlayback.identity(false, "History / X", "x.com"));
    }

    @Test public void recognizesXWithoutMatchingUnrelatedChromePages() {
        assertTrue(XPlayback.isX("x.com", "History / X"));
        assertTrue(XPlayback.isX("twitter.com", "Space"));
        assertFalse(XPlayback.isX("example.com", "History / X"));
        assertFalse(XPlayback.isX("notx.com", "Music"));
    }

    @Test public void chromeMayReportTheSpaceHostInsteadOfTheDomain() {
        assertTrue(XPlayback.isX("サンプル（host）", "History / X"));
        assertTrue(XPlayback.isX("Host", "Space / X"));
        assertTrue(XPlayback.isX(null, "History / X"));
        assertFalse(XPlayback.isX("Host", "Music"));
        assertFalse(XPlayback.isX("https://example.com", "History / X"));
        assertFalse(XPlayback.isX("notx.com", "History / X"));
    }

    @Test public void chromeMediaSiteMustMatchExactly() {
        assertTrue(XPlayback.isXSite(new StringBuilder(" X.com ")));
        assertTrue(XPlayback.isXSite("www.twitter.com"));
        assertFalse(XPlayback.isXSite(null));
        assertFalse(XPlayback.isXSite("x.com.example.com"));
        assertFalse(XPlayback.isXSite("notx.com"));
    }

    @Test public void refreshedClockDoesNotInterruptContinuousAudio() {
        assertFalse(XPlayback.jumped(1000, 0, 1, 1252, 250000000, 1));
        assertTrue(XPlayback.jumped(1000, 0, 1, 16250, 250000000, 1));
        assertTrue(XPlayback.jumped(1000, 0, 1, 1250, 250000000, 2));
    }

    @Test public void estimatesOnlyWhilePlayingWithKnownPosition() {
        assertEquals(173351, XPlayback.estimate(100, 2638620359L, 1, true, 2638793610L));
        assertEquals(5100, XPlayback.estimate(5100, 2000, 1, false, 3000));
        assertEquals(6600, XPlayback.estimate(5100, 2000, 1.5f, true, 3000));
        assertEquals(-1, XPlayback.estimate(-1, 2000, 1, true, 3000));
    }
}
