package cn.hongguo.tv.api;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import static org.junit.Assert.*;

/** Runtime route ordering, host learning and new-contract dispatch tests. */
public final class PlaybackRouteTrackingTest {
    private static final String HOST_A = "api5-normal-sinfonlinea.fqnovel.com";
    private static final String HOST_B = "api5-normal-sinfonlineb.fqnovel.com";
    private static final String VID = "7663495632371321880";
    private static final String[] IDENTITY = {
            "1234567890123456", "2345678901234567",
            "11111111-2222-4333-8444-555555555555", "normal-session", "cold-session"};
    private static final long NOW = 1800000000000L;

    @Test public void manifestRoutesOrderHostsAndSafeProfileHeaders() throws Exception {
        PlaybackRouteConfig.Snapshot routes = PlaybackRouteConfig.parseManifest(
                manifest(new JSONArray()
                        .put(route("single-first", "single", "POST",
                                "/novel/player/video_model/v1/"))
                        .put(route("player-second", "player_bucket", "POST",
                                "/novel/player/multi_video_model/player/v1")),
                        new JSONObject().put("headers", new JSONObject()
                                .put("lc", "202").put("sdk-version", "3"))
                                .put("versionCode", "75132")
                                .put("versionName", "7.5.1.32"),
                        new JSONArray().put(HOST_B).put(HOST_A)).toString(),
                PlaybackRouteConfig.BUILTIN, 1000L);
        FakeTransport transport = new FakeTransport(call -> modelReply());
        Api api = api(transport, routes, PlaybackRouteHealth.memory(() -> NOW));
        JSONObject response = api.videoModel(VID);
        assertNotNull(Api.findVideoModel(response, VID));
        assertEquals(1, transport.calls.size());
        Call call = transport.calls.get(0);
        assertTrue(call.url, call.url.startsWith("https://" + HOST_B + "/novel/player/video_model/v1/?"));
        assertFalse(call.url, call.url.contains("version_name=7.5.1.32"));
        assertTrue(call.url, call.url.contains("version_name=7.4.7.32"));
        assertEquals("202", call.headers.get("lc"));
        assertEquals("3", call.headers.get("sdk-version"));
        assertEquals("cn-sc", call.headers.get("x-tt-store-region"));
        assertEquals(cn.hongguo.tv.account.DeviceRegistration.userAgent(null),
                call.headers.get("user-agent"));
        assertEquals("install_id=" + IDENTITY[1], call.headers.get("cookie"));
        assertFalse(call.headers.containsKey("x-tt-token"));
    }

