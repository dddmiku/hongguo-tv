package cn.hongguo.tv.api;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** Manifest refresh, cache, rollback, redirect and failure-learning tests. */
public final class PlaybackRouteRuntimeTest {
    private static final String HOST_A = "api5-normal-sinfonlinea.fqnovel.com";
    private static final String HOST_B = "api5-normal-sinfonlineb.fqnovel.com";

    @Test public void refreshCachesManifestAndHonorsRemoteTtl() throws Exception {
        MemoryStore store = new MemoryStore();
        MutableClock clock = new MutableClock(1000L);
        final int[] fetches = {0};
        PlaybackRouteRuntime.Fetcher fetcher = url -> {
            fetches[0]++;
            return new PlaybackRouteRuntime.Fetched(200, url,
                    manifest(2, 600, HOST_B).toString());
        };
        PlaybackRouteRuntime runtime = new PlaybackRouteRuntime(store, fetcher, clock);
        assertEquals(0, runtime.snapshot().revision);
        assertTrue(runtime.refreshIfNeeded());
        assertEquals(2, runtime.snapshot().revision);
        assertEquals(1000L, runtime.snapshot().fetchedAtMs);
        assertNotNull(store.read(PlaybackRouteRuntime.KEY_SNAPSHOT));
        assertEquals(1, fetches[0]);

        assertFalse(runtime.refreshIfNeeded());
        assertEquals(1, fetches[0]);

        clock.now += 601_000L;
        assertTrue(runtime.refreshIfNeeded());
        assertEquals(2, fetches[0]);
        assertEquals(602_000L, runtime.snapshot().fetchedAtMs);
    }

    @Test public void networkFailureKeepsLastSnapshotAndThrottlesRetry() throws Exception {
        MemoryStore store = new MemoryStore();
        MutableClock clock = new MutableClock(1000L);
        final int[] fetches = {0};
        final boolean[] offline = {false};
        PlaybackRouteRuntime.Fetcher fetcher = url -> {
            fetches[0]++;
            if (offline[0]) throw new IOException("offline");
            return new PlaybackRouteRuntime.Fetched(200, url,
                    manifest(2, 600, HOST_B).toString());
        };
        PlaybackRouteRuntime runtime = new PlaybackRouteRuntime(store, fetcher, clock);
        assertTrue(runtime.refreshIfNeeded());
        String cachedBefore = store.read(PlaybackRouteRuntime.KEY_SNAPSHOT);
        long fingerprint = runtime.snapshot().fetchedAtMs;
        offline[0] = true;
        clock.now += 601_000L;
        assertFalse(runtime.refreshIfNeeded());
        assertEquals(2, runtime.snapshot().revision);
        assertEquals(fingerprint, runtime.snapshot().fetchedAtMs);
        assertEquals(cachedBefore, store.read(PlaybackRouteRuntime.KEY_SNAPSHOT));
        int attempts = fetches[0];
        clock.now += 30_000L;
        assertFalse("Retry within the failure backoff must not hit the network",
                runtime.refreshIfNeeded());
        assertEquals(attempts, fetches[0]);
        clock.now += 31_000L;
        assertFalse(runtime.refreshIfNeeded());
        assertEquals(attempts + PlaybackRouteConfig.MANIFEST_SOURCES.size(), fetches[0]);
        assertEquals(2, runtime.snapshot().revision);
    }

