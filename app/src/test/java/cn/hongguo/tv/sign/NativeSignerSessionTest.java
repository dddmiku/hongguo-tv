package cn.hongguo.tv.sign;

import org.junit.Test;
import static org.junit.Assert.*;

public class NativeSignerSessionTest {
    @Test public void httpCallbackAloneIsEnoughAfterSuccessfulInitialization() {
        assertTrue(RequestSigner.hasUsableManager(true,0L,42L));
    }
    @Test public void sdkWithoutHttpCallbackCanUseFallbackManager() {
        assertTrue(RequestSigner.hasUsableManager(true,42L,0L));
    }
    @Test public void initializedSdkWithNoHandleIsNotReady() {
        assertFalse(RequestSigner.hasUsableManager(true,0L,0L));
    }
    @Test public void failedInitializationCannotReuseStaleCallbackOrFallback() {
        assertFalse(RequestSigner.hasUsableManager(false,42L,42L));
        assertFalse(RequestSigner.hasUsableManager(false,0L,42L));
        assertFalse(RequestSigner.hasUsableManager(false,42L,0L));
    }
}
