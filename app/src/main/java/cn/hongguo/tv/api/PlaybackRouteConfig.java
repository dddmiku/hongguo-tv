package cn.hongguo.tv.api;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Validated, data-only playback route manifest shared with the desktop client.
 *
 * The manifest can reorder official hosts and known request contracts, and can
 * override a small allowlist of playback header constants. It cannot inject a
 * host, URL, query, signing algorithm, executable code or account material.
 * Version fields are read-only metadata: device registration and the native
 * signer stay on the APK's pinned profile until a reviewed release migrates
 * them together.
 */
final class PlaybackRouteConfig {
    static final String MANIFEST_URL =
            "https://raw.githubusercontent.com/dddmiku/hongguo-desktop/main/service/api-runtime.json";
    static final String MANIFEST_HOST = "raw.githubusercontent.com";
    static final String MANIFEST_PATH =
            "/dddmiku/hongguo-desktop/main/service/api-runtime.json";
    static final String MANIFEST_GHPROXY_URL =
            "https://ghproxy.net/https://raw.githubusercontent.com/dddmiku/hongguo-desktop/main/service/api-runtime.json";
    static final String MANIFEST_GHPROXY_HOST = "ghproxy.net";
    static final String MANIFEST_GHPROXY_PATH =
            "/https://raw.githubusercontent.com/dddmiku/hongguo-desktop/main/service/api-runtime.json";
    static final String MANIFEST_GHPROXY2_URL =
            "https://gh-proxy.com/https://raw.githubusercontent.com/dddmiku/hongguo-desktop/main/service/api-runtime.json";
    static final String MANIFEST_GHPROXY2_HOST = "gh-proxy.com";
    static final String MANIFEST_GHPROXY2_PATH = MANIFEST_GHPROXY_PATH;
    static final String MANIFEST_CDN_URL =
            "https://cdn.jsdelivr.net/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json";
    static final String MANIFEST_CDN_HOST = "cdn.jsdelivr.net";
    static final String MANIFEST_CDN_PATH =
            "/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json";
    static final String MANIFEST_FASTLY_URL =
            "https://fastly.jsdelivr.net/gh/dddmiku/hongguo-desktop@main/service/api-runtime.json";
    static final String MANIFEST_FASTLY_HOST = "fastly.jsdelivr.net";
    static final String MANIFEST_FASTLY_PATH = MANIFEST_CDN_PATH;
    static final int MAX_MANIFEST_BYTES = 16384;
    static final int MAX_HOSTS = 8;
    static final int MAX_ROUTES = 8;
    static final int DEFAULT_REFRESH_SECONDS = 900;
    static final int MIN_REFRESH_SECONDS = 300;
    static final int MAX_REFRESH_SECONDS = 21600;
    static final int MAX_PROFILE_HEADERS = 10;

    static final String KIND_PLAYER_BUCKET = "player_bucket";
    static final String KIND_MULTI_BUCKET = "multi_bucket";
    static final String KIND_SINGLE = "single";
    static final String KIND_VIDEO_TAB_MULTI = "video_tab_multi";
    static final String KIND_VIDEO_TAB_SINGLE = "video_tab_single";

    private static final Pattern HOST_PATTERN = Pattern.compile(
            "^(?:api[a-z0-9-]*\\.fqnovel\\.com|reading\\.snssdk\\.com)$");
    private static final Pattern ROUTE_ID_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{0,31}$");
    private static final Pattern PATH_PATTERN = Pattern.compile(
            "^/[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*/?$");
    private static final Pattern VERSION_NAME_PATTERN =
            Pattern.compile("^[0-9]{1,4}(?:\\.[0-9]{1,4}){1,3}$");
    private static final Pattern DIGITS_PATTERN = Pattern.compile("^[1-9][0-9]{0,11}$");
    private static final Pattern HEADER_SAFE_PATTERN = Pattern.compile("^[\\x20-\\x7e]{1,200}$");

