package cn.hongguo.tv.account;

import java.io.IOException;
import org.junit.Test;
import cn.hongguo.tv.sign.RequestSigner;
import static org.junit.Assert.*;

public class QrSigningFailureTest {
    @Test public void unknownLocalFailureDoesNotClaimUnsupportedArchitecture() {
        QrLoginManager.QrException failure = AccountApi.qrSigningFailure(
                new IOException("synthetic-private-request-material"));
        assertFalse(failure.retryable);
        assertFalse("Unknown local errors cannot diagnose ARM support",
                failure.getMessage().contains("支持 ARM"));
        assertFalse(failure.getMessage().contains("synthetic-private"));
        assertNull(failure.getCause());
    }

    @Test public void localStagesStayDistinctWithoutLeakingRequestMaterial() {
        for (String stage : new String[]{"ABI_MISMATCH", "INTEGRITY", "LOAD",
                "CONFIG", "INITIALIZE", "SIGN", "CONTEXT", "REQUEST"}) {
            QrLoginManager.QrException failure = AccountApi.qrSigningFailure(
                    new RequestSigner.SigningException(stage));
            assertEquals("QR_LOCAL_" + stage, failure.code);
            assertTrue(failure.getMessage().contains(stage));
            assertFalse(failure.getMessage().contains("支持 ARM"));
            assertFalse(failure.retryable);
            assertNull(failure.getCause());
        }
    }

    @Test public void verifierPreservesLocalFailureInsteadOfRetryingAsNetwork() throws Exception {
        QrLoginManager.QrException expected = AccountApi.qrSigningFailure(
                new RequestSigner.SigningException("LOAD"));
        Account candidate = Account.candidate("", "", "", "");
        try {
            QrMobileVerifier.verify(candidate, (path, query, account) -> { throw expected; });
            fail("Local component failure must reject the unverified session");
        } catch (QrLoginManager.QrException actual) {
            assertSame(expected, actual);
            assertFalse(actual.retryable);
        }
    }
}
