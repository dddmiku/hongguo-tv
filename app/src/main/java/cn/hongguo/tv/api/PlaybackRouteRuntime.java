package cn.hongguo.tv.api;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Small, bounded, data-only manifest runtime shared by all TV Api instances.
 *
 * Startup reads only a validated local cache. A single daemon worker refreshes
 * the pinned HTTPS manifest in the background, keeps the last good snapshot on
 * every failure and persists only public route data.
 */
final class PlaybackRouteRuntime {
    private static final String TAG = "HgPlaybackRoutes";
    static final String PREFS_NAME = "hg_api_runtime";
    static final String KEY_SNAPSHOT = "snapshot_v1";
    static final String KEY_HEALTH = "host_health_v1";
    static final long RETRY_AFTER_FAILURE_MS = 60_000L;
    static final long MIN_WORKER_WAIT_MS = 30_000L;
    static final long MAX_WORKER_WAIT_MS = 6 * 60 * 60_000L;

    interface Store {
        String read(String key);
        void write(String key, String value);
    }

    interface Fetcher {
        Fetched fetch(String url) throws IOException;
    }

    interface Clock {
        long nowMillis();
    }

    static final class Fetched {
        final int status;
        final String url;
        final String body;

        Fetched(int status, String url, String body) {
            this.status = status;
            this.url = url == null ? "" : url;
            this.body = body == null ? "" : body;
        }
    }

    private final Store store;
    private final Fetcher fetcher;
    private final Clock clock;
    private final PlaybackRouteHealth health;
    private volatile PlaybackRouteConfig.Snapshot current;
    private volatile long lastAttemptMs;

    PlaybackRouteRuntime(Store store, Fetcher fetcher, Clock clock) {
        this.store = store;
        this.fetcher = fetcher;
        this.clock = clock == null ? System::currentTimeMillis : clock;
        this.current = loadSnapshot();
        PlaybackRouteHealth.Store healthStore = store == null ? null
                : new PlaybackRouteHealth.Store() {
                    @Override public String read() { return PlaybackRouteRuntime.this.store.read(KEY_HEALTH); }
                    @Override public void write(String value) { PlaybackRouteRuntime.this.store.write(KEY_HEALTH, value); }
                };
        this.health = new PlaybackRouteHealth(healthStore, this.clock::nowMillis);
    }

    private PlaybackRouteConfig.Snapshot loadSnapshot() {
        if (store == null) return PlaybackRouteConfig.BUILTIN;
        try {
            String cached = store.read(KEY_SNAPSHOT);
            if (cached == null || cached.isEmpty()) return PlaybackRouteConfig.BUILTIN;
            return PlaybackRouteConfig.parseCache(cached);
        } catch (Throwable error) {
            return PlaybackRouteConfig.BUILTIN;
        }
    }

    PlaybackRouteConfig.Snapshot snapshot() {
        PlaybackRouteConfig.Snapshot value = current;
        return value == null ? PlaybackRouteConfig.BUILTIN : value;
    }

    PlaybackRouteHealth health() {
        return health;
    }

    /**
     * Refresh once when stale through the ordered, fixed allowlist of sources.
     * The first source that passes every URL, status, size, schema, revision
     * and drift check wins; a failed source falls through to the next one.
     * If every source fails, the previous validated snapshot is preserved.
     */
    synchronized boolean refreshIfNeeded() {
        long now = clock.nowMillis();
        PlaybackRouteConfig.Snapshot previous = snapshot();
        if (previous.isFresh(now)) return false;
        if (lastAttemptMs > 0 && now >= lastAttemptMs
                && now - lastAttemptMs < RETRY_AFTER_FAILURE_MS) return false;
        lastAttemptMs = now;
        for (PlaybackRouteConfig.ManifestSource source : PlaybackRouteConfig.MANIFEST_SOURCES) {
            try {
                Fetched fetched = fetcher.fetch(source.url);
                if (fetched == null || fetched.status != 200) {
                    throw new IOException("manifest status invalid");
                }
                if (!source.url.equals(fetched.url)
                        || PlaybackRouteConfig.manifestSource(fetched.url) == null) {
                    throw new IOException("manifest redirect rejected");
                }
                byte[] bytes = fetched.body.getBytes(StandardCharsets.UTF_8);
                if (bytes.length == 0 || bytes.length > PlaybackRouteConfig.MAX_MANIFEST_BYTES) {
                    throw new IOException("manifest size invalid");
                }
                PlaybackRouteConfig.Snapshot next =
                        PlaybackRouteConfig.parseManifest(fetched.body, previous, now);
                current = next;
                try {
                    if (store != null) store.write(KEY_SNAPSHOT, next.toCacheJson().toString());
                } catch (Throwable ignored) {
                    // A valid in-memory snapshot remains usable if cache IO fails.
                }
                Log.i(TAG, "manifest refreshed revision=" + next.revision
                        + " source=" + source.host);
                return true;
            } catch (Throwable error) {
                // Network or validation failure: try the next pinned source.
                Log.d(TAG, "manifest source failed host=" + source.host
                        + " error=" + error.getClass().getSimpleName());
            }
        }
        Log.d(TAG, "refresh kept previous snapshot: all manifest sources failed");
        return false;
    }

