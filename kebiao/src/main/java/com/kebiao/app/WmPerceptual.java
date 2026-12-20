package com.kebiao.app;

import android.graphics.Bitmap;

/**
 * 感知哈希（pHash）：对图片算一个 63 位的"视觉指纹"。
 *
 * <p>原理：把图缩成 32×32 灰度 → 做二维 DCT → 取左上 8×8 低频块（丢掉直流分量）
 * → 与这 63 个系数的中位数比较，大于记 1、小于记 0，得到 63 bit。
 *
 * <p>为什么用低频：低频描述的是"大块的明暗分布"，也就是人眼感知到的整体形状。
 * 高频细节（噪点、压缩块、文字边缘）会被丢掉，所以 pHash 对**重新压缩、缩放、
 * 轻微调色、加水印**都不敏感，但对**换了内容**很敏感。
 *
 * <p>判定口径：两张图的汉明距离（不同的 bit 数）
 * <ul>
 *   <li>0~5：几乎可以确定是同一张图</li>
 *   <li>6~12：高度相似（可能是同一张图被压缩/缩放/裁边）</li>
 *   <li>13~20：有一定相似性，需要结合特征点判断</li>
 *   <li>&gt;20：基本不是同一张图</li>
 * </ul>
 */
public final class WmPerceptual {

    /** DCT 输入边长 */
    public static final int SIZE = 32;
    /** 保留的低频维度（左上 8×8） */
    public static final int LOW = 8;
    /** 有效位数：8×8 去掉直流分量 = 63 */
    public static final int BITS = LOW * LOW - 1;

    private static final long MASK = (1L << BITS) - 1L;
    private static final double[] COS = new double[SIZE * LOW];

    static {
        // 预算余弦表：COS[x * LOW + k] = cos((2x+1) * k * PI / (2*SIZE))
        for (int x = 0; x < SIZE; x++) {
            for (int k = 0; k < LOW; k++) {
                COS[x * LOW + k] = Math.cos((2 * x + 1) * k * Math.PI / (2.0 * SIZE));
            }
        }
    }

    private WmPerceptual() {
    }

    /** 对 Bitmap 算 pHash（会先缩到 32×32 灰度） */
    public static long of(Bitmap bm) {
        if (bm == null || bm.getWidth() < 1 || bm.getHeight() < 1) return 0L;
        int w = bm.getWidth();
        int h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        return fromGray(gray32From(px, w, h));
    }

    /** 缩放到 32×32 灰度（Bitmap 包装） */
    public static int[] gray32(Bitmap bm) {
        int w = bm.getWidth();
        int h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        return gray32From(px, w, h);
    }

    /** 核心：ARGB 像素数组 → 32×32 灰度，用区域平均（box filter）而不是双线性，抗噪更好 */
    public static int[] gray32From(int[] px, int w, int h) {
        int[] out = new int[SIZE * SIZE];
        for (int ty = 0; ty < SIZE; ty++) {
            int y0 = (int) ((long) ty * h / SIZE);
            int y1 = (int) ((long) (ty + 1) * h / SIZE);
            if (y1 <= y0) y1 = y0 + 1;
            if (y1 > h) y1 = h;
            for (int tx = 0; tx < SIZE; tx++) {
                int x0 = (int) ((long) tx * w / SIZE);
                int x1 = (int) ((long) (tx + 1) * w / SIZE);
                if (x1 <= x0) x1 = x0 + 1;
                if (x1 > w) x1 = w;
                long sum = 0;
                long cnt = 0;
                for (int y = y0; y < y1; y++) {
                    int base = y * w;
                    for (int x = x0; x < x1; x++) {
                        int c = px[base + x];
                        int r = (c >> 16) & 0xFF;
                        int g = (c >> 8) & 0xFF;
                        int b = c & 0xFF;
                        // 亮度（BT.601）
                        sum += (r * 299 + g * 587 + b * 114) / 1000;
                        cnt++;
                    }
                }
                out[ty * SIZE + tx] = cnt > 0 ? (int) (sum / cnt) : 0;
            }
        }
        return out;
    }

    /** 从 32×32 灰度数组算 pHash（纯计算，方便离线单测） */
    public static long fromGray(int[] gray) {
        if (gray == null || gray.length < SIZE * SIZE) return 0L;

        // 行 DCT：只算前 LOW 个频率
        double[][] rows = new double[SIZE][LOW];
        for (int y = 0; y < SIZE; y++) {
            int base = y * SIZE;
            for (int k = 0; k < LOW; k++) {
                double s = 0;
                for (int x = 0; x < SIZE; x++) {
                    s += gray[base + x] * COS[x * LOW + k];
                }
                rows[y][k] = s;
            }
        }

        // 列 DCT：同样只算前 LOW 个
        double[][] d = new double[LOW][LOW];
        for (int k = 0; k < LOW; k++) {
            for (int l = 0; l < LOW; l++) {
                double s = 0;
                for (int y = 0; y < SIZE; y++) {
                    s += rows[y][l] * COS[y * LOW + k];
                }
                d[k][l] = s;
            }
        }

        // 去掉直流分量后取中位数
        double[] v = new double[BITS];
        int n = 0;
        for (int k = 0; k < LOW; k++) {
            for (int l = 0; l < LOW; l++) {
                if (k == 0 && l == 0) continue;
                v[n++] = d[k][l];
            }
        }
        double[] sorted = v.clone();
        java.util.Arrays.sort(sorted);
        double med = sorted[sorted.length / 2];

        long hash = 0L;
        n = 0;
        for (int k = 0; k < LOW; k++) {
            for (int l = 0; l < LOW; l++) {
                if (k == 0 && l == 0) continue;
                if (d[k][l] > med) hash |= (1L << n);
                n++;
            }
        }
        return hash & MASK;
    }

    /** 汉明距离（只算有效 63 位） */
    public static int distance(long a, long b) {
        return Long.bitCount((a ^ b) & MASK);
    }

    /** 转 16 位十六进制（高位补 0，便于存库与展示） */
    public static String hex(long h) {
        String s = Long.toHexString(h & MASK).toUpperCase();
        StringBuilder sb = new StringBuilder();
        for (int i = s.length(); i < 16; i++) sb.append('0');
        return sb.append(s).toString();
    }

    /** 解析十六进制，失败返回 0 */
    public static long parseHex(String s) {
        if (s == null) return 0L;
        String t = s.trim();
        if (t.length() > 16) t = t.substring(t.length() - 16);
        try {
            return Long.parseLong(t, 16) & MASK;
        } catch (Exception e) {
            return 0L;
        }
    }

    /** 距离 → 人类可读的相似度描述 */
    public static String describe(int dist) {
        if (dist <= 5) return "几乎同一张图";
        if (dist <= 12) return "高度相似";
        if (dist <= 20) return "存在相似性";
        return "不是同一张图";
    }
}
