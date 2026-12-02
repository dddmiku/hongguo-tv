package cn.hongguo.tv.sign;

import java.io.File;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;

public class NativeSignerLibraryTest {
    private static File library(String abi) {
        File local = new File("src/main/jniLibs/" + abi + "/libhongguo_signer.so");
        return local.isFile() ? local : new File("app", local.getPath());
    }

    @Test public void arm64ProcessAcceptsTheActualPackaged64BitLibrary() throws Exception {
        NativeSignerLibrary.verify(library("arm64-v8a"), true);
    }

    @Test public void arm32ProcessAcceptsTheActualPackaged32BitLibrary() throws Exception {
        NativeSignerLibrary.verify(library("armeabi-v7a"), false);
    }

    @Test public void mismatchedProcessBitnessIsDistinctFromCorruptLibrary() throws Exception {
        assertFailure("ABI_MISMATCH", library("arm64-v8a"), false);
        assertFailure("ABI_MISMATCH", library("armeabi-v7a"), true);
    }

    @Test public void integrityCheckStillRejectsTamperedLibraryWithCorrectElfClass() throws Exception {
        byte[] bytes = Files.readAllBytes(library("arm64-v8a").toPath());
        bytes[bytes.length - 1] ^= 1;
        // Keep generated fixtures under the build directory, never the system Temp.
        File work = new File("build/test-fixtures/signer");
        assertTrue(work.isDirectory() || work.mkdirs());
        File modified = new File(work, "tampered.so");
        try {
            Files.write(modified.toPath(), bytes);
            assertFailure("INTEGRITY", modified, true);
        } finally {
            Files.deleteIfExists(modified.toPath());
        }
    }

    @Test public void missingLibraryReportsLoadingRatherThanUnsupportedCpu() throws Exception {
        assertFailure("LOAD", new File("build/test-fixtures/signer/nonexistent.so"), true);
    }

    @Test public void exceptionNeverAcceptsArbitraryDiagnosticText() {
        RequestSigner.SigningException failure = new RequestSigner.SigningException("untrusted native error");
        assertEquals("SIGN", failure.getCode());
        assertEquals("内容验证暂不可用", failure.getMessage());
        assertNull(failure.getCause());
    }

    private static void assertFailure(String code, File file, boolean process64Bit) throws Exception {
        try {
            NativeSignerLibrary.verify(file, process64Bit);
            fail("Expected a fixed component failure code");
        } catch (RequestSigner.SigningException failure) {
            assertEquals(code, failure.getCode());
            assertNull(failure.getCause());
        }
    }
}
