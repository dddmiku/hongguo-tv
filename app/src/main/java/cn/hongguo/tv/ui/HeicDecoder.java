package cn.hongguo.tv.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 纯 Java ISOBMFF 解析 + Android MediaCodec HEVC 单帧解码兜底器（API 24+）。
 *
 * 适用场景：
 *   1. Android 7.0–8.1（API 24–27）系统 BitmapFactory 原生不支持 HEIC；
 *   2. 部分 Android 9+ 投影仪 / 电视盒子 ROM 精简了 Skia/ImageDecoder 的 HEIF 支持，
 *      但系统仍内置 software/hardware HEVC 视频解码器。
 *
 * 约束与保护：
 *   - 仅支持标准单图 hvc1 与 grid 拼图 HEIC，不引入任何第三方库；
 *   - 所有解码通过单锁串行，且优先使用软件 HEVC 解码器，避免与播放器争抢有限硬件实例；
 *   - 纯 Java 解析器不依赖 Android 运行时类，可在 JVM 单测中完整验证。
 */
final class HeicDecoder {

    private static final String TAG = "HgHeic";
    private static final String MIME_HEVC = "video/hevc";
    private static final int MAX_DIM = 8192;
    private static final int MAX_GRID_TILES = 256;
    private static final long DECODE_TIMEOUT_MS = 3000L;
    private static final Object DECODE_LOCK = new Object();

    private HeicDecoder() {
    }

    static final class Tile {
        final byte[] hvcC;
        final byte[] sample;
        final int width;
        final int height;

        Tile(byte[] hvcC, byte[] sample, int width, int height) {
            this.hvcC = hvcC;
            this.sample = sample;
            this.width = width;
            this.height = height;
        }
    }

    static final class ParsedHeic {
        final int width;
        final int height;
        final int rotationCcw;
        final int rows;
        final int cols;
        final List<Tile> tiles;

        ParsedHeic(int width, int height, int rotationCcw, int rows, int cols, List<Tile> tiles) {
            this.width = width;
            this.height = height;
            this.rotationCcw = rotationCcw;
            this.rows = rows;
            this.cols = cols;
            this.tiles = tiles;
        }

        boolean isGrid() {
            return rows > 1 || cols > 1 || tiles.size() > 1;
        }
    }

    private static final class Box {
        final String type;
        final int start;
        final int dataStart;
        final int end;

        Box(String type, int start, int dataStart, int end) {
            this.type = type;
            this.start = start;
            this.dataStart = dataStart;
            this.end = end;
        }
    }

    private static final class Property {
        final String type;
        final byte[] hvcC;
        final int width;
        final int height;
        final int rotationCcw;

        Property(String type, byte[] hvcC, int width, int height, int rotationCcw) {
            this.type = type;
            this.hvcC = hvcC;
            this.width = width;
            this.height = height;
            this.rotationCcw = rotationCcw;
        }
    }

    private static final class Extent {
        final long offset;
        final long length;

        Extent(long offset, long length) {
            this.offset = offset;
            this.length = length;
        }
    }

    private static final class ItemLocation {
        final int constructionMethod;
        final int dataRefIndex;
        final long baseOffset;
        final List<Extent> extents;

        ItemLocation(int constructionMethod, int dataRefIndex, long baseOffset, List<Extent> extents) {
            this.constructionMethod = constructionMethod;
            this.dataRefIndex = dataRefIndex;
            this.baseOffset = baseOffset;
            this.extents = extents;
        }
    }

    /** 快速判断字节流是否为 HEIC/HEIF 容器。 */
    static boolean looksLikeHeic(byte[] data) {
        if (data == null || data.length < 16) return false;
        Box ftyp = readBox(data, 0, data.length);
        if (ftyp == null || !"ftyp".equals(ftyp.type)) return false;
        int len = ftyp.end - ftyp.dataStart;
        if (len < 8) return false;
        String major = fourcc(data, ftyp.dataStart);
        if (isHeicBrand(major)) return true;
        for (int pos = ftyp.dataStart + 8; pos + 4 <= ftyp.end; pos += 4) {
            if (isHeicBrand(fourcc(data, pos))) return true;
        }
        return false;
    }

    private static boolean isHeicBrand(String brand) {
        return "heic".equals(brand) || "heix".equals(brand)
                || "hevc".equals(brand) || "hevx".equals(brand)
                || "mif1".equals(brand) || "msf1".equals(brand);
    }

