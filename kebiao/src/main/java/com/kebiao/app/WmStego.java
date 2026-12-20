package com.kebiao.app;

import android.graphics.Bitmap;

import java.util.Locale;

/**
 * 不可见水印（LSB 隐写）。
 *
 * 为什么要它：可见水印是画在画面上的，别人把那一块抠掉 / 糊掉，防伪码就没了，
 * 存证再严密也无从查起。所以在画面上再埋一层肉眼看不见的水印，把「防伪码 +
 * 拍摄时间 + 经纬度」写进像素最低位，抠掉可见水印也带不走它。
 *
 * 设计要点：
 * 1. 必须无损输出（PNG）。JPEG 一压，最低位全被量化掉，隐写就废了 —— 这是
 *    这条链路唯一不能妥协的地方。
 * 2. 平铺冗余：把图切成 16×16 的块，每块都塞一份完整副本（28 字节 = 224 bit，
 *    一块 256 像素刚好够）。整张图有上万块，任意裁掉一部分，剩下的块里仍有
 *    完整副本。
 * 3. 带 CRC16：读出来先校验，对不上就当没有，绝不把垃圾数据当防伪码用。
 * 4. 只动蓝色通道的最低位，每像素最多改 1/255，肉眼完全看不出。
 *
 * 语义：读得出 = 这张图没被重压缩 / 转存 / 截图；读不出 = 已经过二次处理，
 * 不能作为原件采信。
 */
public class WmStego {

    /** 隐写格式版本，以后改结构就升这个号 */
    public static final int VER = 1;

    /** 分块边长：16×16=256 像素，每像素藏 1 bit，够放 224 bit 的一份副本 */
    private static final int TILE = 16;

    /** payload 字节数：2 magic + 1 ver + 1 flags + 10 code + 4 ts + 4 lat + 4 lon + 2 crc */
    private static final int PL_LEN = 28;
    private static final int PL_BITS = PL_LEN * 8;

    private static final byte M0 = 0x4B; // 'K'
    private static final byte M1 = 0x42; // 'B'

    /** Crockford Base32：与可见防伪码同一套字符集 */
    private static final String B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    /** 从照片里读回来的东西 */
    public static class Info {
        public String code = "";
        public long ts = 0;      // 毫秒
        public double lat = 0;
        public double lon = 0;
        public int tiles = 0;    // 命中的块数，越多说明图越完整

