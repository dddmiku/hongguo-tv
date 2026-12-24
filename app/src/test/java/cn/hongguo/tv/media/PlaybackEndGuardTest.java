package cn.hongguo.tv.media;

import org.junit.Test;
import static org.junit.Assert.*;

public class PlaybackEndGuardTest {
    @Test public void ordinaryCompletionUsesDecoderPosition() {
        assertTrue(new PlaybackEndGuard().nearEnd(12000, 12000, 20000, false));
    }
    @Test public void resetPositionAtNaturalEndUsesRecentRunningSample() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(11013, 12000, 11000, 1, true);
        guard.sample(100, 12000, 11900, 1, false);
        assertTrue(guard.nearEnd(100, 12000, 11905, false));
    }
    @Test public void earlyOrStillPlayingCallbackCannotUseEstimate() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(5000, 12000, 5000, 1, true);
        assertFalse(guard.nearEnd(100, 12000, 6000, false));
        guard.sample(11000, 12000, 11000, 1, true);
        assertFalse(guard.nearEnd(100, 12000, 12000, true));
    }
    @Test public void staleOrDifferentMediaSampleCannotComplete() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(11000, 12000, 11000, 1, true);
        assertFalse(guard.nearEnd(100, 12000, 14000, false));
        assertFalse(guard.nearEnd(100, 13000, 12000, false));
        assertFalse(guard.nearEnd(100, 0, 12000, false));
    }
    @Test public void seekOrReplayResetRevokesPreviousSample() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(11000, 12000, 11000, 1, true);
        guard.reset();
        assertFalse(guard.nearEnd(100, 12000, 12000, false));
    }
    @Test public void doubleSpeedUsesMediaTime() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(10000, 12000, 5000, 2, true);
        assertTrue(guard.nearEnd(100, 12000, 6000, false));
    }
    @Test public void trackDurationSlackUpTo1500msStillCompletes() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        assertTrue(guard.nearEnd(10800, 12000, 20000, false));
        assertFalse(guard.nearEnd(10400, 12000, 20000, false));
    }
    @Test public void resetPositionWithSmallDurationDriftAndJitterStillCompletes() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(11000, 12000, 11000, 1, true);
        assertTrue(guard.nearEnd(100, 12100, 13000, false));
        assertTrue(guard.nearEnd(11000, 12000, 12000, false));
    }
    @Test public void stalledAtEndRecoversMissedCompletionAfterConfirmWindow() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(11200, 12000, 11200, 1, true);
        assertFalse(guard.stalledAtEnd(11200, 12000, 11500, false));
        assertFalse(guard.stalledAtEnd(11200, 12000, 12000, false));
        assertTrue(guard.stalledAtEnd(11200, 12000, 12450, false));
    }
    @Test public void stalledAtEndRecoversWhenDecoderResetsPositionToZero() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(11400, 12000, 11400, 1, true);
        assertFalse(guard.stalledAtEnd(0, 12000, 11900, false));
        assertFalse(guard.stalledAtEnd(0, 12000, 12400, false));
        assertTrue(guard.stalledAtEnd(0, 12000, 12850, false));
    }
    @Test public void stalledAtEndNeverFiresMidEpisodeOrWhilePlayingOrAfterReset() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(5000, 12000, 5000, 1, true);
        assertFalse(guard.stalledAtEnd(5000, 12000, 5500, false));
        assertFalse(guard.stalledAtEnd(5000, 12000, 7000, false));

        guard.sample(11500, 12000, 11500, 1, true);
        assertFalse(guard.stalledAtEnd(11500, 12000, 12000, true));
        assertFalse(guard.stalledAtEnd(11500, 12000, 13500, true));

        assertFalse(guard.stalledAtEnd(0, 12000, 12000, false));
        guard.reset();
        assertFalse(guard.stalledAtEnd(0, 12000, 13000, false));
    }
}
