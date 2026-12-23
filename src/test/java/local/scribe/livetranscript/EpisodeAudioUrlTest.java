package local.scribe.livetranscript;

import java.net.URL;
import org.junit.Test;
import static org.junit.Assert.*;

public class EpisodeAudioUrlTest {
    @Test public void upgradesFeedAndRedirectWithoutChangingSignedQuery() throws Exception {
        URL feed = EpisodeAudio.secureUrl(new URL("http://feed.example:80/a%20b?sig=a%2Fb+c"));
        assertEquals("https://feed.example/a%20b?sig=a%2Fb+c", feed.toString());
        URL audio = EpisodeAudio.redirect(feed, "http://cdn.example:8443/path/audio.mp3", 0);
        assertEquals("https://cdn.example:8443/path/audio.mp3", audio.toString());
        assertEquals("https://cdn.example:8443/track", EpisodeAudio.redirect(audio, "../track", 1).toString());
        assertEquals("https://next.example/audio", EpisodeAudio.redirect(audio, "//next.example/audio", 2).toString());
        assertSame(audio, EpisodeAudio.secureUrl(audio));
    }

    @Test public void rejectsUnsafeOrBrokenRedirects() throws Exception {
        URL start = new URL("https://feed.example/audio");
        for (String target : new String[]{null, " ", "file:///tmp/audio", "ftp://example.org/a", "http://user:pass@example.org/a"}) {
            assertThrows(EpisodeAudio.Failure.class, () -> EpisodeAudio.redirect(start, target, 0));
        }
        assertThrows(EpisodeAudio.Failure.class, () -> EpisodeAudio.redirect(start, "/loop", 10));
    }
}
