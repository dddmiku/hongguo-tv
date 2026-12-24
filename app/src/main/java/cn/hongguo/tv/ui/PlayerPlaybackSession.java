package cn.hongguo.tv.ui;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

/**
 * Publishes the player's active state to Android TV and holds the audio focus
 * needed for media playback. The session is explicitly deactivated for pause,
 * background, failure, natural stop and destruction.
 */
final class PlayerPlaybackSession {
    private static final String TAG = "HgPlaybackSession";
    private final Context context;
    private final AudioManager audioManager;
    private MediaSession session;
    private AudioFocusRequest focusRequest;
    private boolean hasAudioFocus;
    private boolean active;
    private String lastTitle;
    private long lastDurationMs = -1;

    PlayerPlaybackSession(Context context) {
        this.context = context.getApplicationContext();
        this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
    }

    void update(int playbackState, String title, long positionMs, long durationMs) {
        boolean shouldPublish = playbackState == PlaybackState.STATE_PLAYING
                || playbackState == PlaybackState.STATE_BUFFERING
                || playbackState == PlaybackState.STATE_PAUSED;
        if (!shouldPublish) {
            deactivate();
            return;
        }
        try {
            ensureSession();
            boolean becameActive = false;
            if (!active) {
                if (!requestAudioFocus()) return;
                active = true;
                becameActive = true;
                if (session != null) {
                    session.setActive(true);
                }
            }
            if (session != null) {
                String safeTitle = title == null ? "" : title;
                long safeDuration = Math.max(0L, durationMs);
                boolean durationChanged = safeDuration > 0 && safeDuration != lastDurationMs;
                if (becameActive || !safeTitle.equals(lastTitle) || durationChanged) {
                    lastTitle = safeTitle;
                    lastDurationMs = safeDuration > 0 ? safeDuration : Math.max(0L, lastDurationMs);
                    session.setMetadata(new MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, lastTitle)
                            .putLong(MediaMetadata.METADATA_KEY_DURATION, lastDurationMs)
                            .build());
                }
                boolean playing = playbackState == PlaybackState.STATE_PLAYING;
                long actions = playing
                        ? PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        : PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_PAUSE;
                session.setPlaybackState(new PlaybackState.Builder()
                        .setActions(actions)
                        .setState(playbackState, Math.max(0L, positionMs), playing ? 1.0f : 0.0f,
                                SystemClock.elapsedRealtime())
                        .build());
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "媒体播放状态更新失败", error);
            deactivate();
        }
    }

    void deactivate() {
        active = false;
        lastTitle = null;
        lastDurationMs = -1;
        try {
            if (session != null) {
                session.setActive(false);
                session.setPlaybackState(new PlaybackState.Builder()
                        .setActions(0)
                        .setState(PlaybackState.STATE_NONE, 0L, 0.0f, SystemClock.elapsedRealtime())
                        .build());
            }
        } catch (RuntimeException ignored) { }
        if (hasAudioFocus) {
            try {
                if (audioManager != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null)
                        audioManager.abandonAudioFocusRequest(focusRequest);
                    else
                        audioManager.abandonAudioFocus(null);
                }
            } catch (RuntimeException ignored) { }
            hasAudioFocus = false;
        }
    }

    void release() {
        deactivate();
        try {
            if (session != null) session.release();
        } catch (RuntimeException ignored) { }
        session = null;
        focusRequest = null;
    }

    boolean activeForTest() { return active; }

    int playbackStateForTest() {
        try {
            if (session == null) return PlaybackState.STATE_NONE;
            PlaybackState state = session.getController().getPlaybackState();
            return state == null ? PlaybackState.STATE_NONE : state.getState();
        } catch (RuntimeException ignored) {
            return PlaybackState.STATE_NONE;
        }
    }

    boolean hasAudioFocusForTest() { return hasAudioFocus; }

    private void ensureSession() {
        if (session != null) return;
        session = new MediaSession(context, "HongguoPlayer");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setPlaybackToLocal(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build());
    }

    private boolean requestAudioFocus() {
        if (audioManager == null || hasAudioFocus) return audioManager != null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                AudioAttributes attributes = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build();
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attributes)
                        .setAcceptsDelayedFocusGain(false)
                        .build();
                hasAudioFocus = audioManager.requestAudioFocus(focusRequest)
                        == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            } else {
                hasAudioFocus = audioManager.requestAudioFocus(null,
                        AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                        == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "获取音频焦点失败", error);
            hasAudioFocus = false;
        }
        return hasAudioFocus;
    }
}
