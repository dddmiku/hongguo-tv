package cn.hongguo.tv.sign;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.test.InstrumentationTestCase;
import java.io.File;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Native compatibility and an optional anonymous content request; no login changes or credential output. */
public class NativeSignerDeviceTest extends InstrumentationTestCase {
    public void testCurrentProcessLibraryAndActualNativeSigning() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        boolean process64Bit = Process.is64Bit();
        File library = new File(context.getApplicationInfo().nativeLibraryDir, "libhongguo_signer.so");
        NativeSignerLibrary.verify(library, process64Bit);
        Method hostAbi = cn.hongguo.tv.account.AccountApi.class.getDeclaredMethod("hostAbi");
        hostAbi.setAccessible(true);
        assertEquals(process64Bit ? "arm64-v8a" : "armeabi-v7a", hostAbi.invoke(null));

        // The native SDK sees a synthetic anonymous request; there is no HTTP call.
        RequestSigner.bind(context);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", "com.phoenix.read/74332");
        Map<String, String> signed = new RequestSigner(context).sign(
                "https://api3-normal-lq.fqnovel.com/reading/user/info/v?version_name=7.4.3.32&version_code=74332&aid=1967", headers);
        assertTrue(signed.containsKey("X-Argus"));
        assertTrue(signed.containsKey("X-Gorgon"));
        assertTrue(signed.containsKey("X-Khronos"));
        assertTrue(RequestSigner.isReady());
        // A second signing call exercises the ready path when only the SDK's
        // HTTP manager callback exists, as on the packaged ARM32 implementation.
        assertTrue(new RequestSigner(context).sign(
                "https://api3-normal-lq.fqnovel.com/reading/user/info/v?version_name=7.4.3.32&version_code=74332&aid=1967", headers)
                .containsKey("X-Gorgon"));
        assertTrue(RequestSigner.isReady());
        android.util.Log.i("HgNativeCheck", "processBits=" + (process64Bit ? 64 : 32)
                + " supportedAbis=" + Arrays.toString(Build.SUPPORTED_ABIS)
                + " libraryIntegrity=passed signing=passed");
    }

    public void testAnonymousContentEndpointAcceptsNativeSignature() throws Exception {
        Context context=getInstrumentation().getTargetContext();
        assertTrue("Only isolated QA packages may run this read test",context.getPackageName().startsWith("cn.hongguo.tv.qa"));
        assertFalse("This request must stay anonymous",cn.hongguo.tv.account.Account.load(context).loggedIn());
        RequestSigner.bind(context);
        org.json.JSONObject response;
        try {
            response=new cn.hongguo.tv.api.Api(context).episodes("7663491547907755033");
        } catch(Exception failure) {
            fail("Anonymous content request failed ("+failure.getClass().getName()+")");return;
        }
        assertTrue("Official content API did not return episode data",
                cn.hongguo.tv.api.Api.parseEpisodes(response,"7663491547907755033").length()>0);
    }
}
