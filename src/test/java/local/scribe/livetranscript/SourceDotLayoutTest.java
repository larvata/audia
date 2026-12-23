package local.scribe.livetranscript;

import org.junit.Test;
import static org.junit.Assert.*;

public class SourceDotLayoutTest {
    @Test public void pixel10ProKeepsFullHaloInsideCorner() {
        int center = SourceDotLayout.firstCenter(42,132,0,47.5f,21,11);
        assertTrue(Math.hypot(132-center,132-47.5)+21+11 <= 132);
        assertEquals(79,center);
    }
    @Test public void leavesSquareAndAlreadyPaddedLayoutsAlone() {
        assertEquals(42,SourceDotLayout.firstCenter(42,0,0,47,21,11));
        assertEquals(42,SourceDotLayout.firstCenter(42,132,0,145,21,11));
        assertEquals(42,SourceDotLayout.firstCenter(42,132,48,47,21,11));
    }
    @Test public void shallowGestureStripStaysClear() {
        assertEquals(132,SourceDotLayout.firstCenter(42,132,0,31,21,11));
    }
}