    /** 解析单图或拼图 HEIC 的主图元数据与 HEVC 码流，不依赖任何 Android 类。 */
    static ParsedHeic parse(byte[] data) {
        if (!looksLikeHeic(data)) return null;
        Box meta = null;
        int pos = 0;
        while (pos < data.length) {
            Box box = readBox(data, pos, data.length);
            if (box == null) break;
            if ("meta".equals(box.type)) {
                meta = box;
                break;
            }
            pos = box.end;
        }
        if (meta == null) return null;

        int childStart = locateMetaChildren(data, meta.dataStart, meta.end);
        if (childStart < 0) return null;

        int primaryItemId = -1;
        int idatStart = -1;
        int idatEnd = -1;
        Map<Integer, String> itemTypes = new HashMap<>();
        Map<Integer, List<Integer>> dimgRefs = new HashMap<>();
        List<Property> properties = new ArrayList<>();
        Map<Integer, List<Integer>> itemProps = new HashMap<>();
        Map<Integer, ItemLocation> locations = new HashMap<>();

        int cur = childStart;
        while (cur < meta.end) {
            Box child = readBox(data, cur, meta.end);
            if (child == null) break;
            switch (child.type) {
                case "pitm":
                    primaryItemId = parsePitm(data, child.dataStart, child.end);
                    break;
                case "iinf":
                    parseIinf(data, child.dataStart, child.end, itemTypes);
                    break;
                case "iref":
                    parseIref(data, child.dataStart, child.end, dimgRefs);
                    break;
                case "iprp":
                    parseIprp(data, child.dataStart, child.end, properties, itemProps);
                    break;
                case "iloc":
                    parseIloc(data, child.dataStart, child.end, locations);
                    break;
                case "idat":
                    idatStart = child.dataStart;
                    idatEnd = child.end;
                    break;
                default:
                    break;
            }
            cur = child.end;
        }

        if (primaryItemId < 0) {
            // 少数文件省略 pitm 时回退到第一个 hvc1 项
            for (Map.Entry<Integer, String> entry : itemTypes.entrySet()) {
                if ("hvc1".equals(entry.getValue())) {
                    primaryItemId = entry.getKey();
                    break;
                }
            }
        }
        if (primaryItemId < 0) return null;

        String primaryType = itemTypes.get(primaryItemId);
        int primaryRot = findRotation(primaryItemId, properties, itemProps);
        int[] primarySize = findSize(primaryItemId, properties, itemProps);

        if ("grid".equals(primaryType)) {
            return parseGridPrimary(data, primaryItemId, primaryRot, primarySize,
                    dimgRefs, properties, itemProps, locations, idatStart, idatEnd);
        }
        if (primaryType != null && !"hvc1".equals(primaryType)) {
            return null;
        }

        Tile tile = buildTile(data, primaryItemId, properties, itemProps, locations, idatStart, idatEnd);
        if (tile == null) return null;
        int outW = primarySize[0] > 0 ? primarySize[0] : tile.width;
        int outH = primarySize[1] > 0 ? primarySize[1] : tile.height;
        if (outW <= 0 || outH <= 0 || outW > MAX_DIM || outH > MAX_DIM) return null;
        return new ParsedHeic(outW, outH, primaryRot, 1, 1, Collections.singletonList(tile));
    }

    private static ParsedHeic parseGridPrimary(byte[] data, int primaryItemId, int primaryRot,
                                               int[] primarySize,
                                               Map<Integer, List<Integer>> dimgRefs,
                                               List<Property> properties,
                                               Map<Integer, List<Integer>> itemProps,
                                               Map<Integer, ItemLocation> locations,
                                               int idatStart, int idatEnd) {
        byte[] gridPayload = extractItemBytes(data, locations.get(primaryItemId), idatStart, idatEnd);
        if (gridPayload == null || gridPayload.length < 8) return null;
        int version = gridPayload[0] & 0xFF;
        if (version != 0) return null;
        int flags = gridPayload[1] & 0xFF;
        int rows = (gridPayload[2] & 0xFF) + 1;
        int cols = (gridPayload[3] & 0xFF) + 1;
        int outW;
        int outH;
        if ((flags & 1) != 0) {
            if (gridPayload.length < 12) return null;
            long w = readU32(gridPayload, 4);
            long h = readU32(gridPayload, 8);
            if (w <= 0 || h <= 0 || w > MAX_DIM || h > MAX_DIM) return null;
            outW = (int) w;
            outH = (int) h;
        } else {
            outW = readU16(gridPayload, 4);
            outH = readU16(gridPayload, 6);
        }
        if (outW <= 0 && primarySize[0] > 0) outW = primarySize[0];
        if (outH <= 0 && primarySize[1] > 0) outH = primarySize[1];
        if (outW <= 0 || outH <= 0 || outW > MAX_DIM || outH > MAX_DIM) return null;

        int expectedTiles = rows * cols;
        if (expectedTiles <= 0 || expectedTiles > MAX_GRID_TILES) return null;
        List<Integer> tileIds = dimgRefs.get(primaryItemId);
        if (tileIds == null || tileIds.size() < expectedTiles) return null;

        List<Tile> tiles = new ArrayList<>(expectedTiles);
        for (int i = 0; i < expectedTiles; i++) {
            Tile tile = buildTile(data, tileIds.get(i), properties, itemProps, locations, idatStart, idatEnd);
            if (tile == null) return null;
            tiles.add(tile);
        }
        return new ParsedHeic(outW, outH, primaryRot, rows, cols, tiles);
    }

