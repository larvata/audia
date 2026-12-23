package local.scribe.livetranscript;

import android.content.Context;
import android.util.Log;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.TreeMap;
import org.tensorflow.lite.Interpreter;

// Both recognition paths supply mono 16 kHz little-endian PCM16.
final class SoundAnalyzer {
    private static Interpreter model;
    private static float[] samples;
    private static boolean disabled;
    private static final float[][] scores = new float[1][521];

    static synchronized SoundKind predict(Context context, byte[] pcm, int offset, int end) {
        if (disabled) return SoundKind.UNKNOWN;
        try {
            if (model == null) {
                try (var input = context.getAssets().open("yamnet.tflite")) {
                    byte[] bytes = input.readAllBytes();
                    var buffer = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder());
                    buffer.put(bytes).rewind();
                    model = new Interpreter(buffer, new Interpreter.Options().setNumThreads(1));
                    samples = new float[model.getInputTensor(0).numElements()];
                }
            }
            int count = Math.min(samples.length, (end - offset) / 2);
            for (int i = 0; i < count; i++, offset += 2) {
                samples[i] = ((pcm[offset] & 255) | pcm[offset + 1] << 8) / 32768f;
            }
            java.util.Arrays.fill(samples, count, samples.length, 0);
            model.run(samples, scores);
            return SoundKind.classify(scores[0]);
        } catch (IOException | RuntimeException | LinkageError failure) {
            disabled = true;
            Log.w("AudiaSound", "Sound labels unavailable", failure);
            return SoundKind.UNKNOWN;
        }
    }

    static TreeMap<Long, SoundKind> analyze(Context context, byte[] pcm, int bytes,
            long origin, long start, long end) {
        var labels = new TreeMap<Long, SoundKind>();
        for (long ms = Math.max(origin, start); ms < end && !Thread.currentThread().isInterrupted(); ms += 960) {
            int offset = (int) (ms - origin) * 32;
            int limit = Math.min(bytes, (int) (end - origin) * 32);
            if (limit - offset < 8000) break;
            // Back up the final window to avoid padding a short tail with silence.
            int from = Math.max(0, Math.min(offset, limit - 30720));
            labels.put(ms + Math.min(480, (limit - offset) / 64), predict(context, pcm, from, limit));
        }
        return labels;
    }
}
