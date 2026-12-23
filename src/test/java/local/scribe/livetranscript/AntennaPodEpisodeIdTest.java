package local.scribe.livetranscript;

import org.junit.Test;
import static org.junit.Assert.*;

public class AntennaPodEpisodeIdTest {
    @Test public void onlyPositiveMediaIdsIdentifyEpisodes() {
        assertTrue(AntennaPodPlayback.hasEpisodeId("69824"));
        for (String id : new String[]{null, "", "0", "-1", "feed:123", "9223372036854775808"}) {
            assertFalse(AntennaPodPlayback.hasEpisodeId(id));
        }
    }
}
