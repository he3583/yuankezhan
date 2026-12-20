package com.kebiao.app;

import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 稳健特征点：在图上找一批"有辨识度的角点"，每个点带一个 256 位描述子。
 *
 * <p>为什么要它：感知哈希（pHash）看的是整体明暗分布，一旦**裁剪**（哪怕只裁掉一条边）
 * 分布就变了，pHash 会大幅漂移。特征点是**局部**的——裁掉一部分，剩下的点还在原地，
 * 描述子不变，所以能对上。这就是"稳健"的含义。
 *
 * <p>算法（无第三方依赖，全部自己实现）：
 * <ol>
 *   <li><b>多尺度</b>：原图 + 0.5× + 0.25× 三个尺度各跑一遍，获得一定的尺度容忍</li>
 *   <li><b>角点</b>：简化 FAST——中心点周围半径 3 的圆周取 16 个像素，
 *       统计比中心亮 t 以上 / 暗 t 以上的个数，任一 ≥ 9 即为候选；
 *       评分 = 圆周与中心的绝对差之和，3×3 邻域内做非极大值抑制</li>
 *   <li><b>描述子</b>：以点为中心取 31×31 邻域（先 3×3 平滑），
 *       用**固定种子**生成的 256 组采样对比较亮度，得到 256 bit（32 字节）</li>
 *   <li><b>匹配</b>：汉明距离最近邻 + 次近邻比 &lt; 0.85 才算匹配；
 *       再对所有匹配对做**平移投票**（把 dx/dy 量化到 16 像素网格取众数），
 *       落在众数桶附近的是内点——这一步能剔掉偶然撞上的错误匹配</li>
 * </ol>
 *
 * <p><b>能力边界（必须如实告诉用户）</b>：抗裁剪、抗缩放、抗轻度重新压缩；
 * <b>不抗旋转</b>（BRIEF 类描述子没有方向归一化），旋转超过 15° 基本对不上。
 * 旋转场景靠 pHash 兜底。
 */
public final class WmFeature {

    /** 最多存多少个点（多了上传体积大，60 个已足够投票） */
    public static final int MAX_PTS = 60;
    /** 去重距离：原图坐标系下相距小于这个值的点视为同一个 */
    public static final int DEDUP_DIST = 12;
    /** 每个描述子字节数（256 bit） */
    public static final int DESC_BYTES = 32;
    /** 采样半径：邻域 31×31 */
    public static final int R = 15;
    /** 每个尺度最多取几个点 */
    public static final int PER_SCALE = 24;
    /** 特征点提取前把图缩到这个长边，控速 */
    public static final int WORK_EDGE = 512;

    private static final int NPAIR = DESC_BYTES * 8;

    /** 采样对：每对 4 个偏移量（x1,y1,x2,y2），已加 R 偏移 */
    private static final int[] PAIRS = new int[NPAIR * 4];

    private static final int[] CX = {0, 1, 2, 3, 3, 3, 2, 1, 0, -1, -2, -3, -3, -3, -2, -1};
    private static final int[] CY = {-3, -3, -2, -1, 0, 1, 2, 3, 3, 3, 2, 1, 0, -1, -2, -3};

    static {
        // 固定种子，保证同一张图每次算出的描述子完全一致
        java.util.Random rnd = new java.util.Random(20261127L);
        int i = 0;
        while (i < NPAIR * 4) {
            int x1 = gauss(rnd);
            int y1 = gauss(rnd);
            int x2 = gauss(rnd);
            int y2 = gauss(rnd);
            // 两点太近的话比较结果没信息量，重抽
            if (Math.abs(x1 - x2) + Math.abs(y1 - y2) < 4) continue;
            PAIRS[i++] = x1 + R;
            PAIRS[i++] = y1 + R;
            PAIRS[i++] = x2 + R;
            PAIRS[i++] = y2 + R;
        }
    }

    private static int gauss(java.util.Random rnd) {
        int v = (int) Math.round(rnd.nextGaussian() * (R / 2.6));
        if (v < -R) v = -R;
        if (v > R) v = R;
        return v;
    }

    /** 一个特征点 */
    public static class Pt {
        public int x, y, scale, score;
        public byte[] d;

        Pt(int x, int y, int scale, int score, byte[] d) {
            this.x = x;
            this.y = y;
            this.scale = scale;
            this.score = score;
            this.d = d;
        }
    }

    private WmFeature() {
    }

    // ─────────────────────────── 提取 ───────────────────────────

