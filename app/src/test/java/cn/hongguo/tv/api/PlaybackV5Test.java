package cn.hongguo.tv.api;

import cn.hongguo.tv.account.ContentBody;
import cn.hongguo.tv.account.DeviceIdentity;
import cn.hongguo.tv.account.DeviceRegistration;
import cn.hongguo.tv.sign.PortableV5Signer;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;

import static org.junit.Assert.*;

/** End-to-end JVM contract tests for the verified raw v5 playback route. */
public final class PlaybackV5Test {
    private static final String DEVICE = "1234567890123456";
    private static final String IID = "2345678901234567";
    private static final String CDID = "11111111-2222-4333-8444-555555555555";
    private static final String VID = "7663495632371321880";
    private static final long NOW = 1800000000000L;
    private static final String[] IDENTITY = {DEVICE, IID, CDID, "normal-session", "cold-session"};
    private static final String BODY = "{\"biz_param\":{"
            + "\"detail_page_version\":0,\"device_level\":3,\"disable_digg_stat\":false,"
            + "\"need_all_video_definition\":true,\"need_mp4_align\":false,"
            + "\"use_os_player\":false,\"use_server_dns\":false,\"video_platform\":1024"
            + "},\"mixed_video_id_map\":{\"1004\":[\"" + VID + "\"]}}";
    private static final List<String> QUERY_KEYS = expectedQueryKeys();

    @Test public void videoModelUsesNativePlayerRouteGzipAndOfficialHeaders() throws Exception {
        RecordingSigner signer = new RecordingSigner();
        FakeTransport transport = new FakeTransport(call -> modelReply());
        int[] legacySignerCalls = {0};
        Api api = api(transport, signer, Api.Credentials.EMPTY, (url, headers, body) -> {
            legacySignerCalls[0]++;
            headers.put("X-Legacy-Signed", "1");
        });
        JSONObject response = api.videoModel(VID);
        assertNotNull(Api.findVideoModel(response, VID));
        assertEquals(1, transport.calls.size());
        assertEquals(0, signer.calls);
        assertEquals(1, legacySignerCalls[0]);
        Call call = transport.calls.get(0);
        assertEquals("POST", call.method);
        assertTrue(call.url, call.url.contains("/novel/player/multi_video_model/player/v1?"));
        assertEquals(QUERY_KEYS, urlQueryKeys(call.url));
        assertEquals("gzip", call.headers.get("content-encoding"));
        assertEquals("gzip", call.headers.get("accept-encoding"));
        assertEquals("application/json; charset=utf-8,application/x-protobuf",
                call.headers.get("accept"));
        assertEquals("application/json; charset=utf-8", call.headers.get("content-type"));
        assertEquals("0", call.headers.get("x-xs-from-web"));
        assertEquals("101", call.headers.get("lc"));
        assertEquals("2", call.headers.get("sdk-version"));
        assertEquals("5051452", call.headers.get("passport-sdk-version"));
        assertEquals("4.0.3.cn", call.headers.get("x-vc-bdturing-sdk-version"));
        assertEquals("cn-sc", call.headers.get("x-tt-store-region"));
        assertEquals("uid", call.headers.get("x-tt-store-region-src"));
        assertTrue(call.headers.get("x-reading-request").matches("1800000000000-[0-9]{9}"));
        assertEquals("install_id=" + IID, call.headers.get("cookie"));
        assertFalse(call.headers.containsKey("x-tt-token"));
        assertEquals("1800000000000", call.headers.get("x-ss-req-ticket"));
        assertEquals(ContentBody.digest(call.body), call.headers.get("x-ss-stub"));
        assertEquals("1", call.headers.get("X-Legacy-Signed"));
        assertEquals(legacySignerCalls[0] == 1, call.legacySigner != null);
        JSONObject body = new JSONObject(new String(gunzip(call.body), StandardCharsets.UTF_8));
        assertEquals("player", body.getString("dr_scene"));
        assertEquals("cold_start_stage",
                body.getJSONObject("biz_param").getString("use_server_dns_scene"));
        assertEquals(1024, body.getJSONObject("biz_param").getInt("video_platform"));
        assertEquals(VID, body.getJSONObject("mixed_video_id_map").getJSONArray("1004").getString(0));
    }

    @Test public void nativePlayerRequestIncludesPersistedKlinkToken() throws Exception {
        String klink = "K".repeat(56);
        String[] identity = {DEVICE, IID, CDID, "normal-session", "cold-session", klink};
        FakeTransport transport = new FakeTransport(call -> modelReply());
        Api api = new Api(transport, new RecordingSigner(), () -> identity.clone(),
                () -> Api.Credentials.EMPTY, (url, headers, body) -> { }, () -> NOW);
        assertNotNull(Api.findVideoModel(api.videoModel(VID), VID));
        String url = transport.calls.get(0).url;
        assertTrue(url, url.contains("&klink_egdi=" + klink));
    }

    @Test public void loggedInCookiePreservesSessionAndReplacesStaleInstallId() throws Exception {
        RecordingSigner signer = new RecordingSigner();
        FakeTransport transport = new FakeTransport(call -> modelReply());
        Api.Credentials credentials = new Api.Credentials(
                "sessionid=fixture; install_id=old-install; passport_csrf_token=csrf", "token-fixture");
        Api api = api(transport, signer, credentials, (url, headers, body) -> { });
        assertNotNull(Api.findVideoModel(api.videoModel(VID), VID));
        Map<String, String> headers = transport.calls.get(0).headers;
        assertEquals("sessionid=fixture; passport_csrf_token=csrf; install_id=" + IID,
                headers.get("cookie"));
        assertEquals("token-fixture", headers.get("x-tt-token"));
        assertEquals(0, signer.calls);
        assertEquals("gzip", transport.calls.get(0).headers.get("content-encoding"));
        assertTrue(transport.calls.get(0).legacySigner != null);
    }

