package cn.hongguo.tv.media;

/** Validates an actual completion callback even when a decoder resets its EOS position. */
public final class PlaybackEndGuard {
    private static final int END_TOLERANCE_MS = 1500;
    private static final long MAX_SAMPLE_AGE_MS = 2500;
    private static final int MAX_DURATION_DRIFT_MS = 250;
    private static final long STALL_CONFIRM_MS = 900;

    private int position, duration;
    private long sampledAt = -1;
    private float speed;
    private long stallSince = -1;
    private int stallPos = -1;

    public void reset() {
        sampledAt = -1;
        stallSince = -1;
        stallPos = -1;
    }

    public void sample(int position, int duration, long now, float speed, boolean playing) {
        // Keep the last running sample if a UI tick runs just before the EOS callback.
        if (!playing || duration <= 0) return;
        this.position = position;
        this.duration = duration;
        this.sampledAt = now;
        this.speed = speed;
        this.stallSince = -1;
        this.stallPos = -1;
    }

    public boolean nearEnd(int current, int duration, long now, boolean playing) {
        if (duration <= 0) return false;
        if (current >= Math.max(0, duration - END_TOLERANCE_MS)) return true;
        long age = now - sampledAt;
        return !playing && sampledAt >= 0 && age >= 0 && age <= MAX_SAMPLE_AGE_MS
                && Math.abs(this.duration - duration) <= MAX_DURATION_DRIFT_MS
                && current <= position
                && position + age * (double) speed >= duration - END_TOLERANCE_MS;
    }

    /**
     * Detects a missed OnCompletionListener callback when MediaPlayer stops
     * near EOS (or resets position after reaching EOS) and stays idle.
     */
    public boolean stalledAtEnd(int current, int duration, long now, boolean playing) {
        if (duration <= 0 || playing) {
            stallSince = -1;
            stallPos = -1;
            return false;
        }
        boolean atEnd = current >= Math.max(0, duration - END_TOLERANCE_MS)
                || nearEnd(current, duration, now, false);
        if (!atEnd) {
            stallSince = -1;
            stallPos = -1;
            return false;
        }
        if (stallSince < 0 || Math.abs(current - stallPos) > 50) {
            stallSince = now;
            stallPos = current;
            return false;
        }
        return now - stallSince >= STALL_CONFIRM_MS;
    }
}
