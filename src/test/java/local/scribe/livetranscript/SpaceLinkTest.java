package local.scribe.livetranscript;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpaceLinkTest {
    @Test public void acceptsSharedTextAndPreservesCase() {
        String id = "1peYqKLVYKkAXY";
        assertEquals(id, SpaceLink.id("Listen now\nhttps://x.com/i/spaces/" + id + "?s=20"));
        assertEquals(id, SpaceLink.id("(https://twitter.com/i/spaces/" + id + "/)"));
        assertEquals(id, SpaceLink.id(SpaceLink.url(id)));
    }

    @Test public void rejectsUnrelatedMalformedAndAmbiguousShares() {
        String link = SpaceLink.url("1peYqKLVYKkAXY");
        for (String text : new String[]{null, "", "https://x.com/home", "https://x.com.fake/i/spaces/123456789",
                "https://example.org/?url=" + link, link + "/other", link + " " + link + "a"}) {
            assertNull(SpaceLink.id(text));
        }
    }
}
