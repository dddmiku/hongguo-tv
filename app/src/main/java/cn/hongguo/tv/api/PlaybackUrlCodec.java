package cn.hongguo.tv.api;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Official playback URL envelope decoder; mirrors the desktop provider contract. */
final class PlaybackUrlCodec {
    private static final byte[] SALT = hex(
        "4dd4c2e6b83162090e52b3c7a6733ba41cb2462b829ab58a196b39db57177524f49baf7f08e8d68d26a72e37c1a95a2f1f05a51892aef2949732b62a38aadd58");
    private PlaybackUrlCodec() {}

    private static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++)
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    /** Returns null for malformed or unsupported envelopes. */
    static String decode(String valueBase64, String seedBase64) {
        if (valueBase64 == null || seedBase64 == null) return null;
        try {
            byte[] cipher = decodeBase64(valueBase64);
            byte[] seed = decodeBase64(seedBase64);
            if (seed.length != 32 || cipher.length < 20 || (cipher.length - 4) % 16 != 0) return null;
            int magic = (cipher[0] & 0xff) | ((cipher[1] & 0xff) << 8);
            int version = (cipher[2] & 0xff) | ((cipher[3] & 0xff) << 8);
            if (magic != 0xA8 || version != 1) return null;
            MessageDigest sha512 = MessageDigest.getInstance("SHA-512");
            byte[] first = sha512.digest(seed);
            byte[] material = sha512.digest(concat(first, SALT));
            Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(material, 0, 16, "AES"),
                    new IvParameterSpec(material, 16, 16));
            String text = new String(aes.doFinal(cipher, 4, cipher.length - 4), "UTF-8");
            return text.isEmpty() ? null : text;
        } catch (Throwable error) {
            return null;
        }
    }

    /** Standard Base64 with optional padding and ASCII whitespace, available before Android 26. */
    static byte[] decodeBase64(String text) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int accumulator = 0, bits = 0, symbols = 0, padding = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            // Matches the ASCII whitespace accepted by the previous \s cleanup.
            if (ch == ' ' || (ch >= '\t' && ch <= '\r')) continue;
            if (ch == '=') {
                padding++;
                if (padding > 2 || symbols % 4 < 2) throw new IllegalArgumentException("Invalid Base64 padding");
                continue;
            }
            if (padding != 0) throw new IllegalArgumentException("Invalid Base64 padding");
            int value;
            if (ch >= 'A' && ch <= 'Z') value = ch - 'A';
            else if (ch >= 'a' && ch <= 'z') value = ch - 'a' + 26;
            else if (ch >= '0' && ch <= '9') value = ch - '0' + 52;
            else if (ch == '+') value = 62;
            else if (ch == '/') value = 63;
            else throw new IllegalArgumentException("Invalid Base64 character");
            accumulator = (accumulator << 6) | value;
            bits += 6;
            symbols++;
            if (bits >= 8) {
                bits -= 8;
                output.write((accumulator >> bits) & 0xff);
            }
        }
        int remainder = symbols % 4;
        if (remainder == 1 || (padding != 0 && padding != 4 - remainder))
            throw new IllegalArgumentException("Invalid Base64 length");
        return output.toByteArray();
    }

    private static byte[] concat(byte[] left, byte[] right) {
        byte[] out = new byte[left.length + right.length];
        System.arraycopy(left, 0, out, 0, left.length);
        System.arraycopy(right, 0, out, left.length, right.length);
        return out;
    }
}
