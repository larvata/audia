package local.scribe.livetranscript;

final class AudioAlignment {
    static final int SAMPLE_RATE = 16_000;
    static final long TRANSITION_NANOS = 300_000_000L;
    private static final long GAP_LEAD_IN_MS = 2_000;
    private static final long MAX_SAMPLE_DISTANCE_NANOS = 400_000_000L;
    private static final double MAX_POSITION_DRIFT_MS = 200;
    private static final long MAX_AUDIO_DRIFT_NANOS = 50_000_000L;

    private final long startNanos;
    private final double startMs;
    private final float speed;
    private long frames;

    AudioAlignment(long startNanos, double startMs, float speed) {
        this.startNanos = startNanos;
        this.startMs = startMs;
        this.speed = speed;
    }

    // Give playback time to settle before the audio that needs another recognition pass.
    static long gapRecoveryPosition(long gapStartMs, float speed) {
        return Math.max(0, gapStartMs - Math.round(GAP_LEAD_IN_MS * speed));
    }

    static long nanosForFrames(long frames) {
        return frames * 1_000_000_000L / SAMPLE_RATE;
    }

    static boolean nearSample(long sampleNanos, long audioNanos) {
        return Math.abs(sampleNanos - audioNanos) <= MAX_SAMPLE_DISTANCE_NANOS;
    }

    static boolean isContinuous(long expectedNanos, double expectedMs, long actualNanos, double actualMs) {
        return Math.abs(expectedNanos - actualNanos) <= MAX_AUDIO_DRIFT_NANOS
                && Math.abs(expectedMs - actualMs) <= MAX_POSITION_DRIFT_MS;
    }

    boolean append(long audioNanos, double episodeMs, int count) {
        if (!isContinuous(startNanos + nanosForFrames(frames), position(frames * 1000.0 / SAMPLE_RATE),
                audioNanos, episodeMs)) return false;
        frames += count;
        return true;
    }

    long position(double recognitionMs) {
        return Math.max(0, Math.round(startMs + recognitionMs * speed));
    }

    long durationMs() {
        return frames * 1000 / SAMPLE_RATE;
    }
}
