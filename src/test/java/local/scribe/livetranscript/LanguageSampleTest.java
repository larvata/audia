package local.scribe.livetranscript;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;
import static local.scribe.livetranscript.LanguageSample.WINDOW;

public class LanguageSampleTest {
    @Test public void skipsIntroAndIsolatedSpeechWhilePreservingOriginalTimeline() throws Exception {
        byte[] pcm = new byte[50 * WINDOW];
        for (int i = 0; i < 50; i++) Arrays.fill(pcm, i * WINDOW, (i + 1) * WINDOW, (byte)i);
        var sample = new LanguageSample();
        var data = ByteBuffer.wrap(pcm);
        LanguageSample.Classifier classify = (audio, start, end) -> {
            int index = audio[start];
            if (index == 6 || index >= 25) return SoundKind.SPEECH;
            if (index < 10) return SoundKind.SONG;
            return index < 20 ? SoundKind.MUSIC : SoundKind.SILENCE;
        };
        data.limit(7 * WINDOW + 16);
        assertFalse(sample.collect(data, classify));
        data.limit(pcm.length);
        assertTrue(sample.collect(data, classify));
        assertEquals(41 * WINDOW, data.position());
        assertEquals(ByteBuffer.wrap(pcm, 25 * WINDOW, 16 * WINDOW), sample.speech());
        assertEquals(ByteBuffer.wrap(pcm, 0, data.position()), sample.original());
        assertEquals(9 * WINDOW, data.remaining());
    }

    @Test public void stopsOnABreakAfterTenSecondsOfSpeech() throws Exception {
        var sample = new LanguageSample();
        assertTrue(sample.collect(ByteBuffer.allocate(30 * WINDOW),
                (bytes, start, end) -> start < 11 * WINDOW ? SoundKind.SPEECH : SoundKind.UNKNOWN));
        assertEquals(11 * WINDOW, sample.speech().remaining());
        assertEquals(12 * WINDOW, sample.original().remaining());
    }

    @Test public void limitsMusicOnlyProbeToThreeMinutes() throws Exception {
        var sample = new LanguageSample();
        var data = ByteBuffer.allocate(181 * LanguageSample.BYTES_PER_SECOND);
        assertTrue(sample.collect(data, (bytes, start, end) -> SoundKind.MUSIC));
        assertEquals(0, sample.speech().remaining());
        assertEquals(LanguageSample.BYTES_PER_SECOND, data.remaining());
    }

    @Test public void preservesPartialLastWindowOnShortEpisodes() throws Exception {
        var sample = new LanguageSample();
        assertFalse(sample.collect(ByteBuffer.allocate(3 * WINDOW + 112), (b,s,e) -> SoundKind.SPEECH));
        assertEquals(3 * WINDOW, sample.speech().remaining());
        assertEquals(3 * WINDOW + 112, sample.original().remaining());
    }
}
