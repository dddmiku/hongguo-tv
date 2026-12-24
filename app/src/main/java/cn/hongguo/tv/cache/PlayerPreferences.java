package cn.hongguo.tv.cache;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * 播放偏好与应用设置统一存储入口。
 *
 * 向后兼容既有存储位置，避免升级后丢用户配置或破坏既有设备测试：
 *   - 清晰度 / 倍速 / 自动连播：写入 {@link #PREFS_PLAYER}（{@code "cn.hongguo.tv.ui.PlayerActivity"}），
 *     并兼容正式包 {@link Activity#getPreferences(int)} 使用的 {@code "ui.PlayerActivity"} 与 Activity 自身 prefs；
 *   - 画面比例：沿用 {@link PlayProgress} 使用的 {@code "hg_progress"}（key {@code "__aspect_mode"}）；
 *   - 缓存上限与自动更新开关：保存在 {@code "hg_tv_settings"}。
 */
public final class PlayerPreferences {

    public static final String PREFS_PLAYER = "cn.hongguo.tv.ui.PlayerActivity";
    static final String PREFS_PLAYER_LOCAL = "ui.PlayerActivity";
    public static final String PREFS_PROGRESS = "hg_progress";
    public static final String PREFS_SETTINGS = "hg_tv_settings";

    public static final String KEY_QUALITY = "quality";
    public static final String KEY_SPEED = "speed";
    public static final String KEY_AUTOPLAY = "autoplay";
    public static final String KEY_ASPECT_MODE = "__aspect_mode";
    public static final String KEY_MEDIA_CACHE_MB = "media_cache_mb";
    public static final String KEY_AUTO_CHECK_UPDATE = "auto_check_update";

    public static final int DEFAULT_QUALITY = 0;
    public static final int DEFAULT_SPEED = 0;
    public static final int DEFAULT_ASPECT = 0;
    public static final boolean DEFAULT_AUTOPLAY = true;
    public static final int DEFAULT_MEDIA_CACHE_MB = 2048;
    public static final boolean DEFAULT_AUTO_CHECK_UPDATE = true;

    public static final String[] QUALITY_LABELS = {"1080p", "720p", "480p"};
    public static final String[] SPEED_LABELS = {"1×", "1.25×", "1.5×", "2×"};
    public static final String[] ASPECT_LABELS = {"适应", "填充", "拉伸"};
    public static final int[] CACHE_MB_OPTIONS = {512, 1024, 2048, 4096};

    private static final long BYTES_PER_KB = 1024L;
    private static final long BYTES_PER_MB = 1024L * 1024L;
    private static final long BYTES_PER_GB = 1024L * 1024L * 1024L;

    private PlayerPreferences() {
    }

    // ------------------------------------------------------------ 纯校验与格式化工具

    public static int clampQuality(int index) {
        return Math.max(0, Math.min(QUALITY_LABELS.length - 1, index));
    }

    public static int clampSpeed(int index) {
        return Math.max(0, Math.min(SPEED_LABELS.length - 1, index));
    }

    public static int clampAspect(int mode) {
        return Math.max(0, Math.min(ASPECT_LABELS.length - 1, mode));
    }

    /** 仅接受预设档位，其他值回退到默认 2048 MB。 */
    public static int normalizeCacheMb(int mb) {
        for (int option : CACHE_MB_OPTIONS) {
            if (option == mb) {
                return mb;
            }
        }
        return DEFAULT_MEDIA_CACHE_MB;
    }

    public static long bytesForCacheMb(int mb) {
        return normalizeCacheMb(mb) * BYTES_PER_MB;
    }

    /** 档位展示文案：512 MB / 1 GB / 2 GB / 4 GB。 */
    public static String formatCacheOptionLabel(int mb) {
        int normalized = normalizeCacheMb(mb);
        if (normalized >= 1024 && normalized % 1024 == 0) {
            return (normalized / 1024) + " GB";
        }
        return normalized + " MB";
    }

    /** 人性化字节大小格式化（B / KB / MB / GB）。 */
    public static String formatBytes(long bytes) {
        if (bytes <= 0L) {
            return "0 B";
        }
        if (bytes < BYTES_PER_KB) {
            return bytes + " B";
        }
        if (bytes < BYTES_PER_MB) {
            return String.format(Locale.US, "%.1f KB", bytes / (double) BYTES_PER_KB);
        }
        if (bytes < BYTES_PER_GB) {
            return String.format(Locale.US, "%.1f MB", bytes / (double) BYTES_PER_MB);
        }
        return String.format(Locale.US, "%.2f GB", bytes / (double) BYTES_PER_GB);
    }

    /** 缓存使用百分比（0..100）。 */
    public static int cacheUsagePercent(long usedBytes, long maxBytes) {
        if (usedBytes <= 0L || maxBytes <= 0L) {
            return 0;
        }
        if (usedBytes >= maxBytes) {
            return 100;
        }
        return (int) Math.min(100L, Math.max(0L, (usedBytes * 100L) / maxBytes));
    }

    // ------------------------------------------------------------ 播放偏好

    public static int quality(Context context) {
        if (context == null) return DEFAULT_QUALITY;
        SharedPreferences source = resolvePlayerPrefsForRead(context, KEY_QUALITY);
        return clampQuality(source == null ? DEFAULT_QUALITY : source.getInt(KEY_QUALITY, DEFAULT_QUALITY));
    }

    public static void setQuality(Context context, int index) {
        if (context == null) return;
        int clamped = clampQuality(index);
        writePlayerInt(context, KEY_QUALITY, clamped);
    }

    public static int speed(Context context) {
        if (context == null) return DEFAULT_SPEED;
        SharedPreferences source = resolvePlayerPrefsForRead(context, KEY_SPEED);
        return clampSpeed(source == null ? DEFAULT_SPEED : source.getInt(KEY_SPEED, DEFAULT_SPEED));
    }

    public static void setSpeed(Context context, int index) {
        if (context == null) return;
        int clamped = clampSpeed(index);
        writePlayerInt(context, KEY_SPEED, clamped);
    }

    public static boolean autoplay(Context context) {
        if (context == null) return DEFAULT_AUTOPLAY;
        SharedPreferences source = resolvePlayerPrefsForRead(context, KEY_AUTOPLAY);
        return source == null ? DEFAULT_AUTOPLAY : source.getBoolean(KEY_AUTOPLAY, DEFAULT_AUTOPLAY);
    }

    public static void setAutoplay(Context context, boolean enabled) {
        if (context == null) return;
        writePlayerBoolean(context, KEY_AUTOPLAY, enabled);
    }

    public static int aspectMode(Context context) {
        if (context == null) return DEFAULT_ASPECT;
        SharedPreferences sp = progressPrefs(context);
        return clampAspect(sp == null ? DEFAULT_ASPECT : sp.getInt(KEY_ASPECT_MODE, DEFAULT_ASPECT));
    }

    public static void setAspectMode(Context context, int mode) {
        if (context == null) return;
        SharedPreferences sp = progressPrefs(context);
        if (sp != null) {
            sp.edit().putInt(KEY_ASPECT_MODE, clampAspect(mode)).apply();
        }
    }

    // ------------------------------------------------------------ 存储与更新设置

    public static int mediaCacheLimitMb(Context context) {
        if (context == null) return DEFAULT_MEDIA_CACHE_MB;
        SharedPreferences sp = settingsPrefs(context);
        int raw = sp == null ? DEFAULT_MEDIA_CACHE_MB : sp.getInt(KEY_MEDIA_CACHE_MB, DEFAULT_MEDIA_CACHE_MB);
        return normalizeCacheMb(raw);
    }

    public static void setMediaCacheLimitMb(Context context, int mb) {
        if (context == null) return;
        SharedPreferences sp = settingsPrefs(context);
        if (sp != null) {
            sp.edit().putInt(KEY_MEDIA_CACHE_MB, normalizeCacheMb(mb)).apply();
        }
    }

    public static long mediaCacheMaxBytes(Context context) {
        return bytesForCacheMb(mediaCacheLimitMb(context));
    }

    public static boolean autoCheckUpdate(Context context) {
        if (context == null) return DEFAULT_AUTO_CHECK_UPDATE;
        SharedPreferences sp = settingsPrefs(context);
        return sp == null ? DEFAULT_AUTO_CHECK_UPDATE : sp.getBoolean(KEY_AUTO_CHECK_UPDATE, DEFAULT_AUTO_CHECK_UPDATE);
    }

    public static void setAutoCheckUpdate(Context context, boolean enabled) {
        if (context == null) return;
        SharedPreferences sp = settingsPrefs(context);
        if (sp != null) {
            sp.edit().putBoolean(KEY_AUTO_CHECK_UPDATE, enabled).apply();
        }
    }

    // ------------------------------------------------------------ SharedPreferences 辅助

    private static Context app(Context context) {
        Context application = context.getApplicationContext();
        return application != null ? application : context;
    }

    private static SharedPreferences progressPrefs(Context context) {
        return app(context).getSharedPreferences(PREFS_PROGRESS, Context.MODE_PRIVATE);
    }

    private static SharedPreferences settingsPrefs(Context context) {
        return app(context).getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE);
    }

    private static SharedPreferences resolvePlayerPrefsForRead(Context context, String key) {
        Context base = app(context);
        SharedPreferences canonical = base.getSharedPreferences(PREFS_PLAYER, Context.MODE_PRIVATE);
        if (canonical != null && canonical.contains(key)) {
            return canonical;
        }
        if (context instanceof Activity) {
            SharedPreferences own = ((Activity) context).getPreferences(Context.MODE_PRIVATE);
            if (own != null && own.contains(key)) {
                return own;
            }
        }
        SharedPreferences local = base.getSharedPreferences(PREFS_PLAYER_LOCAL, Context.MODE_PRIVATE);
        if (local != null && local.contains(key)) {
            return local;
        }
        return canonical;
    }

    private static void writePlayerInt(Context context, String key, int value) {
        Context base = app(context);
        SharedPreferences canonical = base.getSharedPreferences(PREFS_PLAYER, Context.MODE_PRIVATE);
        if (canonical != null) {
            canonical.edit().putInt(key, value).apply();
        }
        SharedPreferences local = base.getSharedPreferences(PREFS_PLAYER_LOCAL, Context.MODE_PRIVATE);
        if (local != null) {
            local.edit().putInt(key, value).apply();
        }
        if (context instanceof Activity) {
            String ownName = ((Activity) context).getLocalClassName();
            if (!PREFS_PLAYER.equals(ownName) && !PREFS_PLAYER_LOCAL.equals(ownName)) {
                SharedPreferences own = ((Activity) context).getPreferences(Context.MODE_PRIVATE);
                if (own != null) {
                    own.edit().putInt(key, value).apply();
                }
            }
        }
    }

    private static void writePlayerBoolean(Context context, String key, boolean value) {
        Context base = app(context);
        SharedPreferences canonical = base.getSharedPreferences(PREFS_PLAYER, Context.MODE_PRIVATE);
        if (canonical != null) {
            canonical.edit().putBoolean(key, value).apply();
        }
        SharedPreferences local = base.getSharedPreferences(PREFS_PLAYER_LOCAL, Context.MODE_PRIVATE);
        if (local != null) {
            local.edit().putBoolean(key, value).apply();
        }
        if (context instanceof Activity) {
            String ownName = ((Activity) context).getLocalClassName();
            if (!PREFS_PLAYER.equals(ownName) && !PREFS_PLAYER_LOCAL.equals(ownName)) {
                SharedPreferences own = ((Activity) context).getPreferences(Context.MODE_PRIVATE);
                if (own != null) {
                    own.edit().putBoolean(key, value).apply();
                }
            }
        }
    }
}