    @Test public void failedHostIsDemotedAndNextRouteUsesHealthyMirror() throws Exception {
        PlaybackRouteConfig.Snapshot routes = twoPostRouteSnapshot();
        PlaybackRouteHealth health = PlaybackRouteHealth.memory(() -> NOW);
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.contains("/multi_video_model/player/v1?")) {
                throw new IOException("primary mirror down");
            }
            if (call.url.contains("/novel/player/video_model/v1/?")) return modelReply();
            throw new AssertionError("Unexpected route " + call.url);
        });
        Api api = api(transport, routes, health);
        assertNotNull(Api.findVideoModel(api.videoModel(VID), VID));
        assertEquals(2, transport.calls.size());
        assertTrue(transport.calls.get(0).url.contains("https://" + HOST_A + "/"));
        assertTrue(transport.calls.get(1).url.contains("https://" + HOST_B + "/"));
        assertEquals(HOST_B, health.order(routes.effectiveHosts).get(0));
    }

    @Test public void emptyHttp200DoesNotCoolHostOrAmplifyMirrorSwitching() throws Exception {
        PlaybackRouteConfig.Snapshot routes = twoPostRouteSnapshot();
        PlaybackRouteHealth health = PlaybackRouteHealth.memory(() -> NOW);
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.contains("/multi_video_model/player/v1?")) {
                return new Api.Reply(200, "");
            }
            return modelReply();
        });
        Api api = api(transport, routes, health);
        assertNotNull(Api.findVideoModel(api.videoModel(VID), VID));
        assertEquals(2, transport.calls.size());
        assertTrue(transport.calls.get(0).url.startsWith("https://" + HOST_A + "/"));
        assertTrue(transport.calls.get(1).url.startsWith("https://" + HOST_A + "/"));
        assertEquals(HOST_A, health.order(routes.effectiveHosts).get(0));
    }

    @Test public void rateLimit429DoesNotCoolHostOrAmplifyMirrorSwitching() throws Exception {
        PlaybackRouteConfig.Snapshot routes = twoPostRouteSnapshot();
        PlaybackRouteHealth health = PlaybackRouteHealth.memory(() -> NOW);
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.contains("/multi_video_model/player/v1?")) {
                return new Api.Reply(429, "");
            }
            return modelReply();
        });
        Api api = api(transport, routes, health);
        assertNotNull(Api.findVideoModel(api.videoModel(VID), VID));
        assertEquals(2, transport.calls.size());
        assertTrue(transport.calls.get(0).url.startsWith("https://" + HOST_A + "/"));
        assertTrue(transport.calls.get(1).url.startsWith("https://" + HOST_A + "/"));
        assertEquals(HOST_A, health.order(routes.effectiveHosts).get(0));
    }

    @Test public void malformedBodyDoesNotCoolHostEither() throws Exception {
        PlaybackRouteConfig.Snapshot routes = twoPostRouteSnapshot();
        PlaybackRouteHealth health = PlaybackRouteHealth.memory(() -> NOW);
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.contains("/multi_video_model/player/v1?")) {
                return new Api.Reply(200, "not-json");
            }
            return modelReply();
        });
        Api api = api(transport, routes, health);
        assertNotNull(Api.findVideoModel(api.videoModel(VID), VID));
        assertEquals(2, transport.calls.size());
        assertTrue(transport.calls.get(0).url.startsWith("https://" + HOST_A + "/"));
        assertTrue(transport.calls.get(1).url.startsWith("https://" + HOST_A + "/"));
        assertEquals(HOST_A, health.order(routes.effectiveHosts).get(0));
    }

    @Test public void terminalAuthenticationNeverRotatesHostOrRoute() throws Exception {
        PlaybackRouteConfig.Snapshot routes = twoPostRouteSnapshot();
        PlaybackRouteHealth health = PlaybackRouteHealth.memory(() -> NOW);
        FakeTransport transport = new FakeTransport(call -> new Api.Reply(401, ""));
        Api api = api(transport, routes, health);
        try {
            api.videoModel(VID);
            fail("Authentication failure must propagate");
        } catch (IOException error) {
            assertEquals("手机登录态已失效，请重新登录后播放", error.getMessage());
        }
        assertEquals(1, transport.calls.size());
        assertEquals(HOST_A, health.order(routes.effectiveHosts).get(0));
    }

    @Test public void singleRouteManifestRetriesNextMirrorAfterGatewayFailure() throws Exception {
        PlaybackRouteConfig.Snapshot routes = PlaybackRouteConfig.parseManifest(
                manifest(new JSONArray().put(route("player", "player_bucket", "POST",
                        "/novel/player/multi_video_model/player/v1")),
                        null, new JSONArray().put(HOST_A).put(HOST_B)).toString(),
                PlaybackRouteConfig.BUILTIN, 1000L);
        PlaybackRouteHealth health = PlaybackRouteHealth.memory(() -> NOW);
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.startsWith("https://" + HOST_A + "/")) {
                return new Api.Reply(503, "");
            }
            return modelReply();
        });
        Api api = api(transport, routes, health);
        assertNotNull(Api.findVideoModel(api.videoModel(VID), VID));
        assertEquals(2, transport.calls.size());
        assertTrue(transport.calls.get(0).url.startsWith("https://" + HOST_A + "/"));
        assertTrue(transport.calls.get(1).url.startsWith("https://" + HOST_B + "/"));
    }

    @Test public void multiBucketAndVideoTabMultiKindsUseTheirOfficialContracts() throws Exception {
        PlaybackRouteConfig.Snapshot routes = PlaybackRouteConfig.parseManifest(
                manifest(new JSONArray()
                        .put(route("multi", "multi_bucket", "POST",
                                "/novel/player/multi_video_model/v1/"))
                        .put(route("tab-multi", "video_tab_multi", "GET",
                                "/reading/bookapi/video_tab/multi_video_model/v1/")),
                        null, new JSONArray().put(HOST_A)).toString(),
                PlaybackRouteConfig.BUILTIN, 1000L);
        FakeTransport transport = new FakeTransport(call -> {
            if (call.method.equals("POST")) return new Api.Reply(200, "");
            return modelReply();
        });
        Api api = api(transport, routes, PlaybackRouteHealth.memory(() -> NOW));
        assertNotNull(Api.findVideoModel(api.videoModel(VID), VID));
        assertEquals(2, transport.calls.size());
        Call multi = transport.calls.get(0);
        assertEquals("POST", multi.method);
        assertTrue(multi.url.contains("/novel/player/multi_video_model/v1/?"));
        assertEquals("gzip", multi.headers.get("content-encoding"));
        JSONObject multiBody = new JSONObject(new String(gunzip(multi.body), StandardCharsets.UTF_8));
        assertFalse(multiBody.has("dr_scene"));
        assertEquals(1024, multiBody.getJSONObject("biz_param").getInt("video_platform"));
        assertEquals(VID, multiBody.getJSONObject("mixed_video_id_map")
                .getJSONArray("1004").getString(0));

        Call tab = transport.calls.get(1);
        assertEquals("GET", tab.method);
        assertTrue(tab.url.contains("/reading/bookapi/video_tab/multi_video_model/v1/?"));
        assertTrue(tab.url.contains("video_id_type=0"));
        assertTrue(tab.url.contains("device_level=1"));
        assertTrue(tab.url.contains("need_all_video_definition=1"));
        assertTrue(tab.url.contains("video_platform=1024"));
        assertFalse(tab.url.contains("manifest_version_code="));
    }

    private static PlaybackRouteConfig.Snapshot twoPostRouteSnapshot() throws Exception {
        return PlaybackRouteConfig.parseManifest(
                manifest(new JSONArray()
                        .put(route("player", "player_bucket", "POST",
                                "/novel/player/multi_video_model/player/v1"))
                        .put(route("single", "single", "POST",
                                "/novel/player/video_model/v1/")),
                        null, new JSONArray().put(HOST_A).put(HOST_B)).toString(),
                PlaybackRouteConfig.BUILTIN, 1000L);
    }

    private static JSONObject manifest(JSONArray routes, JSONObject profile,
                                       JSONArray hosts) throws Exception {
        JSONObject manifest = new JSONObject()
                .put("schemaVersion", 1)
                .put("revision", 7)
                .put("refreshSeconds", 600)
                .put("playbackHosts", hosts)
                .put("playbackRoutes", routes);
        if (profile != null) manifest.put("playbackProfile", profile);
        return manifest;
    }

    private static JSONObject route(String id, String kind, String method, String path)
            throws Exception {
        return new JSONObject().put("id", id).put("kind", kind)
                .put("method", method).put("path", path);
    }

    private static Api api(FakeTransport transport, PlaybackRouteConfig.Snapshot routes,
                           PlaybackRouteHealth health) {
        return new Api(transport, null, () -> IDENTITY.clone(), () -> IDENTITY.clone(),
                () -> Api.Credentials.EMPTY, (url, headers, body) -> { },
                () -> NOW, routes, health);
    }

    private static Api.Reply modelReply() {
        try {
            JSONObject model = new JSONObject().put("video_id", VID)
                    .put("video_list", new JSONArray()
                            .put(new JSONObject().put("main_url", "https://cdn.example/a.mp4"))
                            .put(new JSONObject().put("main_url", "https://cdn.example/b.mp4")));
            JSONObject response = new JSONObject().put("code", 0).put("data",
                    new JSONObject().put("1004", new JSONObject().put(VID,
                            new JSONObject().put("video_model", model.toString()))));
            return new Api.Reply(200, response.toString());
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private static byte[] gunzip(byte[] input) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(input))) {
            byte[] block = new byte[512];
            int count;
            while ((count = gzip.read(block)) != -1) out.write(block, 0, count);
        }
        return out.toByteArray();
    }

    private interface Responder {
        Api.Reply respond(Call call) throws IOException;
    }

    private static final class Call {
        final String method;
        final String url;
        final Map<String, String> headers;
        final byte[] body;

        Call(String method, String url, Map<String, String> headers, byte[] body) {
            this.method = method;
            this.url = url;
            this.headers = new LinkedHashMap<>(headers);
            this.body = body == null ? null : body.clone();
        }
    }

    private static final class FakeTransport implements Api.Transport {
        final List<Call> calls = new ArrayList<>();
        final Responder responder;

        FakeTransport(Responder responder) { this.responder = responder; }

        @Override public Api.Reply get(String url, Map<String, String> headers,
                                       cn.hongguo.tv.net.Http.Signer signer) throws IOException {
            Call call = new Call("GET", url, headers, null);
            calls.add(call);
            if (signer != null) signer.sign(url, call.headers, null);
            return responder.respond(call);
        }

        @Override public Api.Reply post(String url, Map<String, String> headers, byte[] body,
                                        cn.hongguo.tv.net.Http.Signer signer) throws IOException {
            Call call = new Call("POST", url, headers, body);
            calls.add(call);
            if (signer != null) signer.sign(url, call.headers, call.body);
            return responder.respond(call);
        }
    }
}
