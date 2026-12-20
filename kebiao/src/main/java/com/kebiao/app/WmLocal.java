package com.kebiao.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 水印本地比对（1.20.3 起彻底去掉服务端）
 * ------------------------------------------------------------
 * 拍照时把 sha256 / phash / feat 连同防伪码一起写进本机存证库；
 * 验证时重算一遍，四项指标逐项比对，结论逻辑与旧版服务端 /api/wm/detect 完全一致。
 * 返回的 JSON 结构保持兼容，前端 wmModelDetect / wmModelVerify 不用改。
 *
 * 取舍：存证库在用户自己手机上，用户可以删、可以改，防篡改强度不如服务端。
 * 作为个人自查工具够用；要做「给别人证明这张照片没改过」仍需服务端存证。
 */
public final class WmLocal {

    static final String DESC_HASH =
            "把整张图片逐字节算一次 SHA-256，再和存证时记下的成图指纹比。"
                    + "完全一致说明这张图从相机生成到现在一个字节都没动过——没压缩、没转格式、没重新保存。";
    static final String DESC_STEGO =
            "照片像素最低位里埋了 28 字节数据（防伪码 + 拍摄时间 + 经纬度 + 校验码）。"
                    + "它肉眼看不见，也没法像可见水印那样抠掉。能完整读出来，说明图片还是相机写出的原始像素。";
    static final String DESC_PHASH =
            "把图片压成 32×32 灰度再做频域变换，取 64 位低频指纹。"
                    + "它对压缩、缩放、轻微调色不敏感，衡量的是「看起来还是不是同一张图」。";
    static final String DESC_FEATURE =
            "在图上找几十个纹理最突出的关键点，每个点记一段局部纹理描述，"
                    + "再比较两张图有多少点能对上、位置关系是否一致。它抗裁剪——切掉一块，剩下的点照样认得出。";

    private WmLocal() {
    }

    /* ══════════ 按防伪码查本机存证 ══════════ */

    /** 兼容前端 wmModelVerify 的返回结构 */
    public static String verifyByCode(Context ctx, String code) {
        JSONObject out = new JSONObject();
        try {
            String c = norm(code);
            out.put("ok", true);
            out.put("serverTime", now());
            if (c.length() != 16) {
                out.put("ok", false);
                out.put("msg", "防伪码是 16 位字母数字");
                return out.toString();
            }
            JSONObject r = WatermarkCamera.findRecord(ctx, c);
            if (r == null) {
                out.put("found", false);
                return out.toString();
            }
            out.put("found", true);
            // 本机存证没有服务端签名；sigOk 只表示记录来自本机库、格式完整
            out.put("sigOk", true);
            out.put("record", toRecord(r));
            out.put("createdAt", r.optString("time", ""));
            return out.toString();
        } catch (Throwable t) {
            try {
                out = new JSONObject();
                out.put("ok", false);
                out.put("msg", "读取本机存证失败：" + t.getMessage());
            } catch (Throwable ignored) {
            }
            return out.toString();
        }
    }

    /* ══════════ 拿一张图的指纹跟本机存证比对 ══════════ */

