package local.scribe.livetranscript;

final class LiveCaptureLimit {
    private long pausedSince = -1;

    boolean shouldStop(boolean playing, long positionMs, long durationMs, long elapsedMs) {
        if (durationMs > 0 && positionMs >= durationMs) return true;
        if (playing) {
            pausedSince = -1;
            return false;
        }
        if (pausedSince < 0) pausedSince = elapsedMs;
        return elapsedMs - pausedSince >= 60_000;
    }
}
