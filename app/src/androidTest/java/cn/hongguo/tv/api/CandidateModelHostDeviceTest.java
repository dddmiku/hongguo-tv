package cn.hongguo.tv.api;

import android.content.Context;
import android.os.Bundle;
import android.test.InstrumentationTestCase;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.account.DeviceIdentity;
import cn.hongguo.tv.account.DeviceIdentityMigration;
import java.io.File;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

/** Current 7.4.7.32 production route check with the durable candidate. */
public final class CandidateModelHostDeviceTest extends InstrumentationTestCase {
    private static final String SERIES = "7663491547907755033";

    public void testCurrentHostAcceptsNativePlayerModel() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        assertTrue("Only the isolated live QA installation is allowed",
                context.getPackageName().matches("cn\\.hongguo\\.tv\\.qa\\.livearm(32|64)\\.qa"));
        Account account = Account.load(context);
        assertTrue("No session may be used", !account.loggedIn()
                && account.cookie.isEmpty() && account.token.isEmpty());
        try { DeviceIdentity.awaitSnapshot(context); } catch (IOException ignored) { }
        DeviceIdentityMigration.FileStorage storage = new DeviceIdentityMigration.FileStorage(
                new File(context.getNoBackupFilesDir(), "installation-identity-v1.json"));
        DeviceIdentityMigration.Snapshot before;
        try (DeviceIdentityMigration.Lease ignored = storage.lock()) { before = storage.load(); }
        assertNotNull("The original installation state must exist", before);
        assertEquals("A diagnostic cannot consume another registration attempt", 1, before.registrationAttempts());
        DeviceIdentityMigration.Identity candidate = before.phase() == DeviceIdentityMigration.Phase.COMMITTED
                ? before.active() : before.candidate();
        assertNotNull("A diagnostic cannot create a candidate", candidate);
        Api api = new Api(context, candidate);
        JSONArray episodes = Api.parseEpisodes(api.episodes(SERIES), SERIES);
        assertTrue("The same candidate must read the control episode detail", episodes.length() > 0);
        String item = episodes.getJSONObject(0).getString("vid");
        JSONObject parsed = api.videoModel(item);
        JSONObject model = Api.findVideoModel(parsed, item);
        int count = Api.trackCount(parsed);
        Bundle evidence = new Bundle();
        evidence.putString("endpointCheck", "current-host-model-post");
        evidence.putInt("businessCode", parsed == null ? -1 : parsed.optInt("code", -1));
        evidence.putInt("itemCount", count);
        evidence.putBoolean("responseEmpty", parsed == null || parsed.length() == 0);
        evidence.putBoolean("structurePresent", model != null);
        getInstrumentation().sendStatus(2, evidence);
        boolean currentAccepted = model != null && count > 0;
        DeviceIdentityMigration.Snapshot after;
        try (DeviceIdentityMigration.Lease ignored = storage.lock()) { after = storage.load(); }
        assertNotNull(after);
        assertEquals(before.registrationAttempts(), after.registrationAttempts());
        assertEquals(before.phase(), after.phase());
        DeviceIdentityMigration.Identity preserved = after.phase() == DeviceIdentityMigration.Phase.COMMITTED
                ? after.active() : after.candidate();
        assertTrue("Host-only reads must preserve every candidate field", preserved != null
                && candidate.deviceId().equals(preserved.deviceId())
                && candidate.installId().equals(preserved.installId())
                && candidate.cdid().equals(preserved.cdid()));
        assertTrue("The current 7.4.7.32 host must accept the native player model",
                currentAccepted);
        Bundle summary = new Bundle();
        summary.putString("endpointCheck", "host-probe-summary");
        summary.putBoolean("currentHostAccepted", currentAccepted);
        getInstrumentation().sendStatus(2, summary);
    }
}
