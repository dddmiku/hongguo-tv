package cn.hongguo.tv.api;

import android.test.InstrumentationTestCase;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only device probe: simulate the raw GitHub timeout and verify the real
 * ghproxy fallback returns and validates the public runtime manifest.
 */
public final class PlaybackRouteFallbackDeviceTest extends InstrumentationTestCase {
    public void testRawFailureFallsBackToRealCdnManifest() throws Exception {
        final List<String> requested = new ArrayList<>();
        final PlaybackRouteRuntime.HttpFetcher real =
                new PlaybackRouteRuntime.HttpFetcher();
        PlaybackRouteRuntime.Fetcher fetcher = url -> {
            requested.add(url);
            if (PlaybackRouteConfig.MANIFEST_URL.equals(url)) {
                throw new IOException("simulated raw timeout");
            }
            return real.fetch(url);
        };
        MapStore store = new MapStore();
        PlaybackRouteRuntime runtime = new PlaybackRouteRuntime(
                store, fetcher, System::currentTimeMillis);
        assertTrue("CDN fallback did not produce a validated snapshot",
                runtime.refreshIfNeeded());
        assertTrue("Remote manifest revision is unexpectedly old",
                runtime.snapshot().revision >= 3);
        assertEquals("The fallback must stop after the first accepted source",
                2, requested.size());
        assertEquals(PlaybackRouteConfig.MANIFEST_URL, requested.get(0));
        assertEquals(PlaybackRouteConfig.MANIFEST_GHPROXY_URL, requested.get(1));
        assertNotNull(store.read(PlaybackRouteRuntime.KEY_SNAPSHOT));
        System.out.println("revision=" + runtime.snapshot().revision
                + " routes=" + runtime.snapshot().routes.size()
                + " source=" + PlaybackRouteConfig.MANIFEST_GHPROXY_HOST);
        Log.i("HgFallbackQA", "revision=" + runtime.snapshot().revision
                + " routes=" + runtime.snapshot().routes.size()
                + " source=" + PlaybackRouteConfig.MANIFEST_GHPROXY_HOST);
    }

    private static final class MapStore implements PlaybackRouteRuntime.Store {
        private final Map<String, String> values = new LinkedHashMap<>();

        @Override public String read(String key) { return values.get(key); }

        @Override public void write(String key, String value) { values.put(key, value); }
    }
}
