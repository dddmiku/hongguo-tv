package cn.hongguo.tv.api;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.*;

/** Strict data-only manifest validation and cache round-trip coverage. */
public final class PlaybackRouteConfigTest {
    private static JSONObject baseManifest() throws Exception {
        JSONObject manifest = new JSONObject()
                .put("schemaVersion", 1)
                .put("revision", 3)
                .put("refreshSeconds", 600)
                .put("playbackHosts", new JSONArray()
                        .put("api5-normal-sinfonlineb.fqnovel.com")
                        .put("reading.snssdk.com"));
        JSONArray routes = new JSONArray()
                .put(new JSONObject().put("id", "single-first")
                        .put("kind", "single").put("method", "POST")
                        .put("path", "/novel/player/video_model/v1/"))
                .put(new JSONObject().put("id", "player-second")
                        .put("kind", "player_bucket").put("method", "POST")
                        .put("path", "/novel/player/multi_video_model/player/v1"));
        manifest.put("playbackRoutes", routes);
        manifest.put("playbackProfile", new JSONObject()
                .put("headers", new JSONObject()
                        .put("lc", "202")
                        .put("sdk-version", "3")
                        .put("accept", "application/json; charset=utf-8"))
                .put("versionCode", "75132")
                .put("versionName", "7.5.1.32"));
        return manifest;
    }

    @Test public void validManifestOverridesHostsRoutesAndSafeProfile() throws Exception {
        PlaybackRouteConfig.Snapshot snapshot = PlaybackRouteConfig.parseManifest(
                baseManifest().toString(), PlaybackRouteConfig.BUILTIN, 1000L);
        assertEquals(3, snapshot.revision);
        assertEquals(600, snapshot.refreshSeconds);
        assertEquals(Arrays.asList("api5-normal-sinfonlineb.fqnovel.com", "reading.snssdk.com"),
                snapshot.remoteHosts);
        assertEquals("api5-normal-sinfonlineb.fqnovel.com", snapshot.effectiveHosts.get(0));
        assertEquals("reading.snssdk.com", snapshot.effectiveHosts.get(1));
        assertTrue(snapshot.effectiveHosts.containsAll(PlaybackRouteConfig.BUILTIN_HOSTS));
        assertEquals(2, snapshot.routes.size());
        assertEquals("single-first", snapshot.routes.get(0).id);
        assertEquals("player-second", snapshot.routes.get(1).id);
        assertEquals("202", snapshot.effectiveHeaders().get("lc"));
        assertEquals("3", snapshot.effectiveHeaders().get("sdk-version"));
        assertEquals("application/json; charset=utf-8", snapshot.effectiveHeaders().get("accept"));
        assertEquals("cn-sc", snapshot.effectiveHeaders().get("x-tt-store-region"));
        assertEquals("75132", snapshot.profile.versionCode);
        assertEquals("7.5.1.32", snapshot.profile.versionName);

        PlaybackRouteConfig.Snapshot cached = PlaybackRouteConfig.parseCache(
                snapshot.toCacheJson().toString());
        assertEquals(snapshot.revision, cached.revision);
        assertEquals(snapshot.fetchedAtMs, cached.fetchedAtMs);
        assertEquals(snapshot.remoteHosts, cached.remoteHosts);
        assertEquals(snapshot.routes.size(), cached.routes.size());
        assertEquals(snapshot.fingerprint, cached.fingerprint);
        assertEquals("202", cached.effectiveHeaders().get("lc"));
    }

    @Test public void missingOptionalFieldsUseBuiltinRoutesProfileAndRefreshInterval() throws Exception {
        JSONObject manifest = new JSONObject()
                .put("schemaVersion", 1)
                .put("revision", 2)
                .put("playbackHosts", new JSONArray().put("api5-normal-sinfonlinea.fqnovel.com"));
        PlaybackRouteConfig.Snapshot snapshot = PlaybackRouteConfig.parseManifest(
                manifest.toString(), PlaybackRouteConfig.BUILTIN, 2000L);
        assertEquals(PlaybackRouteConfig.DEFAULT_REFRESH_SECONDS, snapshot.refreshSeconds);
        assertEquals(PlaybackRouteConfig.BUILTIN_ROUTES.size(), snapshot.routes.size());
        assertEquals(PlaybackRouteConfig.KIND_PLAYER_BUCKET, snapshot.routes.get(0).kind);
        assertEquals("", snapshot.profile.versionCode);
        assertEquals("101", snapshot.effectiveHeaders().get("lc"));
    }

    @Test public void revisionMustBeMonotonicAndSameRevisionCannotMutate() throws Exception {
        PlaybackRouteConfig.Snapshot current = PlaybackRouteConfig.parseManifest(
                baseManifest().toString(), PlaybackRouteConfig.BUILTIN, 1000L);

        JSONObject older = baseManifest().put("revision", 2);
        assertRejected(older.toString(), current);

        JSONObject mutated = baseManifest()
                .put("playbackHosts", new JSONArray().put("api5-normal-sinfonlinec.fqnovel.com"));
        assertRejected(mutated.toString(), current);

        PlaybackRouteConfig.Snapshot same = PlaybackRouteConfig.parseManifest(
                baseManifest().toString(), current, 2000L);
        assertEquals(current.revision, same.revision);
        assertEquals(current.fingerprint, same.fingerprint);
        assertEquals(2000L, same.fetchedAtMs);
    }

