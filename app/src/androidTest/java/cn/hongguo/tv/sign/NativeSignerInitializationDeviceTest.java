package cn.hongguo.tv.sign;

import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import android.test.InstrumentationTestCase;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.account.DeviceIdentity;
import cn.hongguo.tv.account.DeviceIdentityMigration;
import cn.hongguo.tv.api.Api;
import com.bytedance.mobsec.metasec.ml.MS;
import java.io.File;
import java.io.IOException;
import java.util.Map;

/** Observes the normal anonymous startup; does not register, reset or replace an identity. */
public final class NativeSignerInitializationDeviceTest extends InstrumentationTestCase {
    public void testNormalStartupPreservesCandidateAndCompletesNativeInitialization() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        String pkg = context.getPackageName();
        assertTrue("Only explicit isolated live QA installations are allowed",
                "cn.hongguo.tv.qa.livearm32.qa".equals(pkg)
                        || "cn.hongguo.tv.qa.livearm64.qa".equals(pkg));
        assertEquals(pkg.contains("livearm64"), Process.is64Bit());
        Account account = Account.load(context);
        assertFalse("No account may be used", account.loggedIn());
        assertTrue("No inherited session may be used", account.cookie.isEmpty() && account.token.isEmpty());

        boolean published = false;
        String startupFailure = "NONE";
        try { published = DeviceIdentity.awaitSnapshot(context).migrated(); }
        catch (IOException failure) { startupFailure = "IDENTITY_PENDING"; }
        DeviceIdentityMigration.FileStorage storage = new DeviceIdentityMigration.FileStorage(
                new File(context.getNoBackupFilesDir(), "installation-identity-v1.json"));
        DeviceIdentityMigration.Snapshot stored;
        try (DeviceIdentityMigration.Lease ignored = storage.lock()) { stored = storage.load(); }
        boolean signedAfterRestore = false;
        // A committed cold start correctly skips validation. Exercise the
        // signer independently without making another HTTP request.
        if (published && !RequestSigner.isReady()) {
            Map<String, String> headers = new java.util.LinkedHashMap<>();
            headers.put("user-agent", cn.hongguo.tv.account.DeviceRegistration.userAgent(context));
            Map<String, String> signed = new RequestSigner(context).sign(
                    "https://api5-normal-sinfonlinea.fqnovel.com/reading/user/info/v?aid=8662&version_name=7.4.7.32&version_code=74732",
                    headers, null, DeviceIdentity.awaitReady(context));
            signedAfterRestore = signed.containsKey("X-Argus") && signed.containsKey("X-Gorgon")
                    && signed.containsKey("X-Khronos");
        }

        Bundle evidence = new Bundle();
        evidence.putString("identityCheck", "normal-startup-native-initialization");
        evidence.putString("failureType", startupFailure);
        evidence.putString("identityPhase", stored == null ? "ABSENT" : stored.phase().name());
        evidence.putString("signerStage", RequestSigner.initializationStage());
        evidence.putString("validationStage", Api.identityValidationStage());
        evidence.putInt("businessCode", Api.identityValidationBusinessCode());
        evidence.putInt("processBits", Process.is64Bit() ? 64 : 32);
        evidence.putInt("registrationAttempts", stored == null ? -1 : stored.registrationAttempts());
        evidence.putBoolean("publishedIdentity", published);
        evidence.putBoolean("durableCandidate", stored != null && stored.candidate() != null);
        evidence.putBoolean("nativeSignedAfterCommittedRestore", signedAfterRestore);
        for (Map.Entry<String, Boolean> entry : RequestSigner.initializationFlags().entrySet())
            evidence.putBoolean(entry.getKey(), entry.getValue());
        for (Map.Entry<String, Boolean> entry : MS.environmentFlags().entrySet())
            evidence.putBoolean(entry.getKey(), entry.getValue());
        getInstrumentation().sendStatus(2, evidence);

        assertNotNull("The durable state must survive every diagnostic run", stored);
        assertEquals("The original registration budget must not be consumed again", 1, stored.registrationAttempts());
        assertEquals("Normal startup must validate the existing candidate", DeviceIdentityMigration.Phase.COMMITTED, stored.phase());
        assertTrue("Normal startup must publish only the validated identity", published);
        assertTrue("A successful native startup must retain its HTTP manager", RequestSigner.isReady());
    }
}
