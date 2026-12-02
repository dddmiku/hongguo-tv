package cn.hongguo.tv.api;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Random;
import static org.junit.Assert.*;

public class PlaybackUrlCodecTest {
    private static final String VALUE="qAABANVfcIVUZRdUx1ObFAuPH08bpaHgfffYg/eROnQszbhAe5HAzxHfFLjnDp9rvLiuNw==";
    private static final String SEED="c2VlZHNlZWRzZWVkc2VlZHNlZWRzZWVkc2VlZHNlZWQ=";
    @Test public void decodesTheOfficialPlaybackEnvelope() {
        assertEquals("https://cdn.example.com/compatible.mp4",PlaybackUrlCodec.decode(VALUE,SEED));
    }
    @Test public void rejectsMalformedEnvelopes() {
        assertNull(PlaybackUrlCodec.decode("not-base64!","bad-seed"));
        assertNull(PlaybackUrlCodec.decode(VALUE,"short"));
        assertNull(PlaybackUrlCodec.decode(null,SEED));
    }
    @Test public void decodesWhitespaceAndUnpaddedEnvelopeOnTheCompatiblePath() {
        assertEquals("https://cdn.example.com/compatible.mp4",
                PlaybackUrlCodec.decode(" \t" + VALUE.substring(0, 20) + "\r\n" + VALUE.substring(20),
                        SEED.substring(0, SEED.length() - 1)));
    }
    @Test public void compatibleBase64MatchesStandardVectorsAndPaddingRules() {
        String[] encoded={"","Zg==","Zm8=","Zm9v","Zm9vYg==","Zm9vYmE=","Zm9vYmFy"};
        String[] plain={"","f","fo","foo","foob","fooba","foobar"};
        for(int i=0;i<encoded.length;i++) {
            assertArrayEquals(plain[i].getBytes(StandardCharsets.US_ASCII), PlaybackUrlCodec.decodeBase64(encoded[i]));
            assertArrayEquals(plain[i].getBytes(StandardCharsets.US_ASCII),
                    PlaybackUrlCodec.decodeBase64(encoded[i].replace("=","")));
        }
        assertArrayEquals(new byte[]{(byte)0xfb,(byte)0xff}, PlaybackUrlCodec.decodeBase64("+/8="));
        assertArrayEquals(new byte[]{'f'}, PlaybackUrlCodec.decodeBase64(" \tZ\rg\n\f=\u000b= "));
    }
    @Test public void compatibleBase64RejectsMalformedAlphabetAndPadding() {
        for(String invalid:new String[]{"A","=","====","Zg=","Zg===","Zm9v=","Z=g=","Zg==A","-_8=","Zg!","Zg\u00a0=="}) {
            try {
                PlaybackUrlCodec.decodeBase64(invalid);
                fail("Malformed Base64 must be rejected");
            } catch(IllegalArgumentException expected) { }
        }
    }
    @Test public void compatibleBase64MatchesJdkForSeededBinaryInputs() {
        Random random=new Random(7413);
        for(int size=0;size<513;size++) {
            byte[] expected=new byte[size];random.nextBytes(expected);
            String encoded=Base64.getEncoder().encodeToString(expected);
            assertArrayEquals(expected,PlaybackUrlCodec.decodeBase64(encoded));
            assertArrayEquals(expected,PlaybackUrlCodec.decodeBase64(encoded.replace("=","")));
        }
    }
}