        public String toJson() {
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("ok", true);
                o.put("code", code);
                o.put("ts", ts);
                o.put("lat", lat);
                o.put("lon", lon);
                o.put("tiles", tiles);
                o.put("ver", VER);
                return o.toString();
            } catch (Throwable t) {
                return "{\"ok\":false,\"msg\":\"读取失败\"}";
            }
        }
    }

    /* ══════════════════ 打包 / 解包 ══════════════════ */

    /**
     * 把防伪信息压成 28 字节。
     *
     * @param code 16 位 Crockford Base32 防伪码（不带横线）
     * @param tsMs 拍摄时间，毫秒
     */
    public static byte[] pack(String code, long tsMs, double lat, double lon) {
        byte[] b = new byte[PL_LEN];
        b[0] = M0;
        b[1] = M1;
        b[2] = (byte) VER;
        b[3] = 0;

        // 防伪码：16 个字符 × 5 bit = 80 bit = 10 字节，高位在前
        String c = norm(code);
        int bit = 0;
        for (int i = 0; i < 16; i++) {
            int v = B32.indexOf(c.charAt(i));
            if (v < 0) v = 0;
            for (int k = 4; k >= 0; k--) {
                if (((v >> k) & 1) != 0) b[4 + (bit >> 3)] |= (byte) (1 << (7 - (bit & 7)));
                bit++;
            }
        }

        putInt(b, 14, (int) (tsMs / 1000L));      // 秒级，到 2106 年都不会溢出
        putInt(b, 18, (int) Math.round(lat * 1000000d));
        putInt(b, 22, (int) Math.round(lon * 1000000d));

        int crc = crc16(b, 0, 26);
        b[26] = (byte) ((crc >> 8) & 0xFF);
        b[27] = (byte) (crc & 0xFF);
        return b;
    }

    /** 解包；magic / 版本 / CRC 任何一项不对都返回 null */
    public static Info unpack(byte[] b) {
        if (b == null || b.length < PL_LEN) return null;
        if (b[0] != M0 || b[1] != M1) return null;
        if ((b[2] & 0xFF) != VER) return null;
        int crc = ((b[26] & 0xFF) << 8) | (b[27] & 0xFF);
        if (crc != crc16(b, 0, 26)) return null;

        StringBuilder sb = new StringBuilder(16);
        int bit = 0;
        for (int i = 0; i < 16; i++) {
            int v = 0;
            for (int k = 4; k >= 0; k--) {
                int byteIdx = 4 + (bit >> 3);
                int bitVal = (b[byteIdx] >> (7 - (bit & 7))) & 1;
                v = (v << 1) | bitVal;
                bit++;
            }
            sb.append(B32.charAt(v & 31));
        }

        Info info = new Info();
        info.code = sb.toString();
        info.ts = getInt(b, 14) * 1000L;
        info.lat = getInt(b, 18) / 1000000d;
        info.lon = getInt(b, 22) / 1000000d;
        return info;
    }

    /* ══════════════════ 写 / 读 ══════════════════ */

    /**
     * 把 payload 平铺写进蓝色通道最低位（直接改传入的 bitmap）。
     *
     * @return 实际写入的块数；0 表示图太小，没地方藏
     */
    public static int embed(Bitmap bm, byte[] pl) {
        if (bm == null) return 0;
        int w = bm.getWidth(), h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        int n = embedPixels(px, w, h, pl);
        if (n > 0) bm.setPixels(px, 0, w, 0, 0, w, h);
        return n;
    }

    /** 核心：在 ARGB_8888 像素数组上平铺写入，返回写入块数 */
    public static int embedPixels(int[] px, int w, int h, byte[] pl) {
        if (px == null || pl == null || pl.length != PL_LEN) return 0;
        if (px.length < w * h) return 0;
        int cols = w / TILE, rows = h / TILE;
        if (cols <= 0 || rows <= 0) return 0;

        for (int ty = 0; ty < rows; ty++) {
            for (int tx = 0; tx < cols; tx++) {
                int x0 = tx * TILE, y0 = ty * TILE;
                int n = 0;
                for (int y = y0; y < y0 + TILE && n < PL_BITS; y++) {
                    int row = y * w;
                    for (int x = x0; x < x0 + TILE && n < PL_BITS; x++) {
                        int bitVal = (pl[n >> 3] >> (7 - (n & 7))) & 1;
                        int p = px[row + x];
                        // ARGB_8888 里蓝色在最低字节，只动它的最低位
                        px[row + x] = (p & 0xFFFFFFFE) | bitVal;
                        n++;
                    }
                }
            }
        }
        return cols * rows;
    }

    /**
     * 从图里读回 payload。
     *
     * 先按 (0,0) 对齐试；不行再在 16×16 里逐个偏移试 —— 图被人裁过之后网格会错位，
     * 扫一遍偏移就能重新对上。
     */
    public static Info extract(Bitmap bm) {
        if (bm == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        if (w < TILE || h < TILE) return null;
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        return extractPixels(px, w, h);
    }

    /** 核心：从 ARGB_8888 像素数组提取，含裁剪偏移重对齐 */
    public static Info extractPixels(int[] px, int w, int h) {
        if (px == null || w < TILE || h < TILE || px.length < w * h) return null;

        // 先试标准对齐
        int[] hit = new int[1];
        Info info = tryAt(px, w, h, 0, 0, hit);
        if (info != null) {
            info.tiles = hit[0];
            return info;
        }
        // 再试所有偏移（应对裁剪）
        for (int dy = 0; dy < TILE; dy++) {
            for (int dx = 0; dx < TILE; dx++) {
                if (dx == 0 && dy == 0) continue;
                info = tryAt(px, w, h, dx, dy, hit);
                if (info != null) {
                    info.tiles = hit[0];
                    return info;
                }
            }
        }
        return null;
    }

    /** 按给定偏移扫所有块，第一块解出来就返回，同时统计命中块数 */
    private static Info tryAt(int[] px, int w, int h, int dx, int dy, int[] hitCount) {
        Info first = null;
        int hits = 0;
        for (int y0 = dy; y0 + TILE <= h; y0 += TILE) {
            for (int x0 = dx; x0 + TILE <= w; x0 += TILE) {
                byte[] pl = new byte[PL_LEN];
                int n = 0;
                for (int y = y0; y < y0 + TILE && n < PL_BITS; y++) {
                    int row = y * w;
                    for (int x = x0; x < x0 + TILE && n < PL_BITS; x++) {
                        int bitVal = px[row + x] & 1;
                        if (bitVal != 0) pl[n >> 3] |= (byte) (1 << (7 - (n & 7)));
                        n++;
                    }
                }
                Info info = unpack(pl);
                if (info != null) {
                    hits++;
                    if (first == null) first = info;
                }
            }
        }
        hitCount[0] = hits;
        return first;
    }

    /** 一块都不命中时，给个「这张图没有隐写 / 已被二次处理」的说明用 */
    public static String missMsg() {
        return "这张照片里读不到不可见水印。可能是 1.16.0 之前的版本拍的（那时还没这一层），"
                + "也可能是被微信 / 截图等重新压缩过 —— 隐写信息会随有损压缩一起丢失。";
    }

    /* ══════════════════ 小工具 ══════════════════ */

    /** 统一成 16 位大写、去横线；长度不足补 0，超长截断 */
    private static String norm(String code) {
        String s = code == null ? "" : code.toUpperCase(Locale.US).replaceAll("[^0-9A-Z]", "");
        if (s.length() >= 16) return s.substring(0, 16);
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < 16) sb.append('0');
        return sb.toString();
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) ((v >> 24) & 0xFF);
        b[off + 1] = (byte) ((v >> 16) & 0xFF);
        b[off + 2] = (byte) ((v >> 8) & 0xFF);
        b[off + 3] = (byte) (v & 0xFF);
    }

    private static int getInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    /** CRC-16/CCITT-FALSE，够用且便宜 */
    private static int crc16(byte[] d, int off, int len) {
        int crc = 0xFFFF;
        for (int i = off; i < off + len; i++) {
            crc ^= (d[i] & 0xFF) << 8;
            for (int k = 0; k < 8; k++) {
                crc = ((crc & 0x8000) != 0) ? ((crc << 1) ^ 0x1021) : (crc << 1);
                crc &= 0xFFFF;
            }
        }
        return crc;
    }
}
