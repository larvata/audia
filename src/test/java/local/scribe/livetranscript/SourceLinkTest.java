package local.scribe.livetranscript;

import org.junit.Test;
import static org.junit.Assert.*;

public class SourceLinkTest {
    private static final String ID = "Ab-Cd_Ef123";
    private static final String WATCH = "https://www.youtube.com/watch?v=" + ID;

    @Test public void canonicalizesYouTubeShares() {
        for (String prefix : new String[]{"youtu.be/", "www.youtube.com/live/", "youtube.com/shorts/",
                "www.youtube.com/embed/", "m.youtube.com/watch?list=abcd&v="}) {
            String url = "https://" + prefix + ID + (prefix.contains("?") ? "&" : "?") + "si=abc&t=22";
            assertEquals(WATCH, SourceLink.parse("Video title\n" + url).url());
        }
        assertEquals(WATCH, SourceLink.videoUrl(null, ID));
        assertEquals(WATCH, SourceLink.videoUrl(WATCH, null));
        assertNull(SourceLink.videoUrl(null, "unknown"));
    }

    @Test public void keepsSpacesAndVideosSeparate() {
        String space = "https://x.com/i/spaces/1peYqKLVYKkAXY";
        assertFalse(SourceLink.parse(space).youtube());
        assertNull(SourceLink.parse(space + " " + WATCH));
        assertNull(SourceLink.parse(WATCH + " https://youtu.be/12345678901"));
        for (String invalid : new String[]{"https://youtube.com.example/watch?v=" + ID,
                "https://youtube.com/@channel", "https://youtu.be/short", WATCH + "&v=" + ID,
                "https://other.com/?next=" + WATCH}) assertNull(SourceLink.parse(invalid));
    }

    @Test public void keepsNotebookAndArtifactIdsSeparateFromPlaybackIdentity() {
        String notebook = "11111111-2222-3333-4444-555555555555";
        String artifact = "11111111-aaaa-bbbb-cccc-555555555555";
        for (String host : new String[]{"notebooklm.google.com", "notebook.google.com", "notebooklm.google"}) {
            String base = "https://" + host + "/notebook/" + notebook;
            SourceLink link = SourceLink.parse("Overview\n" + base + "?usp=sharing&artifactId=" + artifact);
            assertTrue(link.notebook());
            assertEquals(base + "?artifactId=" + artifact, link.url());
            assertTrue(link.matchesKey("notebooklm:id:local-session"));
            assertTrue(link.matchesKey("notebooklm:title:Test"));
            assertFalse(link.matchesKey("space"));
            assertFalse(link.matchesKey("youtube:3:FooBar"));
            assertEquals(base, SourceLink.parse(base + "?authuser=1").url());
            assertNull(SourceLink.parse(base + "?artifactId=bad"));
            assertNull(SourceLink.parse(link.url() + "&artifactId=" + artifact));
            assertNull(SourceLink.parse(base + " " + WATCH));
            assertNull(SourceLink.parse(base.replace(host,host + ".example")));
        }
        assertTrue(SourceLink.parse("https://notebooklm.link.google/TestLink123").notebook());
        assertNull(SourceLink.parse("https://notebooklm.google.com/"));
    }
}