    @Test public void rejectsUnsafeOrMalformedManifestValues() throws Exception {
        assertRejected(baseManifest().put("extra", true).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("schemaVersion", 2).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("schemaVersion", "1").toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("revision", 0).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("revision", "3").toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("refreshSeconds", 299).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("refreshSeconds", 21601).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("refreshSeconds", "600").toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("playbackHosts", new JSONArray()).toString(),
                PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("playbackHosts",
                new JSONArray().put("evil.example")).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("playbackHosts",
                new JSONArray().put("API5-NORMAL-SINFONLINEA.FQNOVEL.COM")).toString(),
                PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("playbackHosts",
                new JSONArray().put("https://api5-normal-sinfonlinea.fqnovel.com")).toString(),
                PlaybackRouteConfig.BUILTIN);

        assertRejected(routes(new JSONArray()).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(routes(new JSONArray().put(route("bad", "unknown", "POST",
                "/novel/player/video_model/v1/"))).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(routes(new JSONArray().put(route("bad", "single", "GET",
                "/novel/player/video_model/v1/"))).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(routes(new JSONArray().put(route("bad", "single", "POST",
                "/novel/player/../video_model/v1/"))).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(routes(new JSONArray().put(route("bad", "single", "POST",
                "/novel/player/video_model/v1/%2e%2e/evil"))).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(routes(new JSONArray().put(route("bad", "single", "POST",
                "/novel/player/video_model/v1/?x=1"))).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(routes(new JSONArray().put(route("bad", "video_tab_single", "GET",
                "/reading/bookapi/search/tab/v"))).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(routes(new JSONArray().put(route("same", "single", "POST",
                "/novel/player/video_model/v1/"))
                .put(route("same", "player_bucket", "POST",
                        "/novel/player/multi_video_model/player/v1"))).toString(),
                PlaybackRouteConfig.BUILTIN);
        assertRejected(routes(new JSONArray().put(route("bad", "single", "POST",
                "/novel/player/video_model/v1/").put("extra", "x"))).toString(),
                PlaybackRouteConfig.BUILTIN);

        assertRejected(profile(new JSONObject().put("cookie", "sessionid=x")).toString(),
                PlaybackRouteConfig.BUILTIN);
        assertRejected(profile(new JSONObject().put("x-argus", "signed")).toString(),
                PlaybackRouteConfig.BUILTIN);
        assertRejected(profile(new JSONObject().put("lc", "101\r\nX-Evil: 1")).toString(),
                PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("playbackProfile", new JSONObject()
                .put("versionCode", "abc")).toString(), PlaybackRouteConfig.BUILTIN);
        assertRejected(baseManifest().put("playbackProfile", new JSONObject()
                .put("versionName", "7")).toString(), PlaybackRouteConfig.BUILTIN);
    }

    @Test public void cacheWithUnknownFieldIsRejectedInsteadOfTrustingStaleData() throws Exception {
        PlaybackRouteConfig.Snapshot valid = PlaybackRouteConfig.parseManifest(
                baseManifest().toString(), PlaybackRouteConfig.BUILTIN, 1000L);
        JSONObject cache = valid.toCacheJson().put("unexpected", "value");
        try {
            PlaybackRouteConfig.parseCache(cache.toString());
            fail("Unknown cache fields must be rejected");
        } catch (PlaybackRouteConfig.ManifestException expected) {
            assertEquals("manifest field not allowed", expected.getMessage());
        }
    }

    private static JSONObject route(String id, String kind, String method, String path)
            throws Exception {
        return new JSONObject().put("id", id).put("kind", kind)
                .put("method", method).put("path", path);
    }

    private static JSONObject routes(JSONArray array) throws Exception {
        return new JSONObject()
                .put("schemaVersion", 1)
                .put("revision", 3)
                .put("playbackHosts", new JSONArray().put("api5-normal-sinfonlinea.fqnovel.com"))
                .put("playbackRoutes", array);
    }

    private static JSONObject profile(JSONObject headers) throws Exception {
        return new JSONObject()
                .put("schemaVersion", 1)
                .put("revision", 3)
                .put("playbackHosts", new JSONArray().put("api5-normal-sinfonlinea.fqnovel.com"))
                .put("playbackProfile", new JSONObject().put("headers", headers));
    }

    private static void assertRejected(String manifest, PlaybackRouteConfig.Snapshot cached) {
        try {
            PlaybackRouteConfig.parseManifest(manifest, cached, 1000L);
            fail("Manifest should have been rejected: " + manifest);
        } catch (PlaybackRouteConfig.ManifestException expected) {
            assertNotNull(expected.getMessage());
            assertFalse(expected.getMessage().isEmpty());
        }
    }
}
