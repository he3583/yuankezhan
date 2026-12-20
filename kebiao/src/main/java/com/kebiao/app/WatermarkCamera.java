package com.kebiao.app;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Looper;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 防篡改水印相机。
 *
 * 流程：调系统相机拍原图 → 取定位与地址 → 算原图 SHA-256 → 生成防伪码
 * → 把「时间 / 地点 / 经纬度 / 防伪码」画到照片左下角 → 算水印图 SHA-256
 * → 存相册 → 提交服务器存证（服务端另做 HMAC 签名）。
 *
 * 防伪码 = Base32(SHA-256(时间|经纬度|原图哈希|设备指纹|纳秒)) 取前 16 位，
 * 字符集用 Crockford Base32（去掉 I L O U），避免手抄看错。
 */
public class WatermarkCamera {

    public static final int REQ_PERM = 501;
    public static final int REQ_CAMERA = 502;
    public static final int REQ_PICK = 503;

    private static final String[] PERMS = {
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION};

    /** Crockford Base32：去掉 I L O U，避免与 1 0 混淆 */
    private static final String B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final String SP = "kb_wm";
    private static final int MAX_RECORDS = 20;
    private static final int MAX_EDGE = 2048;

    private static File srcFile;
    private static String gDev = "";
    private static String gVer = "";
    private static String gApi = "";
    private static Cb gCb;

    public interface Cb {
        void onResult(String json);
    }

    /* ══════════════════ 对外入口 ══════════════════ */

    /** 点「拍摄带水印照片」 */
    public static void capture(Activity act, String dev, String ver, String api, Cb cb) {
        gDev = dev == null ? "" : dev;
        gVer = ver == null ? "" : ver;
        gApi = api == null ? "" : api;
        gCb = cb;
        if (!hasPerm(act)) {
            try {
                act.requestPermissions(PERMS, REQ_PERM);
            } catch (Throwable t) {
                cb.onResult(err("无法申请定位权限"));
            }
            return;
        }
        startCamera(act);
    }

    /** 权限回调；返回 true 表示这次回调属于水印相机 */
    public static boolean onPermissions(Activity act, int code, int[] grant) {
        if (code != REQ_PERM) return false;
        boolean ok = grant.length > 0 && grant[0] == PackageManager.PERMISSION_GRANTED;
        // 没授权也允许拍，水印里写「位置未授权」，功能不至于废掉
        if (!ok) {
            gDev = gDev == null ? "" : gDev;
        }
        startCamera(act);
        return true;
    }

    /** 相机回调；返回 true 表示这次回调属于水印相机 */
    public static boolean onActivityResult(final Activity act, int req, int result,
                                           Intent data) {
        if (req == REQ_PICK) {
            final Cb cb = gCb;
            Uri u = (result == Activity.RESULT_OK && data != null) ? data.getData() : null;
            if (u == null) {
                if (cb != null) cb.onResult(err("已取消选择"));
                return true;
            }
            final Uri pu = u;
            new Thread(() -> {
                String out;
                try {
                    out = readFromUri(act, pu);
                } catch (Throwable t) {
                    out = err("读取失败：" + msg(t));
                }
                if (cb != null) cb.onResult(out);
            }, "wm-read").start();
            return true;
        }
        if (req != REQ_CAMERA) return false;
        final Cb cb = gCb;
        if (result != Activity.RESULT_OK) {
            if (cb != null) cb.onResult(err("已取消拍摄"));
            return true;
        }
        if (srcFile == null || !srcFile.exists() || srcFile.length() == 0) {
            if (cb != null) cb.onResult(err("没拿到照片，请重试"));
            return true;
        }
        new Thread(() -> {
            String out;
            try {
                out = process(act);
            } catch (Throwable t) {
                out = err("处理失败：" + msg(t));
            }
            if (cb != null) cb.onResult(out);
        }, "wm-process").start();
        return true;
    }

