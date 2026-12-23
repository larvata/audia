package local.scribe.livetranscript;

import org.junit.Test;
import static org.junit.Assert.*;

public class LiveCaptureLimitTest {
    private final LiveCaptureLimit limit = new LiveCaptureLimit();

    @Test public void endsEvenIfPlayerStillReportsPlaying() {
        assertFalse(limit.shouldStop(true, 999, 1000, 0));
        assertTrue(limit.shouldStop(true, 1001, 1000, 1));
        assertTrue(limit.shouldStop(false, 1000, 1000, 2));
    }

    @Test public void pauseExpiresAfterOneMinute() {
        assertFalse(limit.shouldStop(false, 5, 100, 10));
        assertFalse(limit.shouldStop(false, 5, 100, 60009));
        assertTrue(limit.shouldStop(false, 5, 100, 60010));
    }

    @Test public void resumingResetsTimerForUnknownDuration() {
        assertFalse(limit.shouldStop(false, 0, 0, 0));
        assertFalse(limit.shouldStop(true, 10, 0, 50000));
        assertFalse(limit.shouldStop(false, 20, 0, 51000));
        assertFalse(limit.shouldStop(false, 20, 0, 61000));
        assertTrue(limit.shouldStop(false, 20, 0, 111000));
    }
}
