package local.scribe.livetranscript;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpaceTitleTest {
    @Test public void cleansPreviewAndShareText() {
        assertEquals("小野寺梓’s Space", SpaceTitle.clean("Play recording: 小野寺梓’s Space / X"));
        assertEquals("Space by @host", SpaceTitle.caption("Space by @host\nhttps://x.com/i/spaces/abcd1234?s=20"));
        assertEquals("A &amp; B", SpaceTitle.pageTitle("<head><title>A &amp; B</title></head>"));
    }

    @Test public void hidesGenericLabelsAndLinks() {
        assertNull(SpaceTitle.clean("History / X"));
        assertNull(SpaceTitle.caption("https://x.com/i/spaces/abcd1234"));
        assertNull(SpaceTitle.clean("Visit https://x.com"));
        assertNull(SpaceTitle.pageTitle("<title>unfinished"));
    }
}
