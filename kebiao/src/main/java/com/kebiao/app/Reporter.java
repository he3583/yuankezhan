package com.kebiao.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * 崩溃与反馈的本地留存
 * ------------------------------------------------------------
 * 1.20.3 起彻底不联网：崩溃日志和用户反馈都只写在本机，不再上报任何服务器。
 * · 崩溃：全局兜底捕获 → 写本机 crash 目录，最多留 5 份，「帮助与反馈」里可查看。
 * · 反馈：写本机 feedback 目录，用户可自行导出或截图给开发者。
 *
 * 隐私边界：本机文件只含机型、系统版本、App 版本、错误堆栈和用户自己写的内容；
 * 学号、姓名、课表内容一概不落盘。
 */
public class Reporter {

    private static final String DIR = "crash";
    private static final int MAX_FILES = 5;
    private static boolean installed = false;

    /* ── 崩溃兜底 ── */

    public static void install(final Context ctx) {
        if (installed) return;
        installed = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
            try {
                saveCrash(ctx, ex);
            } catch (Throwable ignored) {
            }
            if (prev != null) prev.uncaughtException(thread, ex);
        });
    }

    private static File crashDir(Context c) {
        File d = new File(c.getFilesDir(), DIR);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static void saveCrash(Context c, Throwable ex) {
        StringBuilder sb = new StringBuilder();
        sb.append("时间：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                .format(new Date())).append('\n');
        sb.append("设备：").append(deviceInfo(c)).append('\n');
        sb.append("线程：").append(Thread.currentThread().getName()).append('\n');
        sb.append("异常：").append(ex.toString()).append("\n\n");
        for (StackTraceElement e : ex.getStackTrace()) {
            sb.append("    at ").append(e.toString()).append('\n');
        }
        Throwable cause = ex.getCause();
        int guard = 0;
        while (cause != null && guard++ < 3) {
            sb.append("\nCaused by: ").append(cause.toString()).append('\n');
            for (StackTraceElement e : cause.getStackTrace()) {
                sb.append("    at ").append(e.toString()).append('\n');
            }
            cause = cause.getCause();
        }
        try {
            File f = new File(crashDir(c),
                    "crash_" + System.currentTimeMillis() + ".txt");
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(sb.toString().getBytes("UTF-8"));
            fo.flush();
            fo.close();
            trimFiles(c);
        } catch (Throwable ignored) {
        }
    }

    private static void trimFiles(Context c) {
        try {
            File[] fs = crashDir(c).listFiles();
            if (fs == null || fs.length <= MAX_FILES) return;
            Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < fs.length - MAX_FILES; i++) fs[i].delete();
        } catch (Throwable ignored) {
        }
    }

    /** 本机最近一次崩溃的内容（给「帮助与反馈」展示用） */
    public static String recentCrash(Context c) {
        try {
            File[] fs = crashDir(c).listFiles();
            if (fs == null || fs.length == 0) return "";
            Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (File f : fs) {
                if (n++ >= 2) break;
                sb.append(read(f)).append('\n');
            }
            String s = sb.toString();
            return s.length() > 4000 ? s.substring(0, 4000) : s;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String read(File f) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 1.20.3 起不再补传；保留空实现只为兼容旧调用点 */
    public static void flushPending(Context c) {
        // 崩溃日志本来就落在本机，「帮助与反馈」直接读，无需任何网络动作
    }

    /* ── 环境信息 ── */

    public static String deviceInfo(Context c) {
        String brand = Build.BRAND == null ? "" : Build.BRAND;
        String model = Build.MODEL == null ? "" : Build.MODEL;
        String name = (brand.isEmpty() || model.toLowerCase(Locale.ROOT)
                .startsWith(brand.toLowerCase(Locale.ROOT))) ? model : brand + " " + model;
        return name + " · Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")";
    }

    public static String version(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /* ── 反馈（1.20.3 起只落本机） ── */

    private static final String FB_DIR = "feedback";
    private static final int MAX_FB = 20;

    public static boolean send(Context c, String kind, String content, String contact) {
        try {
            File d = new File(c.getFilesDir(), FB_DIR);
            if (!d.exists()) d.mkdirs();
            JSONObject o = new JSONObject();
            o.put("kind", kind);
            o.put("content", content == null ? "" : content);
            o.put("contact", contact == null ? "" : contact);
            o.put("device", deviceInfo(c));
            o.put("version", version(c));
            o.put("time", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                    .format(new Date()));
            File f = new File(d, "fb_" + System.currentTimeMillis() + ".txt");
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(o.toString(2).getBytes("UTF-8"));
            fo.flush();
            fo.close();
            trimFb(d);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void trimFb(File d) {
        try {
            File[] fs = d.listFiles();
            if (fs == null || fs.length <= MAX_FB) return;
            Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < fs.length - MAX_FB; i++) fs[i].delete();
        } catch (Throwable ignored) {
        }
    }
}