    private static final Set<String> MANIFEST_KEYS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "schemaVersion", "revision", "playbackHosts", "refreshSeconds",
                    "playbackRoutes", "playbackProfile")));
    private static final Set<String> ROUTE_KEYS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList("id", "kind", "method", "path")));
    private static final Set<String> PROFILE_KEYS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList("headers", "versionCode", "versionName")));
    private static final Set<String> PROFILE_HEADERS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "lc", "sdk-version", "x-vc-bdturing-sdk-version",
                    "passport-sdk-version", "accept", "accept-encoding",
                    "content-type", "x-xs-from-web", "x-tt-store-region",
                    "x-tt-store-region-src")));

    static final class ManifestSource {
        final String url;
        final String host;
        final String path;

        ManifestSource(String url, String host, String path) {
            this.url = url;
            this.host = host;
            this.path = path;
        }
    }

    static final List<ManifestSource> MANIFEST_SOURCES = Collections.unmodifiableList(
            Arrays.asList(
                    new ManifestSource(MANIFEST_URL, MANIFEST_HOST, MANIFEST_PATH),
                    new ManifestSource(MANIFEST_GHPROXY_URL, MANIFEST_GHPROXY_HOST,
                            MANIFEST_GHPROXY_PATH),
                    new ManifestSource(MANIFEST_GHPROXY2_URL, MANIFEST_GHPROXY2_HOST,
                            MANIFEST_GHPROXY2_PATH),
                    new ManifestSource(MANIFEST_CDN_URL, MANIFEST_CDN_HOST, MANIFEST_CDN_PATH),
                    new ManifestSource(MANIFEST_FASTLY_URL, MANIFEST_FASTLY_HOST,
                            MANIFEST_FASTLY_PATH)));

    static final List<String> BUILTIN_HOSTS = Collections.unmodifiableList(Arrays.asList(
            "api5-normal-sinfonlinea.fqnovel.com",
            "api5-normal-sinfonlineb.fqnovel.com",
            "api5-normal-sinfonlinec.fqnovel.com",
            "reading.snssdk.com",
            "api3-normal-sinfonlinea.fqnovel.com",
            "api3-normal-sinfonlineb.fqnovel.com",
            "api5-normal.fqnovel.com",
            "api.fqnovel.com"));

    static final List<Route> BUILTIN_ROUTES = Collections.unmodifiableList(Arrays.asList(
            new Route("player", KIND_PLAYER_BUCKET, "POST",
                    "/novel/player/multi_video_model/player/v1"),
            new Route("single", KIND_SINGLE, "POST",
                    "/novel/player/video_model/v1/"),
            new Route("tab-single", KIND_VIDEO_TAB_SINGLE, "GET",
                    "/reading/bookapi/video_tab/video_model/v1/"),
            new Route("multi", KIND_MULTI_BUCKET, "POST",
                    "/novel/player/multi_video_model/v1/"),
            new Route("tab-multi", KIND_VIDEO_TAB_MULTI, "GET",
                    "/reading/bookapi/video_tab/multi_video_model/v1/")));

    static final Profile BUILTIN_PROFILE = new Profile(
            Collections.<String, String>emptyMap(), "", "");

    static final Snapshot BUILTIN = new Snapshot(
            0, 0L, DEFAULT_REFRESH_SECONDS, Collections.<String>emptyList(),
            BUILTIN_HOSTS, BUILTIN_ROUTES, BUILTIN_PROFILE, "builtin");

    private PlaybackRouteConfig() { }

    static final class ManifestException extends Exception {
        ManifestException(String message) { super(message); }
    }

    static final class Route {
        final String id;
        final String kind;
        final String method;
        final String path;

        Route(String id, String kind, String method, String path) {
            this.id = id;
            this.kind = kind;
            this.method = method;
            this.path = path;
        }

        boolean isGet() { return "GET".equals(method); }

        JSONObject toJson() throws JSONException {
            return new JSONObject()
                    .put("id", id)
                    .put("kind", kind)
                    .put("method", method)
                    .put("path", path);
        }
    }

    static final class Profile {
        final Map<String, String> headers;
        final String versionCode;
        final String versionName;

        Profile(Map<String, String> headers, String versionCode, String versionName) {
            this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.versionCode = versionCode == null ? "" : versionCode;
            this.versionName = versionName == null ? "" : versionName;
        }

        boolean isEmpty() {
            return headers.isEmpty() && versionCode.isEmpty() && versionName.isEmpty();
        }

        JSONObject toJson() throws JSONException {
            JSONObject out = new JSONObject();
            if (!headers.isEmpty()) {
                JSONObject values = new JSONObject();
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    values.put(entry.getKey(), entry.getValue());
                }
                out.put("headers", values);
            }
            if (!versionCode.isEmpty()) out.put("versionCode", versionCode);
            if (!versionName.isEmpty()) out.put("versionName", versionName);
            return out;
        }
    }

    static final class Snapshot {
        final int revision;
        final long fetchedAtMs;
        final int refreshSeconds;
        final List<String> remoteHosts;
        final List<String> effectiveHosts;
        final List<Route> routes;
        final Profile profile;
        final String fingerprint;

        Snapshot(int revision, long fetchedAtMs, int refreshSeconds,
                 List<String> remoteHosts, List<String> effectiveHosts,
                 List<Route> routes, Profile profile, String fingerprint) {
            this.revision = revision;
            this.fetchedAtMs = fetchedAtMs;
            this.refreshSeconds = refreshSeconds;
            this.remoteHosts = Collections.unmodifiableList(new ArrayList<>(remoteHosts));
            this.effectiveHosts = Collections.unmodifiableList(new ArrayList<>(effectiveHosts));
            this.routes = Collections.unmodifiableList(new ArrayList<>(routes));
            this.profile = profile;
            this.fingerprint = fingerprint;
        }

        boolean isFresh(long nowMs) {
            if (revision <= 0 || fetchedAtMs <= 0 || nowMs < fetchedAtMs) return false;
            return nowMs - fetchedAtMs < refreshSeconds * 1000L;
        }

        Map<String, String> effectiveHeaders() {
            Map<String, String> out = new LinkedHashMap<>();
            out.put("accept", "application/json; charset=utf-8,application/x-protobuf");
            out.put("accept-encoding", "gzip");
            out.put("content-type", "application/json; charset=utf-8");
            out.put("x-xs-from-web", "0");
            out.put("x-vc-bdturing-sdk-version", "4.0.3.cn");
            out.put("lc", "101");
            out.put("sdk-version", "2");
            out.put("passport-sdk-version",
                    cn.hongguo.tv.account.DeviceRegistration.passportSdkVersion());
            out.put("x-tt-store-region", "cn-sc");
            out.put("x-tt-store-region-src", "uid");
            out.putAll(profile.headers);
            return Collections.unmodifiableMap(out);
        }

        JSONObject toCacheJson() throws JSONException {
            JSONObject out = new JSONObject()
                    .put("schemaVersion", 1)
                    .put("revision", revision)
                    .put("fetchedAt", fetchedAtMs)
                    .put("refreshSeconds", refreshSeconds)
                    .put("playbackHosts", new JSONArray(remoteHosts));
            JSONArray routeArray = new JSONArray();
            for (Route route : routes) routeArray.put(route.toJson());
            out.put("playbackRoutes", routeArray);
            if (!profile.isEmpty()) out.put("playbackProfile", profile.toJson());
            return out;
        }
    }

    static boolean validHostName(String value) {
        return value != null && value.length() <= 253
                && value.equals(value.trim().toLowerCase(Locale.ROOT))
                && HOST_PATTERN.matcher(value).matches();
    }

    /** Exact allowlist match; source URLs are fixed HTTPS URLs without query or userinfo. */
    static ManifestSource manifestSource(String url) {
        if (url == null) return null;
        for (ManifestSource source : MANIFEST_SOURCES) {
            if (source.url.equals(url)) return source;
        }
        return null;
    }

    static Snapshot parseManifest(String json, Snapshot cached, long nowMs)
            throws ManifestException {
        if (nowMs <= 0) throw new ManifestException("manifest time invalid");
        Parsed parsed = parse(json, false);
        if (cached != null && cached.revision > 0) {
            if (parsed.revision < cached.revision) {
                throw new ManifestException("manifest revision rolled back");
            }
            if (parsed.revision == cached.revision
                    && !parsed.fingerprint.equals(cached.fingerprint)) {
                throw new ManifestException("manifest changed at the same revision");
            }
        }
        return parsed.toSnapshot(nowMs);
    }

    static Snapshot parseCache(String json) throws ManifestException {
        Parsed parsed = parse(json, true);
        if (parsed.fetchedAtMs <= 0) throw new ManifestException("cache time invalid");
        return parsed.toSnapshot(parsed.fetchedAtMs);
    }

    private static final class Parsed {
        int revision;
        long fetchedAtMs;
        int refreshSeconds;
        List<String> hosts;
        List<Route> routes;
        Profile profile;
        String fingerprint;

        Snapshot toSnapshot(long fetchedAt) {
            return new Snapshot(revision, fetchedAt, refreshSeconds, hosts,
                    mergeHosts(hosts), routes, profile, fingerprint);
        }
    }

    private static Parsed parse(String json, boolean cacheMode) throws ManifestException {
        if (json == null || json.isEmpty() || json.length() > MAX_MANIFEST_BYTES) {
            throw new ManifestException("manifest size invalid");
        }
        try {
            JSONObject root = new JSONObject(json);
            Set<String> allowed = new LinkedHashSet<>(MANIFEST_KEYS);
            if (cacheMode) allowed.add("fetchedAt");
            for (java.util.Iterator<String> it = root.keys(); it.hasNext(); ) {
                if (!allowed.contains(it.next())) {
                    throw new ManifestException("manifest field not allowed");
                }
            }
            Parsed out = new Parsed();
            if (integer(root, "schemaVersion", -1) != 1) {
                throw new ManifestException("manifest schema invalid");
            }
            out.revision = integer(root, "revision", -1);
            if (out.revision < 1) throw new ManifestException("manifest revision invalid");
            out.refreshSeconds = root.has("refreshSeconds")
                    ? integer(root, "refreshSeconds", -1) : DEFAULT_REFRESH_SECONDS;
            if (out.refreshSeconds < MIN_REFRESH_SECONDS
                    || out.refreshSeconds > MAX_REFRESH_SECONDS) {
                throw new ManifestException("manifest refresh interval invalid");
            }
            out.hosts = parseHosts(root.optJSONArray("playbackHosts"));
            out.routes = root.has("playbackRoutes")
                    ? parseRoutes(root.optJSONArray("playbackRoutes")) : BUILTIN_ROUTES;
            out.profile = root.has("playbackProfile")
                    ? parseProfile(root.optJSONObject("playbackProfile")) : BUILTIN_PROFILE;
            if (cacheMode) {
                Object fetched = root.opt("fetchedAt");
                if (!(fetched instanceof Number) || fetched instanceof Double
                        || fetched instanceof Float) {
                    throw new ManifestException("cache timestamp invalid");
                }
                out.fetchedAtMs = ((Number) fetched).longValue();
                if (out.fetchedAtMs <= 0) {
                    throw new ManifestException("cache timestamp invalid");
                }
            }
            out.fingerprint = fingerprint(out);
            return out;
        } catch (JSONException error) {
            throw new ManifestException("manifest JSON invalid");
        }
    }

    private static int integer(JSONObject object, String key, int fallback)
            throws ManifestException {
        Object raw = object.opt(key);
        if (raw == null) return fallback;
        if (!(raw instanceof Number) || raw instanceof Double || raw instanceof Float) {
            throw new ManifestException("manifest integer invalid");
        }
        long value = ((Number) raw).longValue();
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new ManifestException("manifest integer invalid");
        }
        return (int) value;
    }

    private static List<String> parseHosts(JSONArray array) throws ManifestException {
        if (array == null || array.length() < 1 || array.length() > MAX_HOSTS) {
            throw new ManifestException("manifest hosts invalid");
        }
        List<String> out = new ArrayList<>();
        for (int index = 0; index < array.length(); index++) {
            Object raw = array.opt(index);
            if (!(raw instanceof String) || !validHostName((String) raw)) {
                throw new ManifestException("manifest host invalid");
            }
            if (!out.contains(raw)) out.add((String) raw);
        }
        return Collections.unmodifiableList(out);
    }

    private static List<Route> parseRoutes(JSONArray array) throws ManifestException {
        if (array == null || array.length() < 1 || array.length() > MAX_ROUTES) {
            throw new ManifestException("manifest routes invalid");
        }
        List<Route> out = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        Set<String> methodPaths = new LinkedHashSet<>();
        for (int index = 0; index < array.length(); index++) {
            JSONObject value = array.optJSONObject(index);
            if (value == null) throw new ManifestException("manifest route invalid");
            for (java.util.Iterator<String> it = value.keys(); it.hasNext(); ) {
                if (!ROUTE_KEYS.contains(it.next())) {
                    throw new ManifestException("manifest route field not allowed");
                }
            }
            String id = string(value, "id");
            String kind = string(value, "kind");
            String method = string(value, "method");
            String path = string(value, "path");
            if (!ROUTE_ID_PATTERN.matcher(id).matches() || !ids.add(id)) {
                throw new ManifestException("manifest route id invalid");
            }
            String expectedMethod = methodForKind(kind);
            if (expectedMethod == null || !expectedMethod.equals(method)) {
                throw new ManifestException("manifest route method invalid");
            }
            if (!validRoutePath(kind, path)) {
                throw new ManifestException("manifest route path invalid");
            }
            if (!methodPaths.add(method + "\n" + path)) {
                throw new ManifestException("manifest route path duplicated");
            }
            out.add(new Route(id, kind, method, path));
        }
        return Collections.unmodifiableList(out);
    }

    private static String methodForKind(String kind) {
        if (KIND_PLAYER_BUCKET.equals(kind) || KIND_MULTI_BUCKET.equals(kind)
                || KIND_SINGLE.equals(kind)) return "POST";
        if (KIND_VIDEO_TAB_MULTI.equals(kind) || KIND_VIDEO_TAB_SINGLE.equals(kind)) return "GET";
        return null;
    }

    private static boolean validRoutePath(String kind, String path) {
        if (path == null || path.length() > 160 || !PATH_PATTERN.matcher(path).matches()
                || path.contains("//") || path.contains("..") || path.contains("%")) {
            return false;
        }
        String prefix;
        if (KIND_PLAYER_BUCKET.equals(kind) || KIND_MULTI_BUCKET.equals(kind)) {
            prefix = "/novel/player/multi_video_model/";
        } else if (KIND_SINGLE.equals(kind)) {
            prefix = "/novel/player/video_model/";
        } else if (KIND_VIDEO_TAB_MULTI.equals(kind)) {
            prefix = "/reading/bookapi/video_tab/multi_video_model/";
        } else if (KIND_VIDEO_TAB_SINGLE.equals(kind)) {
            prefix = "/reading/bookapi/video_tab/video_model/";
        } else {
            return false;
        }
        if (!path.startsWith(prefix) || path.length() <= prefix.length()) return false;
        return true;
    }

    private static Profile parseProfile(JSONObject object) throws ManifestException {
        if (object == null) throw new ManifestException("manifest profile invalid");
        for (java.util.Iterator<String> it = object.keys(); it.hasNext(); ) {
            if (!PROFILE_KEYS.contains(it.next())) {
                throw new ManifestException("manifest profile field not allowed");
            }
        }
        Map<String, String> headers = new LinkedHashMap<>();
        if (object.has("headers")) {
            JSONObject values = object.optJSONObject("headers");
            if (values == null || values.length() > MAX_PROFILE_HEADERS) {
                throw new ManifestException("manifest profile headers invalid");
            }
            for (java.util.Iterator<String> it = values.keys(); it.hasNext(); ) {
                String name = it.next();
                if (!PROFILE_HEADERS.contains(name)) {
                    throw new ManifestException("manifest profile header not allowed");
                }
                Object raw = values.opt(name);
                if (!(raw instanceof String) || !validProfileHeader(name, (String) raw)) {
                    throw new ManifestException("manifest profile header value invalid");
                }
                headers.put(name, (String) raw);
            }
        }
        String versionCode = "";
        if (object.has("versionCode")) {
            Object raw = object.opt("versionCode");
            if (!(raw instanceof String)) throw new ManifestException("manifest versionCode invalid");
            versionCode = (String) raw;
            if (!DIGITS_PATTERN.matcher(versionCode).matches()) {
                throw new ManifestException("manifest versionCode invalid");
            }
        }
        String versionName = "";
        if (object.has("versionName")) {
            versionName = string(object, "versionName");
            if (versionName.length() > 32
                    || !VERSION_NAME_PATTERN.matcher(versionName).matches()) {
                throw new ManifestException("manifest versionName invalid");
            }
        }
        return new Profile(headers, versionCode, versionName);
    }

    private static boolean validProfileHeader(String name, String value) {
        return HEADER_SAFE_PATTERN.matcher(value).matches();
    }

    private static String string(JSONObject object, String key) throws ManifestException {
        Object raw = object.opt(key);
        if (!(raw instanceof String) || ((String) raw).isEmpty()) {
            throw new ManifestException("manifest string invalid");
        }
        return (String) raw;
    }

    private static List<String> mergeHosts(List<String> remote) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (remote != null) out.addAll(remote);
        out.addAll(BUILTIN_HOSTS);
        return Collections.unmodifiableList(new ArrayList<>(out));
    }

    private static String fingerprint(Parsed parsed) {
        StringBuilder value = new StringBuilder();
        value.append(parsed.revision).append('\n')
                .append(parsed.refreshSeconds).append('\n')
                .append(parsed.hosts).append('\n');
        for (Route route : parsed.routes) {
            value.append(route.id).append('|').append(route.kind).append('|')
                    .append(route.method).append('|').append(route.path).append('\n');
        }
        Map<String, String> sorted = new TreeMap<>(parsed.profile.headers);
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            value.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
        }
        value.append(parsed.profile.versionCode).append('|')
                .append(parsed.profile.versionName);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte item : digest) hex.append(String.format(Locale.ROOT, "%02x", item & 255));
            return hex.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