    @Test public void rejectsRedirectsOversizeRollbackMutationAndMalformedBodies() throws Exception {
        MemoryStore store = new MemoryStore();
        MutableClock clock = new MutableClock(1_000_000L);
        PlaybackRouteConfig.Snapshot initial = PlaybackRouteConfig.parseManifest(
                manifest(5, 600, HOST_B).toString(), PlaybackRouteConfig.BUILTIN, 1000L);
        store.write(PlaybackRouteRuntime.KEY_SNAPSHOT, initial.toCacheJson().toString());
        PlaybackRouteRuntime.Fetcher[] current = new PlaybackRouteRuntime.Fetcher[1];
        PlaybackRouteRuntime runtime = new PlaybackRouteRuntime(
                store, url -> current[0].fetch(url), clock);
        assertEquals(5, runtime.snapshot().revision);
        String originalFingerprint = runtime.snapshot().fingerprint;

        current[0] = url -> new PlaybackRouteRuntime.Fetched(302, url, "");
        assertRejectedRefresh(runtime, clock, originalFingerprint);

        current[0] = url -> new PlaybackRouteRuntime.Fetched(200,
                "https://raw.githubusercontent.com/other/repo/main/manifest.json",
                manifest(6, 600, HOST_B).toString());
        assertRejectedRefresh(runtime, clock, originalFingerprint);

        current[0] = url -> new PlaybackRouteRuntime.Fetched(200, url,
                repeat("x", PlaybackRouteConfig.MAX_MANIFEST_BYTES + 1));
        assertRejectedRefresh(runtime, clock, originalFingerprint);

        current[0] = url -> new PlaybackRouteRuntime.Fetched(200, url,
                manifest(4, 600, HOST_B).toString());
        assertRejectedRefresh(runtime, clock, originalFingerprint);

        JSONObject mutated = manifest(5, 600, HOST_B);
        mutated.put("playbackHosts", new JSONArray().put(HOST_A));
        current[0] = url -> new PlaybackRouteRuntime.Fetched(200, url, mutated.toString());
        assertRejectedRefresh(runtime, clock, originalFingerprint);

        current[0] = url -> new PlaybackRouteRuntime.Fetched(200, url, "{not-json");
        assertRejectedRefresh(runtime, clock, originalFingerprint);
    }

    @Test public void loadsValidatedCacheOfflineAndFallsBackForCorruptCache() throws Exception {
        MemoryStore store = new MemoryStore();
        PlaybackRouteConfig.Snapshot cached = PlaybackRouteConfig.parseManifest(
                manifest(3, 600, HOST_B).toString(), PlaybackRouteConfig.BUILTIN, 1000L);
        store.write(PlaybackRouteRuntime.KEY_SNAPSHOT, cached.toCacheJson().toString());
        MutableClock clock = new MutableClock(1_000_000L);
        PlaybackRouteRuntime offline = new PlaybackRouteRuntime(
                store, url -> { throw new IOException("offline"); }, clock);
        assertEquals(3, offline.snapshot().revision);
        assertFalse(offline.refreshIfNeeded());
        assertEquals(3, offline.snapshot().revision);
        assertEquals(cached.fingerprint, offline.snapshot().fingerprint);

        store.write(PlaybackRouteRuntime.KEY_SNAPSHOT, "{broken");
        PlaybackRouteRuntime corrupt = new PlaybackRouteRuntime(
                store, url -> new PlaybackRouteRuntime.Fetched(200, url, ""), clock);
        assertEquals(0, corrupt.snapshot().revision);
        assertEquals(PlaybackRouteConfig.BUILTIN, corrupt.snapshot());
    }

    @Test public void hostHealthPersistsAndMovesFailedMirrorsBehindHealthyOnes() throws Exception {
        MemoryStore store = new MemoryStore();
        MutableClock clock = new MutableClock(1000L);
        PlaybackRouteRuntime runtime = new PlaybackRouteRuntime(
                store, url -> new PlaybackRouteRuntime.Fetched(200, url, ""), clock);
        List<String> hosts = PlaybackRouteConfig.BUILTIN_HOSTS;
        assertEquals(HOST_A, runtime.health().order(hosts).get(0));
        runtime.health().recordFailure(HOST_A);
        assertEquals(HOST_B, runtime.health().order(hosts).get(0));
        assertNotNull(store.read(PlaybackRouteRuntime.KEY_HEALTH));

        PlaybackRouteRuntime restarted = new PlaybackRouteRuntime(
                store, url -> new PlaybackRouteRuntime.Fetched(200, url, ""), clock);
        assertEquals(HOST_B, restarted.health().order(hosts).get(0));
        restarted.health().recordSuccess(HOST_A);
        assertEquals(HOST_A, restarted.health().order(hosts).get(0));
        restarted.health().recordFailure("evil.example");
        assertEquals(HOST_A, restarted.health().order(hosts).get(0));
    }

