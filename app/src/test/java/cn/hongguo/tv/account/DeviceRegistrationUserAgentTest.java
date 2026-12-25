package cn.hongguo.tv.account;

import org.junit.Test;
import static org.junit.Assert.*;

/** Content and registration requests share the actual runtime Android UA. */
public final class DeviceRegistrationUserAgentTest {
    @Test public void nativeContentUserAgentIncludesTheCompleteAndroidBuildContract() {
        String value = DeviceRegistration.userAgent(null);
        assertEquals("com.phoenix.read/74732 (Linux; U; Android 15; zh_CN_#Hans; V2364A; "
                + "Build/V417IR;tt-ok/3.12.13.20)", value);
        assertFalse("A UA cannot introduce another header", value.contains("\r") || value.contains("\n"));
        assertFalse("A UA cannot include an installation query", value.contains("device_id") || value.contains("iid="));
    }
}