    private static Tile buildTile(byte[] data, int itemId, List<Property> properties,
                                  Map<Integer, List<Integer>> itemProps,
                                  Map<Integer, ItemLocation> locations,
                                  int idatStart, int idatEnd) {
        byte[] hvcC = findHvcC(itemId, properties, itemProps);
        if (hvcC == null || hvcCLengthSize(hvcC) <= 0) return null;
        byte[] sample = extractItemBytes(data, locations.get(itemId), idatStart, idatEnd);
        if (sample == null || sample.length == 0) return null;
        int[] size = findSize(itemId, properties, itemProps);
        if (size[0] <= 0 || size[1] <= 0 || size[0] > MAX_DIM || size[1] > MAX_DIM) return null;
        return new Tile(hvcC, sample, size[0], size[1]);
    }

    /** 提取 hvcC 的 NALU 长度前缀字节数（1 / 2 / 4），非法返回 -1。 */
    static int hvcCLengthSize(byte[] hvcC) {
        if (hvcC == null || hvcC.length < 23) return -1;
        int size = (hvcC[21] & 0x03) + 1;
        return (size == 1 || size == 2 || size == 4) ? size : -1;
    }

    /** 将 ISO/IEC 14496-15 hvcC 记录转换为 Annex-B（VPS/SPS/PPS）字节流。 */
    static byte[] hvcCToAnnexB(byte[] hvcC) {
        if (hvcC == null || hvcC.length < 23) return null;
        if (hvcCLengthSize(hvcC) <= 0) return null;
        int numArrays = hvcC[22] & 0xFF;
        int pos = 23;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < numArrays; i++) {
            if (pos + 3 > hvcC.length) return null;
            pos += 1; // array_completeness + NAL_unit_type
            int numNalus = readU16(hvcC, pos);
            pos += 2;
            for (int j = 0; j < numNalus; j++) {
                if (pos + 2 > hvcC.length) return null;
                int nalLen = readU16(hvcC, pos);
                pos += 2;
                if (nalLen <= 0 || pos + nalLen > hvcC.length) return null;
                writeStartCode(out);
                out.write(hvcC, pos, nalLen);
                pos += nalLen;
            }
        }
        byte[] result = out.toByteArray();
        return result.length > 0 ? result : null;
    }

    /** 将长度前缀形式的 HEVC sample（1/2/4 字节长度）转为 Annex-B 字节流。 */
    static byte[] lengthPrefixedToAnnexB(byte[] sample, int lengthSize) {
        if (sample == null || sample.length == 0) return null;
        if (lengthSize != 1 && lengthSize != 2 && lengthSize != 4) return null;
        int pos = 0;
        ByteArrayOutputStream out = new ByteArrayOutputStream(sample.length + 32);
        while (pos < sample.length) {
            if (pos + lengthSize > sample.length) return null;
            long nalLen = readUInt(sample, pos, lengthSize);
            pos += lengthSize;
            if (nalLen <= 0 || nalLen > sample.length - pos) return null;
            writeStartCode(out);
            out.write(sample, pos, (int) nalLen);
            pos += (int) nalLen;
        }
        byte[] result = out.toByteArray();
        return result.length > 0 ? result : null;
    }

    private static void writeStartCode(ByteArrayOutputStream out) {
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(1);
    }

    /**
     * 使用 Android MediaCodec（优先软件 HEVC 解码器）解码 HEIC 单帧并按目标宽度缩放。
     * 任一步骤失败均返回 null，不向调用方抛出异常。
     */
    static Bitmap decode(byte[] data, int targetWidth) {
        if (!looksLikeHeic(data)) return null;
        ParsedHeic parsed = parse(data);
        if (parsed == null || parsed.tiles.isEmpty()) return null;
        synchronized (DECODE_LOCK) {
            try {
                Bitmap full = parsed.isGrid() ? decodeGrid(parsed) : decodeSingleTile(parsed.tiles.get(0), parsed.width, parsed.height);
                if (full == null) return null;
                Bitmap rotated = applyRotation(full, parsed.rotationCcw);
                return scaleDownIfNeeded(rotated, targetWidth);
            } catch (Throwable error) {
                Log.d(TAG, "HEIC 兜底解码失败：" + error.getClass().getSimpleName());
                return null;
            }
        }
    }

    private static Bitmap decodeGrid(ParsedHeic parsed) {
        Tile first = parsed.tiles.get(0);
        int tileW = first.width;
        int tileH = first.height;
        if (tileW <= 0 || tileH <= 0) return null;
        Bitmap canvasBitmap = Bitmap.createBitmap(parsed.width, parsed.height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(canvasBitmap);
        try {
            int idx = 0;
            for (int r = 0; r < parsed.rows; r++) {
                for (int c = 0; c < parsed.cols; c++) {
                    Tile tile = parsed.tiles.get(idx++);
                    Bitmap piece = decodeSingleTile(tile, tile.width, tile.height);
                    if (piece == null) {
                        canvasBitmap.recycle();
                        return null;
                    }
                    try {
                        canvas.drawBitmap(piece, c * tileW, r * tileH, null);
                    } finally {
                        piece.recycle();
                    }
                }
            }
            return canvasBitmap;
        } catch (Throwable error) {
            canvasBitmap.recycle();
            return null;
        }
    }

    private static Bitmap decodeSingleTile(Tile tile, int expectedW, int expectedH) {
        int lengthSize = hvcCLengthSize(tile.hvcC);
        byte[] config = hvcCToAnnexB(tile.hvcC);
        byte[] frame = lengthPrefixedToAnnexB(tile.sample, lengthSize);
        if (config == null || frame == null) return null;

        byte[] combined = new byte[config.length + frame.length];
        System.arraycopy(config, 0, combined, 0, config.length);
        System.arraycopy(frame, 0, combined, config.length, frame.length);

        MediaCodec codec = null;
        try {
            codec = createHevcDecoder();
            if (codec == null) return null;

            int codedW = tile.width > 0 ? tile.width : expectedW;
            int codedH = tile.height > 0 ? tile.height : expectedH;
            MediaFormat format = MediaFormat.createVideoFormat(MIME_HEVC, codedW, codedH);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            format.setByteBuffer("csd-0", ByteBuffer.wrap(config));
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(combined.length + 1024, 256 * 1024));

            codec.configure(format, null, null, 0);
            codec.start();

            boolean frameQueued = false;
            boolean eosQueued = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadline = android.os.SystemClock.elapsedRealtime() + DECODE_TIMEOUT_MS;

            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                if (!eosQueued) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        if (!frameQueued) {
                            if (inBuf == null || inBuf.capacity() < combined.length) return null;
                            inBuf.clear();
                            inBuf.put(combined);
                            codec.queueInputBuffer(inIdx, 0, combined.length, 0, 0);
                            frameQueued = true;
                        } else {
                            if (inBuf != null) inBuf.clear();
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            eosQueued = true;
                        }
                    }
                }

                int outIdx = codec.dequeueOutputBuffer(info, 20000);
                if (outIdx >= 0) {
                    try {
                        if (info.size > 0) {
                            Image image = codec.getOutputImage(outIdx);
                            if (image != null) {
                                try {
                                    MediaFormat outFormat = codec.getOutputFormat(outIdx);
                                    return yuvImageToBitmap(image, outFormat, expectedW, expectedH);
                                } finally {
                                    image.close();
                                }
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(outIdx, false);
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break;
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // 格式更新后继续等待实际帧输出
                }
            }
            return null;
        } catch (Throwable error) {
            Log.d(TAG, "HEVC 单帧解码异常：" + error.getClass().getSimpleName());
            return null;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 优先选择软件 HEVC 解码器（c2.android / OMX.google），
     * 避免并发封面解码与正在播放的视频争抢盒子有限的硬件解码器。
     */
    private static MediaCodec createHevcDecoder() {
        String bestSoftware = null;
        String fallbackSoftware = null;
        try {
            MediaCodecInfo[] codecs = new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos();
            for (MediaCodecInfo info : codecs) {
                if (info.isEncoder()) continue;
                if (!supportsHevc(info)) continue;
                String name = info.getName();
                if (name == null) continue;
                String lower = name.toLowerCase(Locale.US);
                boolean isSoftware = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly())
                        || lower.startsWith("c2.android.")
                        || lower.startsWith("omx.google.")
                        || lower.contains(".sw.");
                if (!isSoftware) continue;
                if ("c2.android.hevc.decoder".equals(lower)) {
                    bestSoftware = name;
                    break;
                }
                if ("omx.google.hevc.decoder".equals(lower) && bestSoftware == null) {
                    bestSoftware = name;
                } else if (fallbackSoftware == null) {
                    fallbackSoftware = name;
                }
            }
        } catch (Throwable ignored) {
        }
        String chosen = bestSoftware != null ? bestSoftware : fallbackSoftware;
        if (chosen != null) {
            try {
                return MediaCodec.createByCodecName(chosen);
            } catch (Throwable ignored) {
            }
        }
        try {
            return MediaCodec.createDecoderByType(MIME_HEVC);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean supportsHevc(MediaCodecInfo info) {
        String[] types = info.getSupportedTypes();
        if (types == null) return false;
        for (String type : types) {
            if (MIME_HEVC.equalsIgnoreCase(type)) return true;
        }
        return false;
    }

    private static Bitmap yuvImageToBitmap(Image image, MediaFormat format, int expectedW, int expectedH) {
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) return null;

        Rect crop = image.getCropRect();
        int cropLeft = crop != null ? Math.max(0, crop.left) : 0;
        int cropTop = crop != null ? Math.max(0, crop.top) : 0;
        int cropW = crop != null && crop.width() > 0 ? crop.width() : image.getWidth();
        int cropH = crop != null && crop.height() > 0 ? crop.height() : image.getHeight();

        if (format != null && format.containsKey("crop-left") && format.containsKey("crop-right")
                && format.containsKey("crop-top") && format.containsKey("crop-bottom")) {
            int fl = Math.max(0, format.getInteger("crop-left"));
            int ft = Math.max(0, format.getInteger("crop-top"));
            int fw = format.getInteger("crop-right") - fl + 1;
            int fh = format.getInteger("crop-bottom") - ft + 1;
            if (fw > 0 && fh > 0 && fl + fw <= image.getWidth() && ft + fh <= image.getHeight()) {
                cropLeft = fl;
                cropTop = ft;
                cropW = fw;
                cropH = fh;
            }
        }

        int outW = expectedW > 0 ? Math.min(expectedW, cropW) : cropW;
        int outH = expectedH > 0 ? Math.min(expectedH, cropH) : cropH;
        if (outW <= 0 || outH <= 0 || cropLeft + outW > image.getWidth() || cropTop + outH > image.getHeight()) {
            return null;
        }

        boolean limitedRange = false;
        if (format != null && format.containsKey(MediaFormat.KEY_COLOR_RANGE)) {
            limitedRange = format.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_LIMITED;
        }

        ByteBuffer yBuf = planes[0].getBuffer();
        ByteBuffer uBuf = planes[1].getBuffer();
        ByteBuffer vBuf = planes[2].getBuffer();
        int yRowStride = planes[0].getRowStride();
        int yPixelStride = planes[0].getPixelStride();
        int uRowStride = planes[1].getRowStride();
        int uPixelStride = planes[1].getPixelStride();
        int vRowStride = planes[2].getRowStride();
        int vPixelStride = planes[2].getPixelStride();

        int[] pixels = new int[outW * outH];
        int yLimit = yBuf.limit();
        int uLimit = uBuf.limit();
        int vLimit = vBuf.limit();

        int dst = 0;
        for (int y = 0; y < outH; y++) {
            int sy = cropTop + y;
            int yRow = sy * yRowStride;
            int cy = sy >> 1;
            int uRow = cy * uRowStride;
            int vRow = cy * vRowStride;
            for (int x = 0; x < outW; x++) {
                int sx = cropLeft + x;
                int yIdx = yRow + sx * yPixelStride;
                int cx = sx >> 1;
                int uIdx = uRow + cx * uPixelStride;
                int vIdx = vRow + cx * vPixelStride;
                if (yIdx >= yLimit || uIdx >= uLimit || vIdx >= vLimit) {
                    pixels[dst++] = 0xFF000000;
                    continue;
                }
                int yVal = yBuf.get(yIdx) & 0xFF;
                int uVal = (uBuf.get(uIdx) & 0xFF) - 128;
                int vVal = (vBuf.get(vIdx) & 0xFF) - 128;
                int r;
                int g;
                int b;
                if (limitedRange) {
                    int c = Math.max(0, yVal - 16) * 1192;
                    r = (c + 1634 * vVal) >> 10;
                    g = (c - 400 * uVal - 833 * vVal) >> 10;
                    b = (c + 2066 * uVal) >> 10;
                } else {
                    r = yVal + ((1436 * vVal) >> 10);
                    g = yVal - ((352 * uVal + 731 * vVal) >> 10);
                    b = yVal + ((1815 * uVal) >> 10);
                }
                pixels[dst++] = 0xFF000000 | (clamp8(r) << 16) | (clamp8(g) << 8) | clamp8(b);
            }
        }

        Bitmap bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(pixels, 0, outW, 0, 0, outW, outH);
        return bitmap;
    }

    private static int clamp8(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private static Bitmap applyRotation(Bitmap source, int rotationCcw) {
        int angle = ((rotationCcw % 360) + 360) % 360;
        if (angle == 0) return source;
        // ISOBMFF irot 定义为逆时针旋转，Matrix.postRotate 为顺时针
        int cw = (360 - angle) % 360;
        Matrix matrix = new Matrix();
        matrix.postRotate(cw);
        Bitmap rotated = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(), matrix, true);
        if (rotated != source) source.recycle();
        return rotated;
    }

    private static Bitmap scaleDownIfNeeded(Bitmap source, int targetWidth) {
        if (source == null || targetWidth <= 0 || source.getWidth() <= targetWidth * 2) return source;
        int dstW = targetWidth;
        int dstH = Math.max(1, Math.round(source.getHeight() * (targetWidth / (float) source.getWidth())));
        Bitmap scaled = Bitmap.createScaledBitmap(source, dstW, dstH, true);
        if (scaled != source) source.recycle();
        return scaled;
    }

    // ------------------------------------------------------------ ISOBMFF Box 解析

    private static int locateMetaChildren(byte[] data, int start, int end) {
        // 标准 ISO/IEC 14496-12 中 meta 是 FullBox（先 4 字节 version/flags）
        if (start + 4 < end) {
            Box probe = readBox(data, start + 4, end);
            if (probe != null && isKnownMetaChild(probe.type)) {
                return start + 4;
            }
        }
        Box fallback = readBox(data, start, end);
        if (fallback != null && isKnownMetaChild(fallback.type)) {
            return start;
        }
        return -1;
    }

    private static boolean isKnownMetaChild(String type) {
        return "hdlr".equals(type) || "pitm".equals(type) || "iinf".equals(type)
                || "iloc".equals(type) || "iprp".equals(type) || "iref".equals(type)
                || "idat".equals(type) || "dinf".equals(type);
    }

    private static int parsePitm(byte[] data, int start, int end) {
        if (start + 6 > end) return -1;
        int version = data[start] & 0xFF;
        if (version == 0) {
            return readU16(data, start + 4);
        }
        if (start + 8 > end) return -1;
        long id = readU32(data, start + 4);
        return id > Integer.MAX_VALUE ? -1 : (int) id;
    }

    private static void parseIinf(byte[] data, int start, int end, Map<Integer, String> itemTypes) {
        if (start + 6 > end) return;
        int version = data[start] & 0xFF;
        int pos = start + 4;
        long count;
        if (version == 0) {
            count = readU16(data, pos);
            pos += 2;
        } else {
            if (pos + 4 > end) return;
            count = readU32(data, pos);
            pos += 4;
        }
        for (long i = 0; i < count && pos < end; i++) {
            Box infe = readBox(data, pos, end);
            if (infe == null) break;
            if ("infe".equals(infe.type) && infe.dataStart + 4 <= infe.end) {
                int infeVer = data[infe.dataStart] & 0xFF;
                int p = infe.dataStart + 4;
                if (infeVer == 2 && p + 8 <= infe.end) {
                    int itemId = readU16(data, p);
                    String itemType = fourcc(data, p + 4);
                    itemTypes.put(itemId, itemType);
                } else if (infeVer == 3 && p + 10 <= infe.end) {
                    long itemId = readU32(data, p);
                    if (itemId <= Integer.MAX_VALUE) {
                        String itemType = fourcc(data, p + 6);
                        itemTypes.put((int) itemId, itemType);
                    }
                }
            }
            pos = infe.end;
        }
    }

    private static void parseIref(byte[] data, int start, int end, Map<Integer, List<Integer>> dimgRefs) {
        if (start + 4 > end) return;
        int version = data[start] & 0xFF;
        int idBytes = version == 0 ? 2 : 4;
        int pos = start + 4;
        while (pos < end) {
            Box ref = readBox(data, pos, end);
            if (ref == null) break;
            if ("dimg".equals(ref.type)) {
                int p = ref.dataStart;
                if (p + idBytes + 2 <= ref.end) {
                    long fromId = readUInt(data, p, idBytes);
                    p += idBytes;
                    int refCount = readU16(data, p);
                    p += 2;
                    if (fromId <= Integer.MAX_VALUE && p + (long) refCount * idBytes <= ref.end) {
                        List<Integer> list = dimgRefs.computeIfAbsent((int) fromId, k -> new ArrayList<>());
                        for (int i = 0; i < refCount; i++) {
                            long toId = readUInt(data, p, idBytes);
                            p += idBytes;
                            if (toId <= Integer.MAX_VALUE) list.add((int) toId);
                        }
                    }
                }
            }
            pos = ref.end;
        }
    }

    private static void parseIprp(byte[] data, int start, int end,
                                  List<Property> properties, Map<Integer, List<Integer>> itemProps) {
        int pos = start;
        while (pos < end) {
            Box child = readBox(data, pos, end);
            if (child == null) break;
            if ("ipco".equals(child.type)) {
                parseIpco(data, child.dataStart, child.end, properties);
            } else if ("ipma".equals(child.type)) {
                parseIpma(data, child.dataStart, child.end, itemProps);
            }
            pos = child.end;
        }
    }

    private static void parseIpco(byte[] data, int start, int end, List<Property> properties) {
        int pos = start;
        while (pos < end) {
            Box prop = readBox(data, pos, end);
            if (prop == null) break;
            switch (prop.type) {
                case "hvcC":
                    properties.add(new Property("hvcC",
                            Arrays.copyOfRange(data, prop.dataStart, prop.end), 0, 0, 0));
                    break;
                case "ispe":
                    if (prop.dataStart + 12 <= prop.end) {
                        long w = readU32(data, prop.dataStart + 4);
                        long h = readU32(data, prop.dataStart + 8);
                        int iw = w <= Integer.MAX_VALUE ? (int) w : 0;
                        int ih = h <= Integer.MAX_VALUE ? (int) h : 0;
                        properties.add(new Property("ispe", null, iw, ih, 0));
                    } else {
                        properties.add(new Property("ispe", null, 0, 0, 0));
                    }
                    break;
                case "irot":
                    int rot = prop.dataStart < prop.end ? (data[prop.dataStart] & 0x03) * 90 : 0;
                    properties.add(new Property("irot", null, 0, 0, rot));
                    break;
                default:
                    properties.add(new Property(prop.type, null, 0, 0, 0));
                    break;
            }
            pos = prop.end;
        }
    }

    private static void parseIpma(byte[] data, int start, int end, Map<Integer, List<Integer>> itemProps) {
        if (start + 8 > end) return;
        int version = data[start] & 0xFF;
        int flags = ((data[start + 1] & 0xFF) << 16)
                | ((data[start + 2] & 0xFF) << 8)
                | (data[start + 3] & 0xFF);
        boolean largeIndex = (flags & 1) != 0;
        long entryCount = readU32(data, start + 4);
        int pos = start + 8;
        int idBytes = version < 1 ? 2 : 4;
        for (long i = 0; i < entryCount && pos + idBytes + 1 <= end; i++) {
            long itemId = readUInt(data, pos, idBytes);
            pos += idBytes;
            int assocCount = data[pos++] & 0xFF;
            List<Integer> list = itemId <= Integer.MAX_VALUE
                    ? itemProps.computeIfAbsent((int) itemId, k -> new ArrayList<>())
                    : null;
            for (int j = 0; j < assocCount; j++) {
                int idx;
                if (largeIndex) {
                    if (pos + 2 > end) return;
                    idx = readU16(data, pos) & 0x7FFF;
                    pos += 2;
                } else {
                    if (pos + 1 > end) return;
                    idx = data[pos++] & 0x7F;
                }
                if (list != null && idx > 0) list.add(idx);
            }
        }
    }

    private static void parseIloc(byte[] data, int start, int end, Map<Integer, ItemLocation> locations) {
        if (start + 8 > end) return;
        int version = data[start] & 0xFF;
        int pos = start + 4;
        int offsetSize = (data[pos] >>> 4) & 0x0F;
        int lengthSize = data[pos] & 0x0F;
        pos++;
        int baseOffsetSize = (data[pos] >>> 4) & 0x0F;
        int indexSize = (version == 1 || version == 2) ? (data[pos] & 0x0F) : 0;
        pos++;

        if (!validFieldSize(offsetSize) || !validFieldSize(lengthSize)
                || !validFieldSize(baseOffsetSize) || !validFieldSize(indexSize)) {
            return;
        }

        long itemCount;
        if (version < 2) {
            if (pos + 2 > end) return;
            itemCount = readU16(data, pos);
            pos += 2;
        } else if (version == 2) {
            if (pos + 4 > end) return;
            itemCount = readU32(data, pos);
            pos += 4;
        } else {
            return;
        }

        int idBytes = version < 2 ? 2 : 4;
        for (long i = 0; i < itemCount && pos < end; i++) {
            if (pos + idBytes > end) return;
            long itemId = readUInt(data, pos, idBytes);
            pos += idBytes;
            int method = 0;
            if (version == 1 || version == 2) {
                if (pos + 2 > end) return;
                method = readU16(data, pos) & 0x0F;
                pos += 2;
            }
            if (pos + 2 + baseOffsetSize + 2 > end) return;
            int dataRefIndex = readU16(data, pos);
            pos += 2;
            long baseOffset = readUInt(data, pos, baseOffsetSize);
            pos += baseOffsetSize;
            int extentCount = readU16(data, pos);
            pos += 2;

            List<Extent> extents = new ArrayList<>(Math.min(extentCount, 16));
            for (int e = 0; e < extentCount; e++) {
                if (pos + indexSize + offsetSize + lengthSize > end) return;
                pos += indexSize;
                long extOffset = readUInt(data, pos, offsetSize);
                pos += offsetSize;
                long extLen = readUInt(data, pos, lengthSize);
                pos += lengthSize;
                extents.add(new Extent(extOffset, extLen));
            }
            if (itemId <= Integer.MAX_VALUE) {
                locations.put((int) itemId, new ItemLocation(method, dataRefIndex, baseOffset, extents));
            }
        }
    }

    private static boolean validFieldSize(int size) {
        return size == 0 || size == 4 || size == 8;
    }

    private static byte[] extractItemBytes(byte[] data, ItemLocation loc, int idatStart, int idatEnd) {
        if (loc == null || loc.dataRefIndex != 0 || loc.extents.isEmpty()) return null;
        if (loc.constructionMethod != 0 && loc.constructionMethod != 1) return null;
        if (loc.constructionMethod == 1 && (idatStart < 0 || idatEnd <= idatStart)) return null;

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Extent extent : loc.extents) {
            long start = loc.baseOffset + extent.offset;
            long boundEnd = data.length;
            if (loc.constructionMethod == 1) {
                start += idatStart;
                boundEnd = idatEnd;
            }
            if (extent.length <= 0 || start < 0 || start > boundEnd || extent.length > boundEnd - start) {
                return null;
            }
            if (out.size() + extent.length > 8 * 1024 * 1024L) {
                return null;
            }
            out.write(data, (int) start, (int) extent.length);
        }
        byte[] bytes = out.toByteArray();
        return bytes.length > 0 ? bytes : null;
    }

    private static byte[] findHvcC(int itemId, List<Property> properties, Map<Integer, List<Integer>> itemProps) {
        List<Integer> indices = itemProps.get(itemId);
        if (indices == null) return null;
        for (int idx : indices) {
            if (idx >= 1 && idx <= properties.size()) {
                Property p = properties.get(idx - 1);
                if ("hvcC".equals(p.type) && p.hvcC != null) return p.hvcC;
            }
        }
        return null;
    }

    private static int[] findSize(int itemId, List<Property> properties, Map<Integer, List<Integer>> itemProps) {
        List<Integer> indices = itemProps.get(itemId);
        if (indices == null) return new int[]{0, 0};
        for (int idx : indices) {
            if (idx >= 1 && idx <= properties.size()) {
                Property p = properties.get(idx - 1);
                if ("ispe".equals(p.type) && p.width > 0 && p.height > 0) {
                    return new int[]{p.width, p.height};
                }
            }
        }
        return new int[]{0, 0};
    }

    private static int findRotation(int itemId, List<Property> properties, Map<Integer, List<Integer>> itemProps) {
        List<Integer> indices = itemProps.get(itemId);
        if (indices == null) return 0;
        for (int idx : indices) {
            if (idx >= 1 && idx <= properties.size()) {
                Property p = properties.get(idx - 1);
                if ("irot".equals(p.type)) return p.rotationCcw;
            }
        }
        return 0;
    }

    private static Box readBox(byte[] data, int pos, int limit) {
        if (pos < 0 || pos + 8 > limit) return null;
        long size = readU32(data, pos);
        String type = fourcc(data, pos + 4);
        int headerLen = 8;
        if (size == 1) {
            if (pos + 16 > limit) return null;
            size = readU64(data, pos + 8);
            headerLen = 16;
        } else if (size == 0) {
            size = limit - pos;
        }
        if (size < headerLen || size > limit - pos) return null;
        return new Box(type, pos, pos + headerLen, pos + (int) size);
    }

    private static String fourcc(byte[] data, int pos) {
        return new String(data, pos, 4, StandardCharsets.US_ASCII);
    }

    private static int readU16(byte[] data, int pos) {
        return ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
    }

    private static long readU32(byte[] data, int pos) {
        return ((long) (data[pos] & 0xFF) << 24)
                | ((long) (data[pos + 1] & 0xFF) << 16)
                | ((long) (data[pos + 2] & 0xFF) << 8)
                | (data[pos + 3] & 0xFF);
    }

    private static long readU64(byte[] data, int pos) {
        long high = readU32(data, pos);
        long low = readU32(data, pos + 4);
        if (high > 0x7FFFFFFFL) return Long.MAX_VALUE;
        return (high << 32) | low;
    }

    private static long readUInt(byte[] data, int pos, int bytes) {
        if (bytes == 0) return 0;
        if (bytes == 1) return data[pos] & 0xFF;
        if (bytes == 2) return readU16(data, pos);
        if (bytes == 4) return readU32(data, pos);
        if (bytes == 8) return readU64(data, pos);
        return 0;
    }
}
