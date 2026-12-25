package cn.hongguo.tv.account;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class DeviceRegistrationTest {
    private static final String ARM64_SHA256 = "e8cdc23d52b38509342c8a84a16fe2b18e381064cd41435d166c6436cd9769ca";
    private static final String ARM32_SHA256 = "c1083dbde675d48fd84e9650a7d36b4c12b21b8ae534abfb745b8fc9621ee06e";

    @Test public void onlyTheVerifiedLibraryForTheActualProcessEnablesRegistration() {
        assertTrue(DeviceRegistration.runtimeAvailable(false, ARM32_SHA256));
        assertTrue(DeviceRegistration.runtimeAvailable(true, ARM64_SHA256));
        assertFalse(DeviceRegistration.runtimeAvailable(false, ARM64_SHA256));
        assertFalse(DeviceRegistration.runtimeAvailable(true, ARM32_SHA256));
        for (String invalid : new String[]{null, "", "unverified", ARM32_SHA256.toUpperCase(java.util.Locale.ROOT)}) {
            assertFalse(DeviceRegistration.runtimeAvailable(false, invalid));
            assertFalse(DeviceRegistration.runtimeAvailable(true, invalid));
        }
    }

    @Rule public TemporaryFolder files = new TemporaryFolder(new File("build"));

    @Test public void wrongArchitectureLibraryDoesNotReceiveARegistrarOrSpendBudget() throws Exception {
        assertPendingWithoutAttempts(false, ARM64_SHA256);
        assertPendingWithoutAttempts(true, ARM32_SHA256);
    }

    @Test public void missingLibraryDoesNotReceiveARegistrarOrSpendBudget() throws Exception {
        assertPendingWithoutAttempts(true, null);
        assertPendingWithoutAttempts(false, null);
    }

    @Test public void aVerifiedCodecForEitherAbiRegistersOnceAndReusesCommittedState() throws Exception {
        for (boolean process64 : new boolean[]{false, true}) {
            String librarySha256 = process64 ? ARM64_SHA256 : ARM32_SHA256;
            File stateFile = new File(files.newFolder(), "identity.json");
            AtomicInteger registrations = new AtomicInteger();
            for (int boot = 0; boot < 4; boot++) {
                DeviceIdentityMigration.FileStorage storage = new DeviceIdentityMigration.FileStorage(stateFile);
                DeviceIdentityMigration.Registrar raw = DeviceRegistration.runtimeAvailable(process64, librarySha256)
                        ? seed -> {
                            registrations.incrementAndGet();
                            return new DeviceIdentityMigration.RegistrationResult("33333333", "44444444");
                        } : null;
                DeviceIdentityMigration migration = new DeviceIdentityMigration(storage,
                        DeviceIdentity.withDiagnostics(raw, new String[1]), candidate -> true);
                assertNotNull(migration.ensureIdentity(null));
                assertEquals(1, registrations.get());
                try (DeviceIdentityMigration.Lease ignored = storage.lock()) {
                    DeviceIdentityMigration.Snapshot state = storage.load();
                    assertEquals(DeviceIdentityMigration.Phase.COMMITTED, state.phase());
                    assertEquals(1, state.registrationAttempts());
                }
            }
        }
    }

    private void assertPendingWithoutAttempts(boolean process64, String librarySha256) throws Exception {
        File stateFile = new File(files.newFolder(), "identity.json");
        DeviceIdentityMigration.Seed firstSeed = null;
        for (int boot = 0; boot < 4; boot++) {
            DeviceIdentityMigration.FileStorage storage = new DeviceIdentityMigration.FileStorage(stateFile);
            DeviceIdentityMigration.Registrar raw = DeviceRegistration.runtimeAvailable(process64, librarySha256)
                    ? seed -> { throw new AssertionError("Unavailable runtime must not register"); } : null;
            DeviceIdentityMigration.Registrar adapter = DeviceIdentity.withDiagnostics(raw, new String[1]);
            DeviceIdentityMigration migration = new DeviceIdentityMigration(storage, adapter,
                    candidate -> { throw new AssertionError("No candidate should be validated"); });
            try { migration.ensureIdentity(null); fail("Missing registrar must stay pending"); }
            catch (DeviceIdentityMigration.MigrationException expected) {
                assertEquals("REGISTRAR_UNAVAILABLE", expected.code());
            }
            assertNull(adapter);
            try (DeviceIdentityMigration.Lease ignored = storage.lock()) {
                DeviceIdentityMigration.Snapshot state = storage.load();
                assertEquals(0, state.registrationAttempts());
                assertEquals(DeviceIdentityMigration.Phase.PENDING, state.phase());
                assertNull(state.candidate());
                if (firstSeed == null) firstSeed = state.seed();
                assertTrue(firstSeed.installationId().equals(state.seed().installationId()));
            }
        }
    }

    @Test public void encryptorReceivesTheCompleteGzipBodyAndOnlyTheInstallationSeed() throws Exception {
        Map<String, String> profile = profile();
        profile.put("device_id", "11111111");
        profile.put("iid", "22222222");
        DeviceIdentityMigration.Seed seed = new DeviceIdentityMigration.Seed(
                "installation-fixture", "cdid-fixture", "request-fixture");
        byte[] encoded = DeviceRegistration.encode(profile, seed, 1797000000000L, input -> {
            ByteArrayOutputStream plain = new ByteArrayOutputStream();
            try (GZIPInputStream stream = new GZIPInputStream(new ByteArrayInputStream(input))) {
                byte[] buffer = new byte[512];
                int size;
                while ((size = stream.read(buffer)) != -1) plain.write(buffer, 0, size);
            }
            JSONObject payload = new JSONObject(plain.toString("UTF-8"));
            JSONObject header = payload.getJSONObject("header");
            assertEquals("ss_app_log", payload.getString("magic_tag"));
            assertEquals(1797000000000L, payload.getLong("_gen_time"));
            assertEquals(seed.installationId(), header.getString("clientudid"));
            assertEquals(seed.cdid(), header.getString("cdid"));
            assertEquals(seed.requestId(), header.getString("req_id"));
            assertEquals(8662, header.getInt("aid"));
            assertEquals(74732, header.getInt("version_code"));
            assertFalse(header.has("device_id"));
            assertFalse(header.has("iid"));
            assertFalse(header.has("install_id"));
            return new byte[]{1, 2, 3};
        });
        assertArrayEquals(new byte[]{1, 2, 3}, encoded);
    }

    @Test public void registrationRequiresAStrictlySuccessfulHttpResponseAndValidIds() throws Exception {
        DeviceIdentityMigration.RegistrationResult result = DeviceRegistration.parseResponse(200,
                new JSONObject().put("device_id_str", "33333333").put("install_id_str", "44444444")
                        .toString().getBytes("UTF-8"));
        assertEquals("33333333", result.deviceId());
        assertEquals("44444444", result.installId());
        for (int status : new int[]{199, 301, 403, 500}) {
            assertParseFailure("HTTP", status, new JSONObject().put("device_id_str", "33333333")
                    .put("install_id_str", "44444444").toString());
        }
        Object[] invalid = {
                "", "0", "000", "unknown", "null", "-1", "123456789012345678901",
                0, 0L, -1, -1L, Long.MIN_VALUE, 33333333.0, 33333333.5,
                true, JSONObject.NULL, new JSONObject()
        };
        for (Object bad : invalid) {
            assertParseFailure("IDS", 200, new JSONObject().put("device_id_str", bad)
                    .put("install_id_str", "44444444").toString());
            assertParseFailure("IDS", 200, new JSONObject().put("device_id", bad)
                    .put("install_id_str", "44444444").toString());
            assertParseFailure("IDS", 200, new JSONObject().put("device_id_str", "33333333")
                    .put("install_id_str", bad).toString());
            assertParseFailure("IDS", 200, new JSONObject().put("device_id_str", "33333333")
                    .put("install_id", bad).toString());
            assertParseFailure("IDS", 200, new JSONObject().put("device_id_str", "33333333")
                    .put("iid", bad).toString());
        }
        assertParseFailure("IDS", 200, new JSONObject().put("device_id_str", "33333333")
                .put("device_id", -1L).put("install_id_str", "44444444").toString());
        assertParseFailure("IDS", 200, "{\"code\":0,\"device_id\":123456789012345678901,"
                + "\"install_id\":44444444}");
        assertParseFailure("IDS", 200, "{\"code\":0,\"device_id\":1e3,"
                + "\"install_id\":44444444}");
    }

    @Test public void registrationAcceptsStringAndLongAliasesWhenNormalizedValuesMatch() throws Exception {
        String body = "{\"code\":0,"
                + "\"device_id_str\":\"3333333333333333333\","
                + "\"device_id\":3333333333333333333,"
                + "\"install_id_str\":\"4444444444444444444\","
                + "\"install_id\":4444444444444444444,"
                + "\"iid\":4444444444444444444}";
        DeviceIdentityMigration.RegistrationResult result = DeviceRegistration.parseResponse(
                200, body.getBytes(StandardCharsets.UTF_8));
        assertEquals("3333333333333333333", result.deviceId());
        assertEquals("4444444444444444444", result.installId());

        DeviceIdentityMigration.RegistrationResult reversed = DeviceRegistration.parseResponse(200,
                new JSONObject().put("code", 0)
                        .put("device_id_str", 3333333333333333333L)
                        .put("device_id", "3333333333333333333")
                        .put("install_id_str", 4444444444444444444L)
                        .put("install_id", "4444444444444444444")
                        .toString().getBytes(StandardCharsets.UTF_8));
        assertEquals("3333333333333333333", reversed.deviceId());
        assertEquals("4444444444444444444", reversed.installId());
    }

    @Test public void registrationPreservesKlinkTokenAndMigrationRoundTripsIt() throws Exception {
        String klink = "K".repeat(56);
        DeviceIdentityMigration.RegistrationResult result = DeviceRegistration.parseResponse(200,
                new JSONObject().put("device_id_str", "33333333")
                        .put("install_id_str", "44444444")
                        .put("klink_egdi", klink).toString().getBytes(StandardCharsets.UTF_8));
        assertEquals(klink, result.klinkEgdi());
        for (String invalid : new String[]{"bad token", "bad\nvalue",
                "x".repeat(129)}) {
            JSONObject body = new JSONObject().put("device_id_str", "33333333")
                    .put("install_id_str", "44444444").put("klink_egdi", invalid);
            try {
                DeviceRegistration.parseResponse(200, body.toString().getBytes(StandardCharsets.UTF_8));
                fail("Invalid klink token must be rejected");
            } catch (DeviceRegistration.RegistrationException expected) {
                assertEquals("RESPONSE", expected.code());
            }
        }
        File stateFile = new File(files.newFolder(), "klink.json");
        DeviceIdentityMigration.FileStorage storage = new DeviceIdentityMigration.FileStorage(stateFile);
        DeviceIdentityMigration.Identity committed = new DeviceIdentityMigration(storage,
                seed -> new DeviceIdentityMigration.RegistrationResult("33333333", "44444444", klink),
                candidate -> true).ensureIdentity(null);
        assertEquals(klink, committed.klinkEgdi());
        assertEquals(klink, new DeviceIdentityMigration(storage, null, null)
                .ensureIdentity(null).klinkEgdi());
    }

    @Test public void registrationAcceptsNumericOnlyIdsAndNormalizesToDecimalStrings() throws Exception {
        DeviceIdentityMigration.RegistrationResult mixedNumbers = DeviceRegistration.parseResponse(200,
                ("{\"code\":0,\"device_id\":33333333,"
                        + "\"iid\":4444444444444444444}")
                        .getBytes(StandardCharsets.UTF_8));
        assertEquals("33333333", mixedNumbers.deviceId());
        assertEquals("4444444444444444444", mixedNumbers.installId());

        DeviceIdentityMigration.RegistrationResult longNumbers = DeviceRegistration.parseResponse(200,
                new JSONObject().put("code", 0)
                        .put("device_id", Long.MAX_VALUE)
                        .put("install_id", 987654321012345678L)
                        .toString().getBytes(StandardCharsets.UTF_8));
        assertEquals(String.valueOf(Long.MAX_VALUE), longNumbers.deviceId());
        assertEquals("987654321012345678", longNumbers.installId());
    }

    @Test public void failedOrMalformedRegistrationCannotBecomeASuccessfulCandidate() throws Exception {
        assertParseFailure("RESPONSE", 200, "not-json-fixture");
        assertParseFailure("RESPONSE", 200, "[]");
        for (Object code : new Object[]{403, "403", JSONObject.NULL, "invalid", 0.5}) {
            assertParseFailure("RESPONSE", 200, new JSONObject().put("code", code)
                    .put("device_id_str", "33333333").put("install_id_str", "44444444").toString());
        }
        assertParseFailure("IDS", 200, new JSONObject().put("code", 0).toString());
    }

    @Test public void nativeFailuresAndAdapterTextStayPrivate() throws Exception {
        DeviceIdentityMigration.Seed seed = new DeviceIdentityMigration.Seed(
                "installation-fixture", "cdid-fixture", "request-fixture");
        try {
            DeviceRegistration.encode(profile(), seed, 1797000000000L,
                    bytes -> { throw new java.io.IOException("fixture-private-native-material"); });
            fail("A failing native encoder must not produce a request");
        } catch (DeviceRegistration.RegistrationException failure) {
            assertEquals("NATIVE", failure.code());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
            assertFalse(failure.getMessage().contains("fixture-private"));
        }
    }

    @Test public void playbackProfileMatchesTheVerified74732ContractAndOrder() {
        Map<String, String> profile = DeviceRegistration.profile(null);
        assertEquals(Arrays.asList(
                "device_platform", "os", "ssmix", "channel", "aid", "app_name",
                "version_code", "version_name", "manifest_version_code", "update_version_code",
                "resolution", "dpi", "device_type", "device_brand", "language", "os_api",
                "os_version", "ac", "is_64_runtime", "is_64_device", "host_abi",
                "dragon_device_type", "pv_player", "is_x86_device", "compliance_status",
                "need_personal_recommend", "player_so_load", "is_android_pad_screen",
                "rom_version"), new ArrayList<>(profile.keySet()));
        assertEquals("seo_laxin_pc_android", profile.get("channel"));
        assertEquals("V2364A", profile.get("device_type"));
        assertEquals("vivo", profile.get("device_brand"));
        assertEquals("15", profile.get("os_version"));
        assertEquals("35", profile.get("os_api"));
        assertEquals("1440*2560", profile.get("resolution"));
        assertEquals("640", profile.get("dpi"));
        assertEquals("74732", profile.get("version_code"));
        assertEquals("7.4.7.32", profile.get("version_name"));
        assertEquals("74732", profile.get("manifest_version_code"));
        assertEquals("74732", profile.get("update_version_code"));
        assertEquals("74732", profile.get("pv_player"));
        assertEquals("arm64" + "-v8a", profile.get("host_abi"));
        assertEquals("true", profile.get("is_64_runtime"));
        assertEquals("true", profile.get("is_64_device"));
        assertEquals("false", profile.get("is_x86_device"));
        assertEquals("V417IR release-keys", profile.get("rom_version"));
        assertFalse(profile.containsKey("cpu_abi"));
    }

    @Test public void productionJsonRegistrationUsesTheVerifiedProfileWithoutSessionMaterial() throws Exception {
        DeviceIdentityMigration.Seed seed = new DeviceIdentityMigration.Seed(
                "installation-fixture", "cdid-fixture", "request-fixture");
        AtomicReference<String> endpoint = new AtomicReference<>();
        AtomicReference<Map<String, String>> sentHeaders = new AtomicReference<>();
        AtomicReference<byte[]> sentBody = new AtomicReference<>();
        String reply = new JSONObject().put("code", 0)
                .put("device_id_str", "33333333").put("install_id_str", "44444444")
                .put("device_token", "discarded-fixture").toString();
        DeviceIdentityMigration.RegistrationResult result = DeviceRegistration.register(
                seed, 1800000000000L, (url, headers, body) -> {
                    endpoint.set(url);
                    sentHeaders.set(new LinkedHashMap<>(headers));
                    sentBody.set(body.clone());
                    return new DeviceRegistration.RegistrationReply(200,
                            reply.getBytes(StandardCharsets.UTF_8));
                });
        assertEquals("33333333", result.deviceId());
        assertEquals("44444444", result.installId());
        assertEquals("https://log.snssdk.com/service/2/device_register/?aid=8662&app_name=novelread",
                endpoint.get());
        assertEquals("application/json; charset=utf-8", sentHeaders.get().get("Content-Type"));
        assertEquals(DeviceRegistration.userAgent(null), sentHeaders.get().get("User-Agent"));
        assertNull("Registration must never forward an account cookie", sentHeaders.get().get("Cookie"));
        assertFalse(sentHeaders.get().containsKey("authorization"));
        JSONObject payload = new JSONObject(new String(sentBody.get(), StandardCharsets.UTF_8));
        assertEquals("ss_app_log", payload.getString("magic_tag"));
        assertEquals(1800000000000L, payload.getLong("_gen_time"));
        JSONObject header = payload.getJSONObject("header");
        assertEquals(8662, header.getInt("aid"));
        assertEquals("novelread", header.getString("app_name"));
        assertEquals("com.phoenix.read", header.getString("package"));
        assertEquals("7.4.7.32", header.getString("app_version"));
        assertEquals(74732, header.getInt("version_code"));
        assertEquals(74732, header.getInt("update_version_code"));
        assertEquals(74732, header.getInt("manifest_version_code"));
        assertEquals("6.18.0", header.getString("sdk_version"));
        assertEquals("android", header.getString("device_platform"));
        assertEquals("Android", header.getString("os"));
        assertEquals("15", header.getString("os_version"));
        assertEquals(35, header.getInt("os_api"));
        assertEquals("V2364A", header.getString("device_model"));
        assertEquals("vivo", header.getString("device_brand"));
        assertEquals("vivo", header.getString("device_manufacturer"));
        assertEquals(640, header.getInt("density_dpi"));
        assertEquals("mdpi", header.getString("display_density"));
        assertEquals("1440x2560", header.getString("resolution"));
        assertEquals("zh", header.getString("language"));
        assertEquals(8, header.getInt("timezone"));
        assertEquals("wifi", header.getString("access"));
        assertEquals("seo_laxin_pc_android", header.getString("channel"));
        assertEquals("cdid-fixture", header.getString("cdid"));
        assertEquals(16, header.getString("openudid").length());
        for (String forbidden : new String[]{"device_id", "iid", "install_id", "device_id_str",
                "install_id_str", "cookie", "token"}) {
            assertFalse("Anonymous registration cannot embed " + forbidden, header.has(forbidden));
        }
    }

    @Test public void jsonRegistrationAcceptsConsistentAliasesAndRejectsConflicts() throws Exception {
        DeviceIdentityMigration.RegistrationResult aliases = DeviceRegistration.parseResponse(200,
                new JSONObject().put("code", 0)
                        .put("device_id_str", "33333333").put("device_id", "33333333")
                        .put("install_id_str", "44444444").put("iid", "44444444")
                        .toString().getBytes(StandardCharsets.UTF_8));
        assertEquals("33333333", aliases.deviceId());
        assertEquals("44444444", aliases.installId());
        assertParseFailure("IDS", 200, new JSONObject().put("device_id_str", "33333333")
                .put("device_id", "55555555").put("install_id_str", "44444444").toString());
        assertParseFailure("IDS", 200, new JSONObject()
                .put("device_id_str", "3333333333333333333")
                .put("device_id", 3333333333333333334L)
                .put("install_id_str", "4444444444444444444")
                .put("install_id", 4444444444444444444L).toString());
        assertParseFailure("IDS", 200, new JSONObject()
                .put("device_id_str", "33333333").put("device_id", 33333333L)
                .put("install_id", 44444444L).put("iid", 55555555L).toString());
        assertParseFailure("RESPONSE", 200, new JSONObject().put("error_code", 403)
                .put("device_id_str", "33333333").put("install_id_str", "44444444").toString());
    }

    @Test public void jsonRegistrationDoesNotRequireTheLegacyNativeLibrary() {
        assertFalse(DeviceRegistration.isRuntimeAvailable(null));
        assertTrue(DeviceRegistration.runtimeAvailable(true, ARM64_SHA256));
    }

    private static void assertParseFailure(String code, int status, String body) throws Exception {
        try {
            DeviceRegistration.parseResponse(status, body.getBytes("UTF-8"));
            fail("The registration response must be rejected");
        } catch (DeviceRegistration.RegistrationException failure) {
            assertEquals(code, failure.code());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
        }
    }

    private static Map<String, String> profile() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("aid", "8662");
        values.put("channel", "vivo_8662_64");
        values.put("app_name", "novelread");
        values.put("version_name", "7.4.7.32");
        values.put("version_code", "74732");
        values.put("manifest_version_code", "74732");
        values.put("update_version_code", "74732");
        values.put("device_platform", "android");
        values.put("device_type", "fixture-model");
        values.put("device_brand", "fixture-brand");
        values.put("device_manufacturer", "fixture-maker");
        values.put("os_version", "12");
        values.put("os_api", "31");
        values.put("cpu_abi", "fixture-abi");
        return values;
    }
}
