package cn.hongguo.tv.sign;

import org.junit.Test;

import static org.junit.Assert.*;

/** The native signer must default to the verified 74732 playback profile. */
public final class RequestSignerDefaultProfileTest {
    @Test public void omittedVersionFieldsUseTheVerified74732Profile() {
        assertEquals("7.4.7.32", RequestSigner.versionOrDefault(null));
        assertEquals("7.4.7.32", RequestSigner.versionOrDefault(""));
        assertEquals(74732, RequestSigner.versionCodeOrDefault(null));
        assertEquals(74732, RequestSigner.versionCodeOrDefault(""));
        assertEquals(74732, RequestSigner.versionCodeOrDefault("not-a-number"));
        assertEquals("7.4.7.32", com.bytedance.mobsec.metasec.ml.MS.sVersion);
        assertEquals(74732, com.bytedance.mobsec.metasec.ml.MS.sVersionCode);
    }

    @Test public void explicitUrlVersionFieldsRemainAuthoritativeForDiagnostics() {
        assertEquals("7.4.9.32", RequestSigner.versionOrDefault("7.4.9.32"));
        assertEquals(74932, RequestSigner.versionCodeOrDefault("74932"));
    }
}