    /**
     * 特征点包：点集 + 坐标系尺寸。
     * <p>提取时会先把长边缩到 {@link #WORK_EDGE}，所以点坐标属于「缩放后」的坐标系，
     * 必须把那个尺寸一起存下来——比对时才知道两边的坐标该按什么比例对齐。</p>
     */
    public static class Pack {
        public int w, h;
        public List<Pt> pts;

        public Pack(int w, int h, List<Pt> pts) {
            this.w = w;
            this.h = h;
            this.pts = pts;
        }
    }

    /** 从 Bitmap 提取特征点（内部会缩到 WORK_EDGE 长边） */
    public static Pack of(Bitmap bm) {
        if (bm == null) return new Pack(0, 0, new ArrayList<Pt>());
        int w = bm.getWidth();
        int h = bm.getHeight();
        if (w < 40 || h < 40) return new Pack(0, 0, new ArrayList<Pt>());
        int longEdge = Math.max(w, h);
        double sc = longEdge > WORK_EDGE ? (double) WORK_EDGE / longEdge : 1.0;
        int nw = Math.max(40, (int) Math.round(w * sc));
        int nh = Math.max(40, (int) Math.round(h * sc));
        Bitmap small = sc < 1.0 ? Bitmap.createScaledBitmap(bm, nw, nh, true) : bm;
        int[] gray = grayOf(small);
        List<Pt> pts = fromGray(gray, nw, nh);
        if (small != bm) small.recycle();
        return new Pack(nw, nh, pts);
    }

    /** 灰度化（ARGB_8888 → 0..255） */
    public static int[] grayOf(Bitmap bm) {
        int w = bm.getWidth();
        int h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        return grayOf(px, w, h);
    }

