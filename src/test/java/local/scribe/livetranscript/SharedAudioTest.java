package local.scribe.livetranscript;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;

public class SharedAudioTest {
    @Test public void onlyDownloadMismatchOffersTheShareFallback() throws Exception {
        var mismatch = assertThrows(LocalTranscriber.DurationMismatch.class,
                () -> LocalTranscriber.verifyDuration(1694850, 1588190));
        assertTrue(mismatch.getMessage().contains("Media file"));
        LocalTranscriber.verifySharedDuration(1694850, 1694850);
        LocalTranscriber.verifySharedDuration(1694850, 1692850);
        for (long duration : new long[]{0, 1588190, 1660340, 1692849}) {
            var error = assertThrows(EpisodeAudio.Failure.class,
                    () -> LocalTranscriber.verifySharedDuration(1694850, duration));
            assertFalse(error instanceof LocalTranscriber.DurationMismatch);
        }
        assertThrows(EpisodeAudio.Failure.class, () -> LocalTranscriber.verifySharedDuration(0, 1694850));
    }

    @Test public void copyPreservesEveryByteAndRejectsEmptyFiles() throws Exception {
        var file = Files.createTempFile("shared", ".audio");
        try {
            byte[] bytes = new byte[131073];
            new java.util.Random(1).nextBytes(bytes);
            EpisodeAudio.copy(new ByteArrayInputStream(bytes), -1, file.toFile(), p -> fail());
            assertArrayEquals(bytes, Files.readAllBytes(file));
            assertThrows(EpisodeAudio.Failure.class, () -> EpisodeAudio.copy(
                    new ByteArrayInputStream(new byte[0]), -1, file.toFile(), p -> fail()));
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
