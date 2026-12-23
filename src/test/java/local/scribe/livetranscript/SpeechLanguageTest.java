package local.scribe.livetranscript;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class SpeechLanguageTest {
    @Test public void mapsDeviceLanguageTags() {
        for (String tag : new String[]{"cmn-Hans-CN", "zh-Hant-TW", "zh-CN"}) {
            SpeechLanguage.Detection sample = new SpeechLanguage.Detection();
            sample.accept(tag);
            assertEquals(SpeechLanguage.CHINESE, sample.result());
        }
        SpeechLanguage.Detection sample = new SpeechLanguage.Detection();
        sample.accept("ja-jp");
        assertEquals(SpeechLanguage.JAPANESE, sample.result());
    }

    @Test public void requiresClearSupportedMajority() {
        SpeechLanguage.Detection sample = new SpeechLanguage.Detection();
        assertNull(sample.result());
        sample.accept("fr-FR");
        assertNull(sample.result());
        sample.accept("en-us");
        assertNull(sample.result());
        sample.accept("en-CA");
        assertNull(sample.result());
        sample.accept("en-GB");
        assertEquals(SpeechLanguage.ENGLISH, sample.result());
    }
}
