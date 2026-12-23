package local.scribe.livetranscript;

import com.google.mlkit.genai.common.FeatureStatus;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class SentenceAccessTest {
    @Test public void unavailableAndUnknownDevicesCannotOpenTheSheet() {
        assertEquals(SentenceAccess.DISABLED, SentenceAccess.forStatus(FeatureStatus.UNAVAILABLE));
        assertEquals(SentenceAccess.DISABLED, SentenceAccess.forStatus(-1));
    }

    @Test public void supportedDevicesCanReachSetupBeforeOpeningTheSheet() {
        assertEquals(SentenceAccess.SETUP, SentenceAccess.forStatus(FeatureStatus.DOWNLOADABLE));
        assertEquals(SentenceAccess.SETUP, SentenceAccess.forStatus(FeatureStatus.DOWNLOADING));
        assertEquals(SentenceAccess.READY, SentenceAccess.forStatus(FeatureStatus.AVAILABLE));
    }
}
