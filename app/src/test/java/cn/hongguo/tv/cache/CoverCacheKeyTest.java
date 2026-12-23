package cn.hongguo.tv.cache;

import org.junit.Test;
import static org.junit.Assert.*;

public class CoverCacheKeyTest {
    @Test public void onlyAllowlistedHttpsImageCdnCoversAreDiskCached() {
        assertTrue(CoverCacheKey.eligible(
                "https://p3-reading-sign.fqnovelpic.com/novel-pic/abcdef1234567890~tplv-x.image?x=1"));
        assertTrue(CoverCacheKey.eligible(
                "https://p9.byteimg.com/tos-cn-i-abc/cover.heic?sign=2"));
        assertFalse(CoverCacheKey.eligible(
                "http://p3-reading-sign.fqnovelpic.com/novel-pic/abcdef1234567890~tplv-x.image"));
        assertFalse(CoverCacheKey.eligible(
                "https://evil.example.com/novel-pic/abcdef1234567890~tplv-x.image"));
        assertFalse(CoverCacheKey.eligible(
                "https://fqnovelpic.com/novel-pic/abcdef1234567890~tplv-x.image"));
        assertFalse(CoverCacheKey.eligible(
                "https://p3-reading-sign.fqnovelpic.com:8443/novel-pic/abcdef1234567890.image"));
        assertFalse(CoverCacheKey.eligible(
                "https://user@a.fqnovelpic.com/novel-pic/abcdef1234567890.image"));
        assertFalse(CoverCacheKey.eligible(
                "https://p3-reading-sign.fqnovelpic.com/novel-pic/abcdef1234567890.txt"));
        assertFalse(CoverCacheKey.eligible(null));
    }

    @Test public void sameArtworkSharesOneKeyAcrossCdnHostsFormatsAndSignatures() {
        String p3 = CoverCacheKey.cacheKey(
                "https://p3-reading-sign.fqnovelpic.com/novel-pic/0123456789abcdef~tplv-a.image?sign=1");
        String p9 = CoverCacheKey.cacheKey(
                "https://p9.byteimg.com/novel-pic/0123456789abcdef~tplv-b.heic?sign=2");
        String p6 = CoverCacheKey.cacheKey(
                "https://p6-reading-sign.fqnovelpic.com/novel-pic/0123456789abcdef~tplv-c.jpeg");
        assertEquals(p3, p9);
        assertEquals(p3, p6);
        assertEquals(64, p3.length());
    }

    @Test public void nonAssetCoversFallBackToHostAndPathWithoutSignature() {
        String a = CoverCacheKey.cacheKey(
                "https://p3-reading-sign.fqnovelpic.com/tos-cn-i-abc/cover.jpg?sign=1");
        String b = CoverCacheKey.cacheKey(
                "https://p3-reading-sign.fqnovelpic.com/tos-cn-i-abc/cover.jpg?sign=2");
        String c = CoverCacheKey.cacheKey(
                "https://p9.byteimg.com/tos-cn-i-abc/cover.jpg?sign=1");
        assertEquals(a, b);
        assertNotEquals(a, c);
    }
}