    private static boolean hasPerm(Activity act) {
        try {
            return act.checkSelfPermission(PERMS[0]) == PackageManager.PERMISSION_GRANTED
                    || act.checkSelfPermission(PERMS[1]) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void startCamera(Activity act) {
        try {
            File dir = new File(act.getCacheDir(), "wm");
            if (!dir.exists()) dir.mkdirs();
            srcFile = new File(dir, "src_" + System.currentTimeMillis() + ".jpg");
            Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    act, act.getPackageName() + ".fileprovider", srcFile);
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (i.resolveActivity(act.getPackageManager()) == null) {
                if (gCb != null) gCb.onResult(err("这台设备没有可用的相机"));
                return;
            }
            act.startActivityForResult(i, REQ_CAMERA);
        } catch (Throwable t) {
            if (gCb != null) gCb.onResult(err("打开相机失败：" + msg(t)));
        }
    }

    /* ══════════════════ 读不可见水印 ══════════════════ */

    /**
     * 从相册挑一张照片，把里面藏的不可见水印读出来。
     *
     * 用途：照片的可见水印被人抠掉之后，拿原图过来读一遍，照样能拿到防伪码去查存证。
     * 反过来，读不出来就说明这张图已经被重新压缩 / 截图，不能当原件采信。
     */
    public static void pickAndRead(Activity act, String api, Cb cb) {
        gApi = api == null ? "" : api;
        gCb = cb;
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            act.startActivityForResult(Intent.createChooser(i, "选择要检测的照片"), REQ_PICK);
        } catch (Throwable t) {
            if (cb != null) cb.onResult(err("打不开相册：" + msg(t)));
        }
    }

