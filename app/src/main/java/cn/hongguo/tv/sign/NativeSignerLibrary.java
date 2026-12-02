package cn.hongguo.tv.sign;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/** Verify the extracted library selected for this process, independently of device ABI capabilities. */
final class NativeSignerLibrary {
    private static final String SHA64 = "c6831ab265a0cb76dacfa3b7041e9ea0f706490106a74e12f39058671cc14fe3";
    private static final String SHA32 = "90a7a2b5e7f1f3c01100f2c1995b4de2371e9c90b8a2acff4fc2a8aa48764339";

    private NativeSignerLibrary() {}

    static void verify(File library, boolean process64Bit) throws RequestSigner.SigningException {
        if (!library.isFile()) throw new RequestSigner.SigningException("LOAD");
        try (InputStream input = new FileInputStream(library)) {
            byte[] magic = new byte[5];
            int read = 0;
            while (read < magic.length) {
                int count = input.read(magic, read, magic.length - read);
                if (count < 0) break;
                read += count;
            }
            if (read != 5 || magic[0] != 0x7f || magic[1] != 'E' || magic[2] != 'L' || magic[3] != 'F'
                    || (magic[4] != 1 && magic[4] != 2)) {
                throw new RequestSigner.SigningException("INTEGRITY");
            }
            if ((magic[4] == 2) != process64Bit) throw new RequestSigner.SigningException("ABI_MISMATCH");
        } catch (RequestSigner.SigningException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new RequestSigner.SigningException("LOAD");
        }
        try (InputStream input = new FileInputStream(library)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] block = new byte[16384];
            int count;
            while ((count = input.read(block)) > 0) digest.update(block, 0, count);
            StringBuilder actual = new StringBuilder();
            for (byte value : digest.digest()) actual.append(String.format(Locale.ROOT, "%02x", value & 255));
            if (!(process64Bit ? SHA64 : SHA32).equals(actual.toString())) {
                throw new RequestSigner.SigningException("INTEGRITY");
            }
        } catch (RequestSigner.SigningException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new RequestSigner.SigningException("LOAD");
        }
    }
}