    /** 核心：ARGB 像素数组 → 灰度数组（纯计算，可离线单测） */
    public static int[] grayOf(int[] px, int w, int h) {
        int[] g = new int[w * h];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            g[i] = (((c >> 16) & 0xFF) * 299 + ((c >> 8) & 0xFF) * 587 + (c & 0xFF) * 114) / 1000;
        }
        return g;
    }

    /** 核心：从灰度数组提取特征点（纯计算，可离线单测） */
    public static List<Pt> fromGray(int[] gray, int w, int h) {
        List<Pt> all = new ArrayList<>();
        if (gray == null || w < 40 || h < 40) return all;

        // 三个尺度：1.0 / 0.5 / 0.25
        int[][] sizes = new int[3][];
        int[][] grays = new int[3][];
        grays[0] = gray;
        sizes[0] = new int[]{w, h};
        for (int s = 1; s < 3; s++) {
            int nw = w >> s;
            int nh = h >> s;
            if (nw < 40 || nh < 40) {
                sizes[s] = null;
                continue;
            }
            grays[s] = downsample(grays[s - 1], sizes[s - 1][0], sizes[s - 1][1]);
            sizes[s] = new int[]{nw, nh};
        }

        for (int s = 0; s < 3; s++) {
            if (sizes[s] == null) continue;
            List<Pt> got = fastAndDescribe(grays[s], sizes[s][0], sizes[s][1], s);
            all.addAll(got);
        }

        // 坐标统一回原图坐标系（金字塔层坐标 × 2^scale）。
        // 这一步很关键：不同尺度层上检出的同一个物理点，乘回去后会重合，才能被去重；
        // 匹配时的几何投票也必须用原图坐标，否则「缩放」和「裁剪」两种假设区分不出来。
        for (Pt p : all) {
            if (p.scale > 0) {
                int f = 1 << p.scale;
                p.x *= f;
                p.y *= f;
            }
        }
        // 按评分降序，取前 MAX_PTS；同分保持稳定顺序
        Collections.sort(all, new Comparator<Pt>() {
            public int compare(Pt a, Pt b) {
                return Integer.compare(b.score, a.score);
            }
        });
        // 去重：物理位置相近的只留评分最高的那个
        List<Pt> picked = new ArrayList<>();
        for (Pt p : all) {
            boolean dup = false;
            for (int i = 0; i < picked.size(); i++) {
                Pt q = picked.get(i);
                if (Math.abs(p.x - q.x) < DEDUP_DIST && Math.abs(p.y - q.y) < DEDUP_DIST) {
                    dup = true;
                    break;
                }
            }
            if (dup) continue;
            picked.add(p);
            if (picked.size() >= MAX_PTS) break;
        }
        return picked;
    }

    /** 2×2 均值降采样 */
    private static int[] downsample(int[] src, int w, int h) {
        int nw = w >> 1;
        int nh = h >> 1;
        int[] out = new int[nw * nh];
        for (int y = 0; y < nh; y++) {
            int r0 = (y * 2) * w;
            int r1 = (y * 2 + 1) * w;
            for (int x = 0; x < nw; x++) {
                int c = x * 2;
                out[y * nw + x] = (src[r0 + c] + src[r0 + c + 1] + src[r1 + c] + src[r1 + c + 1]) >> 2;
            }
        }
        return out;
    }

    /** 单尺度：FAST 候选 + NMS + 描述子 */
    private static List<Pt> fastAndDescribe(int[] g, int w, int h, int scale) {
        List<Pt> out = new ArrayList<>();
        int margin = R + 4;
        if (w <= margin * 2 || h <= margin * 2) return out;

        // 3×3 平滑后的图，描述子用；检测用原图更灵敏
        int[] sm = smooth3(g, w, h);

        // 1) FAST 候选
        List<int[]> cand = new ArrayList<>();  // {x, y, score}
        int thr = Math.max(12, 18 - scale * 3);
        for (int y = margin; y < h - margin; y++) {
            int base = y * w;
            for (int x = margin; x < w - margin; x++) {
                int c = g[base + x];
                int bright = 0, dark = 0, sum = 0;
                for (int k = 0; k < 16; k++) {
                    int v = g[(y + CY[k]) * w + (x + CX[k])];
                    int d = v - c;
                    if (d > thr) bright++;
                    else if (d < -thr) dark++;
                    sum += Math.abs(d);
                }
                if (bright >= 9 || dark >= 9) {
                    cand.add(new int[]{x, y, sum});
                }
            }
        }
        if (cand.isEmpty()) return out;

        // 2) 非极大值抑制：3×3 内保留评分最高的
        Collections.sort(cand, new Comparator<int[]>() {
            public int compare(int[] a, int[] b) {
                return Integer.compare(b[2], a[2]);
            }
        });
        boolean[] taken = new boolean[w * h];
        int got = 0;
        for (int[] p : cand) {
            if (got >= PER_SCALE) break;
            int x = p[0], y = p[1];
            boolean clash = false;
            for (int dy = -3; dy <= 3 && !clash; dy++) {
                for (int dx = -3; dx <= 3; dx++) {
                    int nx = x + dx, ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                    if (taken[ny * w + nx]) {
                        clash = true;
                        break;
                    }
                }
            }
            if (clash) continue;
            taken[y * w + x] = true;
            byte[] d = describe(sm, w, h, x, y);
            if (d == null) continue;
            out.add(new Pt(x, y, scale, p[2], d));
            got++;
        }
        return out;
    }

    /** 3×3 均值平滑 */
    private static int[] smooth3(int[] g, int w, int h) {
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int s = 0, n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = y + dy;
                    if (ny < 0 || ny >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx;
                        if (nx < 0 || nx >= w) continue;
                        s += g[ny * w + nx];
                        n++;
                    }
                }
                out[y * w + x] = s / n;
            }
        }
        return out;
    }

    /** BRIEF 描述子：256 组固定采样对比较亮度 */
    private static byte[] describe(int[] g, int w, int h, int x, int y) {
        if (x - R < 0 || y - R < 0 || x + R >= w || y + R >= h) return null;
        byte[] d = new byte[DESC_BYTES];
        int base = y * w + x;
        for (int i = 0; i < NPAIR; i++) {
            int o = i * 4;
            int v1 = g[base + (PAIRS[o + 1] - R) * w + (PAIRS[o] - R)];
            int v2 = g[base + (PAIRS[o + 3] - R) * w + (PAIRS[o + 2] - R)];
            if (v1 > v2) d[i >> 3] |= (byte) (1 << (i & 7));
        }
        return d;
    }

    // ─────────────────────────── 匹配 ───────────────────────────

    /** 假设 A：两图同尺度（裁剪场景），残差就是纯平移 */
    public static final int MODE_SHIFT = 0;
    /** 假设 B：两图等比缩放（缩放场景），残差要先按尺寸比缩放再算 */
    public static final int MODE_SCALE = 1;

    /**
     * 匹配两组特征点（默认按同尺度处理，等价于 wA=wB、hA=hB）。
     */
    public static int[] match(List<Pt> a, List<Pt> b) {
        return match(a, b, 1, 1, 1, 1);
    }

    /**
     * 匹配两组特征点，同时尝试两种几何假设并取更可信的那个：
     * <ul>
     *   <li><b>同尺度</b>（抗裁剪）：预期位移是常数，裁剪掉哪一块都不影响</li>
     *   <li><b>等比缩放</b>（抗缩放）：先按两图尺寸比把坐标归一，再看残差</li>
     * </ul>
     * 为什么要两种：裁剪会让「绝对位移」保持一致但「相对位移」错乱；缩放正好相反。
     * 只做一种假设，另一种场景就会全判失败。
     *
     * @param wa 图 A 宽（仅用于缩放假设）
     * @return int[]{匹配对数, 内点数, 胜出的假设 MODE_SHIFT/MODE_SCALE}
     */
    public static int[] match(List<Pt> a, List<Pt> b, int wa, int ha, int wb, int hb) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return new int[]{0, 0, MODE_SHIFT};
        }
        // 最近邻 + 次近邻比
        List<int[]> pairs = new ArrayList<>();  // {ax, ay, bx, by}
        for (Pt pa : a) {
            int best = Integer.MAX_VALUE, second = Integer.MAX_VALUE, bi = -1;
            for (int j = 0; j < b.size(); j++) {
                int dist = hamming(pa.d, b.get(j).d);
                if (dist < best) {
                    second = best;
                    best = dist;
                    bi = j;
                } else if (dist < second) {
                    second = dist;
                }
            }
            if (bi < 0) continue;
            // 128/256 位以内，且明显优于次近邻
            if (best <= 96 && (second == Integer.MAX_VALUE || best * 100 < second * 85)) {
                Pt pb = b.get(bi);
                pairs.add(new int[]{pa.x, pa.y, pb.x, pb.y});
            }
        }
        if (pairs.isEmpty()) return new int[]{0, 0, MODE_SHIFT};

        // 假设 A：同尺度，残差 = 纯平移
        int[] resA = vote(pairs, 1.0, 1.0);
        // 假设 B：等比缩放，先把 A 的坐标按尺寸比放大再算残差
        double sx = wa > 0 && wb > 0 ? (double) wb / wa : 1.0;
        double sy = ha > 0 && hb > 0 ? (double) hb / ha : 1.0;
        int[] resB = vote(pairs, sx, sy);

        if (resB[1] > resA[1]) {
            return new int[]{pairs.size(), resB[1], MODE_SCALE};
        }
        return new int[]{pairs.size(), resA[1], MODE_SHIFT};
    }

    /**
     * 对匹配对做残差投票，返回 {匹配数, 内点数}。
     * 残差 = (bx - ax*sx, by - ay*sy)，量化到 16 像素网格找众数，落在众数桶 ±24 像素内算内点。
     */
    private static int[] vote(List<int[]> pairs, double sx, double sy) {
        java.util.HashMap<Long, Integer> votes = new java.util.HashMap<>();
        int[] rx = new int[pairs.size()];
        int[] ry = new int[pairs.size()];
        for (int i = 0; i < pairs.size(); i++) {
            int[] p = pairs.get(i);
            rx[i] = (int) Math.round(p[2] - p[0] * sx);
            ry[i] = (int) Math.round(p[3] - p[1] * sy);
            long key = bucket(rx[i], ry[i]);
            Integer c = votes.get(key);
            votes.put(key, c == null ? 1 : c + 1);
        }
        long bestKey = 0;
        int bestCount = -1;
        for (java.util.Map.Entry<Long, Integer> e : votes.entrySet()) {
            if (e.getValue() > bestCount) {
                bestCount = e.getValue();
                bestKey = e.getKey();
            }
        }
        int cx = unkeyX(bestKey);
        int cy = unkeyY(bestKey);
        int inliers = 0;
        for (int i = 0; i < rx.length; i++) {
            if (Math.abs(rx[i] - cx) <= 24 && Math.abs(ry[i] - cy) <= 24) inliers++;
        }
        return new int[]{pairs.size(), inliers};
    }

    private static long bucket(int dx, int dy) {
        int qx = Math.floorDiv(dx, 16);
        int qy = Math.floorDiv(dy, 16);
        return ((long) (qx + 4096) << 13) | (qy + 4096);
    }

    private static int unkeyX(long k) {
        return (int) ((k >> 13) & 0x1FFF) - 4096;
    }

    private static int unkeyY(long k) {
        return (int) (k & 0x1FFF) - 4096;
    }

    /** 256 位描述子的汉明距离 */
    public static int hamming(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return Integer.MAX_VALUE;
        int n = 0;
        for (int i = 0; i < a.length; i++) {
            n += Integer.bitCount((a[i] ^ b[i]) & 0xFF);
        }
        return n;
    }

    // ─────────────────────────── 序列化 ───────────────────────────

    /**
     * 编码成紧凑字符串：{@code v1:<坐标宽>x<坐标高>:<base64>}，
     * 每点 37 字节（x:2 / y:2 / scale:1 / desc:32）。
     * 60 点约 2.2 KB，Base64 后约 3 KB，放数据库 TEXT 列毫无压力。
     */
    public static String encode(Pack p) {
        if (p == null || p.pts == null || p.pts.isEmpty()) return "";
        int n = Math.min(p.pts.size(), MAX_PTS);
        byte[] buf = new byte[n * 37];
        int o = 0;
        for (int i = 0; i < n; i++) {
            Pt pt = p.pts.get(i);
            buf[o++] = (byte) ((pt.x >> 8) & 0xFF);
            buf[o++] = (byte) (pt.x & 0xFF);
            buf[o++] = (byte) ((pt.y >> 8) & 0xFF);
            buf[o++] = (byte) (pt.y & 0xFF);
            buf[o++] = (byte) pt.scale;
            System.arraycopy(pt.d, 0, buf, o, DESC_BYTES);
            o += DESC_BYTES;
        }
        return "v1:" + p.w + "x" + p.h + ":" + base64(buf);
    }

    /** 解码，失败返回空包 */
    public static Pack decode(String s) {
        List<Pt> out = new ArrayList<>();
        if (s == null || !s.startsWith("v1:")) return new Pack(0, 0, out);
        int c = s.indexOf(':', 3);
        if (c < 0) return new Pack(0, 0, out);
        int w = 0, h = 0;
        try {
            String[] wh = s.substring(3, c).split("x");
            w = Integer.parseInt(wh[0].trim());
            h = Integer.parseInt(wh[1].trim());
        } catch (Throwable ignored) {
        }
        byte[] buf = unBase64(s.substring(c + 1));
        if (buf == null) return new Pack(w, h, out);
        int n = buf.length / 37;
        for (int i = 0; i < n; i++) {
            int o = i * 37;
            int x = ((buf[o] & 0xFF) << 8) | (buf[o + 1] & 0xFF);
            int y = ((buf[o + 2] & 0xFF) << 8) | (buf[o + 3] & 0xFF);
            int sc = buf[o + 4] & 0xFF;
            byte[] d = new byte[DESC_BYTES];
            System.arraycopy(buf, o + 5, d, 0, DESC_BYTES);
            out.add(new Pt(x, y, sc, 0, d));
        }
        return new Pack(w, h, out);
    }

    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private static String base64(byte[] d) {
        StringBuilder sb = new StringBuilder((d.length + 2) / 3 * 4);
        int i = 0;
        while (i + 2 < d.length) {
            int n = ((d[i] & 0xFF) << 16) | ((d[i + 1] & 0xFF) << 8) | (d[i + 2] & 0xFF);
            sb.append(B64[(n >> 18) & 63]).append(B64[(n >> 12) & 63])
                    .append(B64[(n >> 6) & 63]).append(B64[n & 63]);
            i += 3;
        }
        int rem = d.length - i;
        if (rem == 1) {
            int n = (d[i] & 0xFF) << 16;
            sb.append(B64[(n >> 18) & 63]).append(B64[(n >> 12) & 63]).append("==");
        } else if (rem == 2) {
            int n = ((d[i] & 0xFF) << 16) | ((d[i + 1] & 0xFF) << 8);
            sb.append(B64[(n >> 18) & 63]).append(B64[(n >> 12) & 63])
                    .append(B64[(n >> 6) & 63]).append('=');
        }
        return sb.toString();
    }

    private static byte[] unBase64(String s) {
        int len = s.length();
        if (len % 4 != 0) return null;
        int pad = 0;
        if (len > 0 && s.charAt(len - 1) == '=') pad++;
        if (len > 1 && s.charAt(len - 2) == '=') pad++;
        byte[] out = new byte[len / 4 * 3 - pad];
        int o = 0;
        for (int i = 0; i < len; i += 4) {
            int n = 0;
            for (int k = 0; k < 4; k++) {
                char c = s.charAt(i + k);
                int v;
                if (c == '=') v = 0;
                else {
                    v = indexOf(c);
                    if (v < 0) return null;
                }
                n = (n << 6) | v;
            }
            if (o < out.length) out[o++] = (byte) ((n >> 16) & 0xFF);
            if (o < out.length) out[o++] = (byte) ((n >> 8) & 0xFF);
            if (o < out.length) out[o++] = (byte) (n & 0xFF);
        }
        return out;
    }

    private static int indexOf(char c) {
        for (int i = 0; i < B64.length; i++) if (B64[i] == c) return i;
        return -1;
    }
}
