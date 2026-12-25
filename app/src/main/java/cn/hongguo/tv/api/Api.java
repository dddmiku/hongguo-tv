package cn.hongguo.tv.api;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InterruptedIOException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import cn.hongguo.tv.net.Http;
import cn.hongguo.tv.sign.PortableV5Signer;
import cn.hongguo.tv.sign.RequestSigner;

/**
 * 内容接口客户端。
 *
 * 关键事实（2026-10-20 实测确认）：
 *   1. video_model / search 这两个接口**必须签名**，免签返回空 body。
 *   2. video_model 不带 need_all_video_definition=1 时只返回 1 档
 *      （恒为 720p bytevc2，本地解不了 bv2C 盒 → 整集播不了）。
 *      带上才返回全部档位，其中 1080p 是 bytevc1(H.265)，可正常解码。
 *   3. 搜索接口要求 iid（且不能同时带 device_id），否则 100103 PARAM_INVALID。
 */
public final class Api {

    private static final String TAG = "HgApi";
    private static final String HOST = "https://api5-normal-sinfonlinea.fqnovel.com";
    private static final String V5_PATH = PlaybackV5.PATH;
    private static final String PLAYER_BUCKET_PATH = "/novel/player/multi_video_model/player/v1";
    private static final String SINGLE_MODEL_PATH = "/novel/player/video_model/v1/";
    private final RequestSigner signer;
    private final Http.Signer signerAdapter;
    private final Transport transport;
    private final PlaybackV5.Signer v5Signer;
    private final IdentitySource identitySource;
    private final CommittedIdentitySource committedIdentitySource;
    private final CredentialsSource credentialsSource;
    private final Clock clock;
    /** Non-null only for deterministic JVM tests; production reads the shared runtime. */
    private final PlaybackRouteConfig.Snapshot fixedRoutes;
    private final PlaybackRouteHealth routeHealth;
    private static volatile String identityValidationStage = "NOT_STARTED";
    private static volatile int identityValidationBusinessCode = -1;

    interface Transport {
        Reply get(String url, Map<String, String> headers, Http.Signer signer) throws IOException;
        Reply post(String url, Map<String, String> headers, byte[] body, Http.Signer signer) throws IOException;
    }

    static final class Reply {
        final int code;
        final String body;

        Reply(int code, String body) {
            this.code = code;
            this.body = body == null ? "" : body;
        }

        boolean ok() { return code >= 200 && code < 300 && !body.isEmpty(); }
    }

    static final class Credentials {
        final String cookie;
        final String token;

        Credentials(String cookie, String token) {
            this.cookie = cookie == null ? "" : cookie;
            this.token = token == null ? "" : token;
        }

        static final Credentials EMPTY = new Credentials("", "");
    }

    interface IdentitySource { String[] load() throws IOException; }
    interface CommittedIdentitySource { String[] load() throws IOException; }
    interface CredentialsSource { Credentials load(); }
    interface Clock { long nowMillis(); }

    /** Fixed diagnostics only; never exposes the candidate or response. */
    public static String identityValidationStage() { return identityValidationStage; }
    public static int identityValidationBusinessCode() { return identityValidationBusinessCode; }

    public Api(Context context) {
        this(context, null);
    }

    /** An anonymous, fixed candidate snapshot; never publishes or reads account credentials. */
    public Api(Context context, cn.hongguo.tv.account.DeviceIdentityMigration.Identity candidateIdentity) {
        final Context application = context.getApplicationContext();
        this.signer = new RequestSigner(application);
        this.signerAdapter = this::signInto;
        this.transport = new HttpTransport();
        this.v5Signer = productionV5Signer();
        this.identitySource = () -> candidateIdentity != null
                ? new String[]{candidateIdentity.deviceId(), candidateIdentity.installId(),
                candidateIdentity.cdid(), "", "", candidateIdentity.klinkEgdi()}
                : cn.hongguo.tv.account.DeviceIdentity.awaitReady(application);
        this.committedIdentitySource = () -> candidateIdentity != null
                ? new String[]{candidateIdentity.deviceId(), candidateIdentity.installId(),
                candidateIdentity.cdid(), "", "", candidateIdentity.klinkEgdi()}
                : cn.hongguo.tv.account.DeviceIdentity.awaitCommitted(application).tuple();
        this.credentialsSource = () -> {
            if (candidateIdentity != null) return Credentials.EMPTY;
            cn.hongguo.tv.account.Account account =
                    cn.hongguo.tv.account.Account.load(application);
            return new Credentials(account.cookie, account.token);
        };
        this.clock = System::currentTimeMillis;
        PlaybackRouteRuntime.initialize(application);
        this.fixedRoutes = null;
        PlaybackRouteHealth sharedHealth = PlaybackRouteRuntime.globalHealth();
        this.routeHealth = sharedHealth == null
                ? PlaybackRouteHealth.memory(this.clock::nowMillis) : sharedHealth;
    }

    /** Dependency-injected constructor for deterministic JVM tests. */
    Api(Transport transport, PlaybackV5.Signer v5Signer, IdentitySource identitySource,
        CredentialsSource credentialsSource, Http.Signer legacySigner, Clock clock) {
        this(transport, v5Signer, identitySource, identitySource == null ? null : identitySource::load,
                credentialsSource, legacySigner, clock);
    }

    /** Dependency-injected constructor with independent active/committed identity sources. */
    Api(Transport transport, PlaybackV5.Signer v5Signer, IdentitySource identitySource,
        CommittedIdentitySource committedIdentitySource, CredentialsSource credentialsSource,
        Http.Signer legacySigner, Clock clock) {
        this(transport, v5Signer, identitySource, committedIdentitySource, credentialsSource,
                legacySigner, clock, PlaybackRouteConfig.BUILTIN, memoryHealth(clock));
    }

    /** Test seam for a validated route snapshot and an isolated host-health table. */
    Api(Transport transport, PlaybackV5.Signer v5Signer, IdentitySource identitySource,
        CommittedIdentitySource committedIdentitySource, CredentialsSource credentialsSource,
        Http.Signer legacySigner, Clock clock, PlaybackRouteConfig.Snapshot routes,
        PlaybackRouteHealth routeHealth) {
        this.signer = null;
        this.signerAdapter = legacySigner;
        this.transport = transport;
        this.v5Signer = v5Signer;
        this.identitySource = identitySource;
        this.committedIdentitySource = committedIdentitySource;
        this.credentialsSource = credentialsSource;
        this.clock = clock;
        this.fixedRoutes = routes == null ? PlaybackRouteConfig.BUILTIN : routes;
        this.routeHealth = routeHealth == null ? memoryHealth(clock) : routeHealth;
    }

    private static PlaybackRouteHealth memoryHealth(Clock clock) {
        PlaybackRouteHealth.Clock source = clock == null
                ? System::currentTimeMillis : clock::nowMillis;
        return PlaybackRouteHealth.memory(source);
    }

    private PlaybackRouteConfig.Snapshot routes() {
        return fixedRoutes != null ? fixedRoutes : PlaybackRouteRuntime.currentSnapshot();
    }

    /** Request creation, not Activity construction, waits for background identity initialization. */
    private String[] requestIdentity() throws IOException {
        return identitySource.load();
    }

    private String[] requestCommittedIdentity() throws IOException {
        if (committedIdentitySource == null)
            throw new cn.hongguo.tv.account.DeviceIdentity.IdentityNotReadyException("NOT_COMMITTED");
        return committedIdentitySource.load();
    }

    private void signInto(String url, Map<String, String> headers, byte[] body) throws IOException {
        // The signed fallback URL may omit installation IDs. Still sign it
        // with this API instance's same request/candidate identity snapshot.
        headers.putAll(signer.sign(url, headers, body, requestIdentity()));
    }

    private static final class ProductionV5Signer {
        static final PortableV5Signer PORTABLE = new PortableV5Signer();
        static final PlaybackV5.Signer ADAPTER = portableV5Signer(PORTABLE);
    }

    /**
     * Production portable-v5 adapter backed by one process-wide signer so the
     * protocol counter advances across every Api/Activity instance.
     */
    static PlaybackV5.Signer productionV5Signer() {
        return ProductionV5Signer.ADAPTER;
    }

    /** Shared delegate behind {@link #productionV5Signer()}; package-visible for tests. */
    static PortableV5Signer productionPortableV5Signer() {
        return ProductionV5Signer.PORTABLE;
    }

    /** Narrow production adapter, also usable by deterministic golden-vector tests. */
    static PlaybackV5.Signer portableV5Signer(final PortableV5Signer signer) {
        if (signer == null) throw new IllegalArgumentException("signer");
        return new PlaybackV5.Signer() {
            @Override public PlaybackV5.Result sign(String baseUrl, List<PlaybackV5.Query> orderedQuery,
                                                    byte[] body, long nowMillis, String deviceId)
                    throws IOException {
                List<PortableV5Signer.QueryParam> params = new ArrayList<>(orderedQuery.size());
                for (PlaybackV5.Query query : orderedQuery)
                    params.add(new PortableV5Signer.QueryParam(query.name, query.value));
                PortableV5Signer.Result signed =
                        signer.sign(baseUrl, params, body, nowMillis, deviceId);
                return new PlaybackV5.Result(signed.url, signed.headers);
            }
        };
    }

    private static final class HttpTransport implements Transport {
        @Override public Reply get(String url, Map<String, String> headers, Http.Signer signer)
                throws IOException {
            Http.Response response = Http.get(url, headers, signer);
            return new Reply(response.code, response.body);
        }

        @Override public Reply post(String url, Map<String, String> headers, byte[] body,
                                    Http.Signer signer) throws IOException {
            Http.Response response = Http.post(url, headers, body, signer);
            return new Reply(response.code, response.body);
        }
    }

    /** Anonymous candidate validation; never switches the published identity or account. */
    public static boolean validateIdentity(Context context,
            cn.hongguo.tv.account.DeviceIdentityMigration.Identity candidate) throws IOException {
        identityValidationBusinessCode=-1;
        identityValidationStage="CANDIDATE";
        if(candidate==null)return false;
        Api api=new Api(context,candidate);
        String series="7663491547907755033";
        identityValidationStage="EPISODES";
        JSONObject detail;
        try { detail=api.episodes(series); }
        catch(RequestSigner.SigningException error) {
            identityValidationStage="EPISODES_SIGNER_"+error.getCode();throw error;
        } catch(IOException error) { identityValidationStage="EPISODES_IO";throw error; }
        identityValidationBusinessCode=detail.optInt("code",-1);
        identityValidationStage="EPISODES_CODE";
        if(identityValidationBusinessCode!=0)return false;
        JSONArray episodes=Api.parseEpisodes(detail,series);
        identityValidationStage="EPISODES_EMPTY";
        if(episodes.length()==0)return false;
        String item=episodes.optJSONObject(0).optString("vid","");
        identityValidationStage="EPISODE_ITEM";
        if(item.isEmpty())return false;
        identityValidationStage="MODEL";
        JSONObject response;
        try { response=api.videoModel(item); }
        catch(PlaybackV5.SigningException error) {
            identityValidationStage="MODEL_SIGNER_"+error.code();throw error;
        }
        catch(RequestSigner.SigningException error) {
            identityValidationStage="MODEL_SIGNER_"+error.getCode();throw error;
        } catch(IOException error) { identityValidationStage="MODEL_IO";throw error; }
        identityValidationBusinessCode=response.optInt("code",-1);
        identityValidationStage="MODEL_CODE";
        if(identityValidationBusinessCode!=0)return false;
        identityValidationStage="MODEL_STRUCTURE";
        if(findVideoModel(response,item)==null)return false;
        identityValidationStage="MODEL_TRACKS";
        if(trackCount(response)<=0)return false;
        identityValidationStage="ACCEPTED";
        return true;
    }