    long nextWaitMs() {
        long now = clock.nowMillis();
        PlaybackRouteConfig.Snapshot value = snapshot();
        if (value.revision > 0 && value.fetchedAtMs > 0 && now >= value.fetchedAtMs) {
            long until = value.fetchedAtMs + value.refreshSeconds * 1000L;
            if (until > now) {
                return Math.max(MIN_WORKER_WAIT_MS,
                        Math.min(MAX_WORKER_WAIT_MS, until - now));
            }
        }
        if (lastAttemptMs > 0 && now >= lastAttemptMs
                && now - lastAttemptMs < RETRY_AFTER_FAILURE_MS) {
            return Math.max(MIN_WORKER_WAIT_MS,
                    RETRY_AFTER_FAILURE_MS - (now - lastAttemptMs));
        }
        return MIN_WORKER_WAIT_MS;
    }

    // ---------------------------------------------------------------- production singleton

    private static volatile PlaybackRouteRuntime production;
    private static Thread worker;

    static synchronized void initialize(Context context) {
        if (production != null || context == null) return;
        Context resolved = context.getApplicationContext();
        final Context application = resolved == null ? context : resolved;
        final SharedPreferences preferences =
                application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Store store = new Store() {
            @Override public String read(String key) {
                return preferences.getString(key, null);
            }

            @Override public void write(String key, String value) {
                preferences.edit().putString(key, value).commit();
            }
        };
        final PlaybackRouteRuntime runtime =
                new PlaybackRouteRuntime(store, new HttpFetcher(), System::currentTimeMillis);
        production = runtime;
        worker = new Thread(new Runnable() {
            @Override public void run() {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        runtime.refreshIfNeeded();
                    } catch (Throwable ignored) {
                        // The runtime already keeps the last validated snapshot.
                    }
                    long wait = runtime.nextWaitMs();
                    try {
                        Thread.sleep(wait);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }, "hg-playback-routes");
        worker.setDaemon(true);
        worker.start();
    }

    static PlaybackRouteConfig.Snapshot currentSnapshot() {
        PlaybackRouteRuntime runtime = production;
        return runtime == null ? PlaybackRouteConfig.BUILTIN : runtime.snapshot();
    }

    static PlaybackRouteHealth globalHealth() {
        PlaybackRouteRuntime runtime = production;
        return runtime == null ? null : runtime.health();
    }

    static List<String> orderedHosts(PlaybackRouteConfig.Snapshot snapshot,
                                     PlaybackRouteHealth health, long nowMs) {
        List<String> hosts = snapshot == null
                ? PlaybackRouteConfig.BUILTIN.effectiveHosts : snapshot.effectiveHosts;
        if (health == null) return hosts;
        return health.order(hosts);
    }

    /** Direct, redirect-free fetch of one pinned public manifest source. */
    static final class HttpFetcher implements Fetcher {
        @Override public Fetched fetch(String requestedUrl) throws IOException {
            HttpURLConnection connection = null;
            try {
                PlaybackRouteConfig.ManifestSource source =
                        PlaybackRouteConfig.manifestSource(requestedUrl);
                if (source == null) throw new IOException("manifest URL invalid");
                URL url = new URL(source.url);
                if (!"https".equalsIgnoreCase(url.getProtocol())
                        || !source.host.equalsIgnoreCase(url.getHost())
                        || !source.path.equals(url.getPath())
                        || url.getQuery() != null || url.getUserInfo() != null
                        || url.getRef() != null
                        || (url.getPort() != -1 && url.getPort() != 443)) {
                    throw new IOException("manifest URL invalid");
                }
                connection = (HttpURLConnection) url.openConnection();
                connection.setInstanceFollowRedirects(false);
                // Background-only refresh: allow a slow TLS handshake on TV
                // boxes and emulators without delaying app startup or playback.
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(12000);
                connection.setUseCaches(false);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", "hongguo-tv-api-config");
                int status = connection.getResponseCode();
                String finalUrl = connection.getURL().toExternalForm();
                if (status != 200) return new Fetched(status, finalUrl, "");
                InputStream input = connection.getInputStream();
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] block = new byte[2048];
                int count;
                while ((count = input.read(block)) != -1) {
                    output.write(block, 0, count);
                    if (output.size() > PlaybackRouteConfig.MAX_MANIFEST_BYTES) {
                        throw new IOException("manifest oversized");
                    }
                }
                return new Fetched(status, finalUrl,
                        new String(output.toByteArray(), StandardCharsets.UTF_8));
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
    }
}
