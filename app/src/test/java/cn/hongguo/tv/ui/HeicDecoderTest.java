package cn.hongguo.tv.ui;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/**
 * 纯 JVM 验证 HeicDecoder 的 ISOBMFF（单图 hvc1 / 拼图 grid / iloc v0-v2 / idat / irot）
 * 解析与 hvcC / sample Annex-B 码流转换，不依赖 Android 运行时。
 */
public class HeicDecoderTest {

    @Test
    public void looksLikeHeicRecognizesHeifBrandsAndRejectsJpegPng() {
        byte[] heic = box("ftyp", concat(ascii("heic"), u32(0), ascii("mif1"), ascii("heic")));
        byte[] mif1 = box("ftyp", concat(ascii("mif1"), u32(0), ascii("heix")));
        byte[] mp4 = box("ftyp", concat(ascii("isom"), u32(0), ascii("avc1")));
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1};

        assertTrue(HeicDecoder.looksLikeHeic(heic));
        assertTrue(HeicDecoder.looksLikeHeic(mif1));
        assertFalse(HeicDecoder.looksLikeHeic(mp4));
        assertFalse(HeicDecoder.looksLikeHeic(jpeg));
        assertFalse(HeicDecoder.looksLikeHeic(null));
        assertFalse(HeicDecoder.looksLikeHeic(new byte[8]));
    }

    @Test
    public void parsesSingleImageHeicWithRotationAndExtractsAnnexB() {
        byte[] vps = new byte[]{0x40, 0x01, 0x0C, 0x01};
        byte[] sps = new byte[]{0x42, 0x01, 0x01, 0x02, 0x03};
        byte[] pps = new byte[]{0x44, 0x01, (byte) 0xC0};
        byte[] hvcC = buildHvcC(4, vps, sps, pps);

        byte[] sliceNal = new byte[]{0x26, 0x01, (byte) 0xAF, 0x11, 0x22, 0x33};
        byte[] sample = concat(u32(sliceNal.length), sliceNal);

        byte[] file = buildSingleHeic(400, 534, 1, hvcC, sample);
        HeicDecoder.ParsedHeic parsed = HeicDecoder.parse(file);
        assertNotNull(parsed);
        assertFalse(parsed.isGrid());
        assertEquals(400, parsed.width);
        assertEquals(534, parsed.height);
        assertEquals(90, parsed.rotationCcw);
        assertEquals(1, parsed.tiles.size());

        HeicDecoder.Tile tile = parsed.tiles.get(0);
        assertEquals(4, HeicDecoder.hvcCLengthSize(tile.hvcC));
        assertArrayEquals(
                concat(startCode(), vps, startCode(), sps, startCode(), pps),
                HeicDecoder.hvcCToAnnexB(tile.hvcC));
        assertArrayEquals(
                concat(startCode(), sliceNal),
                HeicDecoder.lengthPrefixedToAnnexB(tile.sample, 4));
    }

    @Test
    public void parsesGridHeicWithIdatConstructionMethod() {
        byte[] vps = new byte[]{0x40, 0x01, 0x0C};
        byte[] sps = new byte[]{0x42, 0x01, 0x01};
        byte[] hvcC = buildHvcC(2, vps, sps);
        byte[] tileSample0 = concat(u16(3), new byte[]{0x26, 0x01, 0x10});
        byte[] tileSample1 = concat(u16(3), new byte[]{0x26, 0x01, 0x20});
        byte[] tileSample2 = concat(u16(3), new byte[]{0x26, 0x01, 0x30});
        byte[] tileSample3 = concat(u16(3), new byte[]{0x26, 0x01, 0x40});

        // ImageGrid: version=0, flags=0, rows-1=1 (2 rows), cols-1=1 (2 cols), width=500, height=600
        byte[] gridPayload = concat(new byte[]{0, 0, 1, 1}, u16(500), u16(600));

        byte[] ftyp = box("ftyp", concat(ascii("heic"), u32(0), ascii("mif1"), ascii("heic")));
        byte[] pitm = fullBox("pitm", 0, 0, u16(10));
        byte[] iinf = fullBox("iinf", 0, 0, concat(
                u16(5),
                infeV2(10, "grid"),
                infeV2(1, "hvc1"),
                infeV2(2, "hvc1"),
                infeV2(3, "hvc1"),
                infeV2(4, "hvc1")));
        byte[] dimg = box("dimg", concat(u16(10), u16(4), u16(1), u16(2), u16(3), u16(4)));
        byte[] iref = fullBox("iref", 0, 0, dimg);
        byte[] ipco = box("ipco", concat(
                box("hvcC", hvcC),
                fullBox("ispe", 0, 0, concat(u32(256), u32(320))),
                fullBox("ispe", 0, 0, concat(u32(500), u32(600))),
                box("irot", new byte[]{3})));
        // ipma with flags=1 (15-bit property indices)
        byte[] ipma = fullBox("ipma", 0, 1, concat(
                u32(5),
                u16(10), new byte[]{2}, u16(0x8003), u16(0x8004),
                u16(1), new byte[]{2}, u16(0x8001), u16(0x0002),
                u16(2), new byte[]{2}, u16(0x8001), u16(0x0002),
                u16(3), new byte[]{2}, u16(0x8001), u16(0x0002),
                u16(4), new byte[]{2}, u16(0x8001), u16(0x0002)));
        byte[] iprp = box("iprp", concat(ipco, ipma));
        byte[] idat = box("idat", gridPayload);

        byte[] mdatPayload = concat(tileSample0, tileSample1, tileSample2, tileSample3);
        // 先算出 iloc 长度（version=1, offset=4, len=4, base=0, index=0），从而确定 mdat payload 的绝对偏移
        int ilocPayloadLen = 2 + 2 + 5 * (2 + 2 + 2 + 2 + 8);
        int ilocSize = 12 + ilocPayloadLen;
        int metaSize = 12 + pitm.length + iinf.length + iref.length + iprp.length + idat.length + ilocSize;
        int mdatDataStart = ftyp.length + metaSize + 8;

        int off0 = mdatDataStart;
        int off1 = off0 + tileSample0.length;
        int off2 = off1 + tileSample1.length;
        int off3 = off2 + tileSample2.length;

        byte[] iloc = fullBox("iloc", 1, 0, concat(
                new byte[]{0x44, 0x00},
                u16(5),
                // grid item 10 uses construction_method=1 (idat offset 0)
                u16(10), u16(1), u16(0), u16(1), u32(0), u32(gridPayload.length),
                // tiles 1..4 use construction_method=0 (file offset)
                u16(1), u16(0), u16(0), u16(1), u32(off0), u32(tileSample0.length),
                u16(2), u16(0), u16(0), u16(1), u32(off1), u32(tileSample1.length),
                u16(3), u16(0), u16(0), u16(1), u32(off2), u32(tileSample2.length),
                u16(4), u16(0), u16(0), u16(1), u32(off3), u32(tileSample3.length)));
        assertEquals(ilocSize, iloc.length);

        byte[] meta = fullBox("meta", 0, 0, concat(pitm, iinf, iref, iprp, idat, iloc));
        assertEquals(metaSize, meta.length);
        byte[] mdat = box("mdat", mdatPayload);
        byte[] file = concat(ftyp, meta, mdat);

        HeicDecoder.ParsedHeic parsed = HeicDecoder.parse(file);
        assertNotNull(parsed);
        assertTrue(parsed.isGrid());
        assertEquals(500, parsed.width);
        assertEquals(600, parsed.height);
        assertEquals(2, parsed.rows);
        assertEquals(2, parsed.cols);
        assertEquals(270, parsed.rotationCcw);
        assertEquals(4, parsed.tiles.size());
        assertEquals(2, HeicDecoder.hvcCLengthSize(parsed.tiles.get(0).hvcC));
        assertArrayEquals(concat(startCode(), new byte[]{0x26, 0x01, 0x40}),
                HeicDecoder.lengthPrefixedToAnnexB(parsed.tiles.get(3).sample, 2));
    }

    @Test
    public void rejectsMalformedAndTruncatedInputsSafely() {
        assertNull(HeicDecoder.parse(null));
        assertNull(HeicDecoder.parse(new byte[0]));
        assertNull(HeicDecoder.parse(box("ftyp", concat(ascii("heic"), u32(0)))));
        assertNull(HeicDecoder.hvcCToAnnexB(new byte[10]));
        assertEquals(-1, HeicDecoder.hvcCLengthSize(new byte[10]));

        // lengthSizeMinusOne == 2 -> lengthSize == 3 (ISO/IEC 14496-15 非法值)
        byte[] badLenHvcC = new byte[23];
        badLenHvcC[21] = (byte) 0xFE;
        assertEquals(-1, HeicDecoder.hvcCLengthSize(badLenHvcC));
        assertNull(HeicDecoder.hvcCToAnnexB(badLenHvcC));

        // 越界长度前缀 sample
        assertNull(HeicDecoder.lengthPrefixedToAnnexB(concat(u32(100), new byte[]{1, 2}), 4));
        assertNull(HeicDecoder.lengthPrefixedToAnnexB(new byte[]{1, 2}, 3));

        // 截断的正常 HEIC
        byte[] valid = buildSingleHeic(64, 64, 0,
                buildHvcC(4, new byte[]{0x40, 0x01}),
                concat(u32(4), new byte[]{0x26, 0x01, 0x02, 0x03}));
        byte[] truncated = new byte[valid.length - 3];
        System.arraycopy(valid, 0, truncated, 0, truncated.length);
        assertNull(HeicDecoder.parse(truncated));
    }

    private static byte[] buildSingleHeic(int width, int height, int irotVal, byte[] hvcC, byte[] sample) {
        byte[] ftyp = box("ftyp", concat(ascii("heic"), u32(0), ascii("mif1"), ascii("heic")));
        byte[] pitm = fullBox("pitm", 0, 0, u16(1));
        byte[] iinf = fullBox("iinf", 0, 0, concat(u16(1), infeV2(1, "hvc1")));
        byte[] ipco = box("ipco", concat(
                box("hvcC", hvcC),
                fullBox("ispe", 0, 0, concat(u32(width), u32(height))),
                box("irot", new byte[]{(byte) irotVal})));
        byte[] ipma = fullBox("ipma", 0, 0, concat(
                u32(1), u16(1), new byte[]{3},
                new byte[]{(byte) 0x81, 0x02, (byte) 0x83}));
        byte[] iprp = box("iprp", concat(ipco, ipma));

        int ilocSize = 12 + 2 + 2 + (2 + 2 + 2 + 8);
        int metaSize = 12 + pitm.length + iinf.length + iprp.length + ilocSize;
        int mdatDataStart = ftyp.length + metaSize + 8;

        byte[] iloc = fullBox("iloc", 0, 0, concat(
                new byte[]{0x44, 0x00},
                u16(1),
                u16(1), u16(0), u16(1), u32(mdatDataStart), u32(sample.length)));
        assertEquals(ilocSize, iloc.length);

        byte[] meta = fullBox("meta", 0, 0, concat(pitm, iinf, iprp, iloc));
        assertEquals(metaSize, meta.length);
        byte[] mdat = box("mdat", sample);
        return concat(ftyp, meta, mdat);
    }

    private static byte[] buildHvcC(int lengthSize, byte[]... nalus) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1); // configurationVersion
        for (int i = 0; i < 20; i++) out.write(0);
        out.write(0xFC | ((lengthSize - 1) & 3));
        out.write(nalus.length);
        for (byte[] nalu : nalus) {
            out.write((nalu[0] >>> 1) & 0x3F);
            out.write(0);
            out.write(1);
            out.write((nalu.length >>> 8) & 0xFF);
            out.write(nalu.length & 0xFF);
            out.write(nalu, 0, nalu.length);
        }
        return out.toByteArray();
    }

    private static byte[] infeV2(int itemId, String type) {
        return fullBox("infe", 2, 0, concat(u16(itemId), u16(0), ascii(type)));
    }

    private static byte[] box(String type, byte[] payload) {
        return concat(u32(8 + payload.length), ascii(type), payload);
    }

    private static byte[] fullBox(String type, int version, int flags, byte[] payload) {
        byte[] vf = new byte[]{
                (byte) (version & 0xFF),
                (byte) ((flags >>> 16) & 0xFF),
                (byte) ((flags >>> 8) & 0xFF),
                (byte) (flags & 0xFF)
        };
        return box(type, concat(vf, payload));
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] u16(int v) {
        return new byte[]{(byte) ((v >>> 8) & 0xFF), (byte) (v & 0xFF)};
    }

    private static byte[] u32(long v) {
        return new byte[]{
                (byte) ((v >>> 24) & 0xFF),
                (byte) ((v >>> 16) & 0xFF),
                (byte) ((v >>> 8) & 0xFF),
                (byte) (v & 0xFF)
        };
    }

    private static byte[] startCode() {
        return new byte[]{0, 0, 0, 1};
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.write(p, 0, p.length);
        }
        return out.toByteArray();
    }
}