    @Test public void manifestSourcesArePinnedInRequiredOrder() {
        assertEquals(5, PlaybackRouteConfig.MANIFEST_SOURCES.size());
        assertEquals(PlaybackRouteConfig.MANIFEST_URL,
                PlaybackRouteConfig.MANIFEST_SOURCES.get(0).url);
        assertEquals(PlaybackRouteConfig.MANIFEST_GHPROXY_URL,
                PlaybackRouteConfig.MANIFEST_SOURCES.get(1).url);
        assertEquals(PlaybackRouteConfig.MANIFEST_GHPROXY2_URL,
                PlaybackRouteConfig.MANIFEST_SOURCES.get(2).url);
        assertEquals(PlaybackRouteConfig.MANIFEST_CDN_URL,
                PlaybackRouteConfig.MANIFEST_SOURCES.get(3).url);
        assertEquals(PlaybackRouteConfig.MANIFEST_FASTLY_URL,
                PlaybackRouteConfig.MANIFEST_SOURCES.get(4).url);
        assertNotNull(PlaybackRouteConfig.manifestSource(PlaybackRouteConfig.MANIFEST_URL));
        assertNotNull(PlaybackRouteConfig.manifestSource(PlaybackRouteConfig.MANIFEST_GHPROXY_URL));
        assertNotNull(PlaybackRouteConfig.manifestSource(PlaybackRouteConfig.MANIFEST_GHPROXY2_URL));
        assertNotNull(PlaybackRouteConfig.manifestSource(PlaybackRouteConfig.MANIFEST_CDN_URL));
        assertNotNull(PlaybackRouteConfig.manifestSource(PlaybackRouteConfig.MANIFEST_FASTLY_URL));
        assertNull(PlaybackRouteConfig.manifestSource(PlaybackRouteConfig.MANIFEST_URL + "?x=1"));
        assertNull(PlaybackRouteConfig.manifestSource(
                "https://cdn.jsdelivr.net:443/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json"));
        assertNull(PlaybackRouteConfig.manifestSource(
                "http://cdn.jsdelivr.net/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json"));
        assertNull(PlaybackRouteConfig.manifestSource(
                "https://user@cdn.jsdelivr.net/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json"));
    }

    @Test public void primaryFailureFallsBackToMirrorAndStopsAfterFirstAcceptedSource()
            throws Exception {
        MemoryStore store = new MemoryStore();
        MutableClock clock = new MutableClock(1000L);
        List<String> requested = new ArrayList<>();
        PlaybackRouteRuntime runtime = new PlaybackRouteRuntime(store, url -> {
            requested.add(url);
            if (PlaybackRouteConfig.MANIFEST_URL.equals(url)) {
                throw new IOException("primary blocked");
            }
            if (PlaybackRouteConfig.MANIFEST_GHPROXY_URL.equals(url)) {
                return new PlaybackRouteRuntime.Fetched(200, url,
                        manifest(3, 600, HOST_B).toString());
            }
            throw new AssertionError("Later source must not be requested");
        }, clock);
        assertTrue(runtime.refreshIfNeeded());
        assertEquals(3, runtime.snapshot().revision);
        assertEquals(Arrays.asList(PlaybackRouteConfig.MANIFEST_URL,
                PlaybackRouteConfig.MANIFEST_GHPROXY_URL), requested);
        assertNotNull(store.read(PlaybackRouteRuntime.KEY_SNAPSHOT));
    }

    @Test public void allSourcesFailureTriesEverySourceAndKeepsCachedSnapshot() throws Exception {
        MemoryStore store = new MemoryStore();
        PlaybackRouteConfig.Snapshot cached = PlaybackRouteConfig.parseManifest(
                manifest(2, 600, HOST_B).toString(), PlaybackRouteConfig.BUILTIN, 1000L);
        store.write(PlaybackRouteRuntime.KEY_SNAPSHOT, cached.toCacheJson().toString());
        MutableClock clock = new MutableClock(1_000_000L);
        List<String> requested = new ArrayList<>();
        PlaybackRouteRuntime runtime = new PlaybackRouteRuntime(store, url -> {
            requested.add(url);
            throw new IOException("offline");
        }, clock);
        assertFalse(runtime.refreshIfNeeded());
        assertEquals(Arrays.asList(PlaybackRouteConfig.MANIFEST_URL,
                PlaybackRouteConfig.MANIFEST_GHPROXY_URL,
                PlaybackRouteConfig.MANIFEST_GHPROXY2_URL,
                PlaybackRouteConfig.MANIFEST_CDN_URL,
                PlaybackRouteConfig.MANIFEST_FASTLY_URL), requested);
        assertEquals(2, runtime.snapshot().revision);
        assertEquals(cached.fingerprint, runtime.snapshot().fingerprint);
        assertEquals(cached.toCacheJson().toString(),
                PlaybackRouteConfig.parseCache(store.read(PlaybackRouteRuntime.KEY_SNAPSHOT))
                        .toCacheJson().toString());
    }