    @Test public void inlineModelInPrimaryResponseIsAcceptedWithoutFallback() throws Exception {
        RecordingSigner signer = new RecordingSigner();
        String reply = new JSONObject().put("code", 0).put("data", new JSONObject()
                .put("video_list", new org.json.JSONArray()
                        .put(new JSONObject().put("main_url", "https://cdn.example/a.mp4"))
                        .put(new JSONObject().put("main_url", "https://cdn.example/b.mp4"))))
                .toString();
        FakeTransport transport = new FakeTransport(call -> new Api.Reply(200, reply));
        Api api = api(transport, signer, Api.Credentials.EMPTY, (url, headers, body) -> { });
        JSONObject response = api.videoModel(VID);
        JSONObject model = Api.findVideoModel(response, VID);
        assertNotNull(model);
        assertEquals(2, model.getJSONArray("video_list").length());
        assertEquals(1, transport.calls.size());
    }

    @Test public void modelForAnotherVideoCannotSatisfyTheRequestedEpisode() throws Exception {
        RecordingSigner signer = new RecordingSigner();
        JSONObject model = new JSONObject().put("video_list",
                new org.json.JSONArray().put(new JSONObject().put("main_url", "https://cdn.example/other.mp4")));
        String reply = new JSONObject().put("code", 0)
                .put("data", new JSONObject().put("1004", new JSONObject()
                        .put("9999999999999999999", new JSONObject()
                                .put("video_model", model.toString())))).toString();
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.contains("/novel/player/multi_video_model/player/v1?"))
                return new Api.Reply(200, reply);
            return new Api.Reply(200, "");
        });
        Api api = api(transport, signer, Api.Credentials.EMPTY, (url, headers, body) -> { });
        try {
            api.videoModel(VID);
            fail("A model keyed to another video must not be returned");
        } catch (IOException expected) {
            assertFalse(expected.getMessage() == null || expected.getMessage().isEmpty());
        }
        assertTrue(transport.calls.size() > 1);
    }

    @Test public void emptyPlayerModelFallsBackToSignedSingleRouteWithAccountBindings() throws Exception {
        RecordingSigner signer = new RecordingSigner();
        int[] legacySignatures = {0};
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.contains("/novel/player/multi_video_model/player/v1?"))
                return new Api.Reply(200, "");
            if (call.url.contains("/novel/player/video_model/v1/?")) return modelReply();
            throw new AssertionError("Unexpected route " + call.url);
        });
        Api api = api(transport, signer, new Api.Credentials("sessionid=fixture", "token-fixture"),
                (url, headers, body) -> {
                    legacySignatures[0]++;
                    headers.put("X-Legacy-Signed", "1");
                });
        JSONObject response = api.videoModel(VID);
        assertNotNull(Api.findVideoModel(response, VID));
        assertEquals(2, transport.calls.size());
        assertEquals(0, signer.calls);
        Call first = transport.calls.get(0);
        Call second = transport.calls.get(1);
        assertTrue(first.url.contains("/novel/player/multi_video_model/player/v1?"));
        assertEquals("gzip", first.headers.get("content-encoding"));
        assertTrue(second.url.contains("/novel/player/video_model/v1/?"));
        assertEquals("gzip", second.headers.get("content-encoding"));
        assertEquals("1", second.headers.get("X-Legacy-Signed"));
        assertEquals("sessionid=fixture; install_id=" + IID, second.headers.get("cookie"));
        assertEquals("token-fixture", second.headers.get("x-tt-token"));
        assertEquals(2, legacySignatures[0]);
        JSONObject firstBody = new JSONObject(new String(gunzip(first.body), StandardCharsets.UTF_8));
        assertEquals("player", firstBody.getString("dr_scene"));
        assertEquals("1004", firstBody.getJSONObject("mixed_video_id_map").keys().next());
        JSONObject secondBody = new JSONObject(new String(gunzip(second.body), StandardCharsets.UTF_8));
        assertEquals(VID, secondBody.getString("video_id"));
        assertEquals(1004, secondBody.getInt("content_type"));
    }

    @Test public void singleRouteAndVideoTabRetryRemainAvailableAfterEmptyResponses() throws Exception {
        RecordingSigner signer = new RecordingSigner();
        int[] videoTabCalls = {0};
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.contains("/multi_video_model/player/v1?")) return new Api.Reply(200, "");
            if (call.url.contains("/novel/player/video_model/v1/?")) return new Api.Reply(200, "");
            if (call.url.contains("/reading/bookapi/video_tab/video_model/v1/")) {
                videoTabCalls[0]++;
                return videoTabCalls[0] == 1 ? new Api.Reply(200, "") : modelReply();
            }
            throw new AssertionError("Unexpected route " + call.url);
        });
        Api api = api(transport, signer, Api.Credentials.EMPTY, (url, headers, body) -> { });
        JSONObject response = api.videoModel(VID);
        assertNotNull(Api.findVideoModel(response, VID));
        assertEquals(4, transport.calls.size());
        assertEquals(2, videoTabCalls[0]);
        assertEquals("POST", transport.calls.get(0).method);
        assertEquals("POST", transport.calls.get(1).method);
        assertEquals("GET", transport.calls.get(2).method);
        assertEquals("GET", transport.calls.get(3).method);
        JSONObject single = new JSONObject(new String(gunzip(transport.calls.get(1).body),
                StandardCharsets.UTF_8));
        assertEquals(VID, single.getString("video_id"));
        assertEquals(1004, single.getInt("content_type"));
        assertEquals(3, single.getJSONObject("biz_param").getInt("video_platform"));
        assertEquals("", single.getJSONObject("biz_param").getString("from_video_id"));
        assertEquals(1, single.getJSONObject("biz_param").getInt("source"));
        assertTrue(transport.calls.get(2).url.contains("video_id=" + VID));
    }

    @Test public void cancellationBeforeAndDuringRequestStopsAllFallback() throws Exception {
        RecordingSigner signer = new RecordingSigner();
        FakeTransport unused = new FakeTransport(call -> { throw new AssertionError("Must not send"); });
        Api api = api(unused, signer, Api.Credentials.EMPTY, (url, headers, body) -> { });
        Thread.currentThread().interrupt();
        try {
            api.videoModel(VID);
            fail("Cancelled caller must not start a request");
        } catch (InterruptedIOException cancelled) {
            assertEquals("播放请求已取消", cancelled.getMessage());
        } finally {
            Thread.interrupted();
        }
        assertEquals(0, unused.calls.size());
        assertEquals(0, signer.calls);

        FakeTransport interrupted = new FakeTransport(call -> {
            Thread.currentThread().interrupt();
            throw new IOException("socket interrupted");
        });
        int[] signed = {0};
        Api running = api(interrupted, new RecordingSigner(), Api.Credentials.EMPTY,
                (url, headers, body) -> signed[0]++);
        try {
            running.videoModel(VID);
            fail("Interrupted transport must cancel");
        } catch (InterruptedIOException cancelled) {
            assertEquals("播放请求已取消", cancelled.getMessage());
        } finally {
            Thread.interrupted();
        }
        assertEquals(1, interrupted.calls.size());
        assertEquals(1, signed[0]);
        assertTrue(interrupted.calls.get(0).url
                .contains("/novel/player/multi_video_model/player/v1?"));
    }

    @Test public void authenticationAndRestrictionCodesPropagateWithoutFallback() throws Exception {
        Object[] authCases = {
                new Api.Reply(401, ""), new Api.Reply(403, "forbidden"),
                new Api.Reply(200, "{\"code\":401}"), new Api.Reply(200, "{\"code\":403}"),
                new Api.Reply(200, "{\"code\":8}"), new Api.Reply(200, "{\"code\":1001}"),
                new Api.Reply(200, "{\"Code\":403}")
        };
        for (Object input : authCases) {
            Api.Reply reply = (Api.Reply) input;
            FakeTransport transport = new FakeTransport(call -> reply);
            int[] signed = {0};
            Api api = api(transport, new RecordingSigner(), Api.Credentials.EMPTY,
                    (url, headers, body) -> signed[0]++);
            try {
                api.videoModel(VID);
                fail("Authentication response must propagate");
            } catch (IOException error) {
                assertEquals("手机登录态已失效，请重新登录后播放", error.getMessage());
            }
            assertEquals(1, transport.calls.size());
            assertEquals(1, signed[0]);
        }
        for (int code : new int[]{110001, 100001, 100002}) {
            FakeTransport transport = new FakeTransport(call ->
                    new Api.Reply(200, "{\"code\":" + code + "}"));
            int[] signed = {0};
            Api api = api(transport, new RecordingSigner(), Api.Credentials.EMPTY,
                    (url, headers, body) -> signed[0]++);
            try {
                api.videoModel(VID);
                fail("Restricted response must propagate");
            } catch (IOException error) {
                assertEquals("手机播放暂时受限，请稍后重试", error.getMessage());
            }
            assertEquals(1, transport.calls.size());
            assertEquals(1, signed[0]);
        }
    }

    @Test public void tamperedSignerResultsNeverReachTransportAndSurfaceAsSigningFailure() throws Exception {
        List<ResultMutation> mutations = Arrays.asList(
                (url, headers) -> url.replace("_rticket=1800000000003", "_rticket=1800000000004"),
                (url, headers) -> url.replace("ts=1800000000", "ts=1800000001"),
                (url, headers) -> swapFirstTwoQueryPairs(url),
                (url, headers) -> {
                    headers.put("x-ss-stub", "00000000000000000000000000000000");
                    return url;
                },
                (url, headers) -> {
                    headers.remove("x-medusa");
                    return url;
                },
                (url, headers) -> {
                    headers.put("x-argus", base64(littleEndian(1800000001L)));
                    return url;
                },
                (url, headers) -> {
                    headers.put("x-argus", addNonCanonicalPaddingBits(headers.get("x-argus")));
                    return url;
                });
        for (ResultMutation mutation : mutations) {
            RecordingSigner signer = new RecordingSigner();
            PlaybackV5.Result valid = validResult(PlaybackV5.BASE_URL,
                    PlaybackV5.query(IDENTITY), BODY.getBytes(StandardCharsets.UTF_8), NOW, NOW + 3);
            signer.resultOverride = mutate(valid, mutation);
            try {
                PlaybackV5.signAndVerify(signer, IDENTITY, "", "", NOW,
                        BODY.getBytes(StandardCharsets.UTF_8));
                fail("Tampered signing result must be rejected");
            } catch (PlaybackV5.SigningException error) {
                assertEquals("VERIFY", error.code());
            }
        }
    }

    @Test public void invalidSignerInputsAndRuntimeFailuresUseFixedCodes() throws Exception {
        PlaybackV5.Signer failing = (baseUrl, query, body, now, deviceId) -> {
            throw new IllegalStateException("fixture-private-random");
        };
        try {
            PlaybackV5.signAndVerify(failing, IDENTITY, "", "", NOW, BODY.getBytes(StandardCharsets.UTF_8));
            fail("Runtime failure must become a fixed signing error");
        } catch (PlaybackV5.SigningException error) {
            assertEquals("SIGN", error.code());
            assertFalse(error.getMessage().contains("fixture-private"));
        }
        try {
            PlaybackV5.signAndVerify(new RecordingSigner(), new String[]{"", IID, CDID}, "", "",
                    NOW, BODY.getBytes(StandardCharsets.UTF_8));
            fail("Missing identity must fail before signing");
        } catch (PlaybackV5.SigningException error) {
            assertEquals("REQUEST", error.code());
        }
    }

    @Test public void queryEncodingMatchesThePortableSignerForTildeAsteriskAndSpace() throws Exception {
        List<PlaybackV5.Query> query = Arrays.asList(
                new PlaybackV5.Query("resolution", "1280*2772"),
                new PlaybackV5.Query("cdid", "opaque~value"));
        assertEquals("resolution=1280*2772&cdid=opaque~value",
                PlaybackV5.encodeQuery(query));
        List<PlaybackV5.Query> spaced = Collections.singletonList(
                new PlaybackV5.Query("q", "hello world+plus"));
        assertEquals("q=hello%20world%2Bplus", PlaybackV5.encodeQuery(spaced));
    }

    @Test public void productionV5SignerIsProcessWideAndCounterAdvances() throws Exception {
        PlaybackV5.Signer first = Api.productionV5Signer();
        PlaybackV5.Signer second = Api.productionV5Signer();
        assertSame(first, second);
        PortableV5Signer portable = Api.productionPortableV5Signer();
        assertSame(portable, Api.productionPortableV5Signer());

        Field sequenceField = PortableV5Signer.class.getDeclaredField("sequence");
        sequenceField.setAccessible(true);
        AtomicInteger sequence = (AtomicInteger) sequenceField.get(portable);
        int before = sequence.get();
        List<PlaybackV5.Query> query = PlaybackV5.query(IDENTITY);
        byte[] body = PlaybackV5.body(VID);
        PlaybackV5.Result one = first.sign(
                PlaybackV5.BASE_URL, query, body, NOW, DEVICE);
        int afterOne = sequence.get();
        PlaybackV5.Result two = second.sign(
                PlaybackV5.BASE_URL, query, body, NOW, DEVICE);
        int afterTwo = sequence.get();

        assertEquals(before + 1, afterOne);
        assertEquals(afterOne + 1, afterTwo);
        assertNotEquals(one.headers.get("x-medusa"), two.headers.get("x-medusa"));
        PlaybackV5.Request verified = PlaybackV5.verify(
                two, query, Collections.<String, String>emptyMap(), body, NOW);
        assertTrue(verified.requestTicketMillis >= NOW);
        assertTrue(verified.requestTicketMillis <= NOW + 1023L);
    }

    @Test public void base64ValidationRequiresCanonicalPaddingAndZeroPadBits() {
        assertArrayEquals(new byte[]{0}, PlaybackV5.decodeBase64("AA=="));
        assertArrayEquals(new byte[]{0, 1}, PlaybackV5.decodeBase64("AAE="));
        assertArrayEquals(new byte[]{0, 0, 0}, PlaybackV5.decodeBase64("AAAA"));
        assertArrayEquals(new byte[]{(byte) 0xfb, (byte) 0xff},
                PlaybackV5.decodeBase64("+/8="));

        String[] invalid = {
                "", "AA=", "AAA", "AA===", "AAA==", "A===", "====",
                "AA=A", "AB=C", "AAAA=A==", "AB==", "AAB=",
                "AA==\n", "AA-_", "AA%3D", "====="
        };
        for (String value : invalid) {
            assertNull(value, PlaybackV5.decodeBase64(value));
        }
    }

    @Test public void identityAndVideoIdsRejectLeadingZerosAndOverlongValues() {
        String[] badIds = {
                null, "", "0123456789012345", "123456789",
                repeat("1", 25), "123456789012345a"
        };
        for (int slot = 0; slot < 2; slot++) {
            for (String bad : badIds) {
                String[] identity = IDENTITY.clone();
                identity[slot] = bad;
                try {
                    PlaybackV5.query(identity);
                    fail("accepted invalid identity at slot " + slot + ": " + bad);
                } catch (IllegalArgumentException expected) {
                    // expected
                }
            }
        }
        for (String badCdid : new String[]{"", "bad cdid", "bad\ncdid", repeat("c", 129)}) {
            try {
                PlaybackV5.query(new String[]{DEVICE, IID, badCdid});
                fail("accepted invalid cdid: " + badCdid);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
        assertEquals(DeviceRegistration.profile(null).size() + 3, PlaybackV5.query(
                new String[]{repeat("1", 10), repeat("2", 10), "c"}).size());
        PlaybackV5.query(new String[]{repeat("1", 24), repeat("2", 24), repeat("c", 128)});

        PlaybackV5.rawMultiBody(VID);
        PlaybackV5.rawMultiBody(repeat("1", 30));
        for (String badVid : new String[]{
                null, "", "0", "0123456789", "123abc", "-1", repeat("1", 31)}) {
            try {
                PlaybackV5.rawMultiBody(badVid);
                fail("accepted invalid video id: " + badVid);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
    }

    @Test public void videoModelRejectsInvalidVideoIdBeforeIdentityOrTransport() throws Exception {
        int[] committedCalls = {0};
        int[] signerCalls = {0};
        FakeTransport unused = new FakeTransport(call -> {
            throw new AssertionError("Invalid video id must not reach transport");
        });
        Api api = new Api(unused,
                (baseUrl, query, body, nowMillis, deviceId) -> {
                    signerCalls[0]++;
                    throw new AssertionError("Invalid video id must not reach signer");
                },
                () -> IDENTITY.clone(),
                () -> {
                    committedCalls[0]++;
                    return IDENTITY.clone();
                },
                () -> Api.Credentials.EMPTY,
                (url, headers, body) -> { },
                () -> NOW);
        for (String invalid : new String[]{
                null, "", "0", "0123456789", "123abc", repeat("1", 31)}) {
            try {
                api.videoModel(invalid);
                fail("accepted invalid video id: " + invalid);
            } catch (IOException error) {
                assertEquals("分集编号无效", error.getMessage());
            }
        }
        assertEquals(0, committedCalls[0]);
        assertEquals(0, signerCalls[0]);
        assertEquals(0, unused.calls.size());
    }

    @Test public void verifyRequiresExactRawPathAndCanonicalAuthority() throws Exception {
        List<PlaybackV5.Query> query = PlaybackV5.query(IDENTITY);
        byte[] body = BODY.getBytes(StandardCharsets.UTF_8);
        PlaybackV5.Result valid = validResult(
                PlaybackV5.BASE_URL, query, body, NOW, NOW + 3);
        String[] invalidUrls = {
                valid.finalUrl.replace(PlaybackV5.PATH,
                        "/novel/player/multi_video_model/v1%2F"),
                valid.finalUrl.replace(PlaybackV5.PATH,
                        "/novel/player/multi_video_model/v%31/"),
                valid.finalUrl.replace("https://", "http://"),
                valid.finalUrl.replace("https://", "https://user@"),
                valid.finalUrl.replace("api5-normal-sinfonlineb.fqnovel.com",
                        "api5-normal-sinfonlineb.fqnovel.com.")
        };
        for (String url : invalidUrls) {
            assertVerifyRejected(
                    new PlaybackV5.Result(url, valid.headers), query, body, NOW);
        }
        String canonicalPort = valid.finalUrl.replace(
                "https://api5-normal-sinfonlineb.fqnovel.com",
                "https://api5-normal-sinfonlineb.fqnovel.com:443");
        assertEquals(NOW + 3, PlaybackV5.verify(
                new PlaybackV5.Result(canonicalPort, valid.headers),
                query, Collections.<String, String>emptyMap(), body, NOW)
                .requestTicketMillis);
    }

    @Test public void verifyRejectsNonCanonicalTimeAndOutOfRangeTickets() throws Exception {
        List<PlaybackV5.Query> query = PlaybackV5.query(IDENTITY);
        byte[] body = BODY.getBytes(StandardCharsets.UTF_8);
        PlaybackV5.Result valid = validResult(
                PlaybackV5.BASE_URL, query, body, NOW, NOW + 3);
        String ticketText = Long.toString(NOW + 3);
        String epochText = Long.toString(NOW / 1000L);
        PlaybackV5.Result leadingTicket = new PlaybackV5.Result(
                valid.finalUrl.replace("&_rticket=" + ticketText,
                        "&_rticket=0" + ticketText), valid.headers);
        PlaybackV5.Result leadingEpoch = new PlaybackV5.Result(
                valid.finalUrl.replace("&ts=" + epochText,
                        "&ts=0" + epochText), valid.headers);
        assertVerifyRejected(leadingTicket, query, body, NOW);
        assertVerifyRejected(leadingEpoch, query, body, NOW);

        for (long ticket : new long[]{NOW - 1, NOW + 1024}) {
            assertVerifyRejected(validResult(PlaybackV5.BASE_URL, query, body, NOW, ticket),
                    query, body, NOW);
        }
        PlaybackV5.Result boundary = validResult(
                PlaybackV5.BASE_URL, query, body, NOW, NOW + 1023);
        assertEquals(NOW + 1023, PlaybackV5.verify(
                boundary, query, Collections.<String, String>emptyMap(), body, NOW)
                .requestTicketMillis);
    }

    /** Keeps the standalone portable adapter working for callers outside Api. */
    @Test public void portableSignerAdapterStillProducesVerifiedRequests() throws Exception {
        PortableV5Signer.RandomSource fixed = new PortableV5Signer.RandomSource() {
            @Override public void nextBytes(byte[] target) { Arrays.fill(target, (byte) 0x42); }
            @Override public double nextDouble() { return 0.5d; }
        };
        PortableV5Signer signer = new PortableV5Signer(fixed);
        PlaybackV5.Request request = PlaybackV5.signAndVerify(
                Api.portableV5Signer(signer), IDENTITY, "", "", NOW,
                BODY.getBytes(StandardCharsets.UTF_8));
        assertEquals(PlaybackV5.BASE_URL, request.url.substring(0, request.url.indexOf('?')));
        assertArrayEquals(BODY.getBytes(StandardCharsets.UTF_8), request.body);
        assertTrue(request.url.contains("version_code=74732"));
        assertEquals(String.valueOf(NOW / 1000L), request.headers.get("x-khronos"));
        // 7.4.7.32 画像的 query 摘要命中 selector 偏移 1。
        assertEquals(String.valueOf(NOW + 1), request.headers.get("x-ss-req-ticket"));
        assertTrue(request.url.contains("_rticket=" + (NOW + 1)));
        assertEquals(8, request.headers.get("x-ladon").length());
        assertEquals(8, request.headers.get("x-argus").length());
        assertEquals(52, request.headers.get("x-gorgon").length());
        assertEquals(48, request.headers.get("x-helios").length());
        assertEquals(268, request.headers.get("x-medusa").length());
        assertEquals(ContentBody.digest(BODY.getBytes(StandardCharsets.UTF_8)),
                request.headers.get("x-ss-stub"));
        assertEquals("install_id=" + IID, request.headers.get("cookie"));
    }

    @Test public void searchPinsCommittedIdentityAcrossMobileAndVerificationDetails() throws Exception {
        final String[] legacy = {"9999000000000001", "9999000000000002",
                "legacy-cdid", "legacy-normal", "legacy-cold"};
        final int[] activeCalls = {0}, committedCalls = {0};
        Api.IdentitySource active = () -> { activeCalls[0]++; return legacy.clone(); };
        Api.CommittedIdentitySource committed = () -> {
            committedCalls[0]++; return IDENTITY.clone();
        };
        String detail = new JSONObject().put("code", 0).put("data", new JSONObject()
                .put("12345678", new JSONObject().put("video_data", new JSONObject()
                        .put("series_id", "12345678").put("series_title", "确认作品")
                        .put("total_episode", 23)))).toString();
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.contains("/reading/bookapi/search/tab/v"))
                return new Api.Reply(200, "");
            if (call.url.contains("/novel/player/multi_video_detail/v1/"))
                return new Api.Reply(200, detail);
            throw new AssertionError("Unexpected route " + call.url);
        });
        SearchFallback.Website website = new SearchFallback.Website() {
            @Override public List<Api.Series> load(String query) {
                Api.Series series = new Api.Series();
                series.seriesId = "12345678";
                series.title = "候选作品";
                return Collections.singletonList(series);
            }
        };
        Api api = new Api(transport, new RecordingSigner(), active, committed,
                () -> Api.Credentials.EMPTY, (url, headers, body) -> { }, () -> NOW);
        JSONObject response = api.search("测试", website);
        SearchProtocol.Page page = SearchProtocol.page(response);
        assertEquals("official-web", response.optString("_tv_search_source"));
        assertEquals(1, page.items.size());
        assertEquals("确认作品", page.items.get(0).title);
        assertEquals(2, transport.calls.size());
        for (Call call : transport.calls) {
            assertTrue(call.url, call.url.contains("device_id=" + DEVICE));
            assertTrue(call.url, call.url.contains("iid=" + IID));
            assertTrue(call.url, call.url.contains("cdid=" + encode(CDID)));
            assertFalse(call.url, call.url.contains("9999000000000001"));
            assertEquals(DeviceRegistration.userAgent(null),
                    call.headers.get("user-agent"));
        }
        assertEquals("GET", transport.calls.get(0).method);
        assertEquals("POST", transport.calls.get(1).method);
        assertEquals(1, committedCalls[0]);
        assertEquals("Search must not use the active legacy identity", 0, activeCalls[0]);
    }

    @Test public void searchIdentityNotReadyNeverCallsMobileOrWebsite() throws Exception {
        final String[] legacy = {"9999000000000001", "9999000000000002",
                "legacy-cdid", "legacy-normal", "legacy-cold"};
        DeviceIdentity.IdentityNotReadyException pending =
                new DeviceIdentity.IdentityNotReadyException("PENDING_REGISTER");
        FakeTransport transport = new FakeTransport(call -> {
            throw new AssertionError("No request may start while identity is not committed");
        });
        SearchFallback.Website website = new SearchFallback.Website() {
            @Override public List<Api.Series> load(String query) {
                throw new AssertionError("Website fallback must not mask identity readiness");
            }
        };
        Api api = new Api(transport, new RecordingSigner(), () -> legacy.clone(),
                () -> { throw pending; }, () -> Api.Credentials.EMPTY,
                (url, headers, body) -> { }, () -> NOW);
        try {
            api.search("测试", website);
            fail("Uncommitted search identity must not fall back to legacy or website");
        } catch (DeviceIdentity.IdentityNotReadyException actual) {
            assertSame(pending, actual);
            assertEquals("设备身份初始化中，请重试", actual.getMessage());
            assertEquals("PENDING_REGISTER", actual.reason());
        }
        assertEquals(0, transport.calls.size());
    }

    @Test public void videoModelPinsOneCommittedSnapshotAcrossEveryFallbackRoute() throws Exception {
        final String[] legacy = {"9999000000000001", "9999000000000002",
                "legacy-cdid", "legacy-normal", "legacy-cold"};
        final int[] activeCalls = {0}, committedCalls = {0};
        Api.IdentitySource active = () -> { activeCalls[0]++; return legacy.clone(); };
        Api.CommittedIdentitySource committed = () -> {
            committedCalls[0]++; return IDENTITY.clone();
        };
        FakeTransport transport = new FakeTransport(call -> {
            if (call.url.contains("/multi_video_model/player/v1?")) return new Api.Reply(200, "");
            if (call.url.contains("/novel/player/video_model/v1/?")) return new Api.Reply(200, "");
            if (call.url.contains("/reading/bookapi/video_tab/video_model/v1/"))
                return modelReply();
            throw new AssertionError("Unexpected route " + call.url);
        });
        RecordingSigner signer = new RecordingSigner();
        int[] nativeCalls = {0};
        Api api = new Api(transport, signer, active, committed, () -> Api.Credentials.EMPTY,
                (url, headers, body) -> nativeCalls[0]++, () -> NOW);
        JSONObject response = api.videoModel(VID);
        assertNotNull(Api.findVideoModel(response, VID));
        assertEquals(3, transport.calls.size());
        assertEquals(3, nativeCalls[0]);
        assertEquals(0, signer.calls);
        for (Call call : transport.calls) {
            assertTrue(call.url, call.url.contains("device_id=" + DEVICE));
            assertTrue(call.url, call.url.contains("iid=" + IID));
            assertFalse(call.url, call.url.contains("9999000000000001"));
            assertFalse(call.url, call.url.contains("9999000000000002"));
        }
        assertEquals(1, committedCalls[0]);
        assertEquals("Playback fallback must stay on committed identity", 0, activeCalls[0]);
    }

    @Test public void videoModelIdentityNotReadyShortCircuitsBeforeAnyRouteOrSigner() throws Exception {
        final String[] legacy = {"9999000000000001", "9999000000000002",
                "legacy-cdid", "legacy-normal", "legacy-cold"};
        final int[] activeCalls = {0}, legacySignerCalls = {0};
        DeviceIdentity.IdentityNotReadyException pending =
                new DeviceIdentity.IdentityNotReadyException("LEGACY_VALIDATE");
        FakeTransport transport = new FakeTransport(call -> {
            throw new AssertionError("No playback route may run with uncommitted identity");
        });
        RecordingSigner v5 = new RecordingSigner();
        Api api = new Api(transport, v5, () -> { activeCalls[0]++; return legacy.clone(); },
                () -> { throw pending; }, () -> Api.Credentials.EMPTY,
                (url, headers, body) -> legacySignerCalls[0]++, () -> NOW);
        try {
            api.videoModel(VID);
            fail("Uncommitted playback identity must short-circuit");
        } catch (DeviceIdentity.IdentityNotReadyException actual) {
            assertSame(pending, actual);
            assertEquals("LEGACY_VALIDATE", actual.reason());
        }
        assertEquals(0, transport.calls.size());
        assertEquals(0, v5.calls);
        assertEquals(0, legacySignerCalls[0]);
        assertEquals(0, activeCalls[0]);
    }

    @Test public void nonPlaybackDetailKeepsActiveLegacyIdentityDuringMigration() throws Exception {
        final String[] legacy = {"9999000000000001", "9999000000000002",
                "legacy-cdid", "legacy-normal", "legacy-cold"};
        final int[] committedCalls = {0};
        FakeTransport transport = new FakeTransport(call ->
                new Api.Reply(200, "{\"code\":0,\"data\":{}}"));
        Api api = new Api(transport, new RecordingSigner(),
                () -> legacy.clone(),
                () -> {
                    committedCalls[0]++;
                    throw new DeviceIdentity.IdentityNotReadyException("PENDING_REGISTER");
                }, () -> Api.Credentials.EMPTY, (url, headers, body) -> { }, () -> NOW);
        assertNotNull(api.episodes("12345678"));
        assertEquals(1, transport.calls.size());
        assertTrue(transport.calls.get(0).url.contains("device_id=" + legacy[0]));
        assertTrue(transport.calls.get(0).url.contains("iid=" + legacy[1]));
        assertEquals("Details remain on active identity during migration", 0, committedCalls[0]);
    }

    private static String encode(String value) {
        try { return java.net.URLEncoder.encode(value, "UTF-8"); }
        catch (Exception error) { throw new AssertionError(error); }
    }

    private static Api.Reply oneTrackReply() {
        try {
            JSONObject model = new JSONObject().put("video_list", new org.json.JSONArray()
                    .put(new JSONObject().put("main_url", "https://cdn.example/one.mp4")));
            JSONObject response = new JSONObject().put("code", 0).put("data",
                    new JSONObject().put("video_model", model));
            return new Api.Reply(200, response.toString());
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static Api api(FakeTransport transport, PlaybackV5.Signer signer,
                           Api.Credentials credentials, cn.hongguo.tv.net.Http.Signer legacySigner) {
        return new Api(transport, signer, () -> IDENTITY.clone(), () -> credentials,
                legacySigner, () -> NOW);
    }

    private static List<String> expectedQueryKeys() {
        List<String> keys = new ArrayList<>(DeviceRegistration.profile(null).keySet());
        keys.remove("manifest_version_code");
        keys.add("device_id");
        keys.add("iid");
        keys.add("cdid");
        keys.add("manifest_version_code");
        keys.add("_rticket");
        return Collections.unmodifiableList(keys);
    }

    private static List<String> urlQueryKeys(String url) {
        List<String> keys = new ArrayList<>();
        String query = url.substring(url.indexOf('?') + 1);
        for (String pair : query.split("&")) {
            int equals = pair.indexOf('=');
            keys.add(equals < 0 ? pair : pair.substring(0, equals));
        }
        return keys;
    }

    private static Api.Reply modelReply() {
        try {
            JSONObject model = new JSONObject()
                    .put("video_id", VID)
                    .put("video_list", new org.json.JSONArray()
                            .put(new JSONObject().put("main_url", "https://cdn.example/v1.mp4"))
                            .put(new JSONObject().put("main_url", "https://cdn.example/v2.mp4")));
            JSONObject response = new JSONObject().put("code", 0).put("data",
                    new JSONObject().put("1004", new JSONObject().put(VID,
                            new JSONObject().put("video_model", model.toString()))));
            return new Api.Reply(200, response.toString());
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private static String expectedUrl(List<PlaybackV5.Query> query, long now, long ticket) throws Exception {
        return PlaybackV5.BASE_URL + "?" + PlaybackV5.encodeQuery(query)
                + "&ts=" + (now / 1000L) + "&_rticket=" + ticket;
    }

    private static byte[] gunzip(byte[] input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(input))) {
            byte[] block = new byte[512];
            int count;
            while ((count = gzip.read(block)) != -1) out.write(block, 0, count);
        }
        return out.toByteArray();
    }

    private static String base64(byte[] bytes) { return Base64.getEncoder().encodeToString(bytes); }

    private static byte[] littleEndian(long value) {
        return new byte[]{(byte) value, (byte) (value >>> 8), (byte) (value >>> 16),
                (byte) (value >>> 24)};
    }

    private static byte[] bigEndian(long value) {
        return new byte[]{(byte) (value >>> 24), (byte) (value >>> 16),
                (byte) (value >>> 8), (byte) value};
    }

    private static String repeat(String value, int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) out.append(value);
        return out.toString();
    }

    private static String addNonCanonicalPaddingBits(String encoded) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        char[] chars = encoded.toCharArray();
        int last = chars.length - 1;
        int at;
        if (last >= 1 && chars[last] == '=' && chars[last - 1] == '=') {
            at = last - 2;
        } else if (last >= 0 && chars[last] == '=') {
            at = last - 1;
        } else {
            throw new AssertionError("not padded base64: " + encoded);
        }
        if (at < 0) throw new AssertionError("not padded base64: " + encoded);
        int index = alphabet.indexOf(chars[at]);
        if (index < 0 || index + 1 >= alphabet.length()) {
            throw new AssertionError("not padded base64: " + encoded);
        }
        chars[at] = alphabet.charAt(index + 1);
        return new String(chars);
    }

    private static void assertVerifyRejected(PlaybackV5.Result result,
                                             List<PlaybackV5.Query> query,
                                             byte[] body, long now) {
        try {
            PlaybackV5.verify(result, query,
                    Collections.<String, String>emptyMap(), body, now);
            fail("accepted unverified result " + result.finalUrl);
        } catch (PlaybackV5.SigningException error) {
            assertEquals("VERIFY", error.code());
        }
    }

    private static String swapFirstTwoQueryPairs(String url) {
        int q = url.indexOf('?');
        String base = url.substring(0, q), query = url.substring(q + 1);
        String[] parts = query.split("&");
        String first = parts[0];
        parts[0] = parts[1];
        parts[1] = first;
        StringBuilder out = new StringBuilder(base).append('?');
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) out.append('&');
            out.append(parts[i]);
        }
        return out.toString();
    }

    private interface ResultMutation {
        String mutate(String url, Map<String, String> headers);
    }

    private static PlaybackV5.Result mutate(PlaybackV5.Result original, ResultMutation mutation) {
        Map<String, String> headers = new LinkedHashMap<>(original.headers);
        String url = mutation.mutate(urlCopy(original.finalUrl), headers);
        return new PlaybackV5.Result(url, headers);
    }

    private static String urlCopy(String value) { return new String(value.toCharArray()); }

    private static final class RecordingSigner implements PlaybackV5.Signer {
        int calls;
        String baseUrl;
        List<PlaybackV5.Query> query;
        byte[] body;
        long nowMillis;
        String deviceId;
        PlaybackV5.Result result;
        PlaybackV5.Result resultOverride;

        @Override public PlaybackV5.Result sign(String baseUrl, List<PlaybackV5.Query> orderedQuery,
                                                byte[] body, long nowMillis, String deviceId) throws IOException {
            calls++;
            this.baseUrl = baseUrl;
            this.query = new ArrayList<>(orderedQuery);
            this.body = body.clone();
            this.nowMillis = nowMillis;
            this.deviceId = deviceId;
            result = validResult(baseUrl, orderedQuery, body, nowMillis, nowMillis + 3);
            return resultOverride != null ? resultOverride : result;
        }

        List<String> queryNames() {
            List<String> names = new ArrayList<>();
            for (PlaybackV5.Query pair : query) names.add(pair.name);
            return names;
        }

        String queryValue(String name) {
            for (PlaybackV5.Query pair : query) if (pair.name.equals(name)) return pair.value;
            return null;
        }
    }

    private static PlaybackV5.Result validResult(String baseUrl, List<PlaybackV5.Query> query,
                                                 byte[] body, long now, long ticket) throws IOException {
        long epoch = now / 1000L;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-khronos", Long.toString(epoch));
        headers.put("x-ladon", base64(bigEndian(epoch)));
        headers.put("x-argus", base64(littleEndian(epoch)));
        headers.put("x-helios", base64(new byte[36]));
        headers.put("x-gorgon", repeat("ab", 26));
        headers.put("x-medusa", base64(new byte[120]));
        headers.put("x-ss-stub", ContentBody.digest(body));
        headers.put("x-ss-req-ticket", Long.toString(ticket));
        return new PlaybackV5.Result(baseUrl + "?" + PlaybackV5.encodeQuery(query)
                + "&ts=" + epoch + "&_rticket=" + ticket, headers);
    }

    private static final class Call {
        final String method;
        final String url;
        final Map<String, String> headers;
        final byte[] body;
        final cn.hongguo.tv.net.Http.Signer legacySigner;

        Call(String method, String url, Map<String, String> headers, byte[] body,
             cn.hongguo.tv.net.Http.Signer legacySigner) {
            this.method = method;
            this.url = url;
            this.headers = new LinkedHashMap<>(headers);
            this.body = body == null ? null : body.clone();
            this.legacySigner = legacySigner;
        }
    }

    private interface Responder { Api.Reply respond(Call call) throws IOException; }

    private static final class FakeTransport implements Api.Transport {
        final List<Call> calls = new ArrayList<>();
        final Responder responder;

        FakeTransport(Responder responder) { this.responder = responder; }

        @Override public Api.Reply get(String url, Map<String, String> headers,
                                       cn.hongguo.tv.net.Http.Signer signer) throws IOException {
            if (signer != null) signer.sign(url, headers, null);
            Call call = new Call("GET", url, headers, null, signer);
            calls.add(call);
            return responder.respond(call);
        }

        @Override public Api.Reply post(String url, Map<String, String> headers, byte[] body,
                                        cn.hongguo.tv.net.Http.Signer signer) throws IOException {
            if (signer != null) signer.sign(url, headers, body);
            Call call = new Call("POST", url, headers, body, signer);
            calls.add(call);
            return responder.respond(call);
        }
    }
}
