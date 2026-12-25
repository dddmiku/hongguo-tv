package cn.hongguo.tv.account;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.json.JSONException;
import org.json.JSONObject;

/** Single anonymous installation registration, never an account or identity pool. */
public final class DeviceRegistration {
    private static final int MAX_BYTES = 65536;
    private static final String APP_PACKAGE = "com.phoenix.read";
    private static final String VERSION = "7.4.7.32";
    private static final String VERSION_CODE = "74732";
    private static final String CHANNEL = "seo_laxin_pc_android";
    private static final String DEVICE_MODEL = "V2364A";
    private static final String DEVICE_BRAND = "vivo";
    private static final String DEVICE_MANUFACTURER = "vivo";
    private static final String RESOLUTION = "1440*2560";
    private static final String ROM_VERSION = "V417IR release-keys";
    private static final String PASSPORT_SDK_VERSION = "5051452";
    private static final String PROFILE_USER_AGENT =
            "com.phoenix.read/74732 (Linux; U; Android 15; zh_CN_#Hans; V2364A; "
                    + "Build/V417IR;tt-ok/3.12.13.20)";
    private static final String REGISTRATION_URL =
            "https://log.snssdk.com/service/2/device_register/?aid=8662&app_name=novelread";
    private static final String LIBRARY_SHA256_ARM64 = "e8cdc23d52b38509342c8a84a16fe2b18e381064cd41435d166c6436cd9769ca";
    // Official Maven com.bytedance.frameworks:encryptor:1.0.2.noasan-alpha.3.
    // Its ARM32 JNI owner is com.cmic.applog.encryptor, not the AAR's Java owner.
    // The unmodified library matches the sample codec on 22 offline fixtures.
    private static final String LIBRARY_SHA256_ARM32 = "c1083dbde675d48fd84e9650a7d36b4c12b21b8ae534abfb745b8fc9621ee06e";

    private DeviceRegistration() { }

    static boolean runtimeAvailable(boolean processIs64Bit, String librarySha256) {
        return (processIs64Bit ? LIBRARY_SHA256_ARM64 : LIBRARY_SHA256_ARM32).equals(librarySha256);
    }

    /**
     * The verified production registration contract is plain JSON and needs no
     * local native library. Keep the legacy library checks for explicit offline
     * codec compatibility, but never block the installer registration on them.
     */
    public static boolean isRuntimeAvailable(Context context) {
        return context != null;
    }