    @Test public void maliciousRedirectAndNonAllowlistedFinalUrlsAreRejected() throws Exception {
        String[] badUrls = {
                "https://evil.example/service/api-runtime.json",
                "https://cdn.jsdelivr.net:443/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json",
                "https://cdn.jsdelivr.net/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json?x=1",
                "https://user@cdn.jsdelivr.net/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json",
                "http://cdn.jsdelivr.net/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json"
        };
        for (String bad : badUrls) {
            MemoryStore store = new MemoryStore();
            PlaybackRouteConfig.Snapshot cached = PlaybackRouteConfig.parseManifest(
                    manifest(5, 600, HOST_B).toString(), PlaybackRouteConfig.BUILTIN, 1000L);
            store.write(PlaybackRouteRuntime.KEY_SNAPSHOT, cached.toCacheJson().toString());
            MutableClock clock = new MutableClock(1_000_000L);
            PlaybackRouteRuntime runtime = new PlaybackRouteRuntime(store,
                    url -> new PlaybackRouteRuntime.Fetched(200, bad,
                            manifest(6, 600, HOST_B).toString()), clock);
            assertFalse("Final URL must be rejected: " + bad, runtime.refreshIfNeeded());
            assertEquals(5, runtime.snapshot().revision);
            assertEquals(cached.fingerprint, runtime.snapshot().fingerprint);
        }
    }

    @Test public void staleCdnCannotOverwriteHigherRevisionCache() throws Exception {
        MemoryStore store = new MemoryStore();
        PlaybackRouteConfig.Snapshot cached = PlaybackRouteConfig.parseManifest(
                manifest(5, 600, HOST_B).toString(), PlaybackRouteConfig.BUILTIN, 1000L);
        store.write(PlaybackRouteRuntime.KEY_SNAPSHOT, cached.toCacheJson().toString());
        MutableClock clock = new MutableClock(1_000_000L);
        List<String> requested = new ArrayList<>();
        PlaybackRouteRuntime runtime = new PlaybackRouteRuntime(store, url -> {
            requested.add(url);
            if (PlaybackRouteConfig.MANIFEST_URL.equals(url)) throw new IOException("primary blocked");
            return new PlaybackRouteRuntime.Fetched(200, url,
                    manifest(4, 600, HOST_B).toString());
        }, clock);
        assertFalse(runtime.refreshIfNeeded());
        assertTrue(requested.contains(PlaybackRouteConfig.MANIFEST_GHPROXY_URL));
        assertTrue(requested.contains(PlaybackRouteConfig.MANIFEST_CDN_URL));
        assertEquals(5, runtime.snapshot().revision);
        assertEquals(cached.fingerprint, runtime.snapshot().fingerprint);
        assertEquals(5, PlaybackRouteConfig.parseCache(
                store.read(PlaybackRouteRuntime.KEY_SNAPSHOT)).revision);
    }

    private static JSONObject manifest(int revision, int refreshSeconds, String firstHost) {
        try {
            return new JSONObject()
                    .put("schemaVersion", 1)
                    .put("revision", revision)
                    .put("refreshSeconds", refreshSeconds)
                    .put("playbackHosts", new JSONArray().put(firstHost))
                    .put("playbackRoutes", new JSONArray()
                            .put(new JSONObject().put("id", "player")
                                    .put("kind", "player_bucket").put("method", "POST")
                                    .put("path", "/novel/player/multi_video_model/player/v1")));
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private static void assertRejectedRefresh(PlaybackRouteRuntime runtime, MutableClock clock,
                                              String originalFingerprint) {
        assertFalse(runtime.refreshIfNeeded());
        assertEquals(5, runtime.snapshot().revision);
        assertEquals(originalFingerprint, runtime.snapshot().fingerprint);
        clock.now += PlaybackRouteRuntime.RETRY_AFTER_FAILURE_MS + 1;
    }

    private static String repeat(String value, int count) {
        StringBuilder out = new StringBuilder(value.length() * count);
        for (int index = 0; index < count; index++) out.append(value);
        return out.toString();
    }

    private static final class MutableClock implements PlaybackRouteRuntime.Clock {
        long now;

        MutableClock(long now) { this.now = now; }

        @Override public long nowMillis() { return now; }
    }

    private static final class MemoryStore implements PlaybackRouteRuntime.Store {
        private final Map<String, String> values = new LinkedHashMap<>();

        @Override public String read(String key) { return values.get(key); }

        @Override public void write(String key, String value) { values.put(key, value); }
    }
}