    /** 解码选中的图片：算三个指纹 + 读不可见水印，提交服务端逐项比对 */
    private static String readFromUri(Activity act, Uri u) throws Exception {
        // 必须先量尺寸：这里绝对不能缩放，一重采样 LSB 就全毁了
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        InputStream in0 = act.getContentResolver().openInputStream(u);
        if (in0 == null) return err("读不到这个文件");
        BitmapFactory.decodeStream(in0, null, o);
        try {
            in0.close();
        } catch (Throwable ignored) {
        }
        int longEdge = Math.max(o.outWidth, o.outHeight);
        if (longEdge <= 0) return err("这不是一张能识别的图片");
        if (longEdge > 4096) {
            return err("照片太大（" + o.outWidth + "×" + o.outHeight
                    + "），本 App 拍的原图长边不超过 " + MAX_EDGE + "，这张可能被放大过");
        }

        // ① 文件哈希：必须对「文件原始字节」求 SHA-256，才能和存证时的成图哈希逐字节对齐
        byte[] raw = readUriBytes(act, u);
        if (raw == null || raw.length == 0) return err("读不到这个文件");
        String sha = sha256Hex(raw);

        // ② 原尺寸解码（inSampleSize 必须为 1）
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = 1;
        o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
        InputStream in = act.getContentResolver().openInputStream(u);
        if (in == null) return err("读不到这个文件");
        Bitmap bm;
        try {
            bm = BitmapFactory.decodeStream(in, null, o2);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
        if (bm == null) return err("图片解码失败");

        // ③ 感知哈希 + 稳健特征点（与存证时同一套算法，可直接比对）
        int w = bm.getWidth(), h = bm.getHeight();
        String pHash = WmPerceptual.hex(WmPerceptual.of(bm));
        WmFeature.Pack fp = WmFeature.of(bm);
        String feat = WmFeature.encode(fp);

        // ④ 不可见水印
        WmStego.Info info = WmStego.extract(bm);
        try {
            bm.recycle();
        } catch (Throwable ignored) {
        }

        boolean isPng = raw.length > 4 && (raw[0] & 0xFF) == 0x89 && raw[1] == 'P';
        JSONObject local = new JSONObject();
        local.put("sha256", sha);
        local.put("phash", pHash);
        local.put("featPts", fp.pts.size());
        local.put("w", w);
        local.put("h", h);
        local.put("fmt", isPng ? "png" : "jpg");
        local.put("size", raw.length);
        local.put("stego", info != null);
        if (info != null) {
            local.put("code", info.code);
            local.put("codeG", group(info.code));
            local.put("ts", info.ts);
            local.put("lat", info.lat);
            local.put("lon", info.lon);
            local.put("time", fmt(info.ts, "yyyy-MM-dd HH:mm:ss"));
        }

        // 1.20.3 起比对全在本机完成，不联网
        JSONObject res = WmLocal.detect(act, sha, pHash, feat, w, h, info);
        res.put("local", local);
        return res.toString();
    }

    /** 读 Uri 原始字节（用于对文件本身求哈希，不能重新编码） */
    private static byte[] readUriBytes(Activity act, Uri u) {
        InputStream in = null;
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        try {
            in = act.getContentResolver().openInputStream(u);
            if (in == null) return null;
            byte[] b = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(b)) > 0) {
                total += n;
                if (total > 40 * 1024 * 1024) return null;
                bo.write(b, 0, n);
            }
            return bo.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /* ══════════════════ 主处理 ══════════════════ */

    private static String process(Activity act) throws Exception {
        File src = srcFile;
        byte[] raw = readAll(src);
        String srcHash = sha256Hex(raw);
        long ts = System.currentTimeMillis();

        double lat = 0, lon = 0, acc = 0;
        String addr = "";
        Location loc = locate(act);
        if (loc != null) {
            lat = loc.getLatitude();
            lon = loc.getLongitude();
            acc = loc.getAccuracy();
            addr = reverseGeocode(act, lat, lon);
        }

        String code = makeCode(ts, lat, lon, srcHash, gDev);
        String codeG = group(code);

        Bitmap bm = decode(src);
        bm = applyExif(src.getAbsolutePath(), bm);

        String l1 = fmt(ts, "yyyy-MM-dd HH:mm:ss") + "  " + week(ts);
        String l2;
        if (loc == null) {
            l2 = "位置未获取（未授权定位或无信号）";
        } else {
            l2 = (addr.isEmpty() ? "经纬度" : addr)
                    + " · " + String.format(Locale.US, "%.6f, %.6f", lat, lon)
                    + (acc > 0 ? " ±" + Math.round(acc) + "m" : "");
        }
        Bitmap out = drawWatermark(bm, l1, l2, "防伪码", codeG);

        // 埋不可见水印：可见水印被抠掉也不影响防伪码的可追溯性
        int tiles = WmStego.embed(out, WmStego.pack(code, ts, lat, lon));

        // 感知哈希 + 稳健特征点：为「图片被压缩 / 裁剪后还认不认得出」留一份证据。
        // 两者都基于最终成图计算，验证时对同一张图重算即可复现。
        String pHash = WmPerceptual.hex(WmPerceptual.of(out));
        WmFeature.Pack fp = WmFeature.of(out);
        String feat = WmFeature.encode(fp);

        // 必须存 PNG：JPEG 的有损压缩会把最低位全抹掉，隐写就白做了
        byte[] png = compressPng(out);
        String finalHash = sha256Hex(png);
        int w = out.getWidth(), h = out.getHeight();
        try {
            bm.recycle();
            out.recycle();
        } catch (Throwable ignored) {
        }

        String name = "WM_" + fmt(ts, "yyyyMMdd_HHmmss") + ".png";
        JSONObject saved = savePhoto(act, name, png);

        JSONObject rec = new JSONObject();
        rec.put("code", code);
        rec.put("ts", ts);
        rec.put("lat", lat);
        rec.put("lon", lon);
        rec.put("acc", acc);
        rec.put("addr", addr);
        rec.put("dev", gDev);
        rec.put("ver", gVer);
        rec.put("srcHash", srcHash);
        rec.put("finalHash", finalHash);
        rec.put("w", w);
        rec.put("h", h);
        rec.put("note", "");
        rec.put("phash", pHash);
        rec.put("feat", feat);

        boolean up = false;
        String upMsg = "";
        try {
            up = upload(rec);
            if (!up) upMsg = "未上传，可稍后重试";
        } catch (Throwable t) {
            upMsg = "未上传：" + msg(t);
        }

        JSONObject item = new JSONObject();
        item.put("code", code);
        item.put("codeG", codeG);
        item.put("ts", ts);
        item.put("time", fmt(ts, "yyyy-MM-dd HH:mm:ss"));
        item.put("lat", lat);
        item.put("lon", lon);
        item.put("acc", acc);
        item.put("addr", addr);
        item.put("srcHash", srcHash);
        item.put("finalHash", finalHash);
        item.put("w", w);
        item.put("h", h);
        item.put("uploaded", up);
        item.put("fmt", "png");
        item.put("stego", tiles > 0);
        item.put("tiles", tiles);
        item.put("phash", pHash);
        item.put("featPts", fp.pts.size());
        // 1.20.3 起存下特征点全量，本地验证要拿它做几何比对
        item.put("feat", feat);
        item.put("uri", saved.optString("uri", ""));
        item.put("path", saved.optString("path", ""));
        addRecord(act, item);

        JSONObject out2 = new JSONObject(item.toString());
        out2.put("ok", true);
        if (!upMsg.isEmpty()) out2.put("msg", upMsg);
        // 原图用完即删，只留水印图
        try {
            src.delete();
        } catch (Throwable ignored) {
        }
        return out2.toString();
    }

    /* ══════════════════ 定位 / 地址 ══════════════════ */

    /** 给天气模块用：拿一次经纬度，拿不到返回 null */
    public static double[] locateOnce(Activity act) {
        Location l = locate(act);
        if (l == null) return null;
        return new double[]{l.getLatitude(), l.getLongitude()};
    }

    private static Location locate(Activity act) {
        try {
            LocationManager lm = (LocationManager) act.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return null;
            Location best = null;
            String[] ps = {LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER};
            for (String p : ps) {
                try {
                    Location l = lm.getLastKnownLocation(p);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (Throwable ignored) {
                }
            }
            long now = System.currentTimeMillis();
            if (best != null && now - best.getTime() < 3 * 60 * 1000L) return best;

            final Location[] got = new Location[1];
            final CountDownLatch latch = new CountDownLatch(1);
            LocationListener li = new LocationListener() {
                @Override
                public void onLocationChanged(Location l) {
                    if (l != null) {
                        got[0] = l;
                        latch.countDown();
                    }
                }

                @Override
                public void onStatusChanged(String a, int b, Bundle c) {
                }

                @Override
                public void onProviderEnabled(String a) {
                }

                @Override
                public void onProviderDisabled(String a) {
                }
            };
            String use = null;
            try {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) use = LocationManager.GPS_PROVIDER;
                else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) use = LocationManager.NETWORK_PROVIDER;
            } catch (Throwable ignored) {
            }
            if (use == null) return best;
            try {
                lm.requestLocationUpdates(use, 0L, 0f, li, Looper.getMainLooper());
                latch.await(7, TimeUnit.SECONDS);
            } catch (Throwable ignored) {
            } finally {
                try {
                    lm.removeUpdates(li);
                } catch (Throwable ignored) {
                }
            }
            return got[0] != null ? got[0] : best;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String reverseGeocode(Activity act, double lat, double lon) {
        // 1) 系统 Geocoder（多数国行 ROM 自带，离线可用）
        try {
            if (Geocoder.isPresent()) {
                Geocoder g = new Geocoder(act, Locale.CHINA);
                List<Address> list = g.getFromLocation(lat, lon, 1);
                if (list != null && !list.isEmpty()) {
                    Address a = list.get(0);
                    StringBuilder sb = new StringBuilder();
                    app(sb, a.getAdminArea());
                    String city = a.getLocality();
                    if (city != null && !city.equals(a.getAdminArea())) app(sb, city);
                    app(sb, a.getSubAdminArea());
                    app(sb, a.getSubLocality());
                    app(sb, a.getThoroughfare());
                    if (sb.length() > 0) return sb.toString();
                }
            }
        } catch (Throwable ignored) {
        }
        // 2) 兜底：OpenStreetMap 反查（失败就只留经纬度）
        try {
            String u = "https://nominatim.openstreetmap.org/reverse?format=jsonv2"
                    + "&accept-language=zh-CN&zoom=16&lat=" + lat + "&lon=" + lon;
            HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(3500);
            c.setReadTimeout(3500);
            c.setRequestProperty("User-Agent", "KebiaoApp/1.12 (watermark)");
            String body = new String(readAll(c.getInputStream()), "UTF-8");
            c.disconnect();
            JSONObject o = new JSONObject(body);
            String name = o.optString("display_name", "");
            if (!name.isEmpty()) {
                String[] parts = name.split(",");
                StringBuilder sb = new StringBuilder();
                for (int i = Math.min(parts.length, 4) - 1; i >= 0; i--) {
                    String p = parts[i].trim();
                    if (p.isEmpty() || p.matches("[0-9]+")) continue;
                    sb.append(p);
                }
                if (sb.length() > 0) return sb.toString();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void app(StringBuilder sb, String s) {
        if (s == null) return;
        s = s.trim();
        if (s.isEmpty()) return;
        if (sb.indexOf(s) >= 0) return;
        sb.append(s);
    }

    /* ══════════════════ 图片处理 ══════════════════ */

    private static Bitmap decode(File f) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / sample > MAX_EDGE) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
        if (bm == null) throw new IllegalStateException("图片解码失败");
        return bm;
    }

    private static Bitmap applyExif(String path, Bitmap bm) {
        try {
            ExifInterface ex = new ExifInterface(path);
            int o = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            Matrix m = new Matrix();
            if (o == ExifInterface.ORIENTATION_ROTATE_90) m.postRotate(90);
            else if (o == ExifInterface.ORIENTATION_ROTATE_180) m.postRotate(180);
            else if (o == ExifInterface.ORIENTATION_ROTATE_270) m.postRotate(270);
            else if (o == ExifInterface.ORIENTATION_FLIP_HORIZONTAL) m.postScale(-1, 1);
            else if (o == ExifInterface.ORIENTATION_FLIP_VERTICAL) m.postScale(1, -1);
            else return bm;
            Bitmap r = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
            if (r != bm) bm.recycle();
            return r;
        } catch (Throwable t) {
            return bm;
        }
    }

    private static Bitmap drawWatermark(Bitmap src, String l1, String l2,
                                        String label3, String code3) {
        Bitmap out = src.copy(Bitmap.Config.ARGB_8888, true);
        if (out == null) out = src;
        Canvas c = new Canvas(out);
        int W = out.getWidth(), H = out.getHeight();

        float base = Math.max(W * 0.0205f, 15f);
        float pad = base * 0.9f;
        float lh = base * 1.45f;

        Paint p1 = new Paint(Paint.ANTI_ALIAS_FLAG);
        p1.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p1.setTextSize(base);
        p1.setColor(0xFFFFFFFF);

        Paint p2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        p2.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        p2.setTextSize(base * 0.8f);
        p2.setColor(0xF2FFFFFF);

        // 标签用中文字体，防伪码本体用等宽体（等宽体没有中文字形，不能混排）
        Paint pl = new Paint(Paint.ANTI_ALIAS_FLAG);
        pl.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        pl.setTextSize(base * 0.72f);
        pl.setColor(0xCCFFFFFF);

        Paint pc = new Paint(Paint.ANTI_ALIAS_FLAG);
        pc.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        pc.setTextSize(base * 0.9f);
        pc.setColor(0xFFFFFFFF);

        // 第 4 行：告诉看图的人这照片里还有一层看不见的水印
        Paint p4 = new Paint(Paint.ANTI_ALIAS_FLAG);
        p4.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        p4.setTextSize(base * 0.62f);
        p4.setColor(0xB3FFFFFF);

        // 地址可能很长，先按可用宽度缩字号，还放不下就省略号截断
        float maxW = W - pad * 2 - pad * 1.45f - pad * 0.7f;
        String t1 = fit(p1, l1, maxW, base * 0.72f);
        String t2 = fit(p2, l2, maxW, base * 0.55f);
        float labW = pl.measureText(label3);
        float gap = base * 0.45f;
        String t3 = fit(pc, code3, Math.max(maxW - labW - gap, base * 4), base * 0.6f);
        String t4 = fit(p4, "本图含不可见防伪水印 · 抠掉可见水印或二次压缩都会失效",
                maxW, base * 0.45f);

        float w1 = p1.measureText(t1);
        float w2 = p2.measureText(t2);
        float w3 = labW + gap + pc.measureText(t3);
        float w4 = p4.measureText(t4);
        float bw = Math.min(Math.max(Math.max(w1, Math.max(w2, w3)), w4) + pad * 2.2f, W - pad * 2);
        float bh = lh * 3.75f + pad * 1.1f;
        float x = pad;
        float y = H - bh - pad;

        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(0x73000000);
        float rr = base * 0.55f;
        c.drawRoundRect(new RectF(x, y, x + bw, y + bh), rr, rr, bg);

        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        bar.setColor(0xE6FFFFFF);
        float barW = base * 0.15f;
        c.drawRoundRect(new RectF(x, y + pad * 0.62f, x + barW, y + bh - pad * 0.62f),
                barW / 2, barW / 2, bar);

        float tx = x + pad * 1.45f;
        float ty = y + pad * 0.55f + lh * 0.78f;
        c.drawText(t1, tx, ty, p1);
        c.drawText(t2, tx, ty + lh, p2);
        c.drawText(label3, tx, ty + lh * 2, pl);
        c.drawText(t3, tx + labW + gap, ty + lh * 2, pc);
        c.drawText(t4, tx, ty + lh * 2.9f, p4);
        return out;
    }

    /** 一行文字塞进 maxW：先缩字号到 minSize，再不行就截断加省略号 */
    private static String fit(Paint p, String s, float maxW, float minSize) {
        if (s == null || s.isEmpty()) return "";
        if (p.measureText(s) <= maxW) return s;
        float sz = p.getTextSize();
        while (sz > minSize && p.measureText(s) > maxW) {
            sz -= 0.5f;
            p.setTextSize(sz);
        }
        if (p.measureText(s) <= maxW) return s;
        String ell = "…";
        int n = s.length();
        while (n > 1 && p.measureText(s.substring(0, n) + ell) > maxW) n--;
        return s.substring(0, n) + ell;
    }

    private static byte[] compressPng(Bitmap bm) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        bm.compress(Bitmap.CompressFormat.PNG, 100, bo);
        return bo.toByteArray();
    }

    /** 存相册：Android 10+ 直接进 Pictures/我的课表；更低版本放 App 外部目录 */
    private static JSONObject savePhoto(Activity act, String name, byte[] data) {
        JSONObject o = new JSONObject();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                v.put(MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/我的课表");
                v.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri uri = act.getContentResolver().insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    OutputStream os = act.getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        os.write(data);
                        os.flush();
                        os.close();
                    }
                    v.clear();
                    v.put(MediaStore.Images.Media.IS_PENDING, 0);
                    act.getContentResolver().update(uri, v, null, null);
                    o.put("uri", uri.toString());
                    o.put("path", "");
                    return o;
                }
            }
            File dir = act.getExternalFilesDir("watermark");
            if (dir == null) dir = new File(act.getFilesDir(), "watermark");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, name);
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(data);
            fo.flush();
            fo.close();
            o.put("uri", "");
            o.put("path", f.getAbsolutePath());
        } catch (Throwable t) {
            try {
                o.put("uri", "");
                o.put("path", "");
            } catch (Throwable ignored) {
            }
        }
        return o;
    }

    /* ══════════════════ 防伪码 / 哈希 ══════════════════ */

    private static String makeCode(long ts, double lat, double lon,
                                   String srcHash, String dev) {
        try {
            String seed = ts + "|" + String.format(Locale.US, "%.6f,%.6f", lat, lon)
                    + "|" + srcHash + "|" + dev + "|" + (System.nanoTime() & 0xFFFFFL);
            byte[] h = MessageDigest.getInstance("SHA-256").digest(seed.getBytes("UTF-8"));
            return base32(h, 16);
        } catch (Throwable t) {
            return "0000000000000000";
        }
    }

    private static String base32(byte[] h, int n) {
        StringBuilder sb = new StringBuilder();
        int buf = 0, bits = 0, i = 0;
        while (sb.length() < n && i < h.length) {
            if (bits < 5) {
                buf = (buf << 8) | (h[i++] & 0xFF);
                bits += 8;
            }
            int v = (buf >> (bits - 5)) & 31;
            bits -= 5;
            sb.append(B32.charAt(v));
        }
        while (sb.length() < n) sb.append('0');
        return sb.toString();
    }

    /** XXXXXXXXXXXXXXXX → XXXX-XXXX-XXXX-XXXX */
    public static String group(String code) {
        if (code == null) return "";
        String c = code.replace("-", "").toUpperCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < c.length(); i++) {
            if (i > 0 && i % 4 == 0) sb.append('-');
            sb.append(c.charAt(i));
        }
        return sb.toString();
    }

    private static String sha256Hex(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /* ══════════════════ 上传 ══════════════════ */

    /** 1.20.3 起存证只留本机，不再上传；保留方法签名供调用方判断「已存证」 */
    private static boolean upload(JSONObject rec) throws Exception {
        return true;
    }

    /** 1.20.3 起存证只在本机，没有「重传」这回事 */
    public static void retry(Context ctx, String api, String code, Cb cb) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("code", code);
            o.put("uploaded", true);
            o.put("msg", "存证已保存在本机，不需要联网重传");
            if (cb != null) cb.onResult(o.toString());
        } catch (Throwable t) {
            if (cb != null) cb.onResult(err("操作失败：" + msg(t)));
        }
    }

    /* ══════════════════ 本地记录 ══════════════════ */

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static String listJson(Context c) {
        JSONArray a = readArr(c);
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("list", a);
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    /** 全部本机存证（本地比对时遍历用） */
    public static JSONArray allRecords(Context c) {
        return readArr(c);
    }

    private static JSONArray readArr(Context c) {
        try {
            return new JSONArray(sp(c).getString("list", "[]"));
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    private static void addRecord(Context c, JSONObject item) {
        try {
            JSONArray old = readArr(c);
            JSONArray na = new JSONArray();
            na.put(item);
            for (int i = 0; i < old.length() && na.length() < MAX_RECORDS; i++) {
                JSONObject o = old.optJSONObject(i);
                if (o == null) continue;
                if (o.optString("code").equals(item.optString("code"))) continue;
                na.put(o);
            }
            sp(c).edit().putString("list", na.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static JSONObject findRecord(Context c, String code) {
        String t = code == null ? "" : code.replace("-", "").replace(" ", "").toUpperCase(Locale.US);
        JSONArray a = readArr(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optString("code").equals(t)) return o;
        }
        return null;
    }

    private static void updateUploaded(Context c, String code, boolean up) {
        try {
            String t = code == null ? "" : code.replace("-", "").replace(" ", "").toUpperCase(Locale.US);
            JSONArray a = readArr(c);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && o.optString("code").equals(t)) o.put("uploaded", up);
            }
            sp(c).edit().putString("list", a.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /* ══════════════════ 小工具 ══════════════════ */

    private static String fmt(long ts, String pat) {
        try {
            return new SimpleDateFormat(pat, Locale.CHINA).format(new Date(ts));
        } catch (Throwable t) {
            return "";
        }
    }

    private static String week(long ts) {
        String[] w = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        try {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTimeInMillis(ts);
            return w[c.get(java.util.Calendar.DAY_OF_WEEK) - 1];
        } catch (Throwable t) {
            return "";
        }
    }

    private static byte[] readAll(File f) throws Exception {
        InputStream in = new java.io.FileInputStream(f);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }

    private static String msg(Throwable t) {
        String m = t == null ? "" : t.getMessage();
        return (m == null || m.isEmpty()) ? "未知错误" : m;
    }

    private static String err(String m) {
        try {
            return new JSONObject().put("ok", false).put("msg", m).toString();
        } catch (Throwable t) {
            return "{\"ok\":false}";
        }
    }
}