    static boolean libraryIntegrityVerified(File library, boolean processIs64Bit) {
        try (FileInputStream stream = new FileInputStream(library)) {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) hash.update(buffer, 0, count);
            return runtimeAvailable(processIs64Bit, hex(hash.digest()));
        } catch (Exception error) {
            return false;
        }
    }

    public interface Encryptor { byte[] encrypt(byte[] input) throws Exception; }

    public static String versionName() { return VERSION; }
    public static int versionCodeInt() { return 74732; }
    public static String versionCode() { return VERSION_CODE; }
    public static String romVersion() { return ROM_VERSION; }
    public static String passportSdkVersion() { return PASSPORT_SDK_VERSION; }

    /** Fixed stage only. Server text, native exception details and IDs never escape. */
    public static final class RegistrationException extends IOException {
        private final String code;
        private RegistrationException(String code) {
            super("Installation registration " + code);
            this.code = code;
        }
        public String code() { return code; }
    }

    /**
     * Fixed, verified playback/registration profile. The upstream soft-blocks
     * the previous HONOR/Android 12 hardware profile for playback, so the
     * verified field set and insertion order are part of the request contract.
     */
    public static Map<String, String> profile(Context context) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("device_platform", "android");
        values.put("os", "android");
        values.put("ssmix", "a");
        values.put("channel", CHANNEL);
        values.put("aid", "8662");
        values.put("app_name", "novelread");
        values.put("version_code", VERSION_CODE);
        values.put("version_name", VERSION);
        values.put("manifest_version_code", VERSION_CODE);
        values.put("update_version_code", VERSION_CODE);
        values.put("resolution", RESOLUTION);
        values.put("dpi", "640");
        values.put("device_type", DEVICE_MODEL);
        values.put("device_brand", DEVICE_BRAND);
        values.put("language", "zh");
        values.put("os_api", "35");
        values.put("os_version", "15");
        values.put("ac", "wifi");
        values.put("is_64_runtime", "true");
        values.put("is_64_device", "true");
        values.put("host_abi", "arm64-v8a");
        values.put("dragon_device_type", "phone");
        values.put("pv_player", VERSION_CODE);
        values.put("is_x86_device", "false");
        values.put("compliance_status", "0");
        values.put("need_personal_recommend", "1");
        values.put("player_so_load", "1");
        values.put("is_android_pad_screen", "0");
        values.put("rom_version", ROM_VERSION);
        return Collections.unmodifiableMap(values);
    }

    /**
     * Full passport/account profile aligned with the verified 74732 device
     * snapshot. Native signer defaults and login form fields both derive from
     * this single definition so no legacy hardware/version can leak in.
     */
    static Map<String, String> passportProfile() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("device_brand", DEVICE_BRAND);
        values.put("device_manufacturer", DEVICE_MANUFACTURER);
        values.put("device_type", DEVICE_MODEL);
        values.put("resolution", RESOLUTION);
        values.put("dpi", "640");
        values.put("os", "android");
        values.put("os_version", "15");
        values.put("os_api", "35");
        values.put("rom_version", ROM_VERSION);
        values.put("host_abi", "arm64" + "-v8a");
        values.put("channel", CHANNEL);
        values.put("ac", "wifi");
        values.put("ssmix", "a");
        values.put("language", "zh");
        values.put("dragon_device_type", "phone");
        values.put("manifest_version_code", VERSION_CODE);
        values.put("update_version_code", VERSION_CODE);
        values.put("version_code", VERSION_CODE);
        values.put("version_name", VERSION);
        values.put("pv_player", VERSION_CODE);
        values.put("compliance_status", "0");
        values.put("need_personal_recommend", "1");
        values.put("player_so_load", "1");
        values.put("is_android_pad_screen", "0");
        values.put("okhttp_version", "4.2.243.31-douyin");
        values.put("use_store_region_cookie", "1");
        values.put("use_new_token_expire_rule", "true");
        values.put("passport-sdk-version", PASSPORT_SDK_VERSION);
        values.put("aid", "8662");
        values.put("app_name", "novelread");
        values.put("device_platform", "android");
        values.put("gender", "2");
        values.put("har_status", "0");
        values.put("charging", "0");
        values.put("network_type", "4");
        values.put("down_speed", "60000");
        values.put("font_scale", "100");
        values.put("battery_pct", "93");
        values.put("screen_brightness", "102");
        values.put("current_volume", "0");
        values.put("app_dark_mode", "0");
        values.put("sys_dark_mode", "0");
        values.put("sys_mini_window", "0");
        values.put("app_mini_window", "0");
        values.put("is_power_save_mode", "0");
        values.put("normal_session_cnt_in_day", "1");
        values.put("normal_session_cnt_in_life", "1");
        values.put("cold_start_session_cnt_in_day", "1");
        values.put("cold_start_session_cnt_in_life", "1");
        return Collections.unmodifiableMap(values);
    }

    /** The verified 74732 player/registration UA; independent of the TV hardware. */
    public static String userAgent(Context context) {
        return PROFILE_USER_AGENT;
    }

    public static DeviceIdentityMigration.Registrar registrar(Context context) {
        final Context application = context == null ? null : context.getApplicationContext();
        return seed -> register(application, seed);
    }

    /** Narrow injectable transport for JSON registration contract tests. */
    interface RegistrationTransport {
        RegistrationReply post(String url, Map<String, String> headers, byte[] body) throws IOException;
    }

    static final class RegistrationReply {
        final int status;
        final byte[] body;
        RegistrationReply(int status, byte[] body) {
            this.status = status;
            this.body = body == null ? new byte[0] : body.clone();
        }
    }

    /**
     * Production registration JSON. Mirrors the verified anonymous 74732
     * contract and never carries account cookies, tokens or old identifiers.
     */
    static JSONObject registrationPayload(DeviceIdentityMigration.Seed seed, long now)
            throws RegistrationException {
        if (seed == null || now <= 0) throw failure("ENCODE");
        try {
            JSONObject header = new JSONObject()
                    .put("aid", 8662)
                    .put("app_name", "novelread")
                    .put("package", APP_PACKAGE)
                    .put("app_version", VERSION)
                    .put("version_code", 74732)
                    .put("update_version_code", 74732)
                    .put("manifest_version_code", 74732)
                    .put("sdk_version", "6.18.0")
                    .put("device_platform", "android")
                    .put("os", "Android")
                    .put("os_version", "15")
                    .put("os_api", 35)
                    .put("device_model", DEVICE_MODEL)
                    .put("device_brand", DEVICE_BRAND)
                    .put("device_manufacturer", DEVICE_MANUFACTURER)
                    .put("density_dpi", 640)
                    .put("display_density", "mdpi")
                    .put("resolution", "1440x2560")
                    .put("language", "zh")
                    .put("timezone", 8)
                    .put("access", "wifi")
                    .put("channel", CHANNEL)
                    .put("cdid", seed.cdid())
                    .put("openudid", digest((seed.installationId() + "/openudid")
                            .getBytes(StandardCharsets.UTF_8)).substring(0, 16));
            return new JSONObject()
                    .put("magic_tag", "ss_app_log")
                    .put("header", header)
                    .put("_gen_time", now);
        } catch (JSONException | IOException | RuntimeException error) {
            throw failure("ENCODE");
        }
    }

    /** One JSON POST with explicit endpoint/body/header verification. */
    static DeviceIdentityMigration.RegistrationResult register(
            DeviceIdentityMigration.Seed seed, long now, RegistrationTransport transport)
            throws RegistrationException {
        if (transport == null) throw failure("ENCODE");
        byte[] payload = null;
        byte[] response = null;
        try {
            payload = registrationPayload(seed, now).toString().getBytes(StandardCharsets.UTF_8);
            if (payload.length == 0 || payload.length > MAX_BYTES) throw failure("ENCODE");
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Type", "application/json; charset=utf-8");
            headers.put("User-Agent", PROFILE_USER_AGENT);
            RegistrationReply reply;
            try { reply = transport.post(REGISTRATION_URL, headers, payload); }
            catch (RegistrationException error) { throw failure(error.code()); }
            catch (IOException | RuntimeException error) { throw failure("NETWORK"); }
            if (reply == null) throw failure("RESPONSE");
            response = reply.body.clone();
            return parseResponse(reply.status, response);
        } finally {
            if (payload != null) Arrays.fill(payload, (byte) 0);
            if (response != null) Arrays.fill(response, (byte) 0);
        }
    }

    /** GZIP is closed before the native encryptor sees its complete byte array. */
    public static byte[] encode(Map<String, String> profile, DeviceIdentityMigration.Seed seed,
                                long now, Encryptor encryptor) throws RegistrationException {
        if (profile == null || seed == null || now <= 0 || encryptor == null) throw failure("ENCODE");
        byte[] compressed = null;
        try {
            String cpuAbi = profile.get("cpu_abi");
            if (cpuAbi == null || cpuAbi.isEmpty()) cpuAbi = "arm64" + "-v8a";
            String manufacturer = profile.get("device_manufacturer");
            if (manufacturer == null || manufacturer.isEmpty()) manufacturer = DEVICE_MANUFACTURER;
            JSONObject header = new JSONObject();
            for (String key : new String[]{"aid", "version_code", "manifest_version_code", "update_version_code", "os_api"}) {
                String value = required(profile, key);
                if (!value.matches("[1-9][0-9]{0,9}")) throw failure("ENCODE");
                header.put(key, Long.parseLong(value));
            }
            header.put("package", APP_PACKAGE).put("app_version", required(profile, "version_name"))
                    .put("app_version_minor", "").put("app_name", required(profile, "app_name"))
                    .put("channel", required(profile, "channel"))
                    .put("device_platform", required(profile, "device_platform"))
                    .put("os", "Android").put("os_version", required(profile, "os_version"))
                    .put("device_model", required(profile, "device_type"))
                    .put("device_brand", required(profile, "device_brand"))
                    .put("device_manufacturer", manufacturer)
                    .put("cpu_abi", cpuAbi)
                    .put("sdk_version_code", 403024451).put("sdk_target_version", 30)
                    .put("sdk_version", "4.3.2-rc.44.1-bugfix").put("sdk_flavor", "cnInner")
                    .put("git_hash", "30e8a4b").put("guest_mode", 0).put("not_request_sender", 1)
                    .put("release_build", "").put("cdid", seed.cdid()).put("clientudid", seed.installationId())
                    .put("openudid", digest(seed.installationId().getBytes(StandardCharsets.UTF_8)).substring(0, 16))
                    .put("req_id", seed.requestId());
            byte[] plain = new JSONObject().put("header", header).put("magic_tag", "ss_app_log")
                    .put("_gen_time", now).toString().getBytes(StandardCharsets.UTF_8);
            try {
                if (plain.length > MAX_BYTES) throw failure("ENCODE");
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                try (GZIPOutputStream gzip = new GZIPOutputStream(output)) { gzip.write(plain); }
                compressed = output.toByteArray();
            } finally { Arrays.fill(plain, (byte) 0); }
            byte[] encrypted;
            try { encrypted = encryptor.encrypt(compressed); }
            catch (RegistrationException error) { throw failure(error.code()); }
            catch (Exception | LinkageError error) { throw failure("NATIVE"); }
            if (encrypted == null || encrypted.length == 0 || encrypted.length > MAX_BYTES) throw failure("NATIVE");
            return encrypted;
        } catch (RegistrationException error) { throw failure(error.code()); }
        catch (JSONException | IOException | RuntimeException error) { throw failure("ENCODE"); }
        finally { if (compressed != null) Arrays.fill(compressed, (byte) 0); }
    }

    public static DeviceIdentityMigration.RegistrationResult parseResponse(int status, byte[] body)
            throws RegistrationException {
        if (status != 200) throw failure("HTTP");
        if (body == null || body.length == 0 || body.length > MAX_BYTES) throw failure("RESPONSE");
        try {
            JSONObject response = new JSONObject(new String(body, StandardCharsets.UTF_8));
            if (response.has("code") && !"0".equals(String.valueOf(response.opt("code"))))
                throw failure("RESPONSE");
            if (response.has("error_code") && !"0".equals(String.valueOf(response.opt("error_code"))))
                throw failure("RESPONSE");
            String device = responseId(response, "device_id_str", "device_id");
            String install = responseId(response, "install_id_str", "install_id", "iid");
            String klink = response.optString("klink_egdi", "");
            if (!klink.isEmpty()) {
                if (klink.length() > 128) throw failure("RESPONSE");
                for (int index = 0; index < klink.length(); index++) {
                    char value = klink.charAt(index);
                    if (value < 0x21 || value > 0x7e) throw failure("RESPONSE");
                }
            }
            return new DeviceIdentityMigration.RegistrationResult(device, install, klink);
        } catch (RegistrationException error) { throw failure(error.code()); }
        catch (JSONException | RuntimeException error) { throw failure("RESPONSE"); }
    }

    private static DeviceIdentityMigration.RegistrationResult register(Context context, DeviceIdentityMigration.Seed seed)
            throws RegistrationException {
        if (context == null) throw failure("ENCODE");
        return register(seed, System.currentTimeMillis(), (url, headers, body) -> {
            HttpURLConnection connection = null;
            byte[] response = null;
            try {
                connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setRequestMethod("POST");
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(15000);
                connection.setUseCaches(false);
                connection.setDoOutput(true);
                for (Map.Entry<String, String> entry : headers.entrySet())
                    connection.setRequestProperty(entry.getKey(), entry.getValue());
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = connection.getOutputStream()) { output.write(body); }
                int status = connection.getResponseCode();
                try (InputStream input = status >= 400 ? connection.getErrorStream()
                        : connection.getInputStream()) {
                    response = input == null ? new byte[0] : readBounded(input);
                }
                return new RegistrationReply(status, response);
            } catch (IOException | RuntimeException error) {
                throw failure("NETWORK");
            } finally {
                if (response != null) Arrays.fill(response, (byte) 0);
                if (connection != null) connection.disconnect();
            }
        });
    }

    private static String responseId(JSONObject response, String... keys) throws RegistrationException {
        String found = null;
        for (String key : keys) {
            if (!response.has(key)) continue;
            String value = normalizeResponseId(response.opt(key));
            if (value == null) throw failure("IDS");
            if (found != null && !found.equals(value)) throw failure("IDS");
            found = value;
        }
        if (found == null) throw failure("IDS");
        return found;
    }

    private static String normalizeResponseId(Object raw) {
        String value;
        if (raw instanceof String) {
            value = (String) raw;
        } else if (raw instanceof Byte || raw instanceof Short
                || raw instanceof Integer || raw instanceof Long) {
            long number = ((Number) raw).longValue();
            if (number <= 0L) return null;
            value = Long.toString(number);
        } else {
            return null;
        }
        if (value.isEmpty() || value.length() > 20
                || value.charAt(0) < '1' || value.charAt(0) > '9')
            return null;
        for (int i = 1; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < '0' || ch > '9') return null;
        }
        return value;
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[2048];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > MAX_BYTES) throw failure("RESPONSE");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static String required(Map<String, String> profile, String key) throws RegistrationException {
        String value = profile.get(key);
        if (value == null || value.isEmpty() || value.length() > 256 || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0)
            throw failure("ENCODE");
        return value;
    }

    private static String digest(byte[] input) throws IOException {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(input)); }
        catch (java.security.NoSuchAlgorithmException error) { throw failure("ENCODE"); }
    }
    private static String hex(byte[] input) {
        char[] alphabet = "0123456789abcdef".toCharArray();
        StringBuilder result = new StringBuilder(input.length * 2);
        for (byte value : input) result.append(alphabet[(value >>> 4) & 15]).append(alphabet[value & 15]);
        return result.toString();
    }
    private static RegistrationException failure(String code) { return new RegistrationException(code); }
}
