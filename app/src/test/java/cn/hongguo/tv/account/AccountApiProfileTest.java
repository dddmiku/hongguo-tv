package cn.hongguo.tv.account;

import org.junit.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

/** JVM contracts for passport/login, QR-mobile and account request profiles. */
public final class AccountApiProfileTest {
    private static final String[] DEVICE = {
            "33333333", "44444444", "cdid-fixture", "normal-session", "cold-session"
    };
    private static final String OLD_UA =
            "com.phoenix.read/73932 (Linux; U; Android 16; zh_CN; 25053RT47C; "
                    + "Build/BP2A.250605.031.A3; Cronet/TTNetVersion:04657795 2026-01-23 "
                    + "QuicVersion:c67e9834 2025-09-08)";
    private static final String NEW_UA =
            "com.phoenix.read/74732 (Linux; U; Android 15; zh_CN_#Hans; V2364A; "
                    + "Build/V417IR;tt-ok/3.12.13.20)";

    @Test public void passportFormUsesTheVerified74732ProfileAndIdentitySnapshot() throws Exception {
        Map<String, String> form = AccountApi.passportFormParams(DEVICE);
        Map<String, String> passportProfile = DeviceRegistration.passportProfile();
        Map<String, String> contentProfile = DeviceRegistration.profile(null);
        for (Map.Entry<String, String> entry : passportProfile.entrySet()) {
            if (!contentProfile.containsKey(entry.getKey())) continue;
            assertEquals("Passport profile drifted from content profile for " + entry.getKey(),
                    entry.getValue(), contentProfile.get(entry.getKey()));
        }
        assertEquals("android", form.get("device_platform"));
        assertEquals("android", form.get("os"));
        assertEquals("a", form.get("ssmix"));
        assertEquals("wifi", form.get("ac"));
        assertEquals("app", form.get("account_sdk_source"));
        assertEquals("captcha,verify", form.get("passport_support_flow"));
        assertEquals("1", form.get("mix_mode"));
        assertEquals("8662", form.get("aid"));
        assertEquals("novelread", form.get("app_name"));
        assertEquals("android", form.get("device_platform"));
        assertEquals("74732", form.get("version_code"));
        assertEquals("7.4.7.32", form.get("version_name"));
        assertEquals("74732", form.get("update_version_code"));
        assertEquals("74732", form.get("manifest_version_code"));
        assertEquals("74732", form.get("pv_player"));
        assertEquals("vivo", form.get("device_brand"));
        assertEquals("vivo", form.get("device_manufacturer"));
        assertEquals("V2364A", form.get("device_type"));
        assertEquals("1440*2560", form.get("resolution"));
        assertEquals("640", form.get("dpi"));
        assertEquals("15", form.get("os_version"));
        assertEquals("35", form.get("os_api"));
        assertEquals("V417IR release-keys", form.get("rom_version"));
        assertEquals("arm64" + "-v8a", form.get("host_abi"));
        assertEquals("seo_laxin_pc_android", form.get("channel"));
        assertEquals("5051452", form.get("passport-sdk-version"));
        assertEquals("4.2.243.31-douyin", form.get("okhttp_version"));
        assertEquals(DEVICE[0], form.get("device_id"));
        assertEquals(DEVICE[1], form.get("iid"));
        assertEquals(DEVICE[2], form.get("cdid"));
        assertEquals(DEVICE[3], form.get("normal_session_id"));
        assertEquals(DEVICE[4], form.get("cold_start_session_id"));
        for (String value : form.values()) {
            assertFalse("Legacy device profile leaked: " + value,
                    value.contains("HONOR") || value.contains("PGT-AN10")
                            || value.contains("vivo_8662_64") || value.contains("73932")
                            || value.contains("7.3.9.32") || value.contains("25053RT47C")
                            || value.contains("Redmi") || value.contains("Xiaomi")
                            || value.contains("BP2A.250605.031.A3") || value.contains("50561")
                            || value.contains("update_64") || value.contains("1280*2772")
                            || value.contains("Cronet/TTNetVersion") || value.contains("1080*1920"));
        }
        try {
            AccountApi.passportFormParams(new String[]{"", "44444444", "cdid"});
            fail("A missing device_id must not produce a passport form");
        } catch (IOException expected) {
            assertEquals("设备身份暂不可用", expected.getMessage());
        }
    }

    @Test public void passportUrlCarriesNewVersionContextForTheNativeSigner() throws Exception {
        String value = AccountApi.passportUrl("/passport/mobile/send_code/v1/");
        assertTrue(value.startsWith("https://security.snssdk.com/passport/mobile/send_code/v1/?"));
        URI uri = URI.create(value);
        assertEquals("security.snssdk.com", uri.getHost());
        assertEquals("8662", query(uri, "aid"));
        assertEquals("android", query(uri, "device_platform"));
        assertEquals("74732", query(uri, "version_code"));
        assertEquals("7.4.7.32", query(uri, "version_name"));
        assertEquals("74732", query(uri, "update_version_code"));
        assertEquals("74732", query(uri, "manifest_version_code"));
        assertFalse(value.contains("73932") || value.contains("7.3.9.32"));
    }