    /**
     * @param sha   待验图的原始字节 SHA-256
     * @param phash 待验图的感知哈希（hex）
     * @param feat  待验图的特征点编码（v1:WxH:base64）
     * @param st    从待验图里读出的隐写信息，读不到传 null
     * @return 兼容前端 wmModelDetect 的返回结构
     */
    public static JSONObject detect(Context ctx, String sha, String phash, String feat,
                                    int w, int h, WmStego.Info st) {
        JSONObject out = new JSONObject();
        try {
            out.put("serverTime", now());

            JSONObject rec = null;
            String how = "";

            // ① 有防伪码先按码找
            String code = (st == null || st.code == null) ? "" : norm(st.code);
            if (code.length() == 16) {
                rec = WatermarkCamera.findRecord(ctx, code);
                if (rec != null) how = "code";
            }

            // ② 隐写被毁时按感知哈希反查最像的一条
            if (rec == null) {
                JSONArray all = WatermarkCamera.allRecords(ctx);
                long target = WmPerceptual.parseHex(phash);
                int bestD = 99;
                JSONObject best = null;
                for (int i = 0; i < all.length(); i++) {
                    JSONObject o = all.optJSONObject(i);
                    if (o == null) continue;
                    String rp = o.optString("phash", "");
                    if (rp.isEmpty()) continue;
                    int d = WmPerceptual.distance(target, WmPerceptual.parseHex(rp));
                    if (d < bestD) {
                        bestD = d;
                        best = o;
                    }
                }
                if (best != null && bestD <= 20) {
                    rec = best;
                    how = "phash";
                }
            }

            if (rec == null) {
                JSONArray items = new JSONArray();
                items.put(item("hash", "文件哈希", "fail", false, short16(sha), "—",
                        "本机存证库里没有任何一条的感知哈希与这张图接近", DESC_HASH));
                items.put(item("stego", "不可见水印", "fail", false,
                        code.isEmpty() ? "未读到" : code, "—",
                        "读不到像素里埋的防伪码，且无法反查出对应存证", DESC_STEGO));
                items.put(item("phash", "感知哈希", "fail", false, short16(phash), "—",
                        "在本机所有存证记录里都没找到视觉上接近的图", DESC_PHASH));
                items.put(item("feature", "稳健特征点", "fail", false, "—", "—",
                        "没有可比对的存证记录", DESC_FEATURE));
                out.put("ok", true);
                out.put("matched", false);
                out.put("how", "");
                out.put("items", items);
                out.put("conclusion", concl("fail", "未查到对应存证",
                        "这张图在本机找不到匹配的存证记录。可能是：这张图不是本 App 拍的、"
                                + "图片被改动太多、或者换过手机（存证库只在本机）。"));
                return out;
            }

            /* ── 四项指标 ── */
            JSONArray items = new JSONArray();
            String rCode = rec.optString("code", "");
            String fh = rec.optString("finalHash", "").toLowerCase(java.util.Locale.US);

            // ① 文件哈希
            boolean hashOk = !fh.isEmpty() && sha != null && sha.equalsIgnoreCase(fh);
            items.put(item("hash", "文件哈希", hashOk ? "pass" : "fail", hashOk,
                    short16(sha), fh.isEmpty() ? "—" : short16(fh),
                    hashOk ? "与存证记录的成图哈希逐字节一致"
                            : "与存证记录的成图哈希不一致——图片被重新编码、转存或改动过",
                    DESC_HASH));

            // ② 不可见水印
            String sCode = (st == null || st.code == null) ? "" : norm(st.code);
            if (sCode.isEmpty()) {
                items.put(item("stego", "不可见水印", "fail", false, "未读到", rCode,
                        "像素最低位里读不出完整数据（CRC 校验没过）——图片被压缩或重新保存过",
                        DESC_STEGO));
            } else if (!sCode.equals(norm(rCode))) {
                items.put(item("stego", "不可见水印", "fail", false, sCode, rCode,
                        "读出的防伪码与存证记录对不上", DESC_STEGO));
            } else {
                long rts = rec.optLong("ts", 0);
                double rlat = rec.optDouble("lat", 0);
                double rlon = rec.optDouble("lon", 0);
                long dt = Math.abs(st.ts - rts);
                boolean geoSame = dt <= 2000
                        && Math.abs(st.lat - rlat) <= 2e-6
                        && Math.abs(st.lon - rlon) <= 2e-6;
                items.put(item("stego", "不可见水印", geoSame ? "pass" : "warn", geoSame,
                        sCode, rCode,
                        geoSame ? "防伪码、拍摄时间、经纬度与存证记录完全一致"
                                : "防伪码对上了，但内嵌时间/坐标与存证有偏差（时间差 " + dt + " 毫秒）",
                        DESC_STEGO));
            }

            // ③ 感知哈希
            String rph = rec.optString("phash", "").toLowerCase(java.util.Locale.US);
            if (rph.isEmpty()) {
                items.put(item("phash", "感知哈希", "skip", true, short16(phash), "无",
                        "这条存证生成于 1.17.0 之前，当时还没有记录感知哈希，本项无法比对", DESC_PHASH));
            } else {
                int dist = WmPerceptual.distance(WmPerceptual.parseHex(phash),
                        WmPerceptual.parseHex(rph));
                String lv = dist <= 10 ? "pass" : (dist <= 20 ? "warn" : "fail");
                items.put(item("phash", "感知哈希", lv, "pass".equals(lv),
                        short16(phash), short16(rph),
                        dist <= 10 ? ("汉明距离 " + dist + "/64，视觉特征高度吻合")
                                : (dist <= 20 ? ("汉明距离 " + dist + "/64，视觉特征大体一致，但有可见改动")
                                : ("汉明距离 " + dist + "/64，画面已经明显不是同一张")),
                        DESC_PHASH));
            }

            // ④ 稳健特征点
            String rfeat = rec.optString("feat", "");
            WmFeature.Pack fb = WmFeature.decode(rfeat);
            if (fb == null || fb.pts == null || fb.pts.isEmpty()) {
                items.put(item("feature", "稳健特征点", "skip", true, "—", "无",
                        "这条存证生成于 1.17.0 之前，没有记录特征点，本项无法比对", DESC_FEATURE));
            } else {
                WmFeature.Pack fa = WmFeature.decode(feat);
                int[] res = WmFeature.match(fa == null ? null : fa.pts, fb.pts,
                        w, h, rec.optInt("w", 0), rec.optInt("h", 0));
                int pairs = res[0], inl = res[1], mode = res[2];
                int base = Math.max(1, Math.min(
                        fa == null || fa.pts == null ? 0 : fa.pts.size(), fb.pts.size()));
                double rate = inl / (double) base;
                String lv = (inl >= 8 && rate >= 0.25) ? "pass" : (inl >= 4 ? "warn" : "fail");
                String geo = (mode == WmFeature.MODE_SCALE) ? "检测到等比缩放" : "检测到平移或裁剪";
                items.put(item("feature", "稳健特征点", lv, "pass".equals(lv),
                        "命中 " + inl + " / " + base, "≥8",
                        inl + " 个关键点几何一致（内点率 " + (int) (rate * 100) + "%），" + geo,
                        DESC_FEATURE));
            }

            /* ── 结论（与服务端同一套判定） ── */
            String lvHash = lvl(items, 0), lvStego = lvl(items, 1);
            String lvPh = lvl(items, 2), lvFt = lvl(items, 3);
            boolean visualSkip = "skip".equals(lvPh) && "skip".equals(lvFt);
            boolean visualOk = ("pass".equals(lvPh) || "skip".equals(lvPh))
                    && ("pass".equals(lvFt) || "skip".equals(lvFt));

            JSONObject concl;
            if ("pass".equals(lvHash) && "pass".equals(lvStego)) {
                concl = concl("pass", "检测通过",
                        "四项指标全部对上。这张图就是存证时的原始文件，"
                                + "从相机生成到现在没有被改动过任何一个字节。");
            } else if (visualSkip) {
                if ("pass".equals(lvStego)) {
                    concl = concl("partial", "水印通过，缺少画面比对",
                            "这条存证早于 1.17.0，没有记录感知哈希与稳健特征点，"
                                    + "无法做画面相似度复核。不可见水印读到了，说明像素仍是原件，"
                                    + "但整体只能算部分验证。");
                } else {
                    concl = concl("partial", "无法完整检测",
                            "这条存证早于 1.17.0，没有记录感知哈希与稳健特征点；"
                                    + "同时文件哈希和不可见水印也都没对上，缺少可以互相印证的证据，"
                                    + "建议人工核对。");
                }
            } else if (visualOk) {
                if ("fail".equals(lvStego)) {
                    concl = concl("partial", "内容一致，不可见水印已损坏",
                            "画面和构图都与存证吻合，但像素里埋的防伪码读不出来了——"
                                    + "图片被压缩、转格式或重新保存过。画面内容可信，文件本身已不是原件。");
                } else {
                    concl = concl("partial", "内容一致，文件被重新保存",
                            "画面和构图都与存证吻合，但文件哈希对不上——"
                                    + "图片被压缩、缩放或重新保存过。内容可信，文件不是原件。");
                }
            } else if ("fail".equals(lvPh) || "fail".equals(lvFt)) {
                concl = concl("fail", "未通过",
                        "画面特征与存证记录明显不符，这不是存证时的那张图。");
            } else {
                concl = concl("partial", "部分通过", "部分指标存在偏差，建议人工核对。");
            }

            JSONObject outRec = toRecord(rec);
            outRec.put("hasFeat", !rfeat.isEmpty());
            out.put("ok", true);
            out.put("matched", true);
            out.put("how", how);
            out.put("sigOk", true);
            out.put("code", rCode);
            out.put("record", outRec);
            out.put("items", items);
            out.put("conclusion", concl);
            out.put("createdAt", rec.optString("time", ""));
            return out;
        } catch (Throwable t) {
            try {
                JSONObject e = new JSONObject();
                e.put("ok", false);
                e.put("msg", "比对失败：" + t.getMessage());
                return e;
            } catch (Throwable ignored) {
                return new JSONObject();
            }
        }
    }

