package cn.hongguo.tv.cache;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure cover-cache identity rules.
 *
 * Only the public image CDNs are cached on disk (the same allowlist as the
 * desktop client), so test transports and arbitrary hosts never touch it.
 * The same artwork offered as `.image` / `.heic` from different CDN hosts
 * shares one key through its `/novel-pic/<id>` asset path; other covers fall
 * back to host + path without rotating signature parameters.
 */
public final class CoverCacheKey {
    private static final Pattern ASSET = Pattern.compile("^/novel-pic/([0-9a-f]{16,64})(?:~|$)");
    private static final Pattern IMAGE_PATH = Pattern.compile("(?i).*\\.(?:heic|heif|image|jpe?g|png|webp)$");

    private CoverCacheKey() { }

    public static boolean eligible(String url) {
        if (url == null || url.length() > 4096) return false;
        try {
            URI uri = new URI(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            if (uri.getUserInfo() != null || uri.getFragment() != null) return false;
            int port = uri.getPort();
            if (port != -1 && port != 443) return false;
            String host = uri.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            if (host.endsWith(".")) return false;
            boolean allowed = false;
            for (String suffix : new String[]{".fqnovelpic.com", ".byteimg.com"}) {
                if (host.endsWith(suffix) && host.length() > suffix.length()) allowed = true;
            }
            if (!allowed) return false;
            String path = uri.getPath();
            return path != null && IMAGE_PATH.matcher(path).matches();
        } catch (Exception ignored) {
            return false;
        }
    }

    public static String cacheKey(String url) {
        try {
            URI uri = new URI(url);
            String path = uri.getPath() == null ? "" : uri.getPath();
            Matcher asset = ASSET.matcher(path);
            String identity = asset.find()
                    ? "asset\n" + asset.group(1)
                    : (uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT)) + "\n" + path;
            return sha256(identity);
        } catch (Exception ignored) {
            return sha256(String.valueOf(url));
        }
    }

    static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) hex.append(String.format("%02x", b & 0xff));
            return hex.toString();
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }
}
