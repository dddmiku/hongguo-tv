package cn.hongguo.tv.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import cn.hongguo.tv.cache.CoverDiskCache;

/**
 * 极简图片加载器：内存 LRU + 在途请求合并 + ImageView 弱引用订阅。
 *
 * 为什么不引 Glide / Picasso：
 *   包体约束（见 build.gradle）。这里只需要「按 URL 取图、缓存、贴到
 *   ImageView」，不需要额外图片框架与运行时依赖。
 *
 * 为什么需要 tag 校验：
 *   ImageView 会被回收复用，异步回来时它可能已经绑定了别的 URL。
 *   不校验就会出现「封面错位」——列表滚动后图串了。
 */
final class ImageLoader {

    private static final String TAG = "HgImg";
    private static final int TARGET_WIDTH = 400;
    private static final int MAX_IMAGE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 2;

    /** 内存缓存按 1/8 可用内存分配，够放几十张封面。 */
    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 8)) {
                @Override
                protected int sizeOf(String key, Bitmap v) {
                    return v.getByteCount();
                }
            };

    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final Handler UI = new Handler(Looper.getMainLooper());
    /** A queued or running URL owns one task; it never strongly retains a screen. */
    private static final Map<String, PendingImage> PENDING = new HashMap<>();

    private static final class PendingImage {
        final String url;
        final Context appContext;
        final List<WeakReference<ImageView>> views = new ArrayList<>();
        PendingImage(String url, Context appContext) { this.url = url; this.appContext = appContext; }
        void subscribe(ImageView view) {
            boolean subscribed = false;
            for (Iterator<WeakReference<ImageView>> iterator = views.iterator(); iterator.hasNext();) {
                ImageView target = iterator.next().get();
                if (target == null) iterator.remove();
                else if (target == view) subscribed = true;
            }
            if (!subscribed) views.add(new WeakReference<>(view));
        }
    }

    private ImageLoader() {
    }

    /** 把 url 对应的图贴到 view 上；加载中先显示占位色。 */
    static void load(ImageView view, String url) {
        if (url == null || url.isEmpty()) {
            view.setImageDrawable(null);
            view.setTag(null);
            return;
        }
        view.setTag(url);
        Bitmap hit = CACHE.get(url);
        if (hit != null) {
            view.setImageBitmap(hit);
            return;
        }
        view.setImageDrawable(null);
        final PendingImage request;
        synchronized (PENDING) {
            // A worker may have populated the cache since the first lookup.
            hit = CACHE.get(url);
            if (hit != null) { view.setImageBitmap(hit); return; }
            PendingImage existing = PENDING.get(url);
            if (existing != null) { existing.subscribe(view); return; }
            Context context = view.getContext();
            request = new PendingImage(url, context == null ? null : context.getApplicationContext());
            request.subscribe(view);
            PENDING.put(url, request);
        }
        try { POOL.execute(() -> download(request)); }
        catch (RuntimeException failure) {
            finish(request, null);
            Log.d(TAG, "封面任务失败：" + failure.getClass().getSimpleName());
        }
    }

    private static void download(PendingImage request) {
        Bitmap bitmap = null;
        try {
            // Other work may have filled the cache while this task waited in the pool.
            bitmap = CACHE.get(request.url);
            if (bitmap == null) bitmap = CoverDiskCache.get(request.appContext, request.url);
            if (bitmap == null) {
                bitmap = fetch(request.url);
                if (bitmap != null) CoverDiskCache.put(request.appContext, request.url, bitmap);
            }
            if (bitmap != null) CACHE.put(request.url, bitmap);
        } catch (Throwable failure) {
            Log.d(TAG, "封面任务失败：" + failure.getClass().getSimpleName());
        }
        final Bitmap result = bitmap;
        if (!UI.post(() -> finish(request, result))) finish(request, null);
    }

    private static void finish(PendingImage request, Bitmap bitmap) {
        final List<WeakReference<ImageView>> subscribers;
        synchronized (PENDING) {
            if (PENDING.get(request.url) != request) return;
            PENDING.remove(request.url);
            subscribers = new ArrayList<>(request.views);
            request.views.clear();
        }
        // Failures also release the in-flight entry so the next bind can retry.
        if (bitmap == null) return;
        for (WeakReference<ImageView> reference : subscribers) {
            ImageView view = reference.get();
            if (view != null && request.url.equals(view.getTag())) {
                view.setImageBitmap(bitmap);
            }
        }
    }

    private static Bitmap fetch(String url) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                byte[] data = downloadBytes(url);
                if (data == null || data.length == 0) {
                    return null;
                }
                return decode(data, TARGET_WIDTH);
            } catch (IOException transientIo) {
                if (attempt == 0) {
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                    continue;
                }
                Log.d(TAG, "取图失败：" + transientIo.getClass().getSimpleName());
                return null;
            } catch (Throwable e) {
                Log.d(TAG, "取图失败：" + e.getClass().getSimpleName());
                return null;
            }
        }
        return null;
    }

    /**
     * 下载图片原始字节：显式处理最多 2 次 HTTP/HTTPS 重定向。
     * 非 2xx HTTP 状态码直接返回 null（不重试，保证上游限流/错误快速失败）；
     * 仅瞬时网络 I/O 异常向上抛出，由上层轻量重试一次。
     */
    private static byte[] downloadBytes(String url) throws IOException {
        URL current = new URL(url);
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) current.openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(8000);
                c.setReadTimeout(12000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0");
                c.setRequestProperty("Accept", "image/jpeg,image/webp,image/png,image/heic,image/heif,image/*;q=0.5");
                int code = c.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307 || code == 308) {
                    String location = c.getHeaderField("Location");
                    if (location == null || location.isEmpty() || redirects == MAX_REDIRECTS) {
                        return null;
                    }
                    URL next = new URL(current, location);
                    String protocol = next.getProtocol();
                    if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
                        return null;
                    }
                    current = next;
                    continue;
                }
                if (code < 200 || code >= 300) {
                    Log.d(TAG, "取图响应异常：HTTP " + code);
                    return null;
                }
                try (InputStream in = c.getInputStream()) {
                    return readAll(in, MAX_IMAGE_BYTES);
                }
            } finally {
                if (c != null) {
                    c.disconnect();
                }
            }
        }
        return null;
    }

    /**
     * 三层兼容解码：
     *   1. BitmapFactory（JPEG/PNG/WebP 及原生支持 HEIC 设备的快路径）；
     *   2. Android 9+ ImageDecoder（强制软件位图，保证可压缩进 CoverDiskCache）；
     *   3. HeicDecoder（兜底 API 24–27 以及精简 Skia HEIF 支持的投影仪/电视 ROM）。
     */
    static Bitmap decode(byte[] data, int targetWidth) {
        if (data == null || data.length == 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth > 0 && o.outHeight > 0) {
                o.inSampleSize = sample(o.outWidth, targetWidth);
                o.inJustDecodeBounds = false;
                Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (bitmap != null && bitmap.getWidth() > 0 && bitmap.getHeight() > 0) {
                    return bitmap;
                }
            }
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                Bitmap bitmap = ImageDecoder.decodeBitmap(
                        ImageDecoder.createSource(ByteBuffer.wrap(data)),
                        (decoder, info, source) -> {
                            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                            int w = info.getSize().getWidth();
                            int h = info.getSize().getHeight();
                            if (targetWidth > 0 && w > targetWidth * 2 && h > 0) {
                                int dstH = Math.max(1, Math.round(h * (targetWidth / (float) w)));
                                decoder.setTargetSize(targetWidth, dstH);
                            }
                        });
                if (bitmap != null && bitmap.getWidth() > 0 && bitmap.getHeight() > 0) {
                    return bitmap;
                }
            } catch (Throwable ignored) {
            }
        }
        return HeicDecoder.decode(data, targetWidth);
    }

    private static int sample(int w, int target) {
        int s = 1;
        while (w / s > target * 2) {
            s *= 2;
        }
        return s;
    }

    private static byte[] readAll(InputStream in, int limit) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            if (out.size() > limit) {
                return null;
            }
        }
        return out.toByteArray();
    }
}