    /* ══════════ 工具 ══════════ */

    private static JSONObject item(String key, String name, String level, boolean pass,
                                   String value, String expect, String detail, String desc) {
        JSONObject o = new JSONObject();
        try {
            o.put("key", key);
            o.put("name", name);
            o.put("level", level);
            o.put("pass", pass);
            o.put("value", value == null ? "" : value);
            o.put("expect", expect == null ? "" : expect);
            o.put("detail", detail == null ? "" : detail);
            o.put("desc", desc == null ? "" : desc);
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static JSONObject concl(String level, String title, String desc) {
        JSONObject o = new JSONObject();
        try {
            o.put("level", level);
            o.put("title", title);
            o.put("desc", desc);
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static String lvl(JSONArray items, int i) {
        JSONObject o = items.optJSONObject(i);
        return o == null ? "skip" : o.optString("level", "skip");
    }

    /** 本机记录 → 前端 record 结构 */
    private static JSONObject toRecord(JSONObject r) {
        JSONObject o = new JSONObject();
        try {
            o.put("code", r.optString("code", ""));
            o.put("ts", r.optLong("ts", 0));
            o.put("lat", r.optDouble("lat", 0));
            o.put("lon", r.optDouble("lon", 0));
            o.put("addr", r.optString("addr", ""));
            o.put("dev", r.optString("dev", ""));
            o.put("ver", r.optString("ver", ""));
            o.put("srcHash", r.optString("srcHash", ""));
            o.put("finalHash", r.optString("finalHash", ""));
            o.put("w", r.optInt("w", 0));
            o.put("h", r.optInt("h", 0));
            o.put("phash", r.optString("phash", ""));
            o.put("hasFeat", !r.optString("feat", "").isEmpty());
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static String short16(String s) {
        if (s == null) return "";
        return s.length() <= 16 ? s : s.substring(0, 16) + "…";
    }

    private static String norm(String code) {
        if (code == null) return "";
        return code.replace("-", "").replace(" ", "").trim().toUpperCase(java.util.Locale.US);
    }

    private static String now() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                java.util.Locale.CHINA).format(new java.util.Date());
    }
}
