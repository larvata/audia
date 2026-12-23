package local.scribe.livetranscript;

import java.nio.ByteBuffer;

// Keep the unedited intro for transcription. Only the language detector hears the filtered copy.
final class LanguageSample {
    static final int BYTES_PER_SECOND = AudioAlignment.SAMPLE_RATE * Short.BYTES;
    static final int WINDOW = 960 * BYTES_PER_SECOND / 1000;
    static final int LIMIT = 180 * BYTES_PER_SECOND;
    private final byte[] original = new byte[LIMIT];
    private final byte[] speech = new byte[16 * WINDOW];
    private int buffered;
    private int selected;
    private int consecutive;

    interface Classifier {
        SoundKind classify(byte[] pcm, int start, int end);
    }

    boolean collect(ByteBuffer data, Classifier classifier) throws InterruptedException {
        while (data.hasRemaining() && buffered < LIMIT && selected < speech.length) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int n = Math.min(data.remaining(), Math.min(LIMIT - buffered, WINDOW - buffered % WINDOW));
            data.get(original, buffered, n);
            buffered += n;
            if (buffered % WINDOW != 0) continue;
            if (classifier.classify(original, buffered - WINDOW, buffered) != SoundKind.SPEECH) {
                consecutive = 0;
                if (selected >= 10 * BYTES_PER_SECOND) return true;
                continue;
            }
            // Reject isolated speech guesses during a song. Include both windows once confirmed.
            if (++consecutive < 2) continue;
            int run = consecutive == 2 ? 2 * WINDOW : WINDOW;
            int count = Math.min(speech.length - selected, run);
            System.arraycopy(original, buffered - run, speech, selected, count);
            selected += count;
        }
        // After ten seconds of speech, stop at the next break or at 15.36 seconds.
        return buffered == LIMIT || selected == speech.length;
    }

    ByteBuffer original() {
        return ByteBuffer.wrap(original, 0, buffered);
    }

    ByteBuffer speech() {
        return ByteBuffer.wrap(speech, 0, selected);
    }
}
