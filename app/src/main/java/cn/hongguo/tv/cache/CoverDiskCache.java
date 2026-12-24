package cn.hongguo.tv.cache;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded on-disk cover cache (2048 entries / 128 MB / 30 days, LRU by access).
 * Only allowlisted HTTPS CDN covers are stored; decoding still downsamples to
 * the TV poster target. Failures silently fall back to the memory cache.
 */
public final class CoverDiskCache {
    static final int MAX_ENTRIES = 2048;
    static final long MAX_BYTES = 128L * 1024 * 1024;
    static final long MAX_AGE_MS = 30L * 86400000;
    private static final Object LOCK = new Object();
    private static final AtomicInteger WRITES = new AtomicInteger();

    private CoverDiskCache() { }

    private static File directory(Context context) {
        return new File(context.getApplicationContext().getCacheDir(), "covers-v1");
    }

    private static File file(Context context, String url) {
        return new File(directory(context), CoverCacheKey.cacheKey(url) + ".jpg");
    }

    public static Bitmap get(Context context, String url) {
        if (context == null || !CoverCacheKey.eligible(url)) return null;
        File file = file(context, url);
        synchronized (LOCK) {
            if (!file.isFile() || file.length() <= 0) return null;
            long now = System.currentTimeMillis();
            if (now - file.lastModified() > MAX_AGE_MS) { file.delete(); return null; }
            file.setLastModified(now);
        }
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            return BitmapFactory.decodeFile(file.getPath(), options);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void put(Context context, String url, Bitmap bitmap) {
        if (context == null || bitmap == null || !CoverCacheKey.eligible(url)) return;
        File directory = directory(context);
        if (!directory.isDirectory() && !directory.mkdirs()) return;
        File dst = file(context, url), part = new File(dst.getPath() + ".part");
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 86, bytes)) return;
            if (bytes.size() <= 0 || bytes.size() > 2 * 1024 * 1024) return;
            synchronized (LOCK) {
                try (FileOutputStream out = new FileOutputStream(part)) {
                    out.write(bytes.toByteArray());
                    out.getFD().sync();
                }
                if (!part.renameTo(dst)) {
                    if (dst.exists()) dst.delete();
                    if (!part.renameTo(dst)) { part.delete(); return; }
                }
                dst.setLastModified(System.currentTimeMillis());
                if (WRITES.incrementAndGet() % 64 == 1) prune(directory);
            }
        } catch (Throwable ignored) {
            part.delete();
        }
    }

    public static long usedBytes(Context context) {
        if (context == null) return 0L;
        synchronized (LOCK) {
            File directory = directory(context);
            File[] files = directory.listFiles();
            if (files == null) return 0L;
            long total = 0L;
            for (File file : files) {
                if (file.isFile()) {
                    total += file.length();
                }
            }
            return total;
        }
    }

    public static void clear(Context context) {
        if (context == null) return;
        synchronized (LOCK) {
            File directory = directory(context);
            File[] files = directory.listFiles();
            if (files == null) return;
            for (File file : files) {
                if (file.isFile()) {
                    file.delete();
                }
            }
        }
    }

    private static void prune(File directory) {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".jpg"));
        if (files == null || files.length == 0) return;
        long now = System.currentTimeMillis(), bytes = 0;
        int kept = 0;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File file : files) {
            boolean expired = now - file.lastModified() > MAX_AGE_MS;
            if (expired || kept >= MAX_ENTRIES || bytes + file.length() > MAX_BYTES) {
                file.delete();
                continue;
            }
            bytes += file.length();
            kept++;
        }
    }
}