    private static String digits(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append((char) ('0' + (int) (Math.random() * 10)));
        }
        return sb.toString();
    }

    /** Snapshot used by both the actual URL and native signature input. */
    private Map<String, String> baseQuery() throws IOException {
        return baseQuery(requestIdentity());
    }

    private Map<String, String> baseQuery(String[] device) {
        Map<String, String> q = new LinkedHashMap<>(
                cn.hongguo.tv.account.DeviceRegistration.profile(null));
        // manifest_version_code is only sent on the proven player routes.
        q.remove("manifest_version_code");
        q.put("device_id", device[0]);
        q.put("iid", device[1]);
        q.put("cdid", device[2]);
        if (device.length > 5 && device[5] != null && !device[5].isEmpty()) {
            String klink = device[5];
            boolean valid = klink.length() <= 128;
            for (int index = 0; valid && index < klink.length(); index++) {
                char value = klink.charAt(index);
                if (value < 0x21 || value > 0x7e) valid = false;
            }
            if (valid) q.put("klink_egdi", klink);
        }
        return q;
    }

    private Map<String, String> headers(boolean json) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("user-agent", cn.hongguo.tv.account.DeviceRegistration.userAgent(null));
        h.put("accept", "application/json");
        h.put("x-tt-store-region", "cn-sc");
        h.put("x-tt-store-region-src", "uid");
        h.put("passport-sdk-version",
                cn.hongguo.tv.account.DeviceRegistration.passportSdkVersion());
        Credentials credentials = credentialsSource.load();
        if (credentials != null) {
            if (!credentials.cookie.isEmpty()) h.put("cookie", credentials.cookie);
            if (!credentials.token.isEmpty()) h.put("x-tt-token", credentials.token);
        }
        if (json) {
            h.put("content-type", "application/json; charset=utf-8");
        }
        return h;
    }

    private static boolean isPlaybackModelPath(String path) {
        return path.equals(PLAYER_BUCKET_PATH) || path.equals(SINGLE_MODEL_PATH)
                || path.equals(V5_PATH) || path.startsWith("/novel/player/multi_video_model/");
    }

    private static String playbackCookie(String accountCookie, String installId) {
        StringBuilder out = new StringBuilder();
        if (accountCookie != null && !accountCookie.isEmpty()) {
            for (String part : accountCookie.split(";")) {
                String one = part.trim();
                if (one.isEmpty()) continue;
                int equals = one.indexOf('=');
                String name = equals < 0 ? one : one.substring(0, equals).trim();
                if ("install_id".equalsIgnoreCase(name)) continue;
                if (out.length() > 0) out.append("; ");
                out.append(one);
            }
        }
        if (installId != null && !installId.isEmpty()) {
            if (out.length() > 0) out.append("; ");
            out.append("install_id=").append(installId);
        }
        return out.toString();
    }

    private Map<String, String> playbackHeaders(String[] identity, long now,
                                                PlaybackRouteConfig.Snapshot routes) {
        Map<String, String> h = headers(true);
        String[] pinned = identity == null ? null : identity.clone();
        Credentials credentials = credentialsSource == null ? Credentials.EMPTY : credentialsSource.load();
        if (credentials == null) credentials = Credentials.EMPTY;
        String installId = pinned != null && pinned.length > 1 ? pinned[1] : "";
        String cookie = playbackCookie(credentials.cookie, installId);
        if (!cookie.isEmpty()) h.put("cookie", cookie); else h.remove("cookie");
        if (!credentials.token.isEmpty()) h.put("x-tt-token", credentials.token);
        int random = java.util.concurrent.ThreadLocalRandom.current().nextInt(100000000, 1000000000);
        h.put("user-agent", cn.hongguo.tv.account.DeviceRegistration.userAgent(null));
        h.put("accept-encoding", "gzip");
        h.put("accept", "application/json; charset=utf-8,application/x-protobuf");
        h.put("content-type", "application/json; charset=utf-8");
        h.put("x-xs-from-web", "0");
        h.put("x-ss-req-ticket", String.valueOf(now));
        h.put("x-reading-request", now + "-" + random);
        h.put("x-vc-bdturing-sdk-version", "4.0.3.cn");
        h.put("lc", "101");
        h.put("sdk-version", "2");
        h.put("passport-sdk-version",
                cn.hongguo.tv.account.DeviceRegistration.passportSdkVersion());
        h.put("x-tt-store-region", "cn-sc");
        h.put("x-tt-store-region-src", "uid");
        // The manifest may override only the validated playback header constants.
        // Cookie, token, signing and identity headers are never data-driven.
        PlaybackRouteConfig.Snapshot selected = routes == null
                ? PlaybackRouteConfig.BUILTIN : routes;
        h.putAll(selected.effectiveHeaders());
        return h;
    }

    /** 需要 manifest_version_code 的播放器数据接口（缺该参数上游回 200+0 字节）。
     * 桌面端 A/B 只证实 /novel/player/ 需要；video_tab 注入反而会拿到空体。 */
    static boolean needsManifestVersion(String path) {
        return path.startsWith("/novel/player/");
    }

    /** 可测的完整 query 组装：含播放器数据路径的 manifest_version_code 注入。 */
    static String playerQuery(Map<String, String> base, String path, Map<String, String> extra) {
        Map<String, String> q = new LinkedHashMap<>(base);
        if (extra != null) q.putAll(extra);
        if (needsManifestVersion(path) && q.get("manifest_version_code") == null) {
            q.put("manifest_version_code",
                    q.getOrDefault("version_code",
                            cn.hongguo.tv.account.DeviceRegistration.versionCode()));
        }
        return q.keySet().stream()
                .map(key -> key + "=" + q.get(key))
                .collect(java.util.stream.Collectors.joining("&"));
    }

    private String url(String path, Map<String, String> extra) throws IOException {
        return url(path, extra, null);
    }

    private String url(String path, Map<String, String> extra, String[] pinnedIdentity)
            throws IOException {
        return url(path, extra, pinnedIdentity, clock.nowMillis());
    }

    private String url(String path, Map<String, String> extra, String[] pinnedIdentity, long nowMs)
            throws IOException {
        return url(HOST, path, extra, pinnedIdentity, nowMs);
    }

    private String url(String baseUrl, String path, Map<String, String> extra,
                       String[] pinnedIdentity, long nowMs) throws IOException {
        if (!validBaseUrl(baseUrl)) throw new IOException("接口线路无效");
        Map<String, String> q = pinnedIdentity == null ? baseQuery()
                : baseQuery(pinnedIdentity);
        if (extra != null) {
            q.putAll(extra);
        }
        if (needsManifestVersion(path) && q.get("manifest_version_code") == null) {
            // 取流接口缺非空 manifest_version_code 时上游回 HTTP 200 + 0 字节
            // （与桌面端 1.5.8 同一上游契约变更，A/B 已证实该值不被比对，
            // 只要求非空）。覆盖 /novel/player/ 与 /reading/bookapi/video_tab/
            // 两条真实取流路由，其他接口保持原契约。
            q.put("manifest_version_code",
                    q.getOrDefault("version_code",
                            cn.hongguo.tv.account.DeviceRegistration.versionCode()));
        }
        q.put("_rticket", String.valueOf(nowMs));
        StringBuilder sb = new StringBuilder(baseUrl).append(path).append('?');
        boolean first = true;
        for (Map.Entry<String, String> e : q.entrySet()) {
            if (!first) {
                sb.append('&');
            }
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
            first = false;
        }
        return sb.toString();
    }

    private static boolean validBaseUrl(String baseUrl) {
        if (baseUrl == null || !baseUrl.startsWith("https://")) return false;
        return PlaybackRouteConfig.validHostName(baseUrl.substring("https://".length()));
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private JSONObject get(String path, Map<String, String> extra) throws IOException {
        Reply r = getReply(path, extra);
        return jsonReply(path, r);
    }

    private JSONObject get(String path, Map<String, String> extra, String[] identity)
            throws IOException {
        return jsonReply(path, getReply(path, extra, identity));
    }

    private Reply getReply(String path, Map<String, String> extra) throws IOException {
        return getReply(path, extra, null);
    }

    private Reply getReply(String path, Map<String, String> extra, String[] identity)
            throws IOException {
        return transport.get(url(path, extra, identity), headers(false), signerFor(identity));
    }

    private Reply getPlaybackReply(String baseUrl, String path, Map<String, String> extra,
                                   String[] identity, PlaybackRouteConfig.Snapshot routes,
                                   long now) throws IOException {
        return transport.get(url(baseUrl, path, extra, identity, now),
                playbackHeaders(identity, now, routes), signerFor(identity));
    }

    /** A pinned request signs only with its own identity snapshot. */
    private Http.Signer signerFor(String[] identity) {
        if (identity == null || signer == null) return signerAdapter;
        final String[] frozen = identity.clone();
        return (url, headers, body) -> headers.putAll(signer.sign(url, headers, body, frozen));
    }

    private JSONObject jsonReply(String path, Reply r) throws IOException {
        if (!r.ok()) {
            throw new IOException("接口无响应（HTTP " + r.code + "）");
        }
        // 只记录结构诊断，原始响应可能包含带签名的取流地址。
        Log.d(TAG, path + " HTTP=" + r.code + " bytes=" + (r.body == null ? 0 : r.body.length()));
        try {
            return new JSONObject(r.body);
        } catch (Exception e) {
            throw new IOException("响应格式异常");
        }
    }

    private JSONObject post(String path, String jsonBody) throws IOException {
        return post(path, jsonBody, null);
    }

    private JSONObject post(String path, String jsonBody, String[] identity) throws IOException {
        if (V5_PATH.equals(path)) {
            String[] pinned = identity == null ? requestCommittedIdentity() : identity;
            return jsonReply(path, postV5Reply(
                    jsonBody.getBytes(StandardCharsets.UTF_8), pinned));
        }
        return jsonReply(path, postLegacyReply(path, jsonBody, identity));
    }

    private Reply postLegacyReply(String path, String jsonBody) throws IOException {
        return postLegacyReply(path, jsonBody, null);
    }

    private Reply postLegacyReply(String path, String jsonBody, String[] identity)
            throws IOException {
        long now = clock.nowMillis();
        return postLegacyReply(HOST, path, jsonBody, identity,
                PlaybackRouteConfig.BUILTIN, now, isPlaybackModelPath(path));
    }

    private Reply postLegacyReply(String baseUrl, String path, String jsonBody, String[] identity,
                                  PlaybackRouteConfig.Snapshot routes, long now,
                                  boolean playback) throws IOException {
        Map<String,String> requestHeaders = playback
                ? playbackHeaders(identity, now, routes) : headers(true);
        byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
        if (path.startsWith("/novel/player/")) {
            try {
                cn.hongguo.tv.account.ContentBody body = new cn.hongguo.tv.account.ContentBody(new JSONObject(jsonBody));
                bytes = body.bytes;
                requestHeaders.put("content-encoding", "gzip");
                requestHeaders.put("x-ss-stub", body.digest);
            } catch (org.json.JSONException error) {
                throw new RouteFailure("请求格式异常", false);
            }
        }
        return transport.post(url(baseUrl, path, null, identity, now), requestHeaders, bytes,
                signerFor(identity));
    }

    /**
     * Raw UTF-8 JSON + branch-tuned v5 signature. The URL, raw body and signed
     * headers are validated as one unit before the transport sees them; no
     * gzip pass and no second signing callback may alter them.
     */
    private Reply postV5Reply(byte[] body) throws IOException {
        return postV5Reply(body, requestCommittedIdentity());
    }

    private Reply postV5Reply(byte[] body, String[] identity) throws IOException {
        Credentials credentials = credentialsSource == null ? null : credentialsSource.load();
        if (credentials == null) credentials = Credentials.EMPTY;
        long now = clock.nowMillis();
        PlaybackV5.Request signed = PlaybackV5.signAndVerify(
                v5Signer, identity, credentials.cookie, credentials.token, now, body);
        return transport.post(signed.url, signed.headers, signed.body, null);
    }

    /** 首页推荐流（列表类接口，理论上可免签，这里仍走签名保持一致性）。 */
    public JSONObject feed() throws IOException {
        return get("/reading/bookapi/bookmall/tab/v", null);
    }

    /**
     * 首页推荐流（分页）。
     *
     * 实测（桌面端逐字段确认）：一页固定 6 条，stream_count 调多大都一样；
     * 游标是 tab_item[0].next_offset，不是 cell_data[0].next_offset（后者恒为 6）。
     * 不带 session_id 直接给 offset>0 会报 101116 SERVICE_ERROR，
     * 所以必须把上次返回的 session 带回来。
     *
     * @param session 上次返回的 session，首次传 ""
     * @param offset  上次返回的 offset，首次传 0
     */
    public FeedPage feed(String session, int offset) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("tab_type", "26");
        q.put("tab_index", "0");
        q.put("offset", String.valueOf(Math.max(0, offset)));
        q.put("stream_count", "20");
        q.put("client_req_type", "2");
        q.put("client_template", "2");
        q.put("screen_width_px", "1350");
        if (session != null && !session.isEmpty()) {
            q.put("session_id", session);
        }
        JSONObject j = get("/reading/bookapi/bookmall/tab/v", q);

        FeedPage p = new FeedPage();
        p.session = session == null ? "" : session;
        p.offset = offset;
        JSONObject data = j.optJSONObject("data");
        JSONArray tabs = data == null ? null : data.optJSONArray("tab_item");
        JSONObject tab = tabs != null && tabs.length() > 0 ? tabs.optJSONObject(0) : null;
        if (tab == null) {
            return p;
        }
        // 游标在 tab 上，不在 cell 上
        p.session = tab.optString("session_id", p.session);
        p.offset = tab.optInt("next_offset", offset + 1);
        p.hasMore = tab.optBoolean("has_more", false);

        // 条目在 tab.cell_data[0].cell_data[*].video_data[*]
        JSONArray cells = tab.optJSONArray("cell_data");
        JSONObject first = cells != null && cells.length() > 0 ? cells.optJSONObject(0) : null;
        JSONArray inner = first == null ? null : first.optJSONArray("cell_data");
        if (inner != null) {
            for (int i = 0; i < inner.length(); i++) {
                JSONObject c = inner.optJSONObject(i);
                JSONArray vids = c == null ? null : c.optJSONArray("video_data");
                if (vids == null) {
                    continue;
                }
                for (int k = 0; k < vids.length(); k++) {
                    Series s = Series.from(vids.optJSONObject(k));
                    if (s != null) {
                        p.items.add(s);
                    }
                }
            }
        }
        return p;
    }

    /** Original comic boards remain available to older callers. */
    public List<Series> rank(String board, int limit) throws IOException {
        return rank("comic", board, limit);
    }

    /** Official ranking cells for every content type; never substitutes a browse sort. */
    public List<Series> rank(String category, String board, int limit) throws IOException {
        return rank(category, board, limit, "", "");
    }

    /** One official ranking cell, with optional real panel/background filter IDs. */
    public List<Series> rank(String category, String board, int limit, String panel, String background)
            throws IOException {
        int want = Math.max(1, Math.min(200, limit));
        List<Series> out = new ArrayList<>();
        RankCursor cursor = openRank(category, board, panel, background);
        while (out.size() < want && !cursor.done()) {
            List<Series> batch = cursor.next(want - out.size());
            if (batch.isEmpty()) break;
            out.addAll(batch);
        }
        return out.size() > want ? new ArrayList<>(out.subList(0, want)) : out;
    }

    /**
     * Incremental official ranking reader: each next(limit) fetches only the
     * upstream pages needed for that batch, preserving the continuation cursor,
     * cross-page de-duplication, continuous rank numbers and the panel selector.
     */
    public RankCursor openRank(String category, String board, String panel, String background)
            throws IOException {
        return new RankCursor(category, board, panel, background);
    }

    public final class RankCursor {
        private final String category, board, panel, background, session;
        private final java.util.Set<String> seen = new java.util.HashSet<>();
        private int offset, outCount, stalled, pages;
        private String sessionId = "", rankVersion = "";
        private boolean panelCaptured, done;

        private RankCursor(String category, String board, String panel, String background)
                throws IOException {
            String selected = rankSelectedItems(category);
            String sub = rankSubSelectedItems(category, board);
            if (selected.isEmpty() || sub.isEmpty())
                throw new IllegalArgumentException("该分类不支持此榜单");
            this.category = category;
            this.board = board;
            this.panel = validFilterValue(panel);
            this.background = validFilterValue(background);
            this.session = UUID.randomUUID().toString();
        }

        public boolean done() { return done; }

        public int count() { return outCount; }

        public List<Series> next(int limit) throws IOException {
            int want = Math.max(1, Math.min(200, limit));
            List<Series> out = new ArrayList<>();
            // A 99-row board can span ten or more small upstream pages. Some pages
            // briefly repeat rows before the server advances, so only stop after a
            // sustained run of no new items; the page budget still prevents hangs.
            int maxPages = 40;
            while (!done && out.size() < want && pages < maxPages) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("榜单请求已取消");
                Map<String, String> query = rankQuery(category, board, offset, session, panel, background);
                if (!sessionId.isEmpty()) query.put("session_id", sessionId);
                if (!rankVersion.isEmpty()) query.put("rank_version", rankVersion);
                JSONObject reply = get("/reading/bookapi/bookmall/cell/change/v", query);
                pages++;
                if (!panelCaptured) {
                    rankPanels.put(category + "/" + board, rankPanel(reply, category, board));
                    panelCaptured = true;
                }
                RankPage batch = rankPage(reply, category, offset);
                int before = outCount;
                for (Series series : batch.items) if (seen.add(series.seriesId)) {
                    series.rank = ++outCount;
                    out.add(series);
                }
                stalled = outCount == before ? stalled + 1 : 0;
                if (!batch.hasMore || stalled >= 8 || pages >= maxPages) {
                    done = true;
                    break;
                }
                // Always advance the upstream cursor before returning a partial
                // batch, otherwise the next call would replay this same page.
                offset = batch.nextOffset;
                JSONObject nextSession = rankContinuation(reply);
                sessionId = nextSession.optString("session_id", sessionId);
                rankVersion = nextSession.optString("rank_version", rankVersion);
                if (sessionId.length() > 1024 || rankVersion.length() > 1024) {
                    done = true;
                    break;
                }
            }
            return out;
        }
    }

    private final Map<String, RankPanel> rankPanels =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Last selector returned for this category/board, for the remote's filter menu. */
    public RankPanel rankPanel(String category, String board) {
        RankPanel panel = rankPanels.get(category + "/" + board);
        return panel == null ? RankPanel.EMPTY : panel;
    }

    /** True only for boards exposed by the official selector. */
    public static boolean supportsRankBoard(String category, String board) {
        return !rankSubSelectedItems(category, board).isEmpty();
    }

    /** Ordered official board choices for each content type: {id, label}. */
    public static String[][] rankBoards(String category) {
        if ("series".equals(category)) return new String[][]{{"recommend", "推荐榜"}, {"new", "新季榜"}};
        if ("comic".equals(category)) return new String[][]{
                {"recommend", "推荐榜"}, {"hot", "热播榜"}, {"new", "新剧榜"},
                {"subscribe", "预约榜"}, {"hot_search", "热搜榜"}};
        if ("short_play".equals(category) || "ai_series".equals(category)) return new String[][]{
                {"recommend", "推荐榜"}, {"hot", "热播榜"}, {"new", "新剧榜"},
                {"subscribe", "预约榜"}, {"hot_search", "热搜榜"},
                {"must_watch", "必看榜"}, {"followed", "收藏榜"}};
        return new String[0][];
    }

    public static String rankBoardTitle(String category, String board) {
        for (String[] row : rankBoards(category)) if (row[0].equals(board)) return row[1];
        return "";
    }

    public static String rankCategoryTitle(String category) {
        if ("series".equals(category)) return "系列剧";
        if ("comic".equals(category)) return "漫剧";
        if ("short_play".equals(category)) return "真人剧";
        if ("ai_series".equals(category)) return "AI 剧";
        return "";
    }

    public static String rankSelectedItems(String category) {
        if ("series".equals(category)) return "series_album";
        if ("comic".equals(category)) return "comic_series_rank";
        if ("short_play".equals(category)) return "human";
        if ("ai_series".equals(category)) return "ai_playlet";
        return "";
    }

    public static String rankSubSelectedItems(String category, String board) {
        if ("series".equals(category)) {
            if ("recommend".equals(board)) return "series_album_hot_sc";
            if ("new".equals(board)) return "series_album_new_rank";
            return "";
        }
        if ("comic".equals(category)) {
            if ("recommend".equals(board)) return "comic_series_hot_rank";
            if ("hot".equals(board)) return "comic_series_hot_play";
            if ("new".equals(board)) return "comic_series_new_rank";
            if ("subscribe".equals(board)) return "comic_series_subscribe";
            if ("hot_search".equals(board)) return "comic_series_hot_search";
            return "";
        }
        if ("short_play".equals(category)) {
            if ("recommend".equals(board)) return "human_hot_sc";
            if ("hot".equals(board)) return "human_hot_play";
            if ("new".equals(board)) return "human_new_rank";
            if ("subscribe".equals(board)) return "human_subscribe";
            if ("hot_search".equals(board)) return "human_hot_search";
            if ("must_watch".equals(board)) return "human_must_watch";
            if ("followed".equals(board)) return "human_followed";
            return "";
        }
        if ("ai_series".equals(category)) {
            if ("recommend".equals(board)) return "ai_playlet_hot_sc";
            if ("hot".equals(board)) return "ai_playlet_hot_play";
            if ("new".equals(board)) return "ai_playlet_new_rank";
            if ("subscribe".equals(board)) return "ai_playlet_subscribe";
            if ("hot_search".equals(board)) return "ai_playlet_hot_search";
            if ("must_watch".equals(board)) return "ai_playlet_must_watch";
            if ("followed".equals(board)) return "ai_playlet_followed";
        }
        return "";
    }

    /** Confirmed selector IDs are simple tokens; optional panel IDs are comma-joined. */
    private static String validFilterValue(String value) {
        if (value == null || value.isEmpty()) return "";
        if (value.length() > 160 || !value.matches("[A-Za-z0-9_,-]+"))
            throw new IllegalArgumentException("榜单分类不正确");
        return value;
    }

    /** Server-issued ranking continuation; data-level wins over cell_view-level. */
    static JSONObject rankContinuation(JSONObject reply) {
        JSONObject result = new JSONObject();
        JSONObject data = reply == null ? null : reply.optJSONObject("data");
        JSONObject view = data == null ? null : data.optJSONObject("cell_view");
        for (String name : new String[]{"session_id", "rank_version"}) {
            String value = data != null ? data.optString(name, "") : "";
            if (value.isEmpty() && view != null) value = view.optString(name, "");
            if (!value.isEmpty()) {
                try { result.put(name, value); }
                catch (org.json.JSONException ignored) { return new JSONObject(); }
            }
        }
        return result;
    }

    /** Confirmed from the upstream ranking selector and live responses. */
    public static Map<String, String> rankQuery(String category, String board, int offset, String session) {
        return rankQuery(category, board, offset, session, "", "");
    }

    /** Confirmed ranking query; panel/background IDs come from the live selector. */
    public static Map<String, String> rankQuery(String category, String board, int offset,
                                                String session, String panel, String background) {
        String selected = rankSelectedItems(category), sub = rankSubSelectedItems(category, board);
        if (selected.isEmpty()) throw new IllegalArgumentException("不支持的榜单分类");
        if (sub.isEmpty()) throw new IllegalArgumentException("该分类不支持此榜单");
        Map<String, String> query = new LinkedHashMap<>();
        query.put("cell_id", "7470092475068071998");
        query.put("tab_type", "26");
        query.put("client_req_type", "2");
        query.put("client_template", "2");
        query.put("screen_width_px", "1350");
        query.put("selected_items", selected);
        query.put("sub_selected_items", sub);
        query.put("session_uuid", session);
        panel = validFilterValue(panel);
        background = validFilterValue(background);
        if (!panel.isEmpty()) query.put("panel_selected_items", panel);
        if (!background.isEmpty()) query.put("background_selected_items", background);
        if (offset > 0) query.put("offset", String.valueOf(offset));
        return query;
    }

    public static final class RankPage {
        public final List<Series> items = new ArrayList<>();
        public int nextOffset;
        public boolean hasMore;
    }

    public static final class RankOption {
        public final String id;
        public final String name;

        RankOption(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    public static final class RankGroup {
        public final String name;
        public final String type;
        public final List<RankOption> items;

        RankGroup(String name, String type, List<RankOption> items) {
            this.name = name;
            this.type = type;
            this.items = items;
        }
    }

    /** Real options from cell_selector for the selected category and board. */
    public static final class RankPanel {
        public static final RankPanel EMPTY = new RankPanel(
                java.util.Collections.emptyList(), java.util.Collections.emptyList());
        public final List<RankGroup> groups;
        public final List<RankGroup> backgrounds;

        RankPanel(List<RankGroup> groups, List<RankGroup> backgrounds) {
            this.groups = groups;
            this.backgrounds = backgrounds;
        }

        public boolean isEmpty() { return groups.isEmpty() && backgrounds.isEmpty(); }
    }

    /** Parse the panel/background selectors belonging to the active board. */
    public static RankPanel rankPanel(JSONObject reply, String category, String board) {
        String selected = rankSelectedItems(category), sub = rankSubSelectedItems(category, board);
        JSONObject data = reply == null ? null : reply.optJSONObject("data");
        JSONObject view = data == null ? null : data.optJSONObject("cell_view");
        JSONObject selector = view == null ? null : view.optJSONObject("cell_selector");
        JSONObject outer = selector == null ? null : selector.optJSONObject("outer_row");
        JSONArray categories = outer == null ? null : outer.optJSONArray("items");
        if (selected.isEmpty() || sub.isEmpty() || categories == null) return RankPanel.EMPTY;
        for (int i = 0; i < categories.length(); i++) {
            JSONObject categoryRow = categories.optJSONObject(i);
            if (categoryRow == null || !selected.equals(categoryRow.optString("selector_item_id", ""))) continue;
            JSONObject subSelector = categoryRow.optJSONObject("sub_cell_selector");
            JSONObject subOuter = subSelector == null ? null : subSelector.optJSONObject("outer_row");
            JSONArray boards = subOuter == null ? null : subOuter.optJSONArray("items");
            if (boards == null) return RankPanel.EMPTY;
            for (int j = 0; j < boards.length(); j++) {
                JSONObject boardRow = boards.optJSONObject(j);
                if (boardRow == null || !sub.equals(boardRow.optString("selector_item_id", ""))) continue;
                List<RankGroup> groups = panelGroups(boardRow.optJSONObject("panel_selector"));
                List<RankGroup> backgrounds = panelGroups(boardRow.optJSONObject("background_selector"));
                if (groups.isEmpty() && backgrounds.isEmpty()) return RankPanel.EMPTY;
                return new RankPanel(
                        java.util.Collections.unmodifiableList(groups),
                        java.util.Collections.unmodifiableList(backgrounds));
            }
            return RankPanel.EMPTY;
        }
        return RankPanel.EMPTY;
    }

    private static List<RankGroup> panelGroups(JSONObject selector) {
        List<RankGroup> groups = new ArrayList<>();
        if (selector == null) return groups;
        JSONArray rows = selector.optJSONArray("inner_rows");
        if (rows == null) return groups;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            JSONArray rawItems = row.optJSONArray("items");
            if (rawItems == null) continue;
            List<RankOption> items = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int j = 0; j < rawItems.length() && items.size() < 80; j++) {
                JSONObject item = rawItems.optJSONObject(j);
                if (item == null) continue;
                String id = item.optString("selector_item_id", "");
                String name = item.optString("show_name", "").trim();
                if (name.isEmpty() || id.length() > 80 || !seen.add(id + "\n" + name)) continue;
                if (!id.isEmpty() && !id.matches("[A-Za-z0-9_-]+")) continue;
                items.add(new RankOption(id, name.length() > 40 ? name.substring(0, 40) : name));
            }
            if (items.isEmpty()) continue;
            String name = row.optString("row_name", "").trim();
            String type = row.optString("type", "").trim();
            groups.add(new RankGroup(name, type, java.util.Collections.unmodifiableList(items)));
        }
        return groups;
    }

    /** Parse one upstream page without losing its raw-row pagination cursor. */
    public static RankPage rankPage(JSONObject reply, String category, int offset) throws IOException {
        JSONObject data = reply == null ? null : reply.optJSONObject("data");
        JSONObject view = data == null ? null : data.optJSONObject("cell_view");
        JSONArray cells = view == null ? null : view.optJSONArray("cell_data");
        if (reply == null || reply.optInt("code", -1) != 0 || cells == null)
            throw new IOException("榜单暂时无法读取");
        RankPage page = new RankPage();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int index = 0; index < cells.length(); index++) {
            JSONObject cell = cells.optJSONObject(index);
            Object raw = cell == null ? null : cell.opt("video_data");
            JSONObject video = raw instanceof JSONArray ? ((JSONArray) raw).optJSONObject(0)
                    : raw instanceof JSONObject ? (JSONObject) raw : null;
            Series series = Series.from(video);
            if (series == null) continue;
            if ("series".equals(category)) {
                String entry = seriesEntry(video.optString("jump_schema", ""));
                if (!entry.isEmpty() && !entry.equals(series.seriesId)) {
                    series.seriesId = entry;
                    // The ranking card describes the newest season; its entry opens season one.
                    series.episodeCount = 0;
                }
            }
            if (!seen.add(series.seriesId)) continue;
            JSONArray subtitles = video.optJSONArray("sub_title_list");
            if (subtitles != null) {
                StringBuilder joined = new StringBuilder();
                for (int label = 0; label < subtitles.length(); label++) {
                    JSONObject item = subtitles.optJSONObject(label);
                    if (item == null) continue;
                    int dataType = item.optInt("data_type", -1);
                    // 0 = season label, 23 = cast, 27 = hot value shown in its own metric.
                    if (dataType == 0 || dataType == 23 || dataType == 27) continue;
                    String text = item == null ? "" : item.optString("content", "").trim();
                    if (!text.isEmpty() && !text.contains("红果热度值")) {
                        if (joined.length() > 0) joined.append(" · ");
                        joined.append(text);
                    }
                }
                series.category = joined.toString();
                List<String> themeTags = Series.tagsOf(video);
                if (series.tags.isEmpty()) {
                    for (int i = 0; i < themeTags.size() && i < 8; i++) series.tags.add(themeTags.get(i));
                }
            }
            JSONObject rec = video.optJSONObject("rec_text_item");
            if (rec != null) series.hot = rec.optString("RecommendText", series.hot);
            page.items.add(series);
        }
        // cell_view is authoritative, but some responses carry the pagination
        // fields on data instead. Read both before deciding the page is done.
        page.nextOffset = view.optInt("next_offset",
                data.optInt("next_offset", offset + cells.length()));
        boolean more = view.has("has_more") ? view.optBoolean("has_more", false)
                : data.optBoolean("has_more", false);
        page.hasMore = cells.length() > 0 && more && page.nextOffset > offset;
        return page;
    }

    /** Only the confirmed in-app route and a numeric series id can change the playback target. */
    private static String seriesEntry(String schema) {
        try {
            java.net.URI uri = new java.net.URI(schema);
            if (!"dragon8662".equals(uri.getScheme()) || !"videoDetail".equals(uri.getHost())) return "";
            String query = uri.getRawQuery();
            if (query == null) return "";
            for (String part : query.split("&")) {
                String[] pair = part.split("=", 2);
                if (pair.length != 2 || !"video_series_id".equals(java.net.URLDecoder.decode(pair[0], "UTF-8"))) continue;
                String id = java.net.URLDecoder.decode(pair[1], "UTF-8");
                return id.matches("[0-9]{1,32}") ? id : "";
            }
        } catch (Exception ignored) { }
        return "";
    }

    /** 体裁 → 上游 req_scene / genre 值。 */
    public static final String[][] GENRES = {
            {"短剧", "default", "short_play"},
            {"漫剧", "comic_series", "comic_series"},
            {"AI短剧", "ai_series", "ai_series"},
    };

    /**
     * 取某体裁的实时筛选面板，返回主题列表 [[名称, id], ...]。
     *
     * 为什么必须动态取：
     *   主题 id（cate_xxx）是上游分配的，会随运营调整变化。
     *   硬编码一套 id 在短期内能用，但上游一改就全失效 ——
     *   实测硬编码的「玄幻 cate_7」在当前版本返回空列表，
     *   而面板里真实存在的主题是另一批 id。
     *
     * @param genreIndex GENRES 下标
     * @return 主题列表，首项固定是「全部」；失败时返回只含「全部」的列表
     */
    public List<String[]> themes(int genreIndex) throws IOException {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{"全部", ""});
        String[] g = GENRES[Math.max(0, Math.min(genreIndex, GENRES.length - 1))];
        try {
            JSONObject sel = new JSONObject();
            sel.put("category_dim_epoch", new JSONArray());
            sel.put("online_time", new JSONArray());
            sel.put("gender", new JSONArray());
            sel.put("category_dim_role", new JSONArray());
            sel.put("genre", new JSONArray().put(g[2]));
            sel.put("sort", new JSONArray());
            sel.put("category_dim_theme", new JSONArray());

            JSONObject body = new JSONObject();
            body.put("filter_ids", "");
            body.put("req_scene", g[1]);
            body.put("offset", 0);
            body.put("limit", 1);
            body.put("need_selector_panel", true);
            body.put("req_type", "default");
            body.put("client_req_type", 3);
            body.put("select_items", sel);
            body.put("session_id", "");

            JSONObject j = post("/reading/distribution/category/landpage/v", body.toString());
            JSONObject data = j.optJSONObject("data");
            JSONArray rows = data == null ? null : data.optJSONArray("selector_rows");
            Log.d(TAG, "themes: selector_rows=" + (rows == null ? "null" : rows.length()));
            if (rows == null) {
                return out;
            }
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) {
                    continue;
                }
                String type = row.optString("type");
                String rn = row.optString("row_name");
                JSONArray items = row.optJSONArray("items");
                Log.d(TAG, "  row[" + i + "] type=" + type + " name=" + rn
                        + " items=" + (items == null ? 0 : items.length()));
                // 只取主题那一行
                if (!"category_dim_theme".equals(type)) {
                    continue;
                }
                if (items == null) {
                    continue;
                }
                for (int k = 0; k < items.length() && out.size() < 24; k++) {
                    JSONObject it = items.optJSONObject(k);
                    if (it == null) {
                        continue;
                    }
                    String name = it.optString("show_name", "");
                    String id = it.optString("selector_item_id", "");
                    if (!name.isEmpty() && !id.isEmpty()) {
                        out.add(new String[]{name, id});
                    }
                }
                break;
            }
        } catch (org.json.JSONException e) {
            throw new IOException("筛选面板解析失败", e);
        }
        return out;
    }

    /**
     * 分类浏览（首页内容流的主力接口）。
     *
     * 比推荐流强的地方：能按体裁/主题/设定/背景/排序/受众/时间筛选，
     * 返回里带分类标签、评分、播放量、上线时间，能做出「按题材找片」的体验。
     *
     * @param genreIndex GENRES 的下标
     * @param theme      主题 id（如 cate_755），空表示不限
     * @param sort       online_time / hot_score / hot_collect
     * @param offset     偏移
     * @param limit      一页条数（上游一般最多 18）
     */
    public BrowsePage browse(int genreIndex, String theme, String sort,
                               int offset, int limit) throws IOException {
        String[] g = GENRES[Math.max(0, Math.min(genreIndex, GENRES.length - 1))];
        try {
            JSONObject sel = new JSONObject();
            sel.put("category_dim_epoch", new JSONArray());
            sel.put("online_time", new JSONArray());
            sel.put("gender", new JSONArray());
            sel.put("category_dim_role", new JSONArray());
            sel.put("genre", new JSONArray().put(g[2]));
            sel.put("sort", new JSONArray().put(sort == null ? "online_time" : sort));
            sel.put("category_dim_theme",
                    theme == null || theme.isEmpty()
                            ? new JSONArray() : new JSONArray().put(theme));

            JSONObject body = new JSONObject();
            body.put("filter_ids", "");
            body.put("req_scene", g[1]);
            body.put("offset", offset);
            body.put("need_selector_panel", false);
            body.put("limit", limit);
            body.put("select_items", sel);
            body.put("session_id", "");
            body.put("req_type", "only_content");
            body.put("client_req_type", 3);

            return browsePage(post("/reading/distribution/category/landpage/v", body.toString()), offset, limit);
        } catch (org.json.JSONException e) {
            throw new IOException("请求构造失败", e);
        }
    }

    public static final class BrowsePage {
        public final List<Series> items;
        public final int nextOffset;
        public final boolean hasMore;

        private BrowsePage(List<Series> items, int nextOffset, boolean hasMore) {
            this.items = items;
            this.nextOffset = nextOffset;
            this.hasMore = hasMore;
        }
    }

    static BrowsePage browsePage(JSONObject response, int offset, int limit) throws IOException {
        JSONObject data = response.optJSONObject("data");
        if (response.optInt("code", response.optInt("status_code", 0)) != 0 || data == null) {
            throw new IOException("片单暂时不可用");
        }
        JSONArray rows = data.optJSONArray("video_data");
        List<Series> items = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int rowCount = rows == null ? 0 : rows.length();
        for (int i = 0; i < rowCount; i++) {
            JSONObject row = rows.optJSONObject(i);
            Series series = Series.from(row);
            if (series == null || !seen.add(series.seriesId)) continue;
            series.category = categoriesOf(row);
            series.premiere = tagText(row);
            items.add(series);
        }
        int nextOffset = data.optInt("next_offset", offset + rowCount);
        boolean hasMore = rowCount > 0 && nextOffset > offset
                && data.optBoolean("has_more", rowCount >= limit);
        return new BrowsePage(items, nextOffset, hasMore);
    }

    /** 从 category_schema 里抽分类名（形如 [{"name":"玄幻"},...]）。 */
    private static String categoriesOf(JSONObject o) {
        String raw = o.optString("category_schema", "");
        if (raw.isEmpty()) {
            // 兜底：sub_title_list 里的纯文本标签
            JSONArray subs = o.optJSONArray("sub_title_list");
            if (subs != null) {
                for (int i = 0; i < subs.length(); i++) {
                    JSONObject s = subs.optJSONObject(i);
                    String c = s == null ? "" : s.optString("content", "");
                    if (!c.isEmpty() && !c.contains("万") && !c.endsWith("集")
                            && !c.contains("播放") && !c.equals("今日上新")) {
                        return c;
                    }
                }
            }
            return "";
        }
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(raw);
        while (m.find() && names.size() < 3) {
            names.add(m.group(1));
        }
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(n);
        }
        return sb.toString();
    }

    private static String tagText(JSONObject o) {
        JSONObject tag = o.optJSONObject("tag_info");
        return tag == null ? "" : tag.optString("text", "");
    }

    /** 一页推荐流。 */
    public static final class FeedPage {
        public String session = "";
        public int offset;
        public boolean hasMore;
        public final List<Series> items = new ArrayList<>();
    }

    /** 剧集条目（推荐流 / 榜单 / 搜索 / 分类浏览共用）。 */
    public static final class Series {
        public String seriesId = "";
        public String title = "";
        public String cover = "";
        public String intro = "";
        public int episodeCount;
        public int rank;
        public String hot = "";
        /** 分类标签，如「玄幻 · 逆袭」。 */
        public String category = "";
        /** 角标文字，如「今日上新」。 */
        public String premiere = "";
        public String score = "";
        public long scoreCount;
        public String scoreCountText = "";
        public long heatCount;
        public long followCount;
        public long commentCount;
        public String recommendText = "";
        public String heatText = "";
        public String likeText = "";
        public String favoriteText = "";
        public String expectText = "";
        public String reserveText = "";
        public String copyright = "";
        /** 出品方；只有上游明确返回 producer_name 时才填充。 */
        public String producer = "";
        public String producerAvatar = "";
        public String status = "";
        public final List<String> tags = new ArrayList<>();
        public final List<String> actors = new ArrayList<>();
        public final List<Cast> cast = new ArrayList<>();

        public static final class Cast {
            public String name = "";
            public String role = "";
            public String avatar = "";
            public String type = "";
        }

        public String primaryMetric() {
            if (!recommendText.isEmpty()) return recommendText;
            if (!heatText.isEmpty()) return heatText;
            if (!likeText.isEmpty()) return likeText;
            if (!favoriteText.isEmpty()) return favoriteText;
            if (!expectText.isEmpty()) return expectText;
            if (!reserveText.isEmpty()) return reserveText;
            return hot;
        }

        /** One real metric for a compact TV catalog card (heat first for browse cards). */
        public String cardMetricLine() {
            if (!heatText.isEmpty()) return heatText;
            if (!recommendText.isEmpty()) return recommendText;
            if (!likeText.isEmpty()) return likeText;
            if (!favoriteText.isEmpty()) return favoriteText;
            if (!expectText.isEmpty()) return expectText;
            if (!reserveText.isEmpty()) return reserveText;
            if (!score.isEmpty()) return scoreDisplay();
            return "";
        }

        /** All real card metrics without inventing a missing value. */
        public String metricLine() {
            List<String> values = new ArrayList<>();
            addMetric(values, primaryMetric());
            addMetric(values, heatText);
            addMetric(values, recommendText);
            addMetric(values, likeText);
            addMetric(values, favoriteText);
            addMetric(values, expectText);
            addMetric(values, reserveText);
            addMetric(values, score.isEmpty() ? "" : scoreDisplay());
            return TextUtilsJoin(values);
        }

        /** Remaining metrics after the primary value is shown beside the title. */
        public String secondaryMetricLine() {
            String primary = primaryMetric();
            List<String> values = new ArrayList<>();
            if (!heatText.equals(primary)) addMetric(values, heatText);
            if (!recommendText.equals(primary)) addMetric(values, recommendText);
            if (!likeText.equals(primary)) addMetric(values, likeText);
            if (!favoriteText.equals(primary)) addMetric(values, favoriteText);
            if (!expectText.equals(primary)) addMetric(values, expectText);
            if (!reserveText.equals(primary)) addMetric(values, reserveText);
            addMetric(values, score.isEmpty() ? "" : scoreDisplay());
            return TextUtilsJoin(values);
        }

        public String scoreDisplay() {
            String value = validScore(score);
            if (value.isEmpty()) return "";
            return value.endsWith("分") ? value : value + "分";
        }

        public String scoreCountDisplay() {
            if (!scoreCountText.isEmpty()) return scoreCountText;
            return scoreCount > 0 ? peopleText(scoreCount) : "";
        }

        public String detailHeatDisplay() {
            if (heatCount > 0) return countText(heatCount);
            return heatText;
        }

        public String detailFollowDisplay() {
            if (followCount > 0) return countText(followCount);
            return favoriteText;
        }

        public String detailCommentDisplay() {
            return commentCount > 0 ? countText(commentCount) : "";
        }

        public String castLine() {
            List<String> names = new ArrayList<>();
            for (Cast member : cast) {
                if (member.name.isEmpty()) continue;
                String value = member.name;
                if (!member.role.isEmpty() && !member.role.equals(member.name)) value += "（" + member.role + "）";
                names.add(value);
            }
            return TextUtilsJoin(names);
        }

        /** 从上游条目构造；没有 series_id 的返回 null（取不了流）。 */
        public static Series from(JSONObject o) {
            if (o == null) {
                return null;
            }
            String sid = o.optString("series_id", "");
            if (sid.isEmpty()) {
                sid = o.optString("book_id", "");
            }
            String t = o.optString("title", "");
            if (t.isEmpty()) {
                t = o.optString("series_title", "");
            }
            if (sid.isEmpty() || t.isEmpty()) {
                return null;
            }
            Series s = new Series();
            s.seriesId = sid;
            s.title = t;
            s.cover = o.optString("cover", "");
            s.intro = o.optString("video_desc", "");
            if (s.intro.isEmpty()) {
                s.intro = o.optString("series_intro", "");
            }
            s.episodeCount = o.optInt("episode_cnt", 0);
            s.hot = o.optString("rec_text", "");
            s.readMetrics(o);
            return s;
        }

        private void readMetrics(JSONObject o) {
            score = validScore(firstText(o, "score", "score_text"));
            scoreCount = firstLong(o, "score_count", "scoreCount", "score_num", "scoreNum");
            if (scoreCount > 0) scoreCountText = peopleText(scoreCount);
            followCount = Math.max(followCount, firstLong(o, "followed_cnt", "followedCount",
                    "follow_count", "followCount"));
            commentCount = firstLong(o, "all_book_total_comment", "all_book_comment_count",
                    "allBookTotalComment", "book_comment_count", "bookCommentCount",
                    "series_comment_count", "comment_count", "commentCount");
            copyright = firstText(o, "copyright");
            producer = firstText(o, "producer_name", "producerName", "producer");
            producerAvatar = firstText(o, "producer_avatar", "producerAvatar");
            status = statusText(o);
            if (!producer.isEmpty() && producerAvatar.isEmpty())
                producerAvatar = firstText(o, "producer_icon", "producer_cover");
            readSummaryMetrics(o);
            if (tags.isEmpty()) tags.addAll(tagsOf(o));
            if (actors.isEmpty()) actors.addAll(actorsOf(o));
            if (cast.isEmpty()) readCast(o, cast);
        }

        private void readSummaryMetrics(JSONObject o) {
            JSONObject rec = o.optJSONObject("rec_text_item");
            String recommendation = rec == null ? "" : rec.optString("RecommendText", "").trim();
            if (recommendation.isEmpty()) recommendation = o.optString("rec_text", "").trim();
            if (!recommendation.isEmpty()) {
                hot = recommendation;
                takeMetric(recommendation, "");
            }
            JSONArray secondary = o.optJSONArray("secondary_info_list");
            if (secondary != null) {
                for (int i = 0; i < secondary.length(); i++) {
                    JSONObject item = secondary.optJSONObject(i);
                    if (item == null) continue;
                    String text = item.optString("content", "").trim();
                    if (text.isEmpty()) continue;
                    int type = item.optInt("rec_type", -1);
                    String forced = type == 21 ? "score" : type == 50 ? "heat"
                            : type == 0 ? "like" : type == 5 ? "favorite" : "";
                    if (!forced.isEmpty() && !metricMatches(forced, text)) forced = "";
                    takeMetric(text, forced);
                }
            }
            if (heatText.isEmpty()) {
                String fallback = "";
                for (String field : new String[]{"sub_title_list", "series_sub_title_list", "secondary_infos"}) {
                    JSONArray values = o.optJSONArray(field);
                    if (values == null) continue;
                    for (int i = 0; i < values.length() && i < 40; i++) {
                        JSONObject item = values.optJSONObject(i);
                        String text = item == null ? "" : item.optString("content", "").trim();
                        if (text.isEmpty()) continue;
                        if (text.contains("红果热度值")) { heatText = text; break; }
                        // Browse cells expose the hot value as a bare number beside a flame icon.
                        if (fallback.isEmpty() && item.optInt("data_type", -1) == 27) {
                            if (text.contains("热度")) fallback = text;
                            else if (text.matches("\\d+(?:\\.\\d+)?\\s*(?:万|亿)?")) fallback = text + "热度";
                        }
                    }
                    if (!heatText.isEmpty()) break;
                }
                if (heatText.isEmpty() && !fallback.isEmpty()) heatText = fallback;
            }
        }

        private static boolean metricMatches(String kind, String text) {
            if ("score".equals(kind)) return text.contains("评分");
            if ("heat".equals(kind)) return text.contains("热度");
            if ("like".equals(kind)) return text.contains("点赞");
            if ("favorite".equals(kind)) return text.contains("收藏");
            return false;
        }

        /** Map a real metric caption without relabelling shares or other non-matching text. */
        private void takeMetric(String raw, String forced) {
            String text = raw == null ? "" : raw.trim();
            if (text.isEmpty() || text.length() > 80) return;
            String kind = forced == null ? "" : forced;
            if (kind.isEmpty()) {
                if (text.startsWith("评分")) kind = "score";
                else if (text.contains("人评分") || text.contains("人点评")) kind = "score";
                else if (text.contains("推荐") || text.contains("热搜")) kind = "recommend";
                else if (text.contains("热度")) kind = "heat";
                else if (text.contains("点赞")) kind = "like";
                else if (text.contains("收藏")) kind = "favorite";
                else if (text.contains("期待")) kind = "expect";
                else if (text.contains("预约")) kind = "reserve";
            }
            if ("recommend".equals(kind) && recommendText.isEmpty()) recommendText = text;
            else if ("heat".equals(kind) && heatText.isEmpty()) heatText = text;
            else if ("like".equals(kind) && likeText.isEmpty()) likeText = text;
            else if ("favorite".equals(kind) && favoriteText.isEmpty()) favoriteText = text;
            else if ("expect".equals(kind) && expectText.isEmpty()) expectText = text;
            else if ("reserve".equals(kind) && reserveText.isEmpty()) reserveText = text;
            else if ("score".equals(kind)) {
                if (text.contains("人评分") || text.contains("人点评")) {
                    if (scoreCountText.isEmpty()) scoreCountText = text;
                } else if (score.isEmpty()) {
                    String candidate = validScore(text.replaceFirst("^评分\\s*", ""));
                    if (!candidate.isEmpty()) score = candidate;
                    else {
                        java.util.regex.Matcher number = java.util.regex.Pattern
                                .compile("\\d+(?:\\.\\d+)?").matcher(text);
                        if (number.find()) {
                            candidate = validScore(number.group());
                            if (!candidate.isEmpty()) score = candidate;
                        }
                    }
                }
            }
        }

        /** Merge real multi_video_detail fields into a row already shown in the list. */
        public static void applyDetailMetadata(Series target, JSONObject raw) {
            if (target == null || raw == null) return;
            String value = firstText(raw, "series_title", "title");
            if (!value.isEmpty()) target.title = value;
            value = firstText(raw, "series_intro", "intro", "video_desc");
            if (!value.isEmpty()) target.intro = value;
            value = firstText(raw, "series_cover", "cover", "thumb_url");
            if (!value.isEmpty()) target.cover = value;
            int episodes = firstInt(raw, "episode_cnt", "total_episode", "episodeCount");
            if (episodes > 0) target.episodeCount = episodes;
            String detailScore = validScore(firstText(raw, "score", "score_text"));
            if (!detailScore.isEmpty()) target.score = detailScore;
            long count = firstLong(raw, "score_count", "scoreCount", "score_num", "scoreNum");
            if (count > 0) {
                target.scoreCount = count;
                target.scoreCountText = peopleText(count);
            }
            long heat = firstLong(raw, "series_play_cnt", "hot_score", "hot_value", "hotValue");
            if (heat > 0) target.heatCount = heat;
            count = firstLong(raw, "followed_cnt", "followedCount", "follow_count", "followCount");
            if (count > 0) target.followCount = count;
            count = firstLong(raw, "all_book_total_comment", "all_book_comment_count",
                    "allBookTotalComment", "book_comment_count", "bookCommentCount",
                    "series_comment_count", "comment_count", "commentCount");
            if (count > 0) target.commentCount = count;
            value = firstText(raw, "copyright");
            if (!value.isEmpty()) target.copyright = value;
            value = firstText(raw, "producer_name", "producerName", "producer");
            if (!value.isEmpty()) target.producer = value;
            value = firstText(raw, "producer_avatar", "producerAvatar");
            if (!value.isEmpty()) target.producerAvatar = value;
            value = statusText(raw);
            if (!value.isEmpty()) target.status = value;
            target.readSummaryMetrics(raw);
            List<String> detailTags = tagsOf(raw);
            if (!detailTags.isEmpty()) {
                target.tags.clear();
                target.tags.addAll(detailTags);
            }
            List<String> detailActors = actorsOf(raw);
            if (!detailActors.isEmpty()) {
                target.actors.clear();
                target.actors.addAll(detailActors);
            }
            List<Cast> detailCast = new ArrayList<>();
            readCast(raw, detailCast);
            if (!detailCast.isEmpty()) {
                target.cast.clear();
                target.cast.addAll(detailCast);
            }
        }

        public static void applySupplement(Series target, SeriesSupplement extra) {
            if (target == null || extra == null) return;
            String extraScore = validScore(extra.score);
            if (!extraScore.isEmpty()) target.score = extraScore;
            if (extra.scoreCount > 0) {
                target.scoreCount = extra.scoreCount;
                target.scoreCountText = peopleText(extra.scoreCount);
            }
            if (extra.commentCount > 0) target.commentCount = extra.commentCount;
            if (!extra.producer.isEmpty()) {
                target.producer = extra.producer;
                if (!extra.producerAvatar.isEmpty()) target.producerAvatar = extra.producerAvatar;
            }
            if (!extra.cast.isEmpty()) {
                target.cast.clear();
                target.cast.addAll(extra.cast);
            }
        }

        private static void readCast(JSONObject o, List<Cast> out) {
            JSONArray rawCast = o.optJSONArray("celebrities");
            if (rawCast == null) rawCast = o.optJSONArray("actors");
            if (rawCast == null) return;
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < rawCast.length() && out.size() < 20; i++) {
                Object raw = rawCast.opt(i);
                Cast member = new Cast();
                if (raw instanceof JSONObject) {
                    JSONObject item = (JSONObject) raw;
                    member.name = firstText(item, "nickname", "name", "演员");
                    member.role = firstText(item, "role_name", "roleName", "角色");
                    member.avatar = firstText(item, "avatar", "head_image", "头像");
                    String subTitle = firstText(item, "sub_title");
                    member.type = castRoleLabel(subTitle);
                    if (member.role.isEmpty() && subTitle.contains("饰")) member.role = subTitle;
                    if (member.type.isEmpty()) {
                        String roleType = firstText(item, "role_type", "roleType");
                        member.type = castRoleLabel(roleType);
                        if (member.type.isEmpty())
                            member.type = firstText(item, "celebrity_type", "celebrityType", "type");
                    }
                } else if (raw instanceof String) {
                    member.name = ((String) raw).trim();
                }
                if (member.name.isEmpty() || !seen.add(member.name + "\n" + member.role)) continue;
                out.add(member);
            }
        }

        static List<String> tagsOf(JSONObject o) {
            List<String> out = new ArrayList<>();
            if (o == null) return out;
            java.util.Set<String> seen = new java.util.HashSet<>();
            String schema = o.optString("category_schema", "");
            if (!schema.isEmpty()) {
                java.util.regex.Matcher match = java.util.regex.Pattern
                        .compile("\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(schema);
                while (match.find() && out.size() < 8) {
                    String name = match.group(1).trim();
                    addTag(out, seen, name);
                }
            }
            if (!out.isEmpty()) return out;
            JSONArray subs = o.optJSONArray("sub_title_list");
            if (subs == null) subs = o.optJSONArray("series_sub_title_list");
            if (subs == null) return out;
            java.util.Set<String> actors = new java.util.HashSet<>(actorsOf(o));
            // Typed theme tags first, then untyped captions filtered as theme text.
            for (int pass = 0; pass < 2 && out.isEmpty(); pass++) {
                for (int i = 0; i < subs.length() && out.size() < 8; i++) {
                    JSONObject item = subs.optJSONObject(i);
                    if (item == null) continue;
                    int dataType = item.optInt("data_type", -1);
                    if (dataType == 0 || dataType == 23 || dataType == 27) continue;
                    boolean typedTheme = dataType == 3;
                    if (pass == 0 && !typedTheme) continue;
                    if (pass == 1 && typedTheme) continue;
                    String name = item.optString("content", "").trim();
                    if (name.contains("红果热度值")) continue;
                    if (typedTheme || isThemeTag(name, actors)) addTag(out, seen, name);
                }
            }
            return out;
        }

        private static void addTag(List<String> out, java.util.Set<String> seen, String name) {
            if (name == null) return;
            String value = name.trim();
            if (!value.isEmpty() && value.length() <= 40 && seen.add(value)) out.add(value);
        }

        private static boolean isThemeTag(String name, java.util.Set<String> actors) {
            if (name == null || name.isEmpty() || name.length() > 40 || actors.contains(name)) return false;
            return !name.matches(".*(?:更新至|更新到|已完结|连载中|待上线|即将上线|预约|热度|点赞|收藏|评分|推荐|播放|在看|追剧|全\\s*\\d+\\s*集|第\\s*\\d+\\s*[集季]).*");
        }

        static String validScore(String raw) {
            if (raw == null) return "";
            String value = raw.trim();
            if (value.isEmpty() || "null".equalsIgnoreCase(value)) return "";
            String numeric = value.replaceFirst("^评分\\s*", "").replaceFirst("分$", "").trim();
            try {
                double parsed = Double.parseDouble(numeric);
                return Double.isFinite(parsed) && parsed > 0 ? value : "";
            } catch (NumberFormatException error) {
                return "";
            }
        }

        private static List<String> actorsOf(JSONObject o) {
            List<String> out = new ArrayList<>();
            JSONArray subs = o.optJSONArray("sub_title_list");
            if (subs == null) subs = o.optJSONArray("series_sub_title_list");
            if (subs == null) return out;
            for (int i = 0; i < subs.length() && out.size() < 12; i++) {
                JSONObject item = subs.optJSONObject(i);
                if (item == null || item.optInt("data_type", -1) != 23) continue;
                String name = item.optString("content", "").trim();
                if (!name.isEmpty() && !out.contains(name)) out.add(name.length() > 40 ? name.substring(0, 40) : name);
            }
            return out;
        }

        private static String statusText(JSONObject o) {
            String raw = firstText(o, "status", "series_status_text", "seriesStatusText");
            if (!raw.isEmpty()) return raw;
            if (!o.has("series_status")) return "";
            Object rawStatus = o.opt("series_status");
            if (rawStatus == null || rawStatus == JSONObject.NULL) return "";
            String value = String.valueOf(rawStatus).trim();
            if (value.isEmpty() || "null".equalsIgnoreCase(value)) return "";
            if ("1".equals(value) || "true".equalsIgnoreCase(value)) return "已完结";
            if ("0".equals(value) || "false".equalsIgnoreCase(value)) return "连载中";
            return value;
        }

        static String countText(long value) {
            if (value <= 0) return "";
            if (value >= 100000000L) return decimal(value / 100000000d) + "亿";
            if (value >= 10000L) return decimal(value / 10000d) + "万";
            return String.valueOf(value);
        }

        static String peopleText(long value) {
            if (value <= 0) return "";
            return value >= 10000L ? decimal(value / 10000d) + "万人评分" : value + "人评分";
        }

        private static String decimal(double value) {
            String text = String.format(java.util.Locale.US, "%.1f", value);
            return text.endsWith(".0") ? text.substring(0, text.length() - 2) : text;
        }

        private static void addMetric(List<String> values, String value) {
            if (value != null && !value.isEmpty() && !values.contains(value)) values.add(value);
        }

        private static String TextUtilsJoin(List<String> values) {
            StringBuilder builder = new StringBuilder();
            for (String value : values) {
                if (value == null || value.isEmpty()) continue;
                if (builder.length() > 0) builder.append(" · ");
                builder.append(value);
            }
            return builder.toString();
        }

        static String firstText(JSONObject o, String... names) {
            for (String name : names) {
                if (!o.has(name)) continue;
                Object value = o.opt(name);
                if (value == null || value == JSONObject.NULL) continue;
                String text = String.valueOf(value).trim();
                if (!text.isEmpty() && !"null".equals(text)) return text;
            }
            return "";
        }

        static long firstLong(JSONObject o, String... names) {
            for (String name : names) {
                if (!o.has(name)) continue;
                Object value = o.opt(name);
                if (value instanceof Number) return Math.max(0, ((Number) value).longValue());
                if (value != null && value != JSONObject.NULL) {
                    try { return Math.max(0, Long.parseLong(String.valueOf(value).trim())); }
                    catch (NumberFormatException ignored) { }
                }
            }
            return 0;
        }

        private static int firstInt(JSONObject o, String... names) {
            long value = firstLong(o, names);
            return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
        }

        private static String firstNonEmpty(String first, String fallback) {
            return first == null || first.isEmpty() ? fallback : first;
        }

        private static String castRoleLabel(String value) {
            if ("0".equals(value)) return "主演";
            if ("1".equals(value)) return "配角";
            if ("2".equals(value)) return "客串";
            if ("3".equals(value)) return "配音";
            if ("4".equals(value)) return "参演";
            return value != null && (value.contains("主演") || value.contains("配角")
                    || value.contains("客串") || value.contains("配音") || value.contains("参演"))
                    ? value : "";
        }
    }

    /** Independent anonymous profile data; each endpoint fails closed without blocking details. */
    public static final class SeriesSupplement {
        public String score = "";
        public long scoreCount;
        public long commentCount;
        public String producer = "";
        public String producerAvatar = "";
        public final List<Series.Cast> cast = new ArrayList<>();

        public boolean isEmpty() {
            return score.isEmpty() && scoreCount <= 0 && commentCount <= 0
                    && producer.isEmpty() && cast.isEmpty();
        }
    }

    /**
     * Read rating, review count and real creator groups independently. A
     * failure in either endpoint leaves that section empty so the detail sheet
     * still opens with the main episode data.
     */
    public SeriesSupplement seriesSupplement(String seriesId, int timeoutMillis) {
        return seriesSupplement(seriesId, timeoutMillis, this::getAnonymous);
    }

    interface SupplementFetcher {
        JSONObject get(String path, Map<String, String> extra,
                       int connectTimeout, int readTimeout) throws Exception;
    }

    SeriesSupplement seriesSupplement(String seriesId, int timeoutMillis, SupplementFetcher fetcher) {
        SeriesSupplement result = new SeriesSupplement();
        if (seriesId == null || !seriesId.matches("[0-9]{8,24}")) return result;
        int readTimeout = Math.max(4000, Math.min(12000, timeoutMillis));
        int connectTimeout = Math.min(4000, readTimeout);
        Map<String, String> commentQuery = new LinkedHashMap<>();
        commentQuery.put("book_id", seriesId);
        commentQuery.put("count", "1");
        commentQuery.put("offset", "0");
        try {
            readCommentStats(result, fetcher.get("/reading/ugc/novel_comment/book/v",
                    commentQuery, connectTimeout, readTimeout));
        } catch (Exception ignored) { }
        Map<String, String> creatorQuery = new LinkedHashMap<>();
        creatorQuery.put("series_id", seriesId);
        creatorQuery.put("list_type", "3");
        creatorQuery.put("count", "20");
        creatorQuery.put("offset", "0");
        try {
            readCreatorGroups(result, fetcher.get("/reading/user/celebrity/list/v1/",
                    creatorQuery, connectTimeout, readTimeout));
        } catch (Exception ignored) { }
        return result;
    }

    private JSONObject getAnonymous(String path, Map<String, String> extra,
                                    int connectTimeout, int readTimeout) throws IOException {
        Map<String, String> anonymousHeaders = headers(false);
        anonymousHeaders.remove("cookie");
        anonymousHeaders.remove("x-tt-token");
        Http.Response response = Http.get(url(path, extra, null), anonymousHeaders,
                signerFor(null), connectTimeout, readTimeout);
        return jsonReply(path, new Reply(response.code, response.body));
    }

    private static void readCommentStats(SeriesSupplement result, JSONObject response) {
        JSONObject data = response == null ? null : response.optJSONObject("data");
        if (data == null) return;
        JSONObject info = data.optJSONObject("book_info");
        String score = Series.firstText(info == null ? new JSONObject() : info, "score");
        if (score.isEmpty()) score = Series.firstText(data, "score");
        result.score = Series.validScore(score);
        long count = Series.firstLong(info == null ? new JSONObject() : info, "score_cnt", "score_count");
        if (count == 0) count = Series.firstLong(data, "score_cnt", "score_count");
        result.scoreCount = count;
        long comments = Series.firstLong(data, "comment_cnt", "comment_count");
        if (comments == 0 && info != null)
            comments = Series.firstLong(info, "comment_cnt", "comment_count");
        result.commentCount = comments;
    }

    private static void readCreatorGroups(SeriesSupplement result, JSONObject response) {
        JSONObject data = response == null ? null : response.optJSONObject("data");
        JSONArray groups = data == null ? null : data.optJSONArray("main_creator_user_list");
        if (groups == null) return;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            if (group == null) continue;
            String kind = group.optString("group_type", "").trim();
            JSONArray users = group.optJSONArray("ugc_user_infos");
            if (users == null) {
                JSONObject single = group.optJSONObject("ugc_user_infos");
                if (single != null) users = new JSONArray().put(single);
            }
            if (users == null) continue;
            for (int j = 0; j < users.length(); j++) {
                Object rawUser = users.opt(j);
                JSONObject user = rawUser instanceof JSONObject ? (JSONObject) rawUser : null;
                JSONObject base = user == null ? null : user.optJSONObject("base_info");
                if (base == null) base = user;
                if (base == null) continue;
                String name = Series.firstText(base, "user_name", "nickname", "name");
                if (name.isEmpty()) continue;
                String avatar = Series.firstText(base, "user_avatar", "avatar");
                // base_info.description is a creator biography, not a character name.
                String role = "";
                if (kind.contains("出品")) {
                    if (result.producer.isEmpty()) {
                        result.producer = name;
                        result.producerAvatar = avatar;
                    }
                    continue;
                }
                if (!seen.add(kind + "\n" + name + "\n" + role)) continue;
                Series.Cast cast = new Series.Cast();
                cast.name = name;
                cast.role = role;
                cast.avatar = avatar;
                cast.type = kind;
                result.cast.add(cast);
                if (result.cast.size() >= 20) return;
            }
        }
    }

    /** 手机、官网完整结果、官网建议依次降级，展示前独立核对作品详情。 */
    public JSONObject search(String query) throws IOException {
        return search(query, new OfficialWebSearch());
    }

    JSONObject search(String query, SearchFallback.Website website) throws IOException {
        SearchFallback.validQuery(query);
        SearchFallback.checkCanceled(null);
        String[] identity = requestCommittedIdentity();
        return SearchFallback.search(query,
                text -> get("/reading/bookapi/search/tab/v",
                        SearchProtocol.query(text, "0", "", ""), identity),
                website,
                ids -> searchDetails(ids, identity));
    }

    private Map<String, SeasonMatcher.Metadata> searchDetails(List<String> ids, String[] identity)
            throws IOException {
        JSONObject raw = post("/novel/player/multi_video_detail/v1/",
                episodesBody(join(ids)), identity);
        return verifiedSearchDetails(ids, raw);
    }

    /** One malformed/missing candidate must not discard other verified search hits. */
    static Map<String, SeasonMatcher.Metadata> verifiedSearchDetails(List<String> ids, JSONObject raw) throws IOException {
        JSONObject data = raw == null ? null : raw.optJSONObject("data");
        if (data == null || raw.optInt("code", 0) != 0) throw SeasonMatcher.unavailable();
        Map<String, SeasonMatcher.Metadata> out = new LinkedHashMap<>();
        for (String id : ids) {
            JSONObject entry = data.optJSONObject(id);
            JSONObject video = entry == null ? null : entry.optJSONObject("video_data");
            try { out.put(id, SeasonMatcher.Metadata.fromIdentity(id, video)); }
            catch (IOException unavailable) { /* Keep independently verified neighbors. */ }
        }
        return out;
    }

    /** 季发现用的有界搜索，搜索结果仅作为待核对官方详情的候选。 */
    public List<Series> seasonSearch(String query) throws IOException {
        final String[][] identity = new String[1][];
        return SeasonSearch.find(query, q -> {
            if (identity[0] == null) identity[0] = requestCommittedIdentity();
            return get("/reading/bookapi/search/tab/v", q, identity[0]);
        });
    }

    /** 季发现复用候选来源，官方季关系及集数仍由 SeasonRepository 单独核验。 */
    public SeasonDiscovery.Result seasonDiscovery(String query) throws IOException {
        final String[][] identity = new String[1][];
        return SeasonDiscovery.discover(query, params -> {
            if (identity[0] == null) identity[0] = requestCommittedIdentity();
            return get("/reading/bookapi/search/tab/v", params, identity[0]);
        }, new OfficialWebSearch());
    }

    /** 官方季身份；批量响应可省略集列表，匹配成员由仓库补单剧详情。 */
    public Map<String, SeasonMatcher.Metadata> seasonDetails(List<String> seriesIds) throws IOException {
        Map<String, SeasonMatcher.Metadata> out = new LinkedHashMap<>();
        if (seriesIds == null) throw SeasonMatcher.unavailable();
        List<String> ids = new ArrayList<>(); java.util.Set<String> seen = new java.util.HashSet<>();
        for (String id : seriesIds) {
            if (!SeasonMatcher.validId(id)) throw SeasonMatcher.unavailable();
            if (seen.add(id)) ids.add(id);
        }
        for (int start = 0; start < ids.size(); start += META_BATCH) {
            List<String> batch = ids.subList(start, Math.min(start + META_BATCH, ids.size()));
            JSONObject raw = post("/novel/player/multi_video_detail/v1/", episodesBody(join(batch)));
            // Missing optional entries leave a gap; the repository keeps verified neighbors.
            // A missing mandatory current series is still rejected at the repository boundary.
            out.putAll(verifiedSearchDetails(batch, raw));
        }
        return out;
    }
    /**
     * 剧集列表。
     *
     * 接口是 POST /novel/player/multi_video_detail/v1/，不是 episodes/v1/
     * （后者 404）。biz_param 的字段与桌面端一致，少一个都可能拿不到 video_list。
     */
    public JSONObject episodes(String seriesId) throws IOException {
        return post("/novel/player/multi_video_detail/v1/", episodesBody(seriesId));
    }

    /**
     * 构造 multi_video_detail 的请求体。
     *
     * series_id 支持**英文逗号拼接批量**：一次最多 20 个，30 个会被判
     * PARAM_INVALID（与桌面端 get_episodes_batch 的实测结论一致）。
     */
    private static String episodesBody(String seriesIds) throws IOException {
        org.json.JSONObject biz = new org.json.JSONObject();
        try {
            biz.put("detail_page_version", 0);
            biz.put("disable_digg_stat", false);
            biz.put("disable_video_relate_book", false);
            biz.put("need_all_video_definition", false);
            biz.put("need_mp4_align", false);
            biz.put("screen_width_px", "900");
            biz.put("source", 7);
            biz.put("use_os_player", false);
            biz.put("use_server_dns", false);
            org.json.JSONObject body = new org.json.JSONObject();
            body.put("biz_param", biz);
            body.put("series_id", seriesIds);
            return body.toString();
        } catch (org.json.JSONException e) {
            throw new IOException("请求构造失败", e);
        }
    }

    /** 一批最多拼多少个 series_id。30 个会被上游判参数错误。 */
    private static final int META_BATCH = 20;

    /** 剧集元数据（收藏列表补标题/封面用）。 */
    public static final class SeriesMeta {
        public String seriesId = "";
        public String title = "";
        public String cover = "";
        public int episodeCount;
    }

    /**
     * 批量取剧集元数据：标题 / 封面 / 集数。
     *
     * 为什么需要：云端书架接口（bookshelf/video/list/v）**只回 series_id**，
     * 没有标题和封面。不补齐的话收藏页只能显示一串数字。
     *
     * 取不到的系列不出现在返回 map 里（上游对部分 id 会回空 video_data），
     * 调用方按「没有元数据」处理即可，不影响其它条目。
     */
    public Map<String, SeriesMeta> seriesMeta(List<String> seriesIds) throws IOException {
        Map<String, SeriesMeta> out = new LinkedHashMap<>();
        if (seriesIds == null || seriesIds.isEmpty()) {
            return out;
        }
        // 去重 + 过滤明显非法 id，避免一个坏 id 让整批失败
        List<String> ids = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String s : seriesIds) {
            if (s == null || !s.matches("[0-9]{8,24}") || !seen.add(s)) {
                continue;
            }
            ids.add(s);
        }
        for (int from = 0; from < ids.size(); from += META_BATCH) {
            List<String> batch = ids.subList(from, Math.min(from + META_BATCH, ids.size()));
            JSONObject j;
            try {
                j = post("/novel/player/multi_video_detail/v1/", episodesBody(join(batch)));
            } catch (IOException e) {
                Log.w(TAG, "批量取元数据失败（跳过这一批）: " + e.getMessage());
                continue;
            }
            JSONObject data = j.optJSONObject("data");
            if (data == null) {
                continue;
            }
            for (String sid : batch) {
                JSONObject node = data.optJSONObject(sid);
                if (node == null) {
                    continue;
                }
                JSONObject vd = node.optJSONObject("video_data");
                if (vd == null) {
                    vd = node;
                }
                SeriesMeta m = new SeriesMeta();
                m.seriesId = sid;
                m.title = vd.optString("series_title", "");
                m.cover = vd.optString("series_cover", "");
                m.episodeCount = vd.optInt("episode_cnt", 0);
                // 系列封面偶尔为空，退到第一集的封面（竖版海报）
                if (m.cover.isEmpty()) {
                    JSONArray vl = vd.optJSONArray("video_list");
                    if (vl != null) {
                        for (int i = 0; i < vl.length(); i++) {
                            JSONObject e = vl.optJSONObject(i);
                            String c = e == null ? "" : e.optString("episode_cover",
                                    e.optString("cover", ""));
                            if (!c.isEmpty()) {
                                m.cover = c;
                                break;
                            }
                        }
                    }
                }
                if (!m.title.isEmpty() || !m.cover.isEmpty()) {
                    out.put(sid, m);
                }
            }
        }
        return out;
    }

    private static String join(List<String> ids) {
        StringBuilder sb = new StringBuilder();
        for (String s : ids) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(s);
        }
        return sb.toString();
    }

    /**
     * 解析集列表，返回 [{vid, num, title}, ...]，按集号升序。
     *
     * 响应结构（实测 2026-11-03）：
     *   data[series_id].video_data.video_list[] → {vid, vid_index, title}
     * 注意是 data 以 **series_id 为键**再套 video_data，不是 data.video_list。
     * 拿不到 vid 的条目直接丢掉（没有 vid 就取不了流）。
     */
    /**
     * Locate one series entry inside a detail response. Legacy envelopes may
     * omit the keyed series ID, but only explicit matching metadata identifies
     * a replacement and ambiguous matches are rejected.
     */
    public static JSONObject episodeNode(JSONObject resp, String seriesId) {
        if (resp == null || seriesId == null || seriesId.isEmpty()) return null;
        JSONObject data = resp.optJSONObject("data");
        if (data == null) return null;
        JSONObject node = data.optJSONObject(seriesId);
        if (node != null) return node;
        JSONObject found = null;
        java.util.Iterator<String> it = data.keys();
        while (it.hasNext()) {
            JSONObject candidate = data.optJSONObject(it.next());
            if (!episodeIdentityMatches(candidate, seriesId)) continue;
            if (found != null) return null;
            found = candidate;
        }
        return found;
    }

    public static JSONArray parseEpisodes(JSONObject resp, String seriesId) {
        JSONArray out = new JSONArray();
        if (resp == null || seriesId == null || seriesId.isEmpty()
                || resp.optInt("code", resp.optInt("status_code", 0)) != 0) return out;
        JSONObject node = episodeNode(resp, seriesId);
        if (node == null) return out;
        JSONObject vd = node.optJSONObject("video_data");
        if (vd == null) {
            vd = node;
        }
        String entryId = node.optString("series_id", "");
        String videoId = vd.optString("series_id", "");
        if ((!entryId.isEmpty() && !seriesId.equals(entryId))
                || (!videoId.isEmpty() && !seriesId.equals(videoId))) return out;
        JSONArray list = vd.optJSONArray("video_list");
        if (list == null) {
            return out;
        }
        java.util.List<JSONObject> tmp = new java.util.ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String vid = o.optString("vid", "");
            if (vid.isEmpty()) {
                vid = o.optString("video_id", "");
            }
            if (vid.isEmpty()) {
                continue;
            }
            JSONObject item = new JSONObject();
            try {
                item.put("vid", vid);
                item.put("num", o.optInt("vid_index", i + 1));
                item.put("title", o.optString("title", ""));
                tmp.add(item);
            } catch (Exception ignored) {
            }
        }
        // 按集号排序：上游返回顺序不保证
        java.util.Collections.sort(tmp, (a, b) ->
                Integer.compare(a.optInt("num"), b.optInt("num")));
        for (JSONObject o : tmp) {
            out.put(o);
        }
        return out;
    }

    private static boolean episodeIdentityMatches(JSONObject entry, String requested) {
        if (entry == null) return false;
        JSONObject video = entry.optJSONObject("video_data");
        String entryId = entry.optString("series_id", "");
        String videoId = video == null ? "" : video.optString("series_id", "");
        return (requested.equals(entryId) || requested.equals(videoId))
                && (entryId.isEmpty() || requested.equals(entryId))
                && (videoId.isEmpty() || requested.equals(videoId));
    }

    /**
     * 取流。**必须带 need_all_video_definition=1**，否则只回一档 360p。
     *
     * 实测（MuMu / 2026-11-03）：参数生效的前提是 iid 为服务端注册过的值。
     * 用随机 iid 时同一个请求返回 video_list=[] 且 auto_definition=360p，
     * 换成已注册身份后立刻回 5 档（360p~1080p，全 bytevc1）。
     */
    public JSONObject videoModel(String vid) throws IOException {
        if (!PlaybackV5.isVideoId(vid)) throw new IOException("分集编号无效");
        checkCancelled();
        // Search and every playback route share one committed snapshot; an
        // uncommitted identity must short-circuit before any route is touched.
        String[] identity = requestCommittedIdentity();
        PlaybackRouteConfig.Snapshot routes = routes();
        IOException lastError = null;
        JSONObject lastTabResponse = null;
        List<PlaybackRouteConfig.Route> routeList = routes.routes;
        for (int routeIndex = 0; routeIndex < routeList.size(); routeIndex++) {
            checkCancelled();
            PlaybackRouteConfig.Route route = routeList.get(routeIndex);
            boolean lastRoute = routeIndex == routeList.size() - 1;
            // A normal route uses the best learned host. The last route gets a
            // second attempt on the next host (or the same host when only one
            // mirror exists) so a single-route manifest still survives a dead
            // primary mirror without multiplying traffic on every fallback.
            int attempts = lastRoute
                    || PlaybackRouteConfig.KIND_VIDEO_TAB_SINGLE.equals(route.kind) ? 2 : 1;
            List<String> tried = new ArrayList<>(attempts);
            for (int attempt = 0; attempt < attempts; attempt++) {
                checkCancelled();
                long now = clock.nowMillis();
                List<String> ordered = PlaybackRouteRuntime.orderedHosts(
                        routes, routeHealth, now);
                String host;
                try {
                    host = chooseHost(ordered, tried);
                } catch (IOException error) {
                    lastError = error;
                    break;
                }
                tried.add(host);
                try {
                    JSONObject response = executePlaybackRoute(
                            route, host, vid, identity, routes, now);
                    rejectTerminalBusinessCode(response);
                    int tracks = trackCount(response);
                    Log.d(TAG, route.kind + " code=" + businessCode(response)
                            + " tracks=" + tracks);
                    JSONObject model = findVideoModel(response, vid);
                    boolean tab = route.kind.startsWith("video_tab_");
                    if (model != null && (!tab || tracks >= 2)) {
                        routeHealth.recordSuccess(host);
                        return response;
                    }
                    if (tab) lastTabResponse = response;
                    // The host answered with valid JSON, so it is not a mirror
                    // failure even when this contract returned no usable model.
                    routeHealth.recordSuccess(host);
                } catch (TerminalPlaybackException error) {
                    throw error;
                } catch (RouteFailure error) {
                    rethrowIfCancelled(error);
                    if (error.hostFailure) routeHealth.recordFailure(host);
                    // Non-host failures (empty 200, 429/4xx, malformed body,
                    // signing/config) leave prior host health untouched.
                    lastError = error;
                    Log.w(TAG, route.kind + " 失败，保留后续兜底");
                } catch (InterruptedIOException error) {
                    rethrowIfCancelled(error);
                    throw error;
                } catch (IOException error) {
                    rethrowIfCancelled(error);
                    // Signing or local configuration failures are not host failures.
                    lastError = error;
                    Log.w(TAG, route.kind + " 失败，保留后续兜底");
                }
            }
        }
        if (lastTabResponse != null) return lastTabResponse;
        throw lastError == null ? new IOException("接口无响应") : lastError;
    }

    private static final class TerminalPlaybackException extends IOException {
        TerminalPlaybackException(String message) { super(message); }
    }

    private static final class RouteFailure extends IOException {
        final boolean hostFailure;

        RouteFailure(String message, boolean hostFailure) {
            super(message);
            this.hostFailure = hostFailure;
        }
    }

    private static String chooseHost(List<String> ordered, List<String> tried)
            throws IOException {
        if (ordered == null || ordered.isEmpty()) throw new IOException("接口线路无效");
        for (String host : ordered) {
            if (!tried.contains(host)) return host;
        }
        return ordered.get(0);
    }

    private JSONObject executePlaybackRoute(PlaybackRouteConfig.Route route, String host,
                                            String vid, String[] identity,
                                            PlaybackRouteConfig.Snapshot routes, long now)
            throws IOException {
        String baseUrl = "https://" + host;
        try {
            JSONObject response;
            switch (route.kind) {
                case PlaybackRouteConfig.KIND_PLAYER_BUCKET:
                    response = legacyPlayerBucketModel(baseUrl, route.path, vid, identity, routes, now);
                    break;
                case PlaybackRouteConfig.KIND_MULTI_BUCKET:
                    response = multiBucketModel(baseUrl, route.path, vid, identity, routes, now);
                    break;
                case PlaybackRouteConfig.KIND_SINGLE:
                    response = singleVideoModel(baseUrl, route.path, vid, identity, routes, now);
                    break;
                case PlaybackRouteConfig.KIND_VIDEO_TAB_MULTI:
                    response = videoTabMultiModel(baseUrl, route.path, vid, identity, routes, now);
                    break;
                case PlaybackRouteConfig.KIND_VIDEO_TAB_SINGLE:
                    response = videoTabSingleModel(baseUrl, route.path, vid, identity, routes, now);
                    break;
                default:
                    throw new RouteFailure("不支持的播放线路", false);
            }
            if (response == null) throw new RouteFailure("接口无响应", true);
            return response;
        } catch (TerminalPlaybackException error) {
            throw error;
        } catch (RouteFailure error) {
            throw error;
        } catch (RequestSigner.SigningException error) {
            throw new RouteFailure(error.getMessage(), false);
        } catch (InterruptedIOException error) {
            rethrowIfCancelled(error);
            throw error;
        } catch (IOException error) {
            rethrowIfCancelled(error);
            throw new RouteFailure(error.getMessage() == null ? "接口无响应" : error.getMessage(), true);
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("播放请求已取消");
    }

    private static boolean cancelled(Throwable error) {
        return Thread.currentThread().isInterrupted()
                || (error instanceof InterruptedIOException
                && "播放请求已取消".equals(error.getMessage()));
    }

    private static void rethrowIfCancelled(IOException error) throws IOException {
        if (cancelled(error)) {
            if (!Thread.currentThread().isInterrupted()) Thread.currentThread().interrupt();
            if (error instanceof InterruptedIOException
                    && "播放请求已取消".equals(error.getMessage())) throw error;
            throw new InterruptedIOException("播放请求已取消");
        }
    }

    private static void requireTerminalHttp(Reply reply) throws IOException {
        if (reply.code == 401 || reply.code == 403)
            throw new TerminalPlaybackException("手机登录态已失效，请重新登录后播放");
    }

    private static JSONObject playbackJson(Reply reply) throws IOException {
        requireTerminalHttp(reply);
        if (!reply.ok()) {
            // Match the desktop tracker: only real transport errors and 5xx
            // gateway failures cool a host. Empty HTTP 200, rate limiting and
            // other 4xx responses are contract/upstream conditions and must not
            // amplify mirror switching.
            boolean hostFailure = reply.code >= 500;
            throw new RouteFailure("接口无响应（HTTP " + reply.code + "）", hostFailure);
        }
        try {
            return new JSONObject(reply.body);
        } catch (Exception error) {
            throw new RouteFailure("响应格式异常", false);
        }
    }

    private static int businessCode(JSONObject response) {
        if (response == null) return 0;
        Object raw = response.has("code") ? response.opt("code")
                : response.has("Code") ? response.opt("Code") : null;
        if (raw == null) return 0;
        try { return Integer.parseInt(String.valueOf(raw)); }
        catch (NumberFormatException error) { return 0; }
    }

    private static void rejectTerminalBusinessCode(JSONObject response) throws IOException {
        int code = businessCode(response);
        if (code == 401 || code == 403 || code == 8 || code == 1001)
            throw new TerminalPlaybackException("手机登录态已失效，请重新登录后播放");
        if (code == 110001 || code == 100001 || code == 100002)
            throw new TerminalPlaybackException("手机播放暂时受限，请稍后重试");
    }

    /** Existing gzip signed player-bucket route. */
    private JSONObject legacyPlayerBucketModel(String baseUrl, String path, String vid,
                                               String[] identity,
                                               PlaybackRouteConfig.Snapshot routes,
                                               long now) throws IOException {
        org.json.JSONObject biz = new org.json.JSONObject();
        try {
            biz.put("detail_page_version", 0);
            biz.put("device_level", 3);
            biz.put("disable_digg_stat", false);
            biz.put("disable_video_relate_book", false);
            biz.put("need_all_video_definition", true);
            biz.put("need_mp4_align", false);
            biz.put("use_os_player", false);
            biz.put("use_server_dns", true);
            biz.put("use_server_dns_scene", "cold_start_stage");
            biz.put("video_platform", 1024);
            org.json.JSONObject map = new org.json.JSONObject();
            map.put("1004", new org.json.JSONArray().put(vid));
            org.json.JSONObject body = new org.json.JSONObject();
            body.put("biz_param", biz);
            body.put("mixed_video_id_map", map);
            body.put("dr_scene", "player");
            Reply reply = postLegacyReply(baseUrl, path, body.toString(), identity,
                    routes, now, true);
            return playbackJson(reply);
        } catch (org.json.JSONException error) {
            throw new RouteFailure("请求格式异常", false);
        }
    }

    /** Older batch route retained as a bounded fallback. */
    private JSONObject multiBucketModel(String baseUrl, String path, String vid,
                                        String[] identity,
                                        PlaybackRouteConfig.Snapshot routes, long now)
            throws IOException {
        org.json.JSONObject biz = new org.json.JSONObject();
        try {
            biz.put("detail_page_version", 0);
            biz.put("device_level", 3);
            biz.put("disable_digg_stat", false);
            biz.put("disable_video_relate_book", false);
            biz.put("need_all_video_definition", true);
            biz.put("need_mp4_align", false);
            biz.put("use_os_player", false);
            biz.put("use_server_dns", false);
            biz.put("video_platform", 1024);
            org.json.JSONObject map = new org.json.JSONObject();
            map.put("1004", new org.json.JSONArray().put(vid));
            org.json.JSONObject body = new org.json.JSONObject();
            body.put("biz_param", biz);
            body.put("mixed_video_id_map", map);
            Reply reply = postLegacyReply(baseUrl, path, body.toString(), identity,
                    routes, now, true);
            return playbackJson(reply);
        } catch (org.json.JSONException error) {
            throw new RouteFailure("请求格式异常", false);
        }
    }

    /** Official signed single-video fallback route. */
    private JSONObject singleVideoModel(String baseUrl, String path, String vid,
                                        String[] identity,
                                        PlaybackRouteConfig.Snapshot routes, long now)
            throws IOException {
        org.json.JSONObject biz = new org.json.JSONObject();
        try {
            biz.put("detail_page_version", 0);
            biz.put("device_level", 3);
            biz.put("disable_digg_stat", false);
            biz.put("disable_video_relate_book", false);
            biz.put("from_video_id", "");
            biz.put("need_all_video_definition", true);
            biz.put("need_mp4_align", false);
            biz.put("source", 1);
            biz.put("use_os_player", false);
            biz.put("use_server_dns", false);
            biz.put("video_platform", 3);
            org.json.JSONObject body = new org.json.JSONObject();
            body.put("video_id", vid);
            body.put("content_type", 1004);
            body.put("biz_param", biz);
            Reply reply = postLegacyReply(baseUrl, path, body.toString(), identity,
                    routes, now, true);
            return playbackJson(reply);
        } catch (org.json.JSONException error) {
            throw new RouteFailure("请求格式异常", false);
        }
    }

    private JSONObject videoTabMultiModel(String baseUrl, String path, String vid,
                                          String[] identity,
                                          PlaybackRouteConfig.Snapshot routes, long now)
            throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("video_id", vid);
        q.put("video_id_type", "0");
        q.put("device_level", "1");
        q.put("need_all_video_definition", "1");
        q.put("need_mp4_align", "0");
        q.put("use_os_player", "0");
        q.put("video_platform", "1024");
        q.put("source", "0");
        q.put("from_video_id", "");
        Reply reply = getPlaybackReply(baseUrl, path, q, identity, routes, now);
        return playbackJson(reply);
    }

    private JSONObject videoTabSingleModel(String baseUrl, String path, String vid,
                                           String[] identity,
                                           PlaybackRouteConfig.Snapshot routes, long now)
            throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("video_id", vid);
        q.put("need_all_video_definition", "1");
        Reply reply = getPlaybackReply(baseUrl, path, q, identity, routes, now);
        return playbackJson(reply);
    }

    /**
     * 数出响应里有多少档清晰度。
     *
     * 两个接口的外层结构不同：GET 是 data.video_model（JSON 字符串），
     * POST 是 data.<vid>.video_model（同样是字符串）。所以先按 vid 找，
     * 再按固定字段名找。
     */
    static int trackCount(JSONObject resp) {
        JSONObject vm = findVideoModel(resp, null);
        if (vm == null) {
            return 0;
        }
        Object list = vm.opt("video_list");
        if (list instanceof org.json.JSONArray) return ((org.json.JSONArray) list).length();
        if (list instanceof JSONObject) {
            JSONObject tracks = (JSONObject) list;
            int count = 0;
            java.util.Iterator<String> keys = tracks.keys();
            while (keys.hasNext()) if (tracks.optJSONObject(keys.next()) != null) count++;
            return count;
        }
        return 0;
    }

    /** 在响应里定位 video_model 对象，严格按请求 vid 分桶并兼容内联模型。 */
    public static JSONObject findVideoModel(JSONObject resp, String vid) {
        if (resp == null || !successEnvelope(resp)) return null;
        JSONObject data = resp.optJSONObject("data");
        if (data == null) return null;
        if (data.has("video_model_data"))
            return resolveVideoModelMap(data.opt("video_model_data"), vid);
        if (data.has("1004"))
            return resolveVideoModelMap(data.opt("1004"), vid);
        if (looksLikeVideoMap(data, vid))
            return resolveVideoModelMap(data, vid);
        if (data.has("video_model"))
            return decodeVideoModel(data.opt("video_model"));
        // Inline model directly under data (e.g. data.video_list).
        if (data.has("video_list")) return decodeVideoModel(data);
        return null;
    }

    private static boolean successEnvelope(JSONObject response) {
        if (response.has("code"))
            return "0".equals(String.valueOf(response.opt("code")));
        if (response.has("Code"))
            return "0".equals(String.valueOf(response.opt("Code")));
        return true;
    }

    private static boolean looksLikeVideoMap(JSONObject data, String vid) {
        java.util.Iterator<String> keys = data.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if ("video_model".equals(key)) continue;
            JSONObject entry = data.optJSONObject(key);
            if (entry != null && (entry.has("video_model") || entry.has("video_list")))
                return true;
        }
        return vid != null && data.optJSONObject(vid) != null
                && (data.has("video_model") || data.optJSONObject(vid).has("video_model"));
    }

    private static JSONObject resolveVideoModelMap(Object raw, String vid) {
        if (!(raw instanceof JSONObject)) return null;
        JSONObject map = (JSONObject) raw;
        String key = vid;
        if (key == null) {
            if (map.length() != 1) return null;
            key = map.keys().next();
        }
        if (!map.has(key)) return null;
        Object entry = map.opt(key);
        if (entry instanceof JSONObject) {
            JSONObject object = (JSONObject) entry;
            if (object.has("video_model"))
                return decodeVideoModel(object.opt("video_model"));
            if (object.has("video_list")) return decodeVideoModel(object);
            return null;
        }
        return decodeVideoModel(entry);
    }

    private static JSONObject decodeVideoModel(Object raw) {
        for (int depth = 0; depth < 4; depth++) {
            if (raw instanceof String) {
                String text = (String) raw;
                if (text.isEmpty()) return null;
                try { raw = new JSONObject(text); }
                catch (Exception ignored) { return null; }
            }
            if (!(raw instanceof JSONObject)) return null;
            JSONObject object = (JSONObject) raw;
            if (object.length() == 0) return null;
            if (!object.has("video_list") && object.has("video_model")) {
                raw = object.opt("video_model");
                continue;
            }
            return object;
        }
        return null;
    }

    /**
     * PC-client parity: some models pin ByteVC2 file ids that TVs cannot decode.
     * The model carries an official signed fallback_api; drop force_fids and ask
     * for codec_type=1 to obtain the compatible (H.264/HEVC) rendition.
     * No website path is used.
     */
    public JSONObject compatibleVideoModel(JSONObject model, String vid) throws IOException {
        if (model == null) return null;
        String fallback = model.optString("fallback_api", "");
        if (fallback.isEmpty()) {
            JSONObject data = model.optJSONObject("data");
            if (data != null) fallback = data.optString("fallback_api", "");
        }
        if (fallback.isEmpty()) return null;
        java.net.URI uri;
        try { uri = java.net.URI.create(fallback); } catch (IllegalArgumentException error) { return null; }
        String host = uri.getHost();
        if (host == null || !(host.equals("snssdk.com") || host.endsWith(".snssdk.com")
                || host.equals("bytedance.com") || host.endsWith(".bytedance.com"))) return null;
        java.util.List<String> pairs = new java.util.ArrayList<>();
        String query = uri.getRawQuery();
        if (query != null) {
            for (String part : query.split("&")) {
                if (part.isEmpty()) continue;
                String key = part;
                int eq = part.indexOf('=');
                if (eq >= 0) key = part.substring(0, eq);
                if ("force_fids".equals(key) || "codec_type".equals(key)) continue;
                pairs.add(part);
            }
        }
        pairs.add("codec_type=1");
        String endpoint = uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath() + "?" + String.join("&", pairs);
        String[] identity = requestCommittedIdentity();
        Reply response = transport.get(endpoint, headers(false), signerFor(identity));
        if (!response.ok()) return null;
        JSONObject payload;
        try { payload = new JSONObject(response.body); } catch (org.json.JSONException error) { return null; }
        if (payload.optInt("code", -1) != 0) return null;
        JSONObject info = payload.optJSONObject("video_info");
        if (info == null || info.optInt("code", -1) != 0) return null;
        JSONObject data = info.optJSONObject("data");
        if (data == null) return null;
        try {
        // The compatible model may deliver base64 URL envelopes plus a per-model
        // key_seed. Decode them exactly as the desktop provider does; otherwise
        // the downloader receives ciphertext instead of an https URL.
        String seed = data.optString("key_seed", model.optString("key_seed", ""));
        if (!seed.isEmpty()) {
            org.json.JSONArray rows = data.optJSONArray("video_list");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    for (String field : new String[]{"main_url", "backup_url_1", "backup_url",
                            "backup_url_2", "backup_url_3"}) {
                        String value = row.optString(field, "");
                        if (value.isEmpty() || value.startsWith("http")) continue;
                        String plain = PlaybackUrlCodec.decode(value, seed);
                        if (plain != null) row.put(field, plain);
                    }
                }
            }
        }
        } catch (org.json.JSONException error) { return null; }
        return data;
    }
}