    @Test public void passportHeadersBindBodyDigestAndNeverSendAnOldAccountCookie() throws Exception {
        byte[] body = "mobile=fixture&code=fixture".getBytes(StandardCharsets.UTF_8);
        Account current = Account.candidate(
                "sessionid=current-account; passport_csrf_token=csrf-current",
                "current-token", "12345678", "fixture");
        Map<String, String> headers = AccountApi.passportHeaders(
                "/passport/mobile/sms_login/", current, "passport_mfa_token=challenge-fixture",
                body, 1800000000000L);
        assertEquals(NEW_UA, headers.get("user-agent"));
        assertNotEquals(OLD_UA, headers.get("user-agent"));
        assertEquals("application/x-www-form-urlencoded", headers.get("content-type"));
        assertEquals("5051452", headers.get("passport-sdk-version"));
        assertEquals("101", headers.get("lc"));
        assertEquals("4.0.3.cn", headers.get("x-vc-bdturing-sdk-version"));
        assertEquals("1800000000000", headers.get("x-ss-req-ticket"));
        assertEquals(ContentBody.digest(body), headers.get("x-ss-stub"));
        assertEquals(32, headers.get("x-ss-stub").length());
        assertEquals("identity", headers.get("Accept-Encoding"));
        assertEquals("passport_mfa_token=challenge-fixture", headers.get("cookie"));
        assertFalse("Login must not carry the previous account session", headers.containsKey("x-tt-token"));
        assertFalse(headers.containsKey("x-tt-passport-csrf-token"));
        assertFalse(headers.containsKey("x-tt-store-region"));
        assertFalse(headers.containsKey("x-tt-store-region-src"));
        assertFalse(headers.toString().contains("current-account"));
        assertFalse(headers.toString().contains("current-token"));
    }

    @Test public void accountAndQrMobileContentRequestsKeepCookiesAndUseTheNewProfile() throws Exception {
        Account account = Account.candidate(
                "sessionid=account-cookie; install_id=old-install", "account-token", "12345678", "fixture");
        Map<String, String> headers = AccountApi.contentHeadersFor(account);
        assertEquals(NEW_UA, headers.get("user-agent"));
        assertEquals("application/json", headers.get("accept"));
        assertEquals("identity", headers.get("Accept-Encoding"));
        assertEquals("sessionid=account-cookie; install_id=old-install", headers.get("cookie"));
        assertEquals("account-token", headers.get("x-tt-token"));

        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("book_type", "2");
        Map<String, String> query = AccountApi.contentQuery(DEVICE, extra, 1800000000000L);
        assertEquals("vivo", query.get("device_brand"));
        assertEquals("V2364A", query.get("device_type"));
        assertEquals("74732", query.get("version_code"));
        assertEquals("7.4.7.32", query.get("version_name"));
        assertEquals("seo_laxin_pc_android", query.get("channel"));
        assertEquals(DEVICE[0], query.get("device_id"));
        assertEquals(DEVICE[1], query.get("iid"));
        assertEquals(DEVICE[2], query.get("cdid"));
        assertEquals("2", query.get("book_type"));
        assertEquals("1800000000000", query.get("_rticket"));
        assertFalse(query.containsKey("manifest_version_code"));
        for (String value : query.values()) {
            assertFalse("Legacy profile leaked into account content query: " + value,
                    value.contains("HONOR") || value.contains("PGT-AN10")
                            || value.contains("vivo_8662_64") || value.contains("73932")
                            || value.contains("7.3.9.32") || value.contains("25053RT47C")
                            || value.contains("Redmi") || value.contains("Xiaomi")
                            || value.contains("BP2A.250605.031.A3") || value.contains("50561")
                            || value.contains("update_64") || value.contains("1280*2772")
                            || value.contains("Cronet/TTNetVersion") || value.contains("1080*1920"));
        }
    }

    @Test public void guestQrMobileRequestCarriesNoAccountSession() throws Exception {
        Map<String, String> guestHeaders = AccountApi.contentHeadersFor(Account.EMPTY);
        assertFalse(guestHeaders.containsKey("cookie"));
        assertFalse(guestHeaders.containsKey("x-tt-token"));
        assertEquals(NEW_UA, guestHeaders.get("user-agent"));
        Account tokenOnly = Account.candidate("", "token-only", "", "");
        assertEquals("token-only", AccountApi.contentHeadersFor(tokenOnly).get("x-tt-token"));
        assertFalse(AccountApi.contentHeadersFor(tokenOnly).containsKey("cookie"));
    }

    private static String query(URI uri, String key) {
        for (String pair : uri.getRawQuery().split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts[0].equals(key)) return parts.length == 2
                    ? java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
        }
        return null;
    }
}
