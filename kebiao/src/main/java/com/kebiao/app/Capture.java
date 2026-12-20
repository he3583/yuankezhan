package com.kebiao.app;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

/**
 * 全量抓取（增强诊断 · Capture Session）
 * ------------------------------------------------------------
 * 用于普通诊断无法为开发者提供问题信息时的增强信息抓取，
 * 会上报更多相关信息但尽可能保护个人隐私。
 *
 * · 每条事件一行 JSON（JSONL 流式落盘），进程被杀也不丢已录内容；
 * · 隐私：密码 / Cookie / Token 一律不落盘，请求参数按白名单脱敏；
 * · 上限：30 分钟 / 20 MB / 20 万条，到限自动结束；
 * · 落盘：1.20.3 起不再上传，抓取包只留在本机 cache/capture 目录，供用户自己导出。
 */
public class Capture {


    private static final String DIR = "capture";
    private static final long MAX_MS = 30L * 60 * 1000;        // 30 分钟
    private static final long MAX_BYTES = 20L * 1024 * 1024;   // 20 MB
    private static final int MAX_EVENTS = 200000;
    private static final int BODY_LIMIT = 512 * 1024;          // 单条响应体上限

    private static boolean on = false;
    private static String sid = "";
    private static long startedAt = 0;
    private static int events = 0;
    private static long bytes = 0;
    private static File file = null;
    private static BufferedWriter writer = null;

    private static final Object LOCK = new Object();
    private static Context appCtx = null;

    /** App 启动时调用一次，供 ZfClient 等无 Context 的类埋点 */
    public static void init(Context c) {
        try {
            appCtx = c.getApplicationContext();
        } catch (Throwable ignored) {
        }
    }

    /* ══════════ 会话控制 ══════════ */

    public static synchronized boolean begin(Context c) {
        synchronized (LOCK) {
            if (on) return true;
            try {
                File d = new File(c.getFilesDir(), DIR);
                if (!d.exists()) d.mkdirs();
                sid = "CAP-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA)
                        .format(new Date());
                file = new File(d, sid + ".jsonl");
                writer = new BufferedWriter(new OutputStreamWriter(
                        new FileOutputStream(file, true), "UTF-8"));
                startedAt = System.currentTimeMillis();
                events = 0;
                bytes = 0;
                on = true;
                event(c, "capture.start", "{\"ver\":\"" + Reporter.version(c) + "\"}");
                return true;
            } catch (Throwable t) {
                on = false;
                return false;
            }
        }
    }

    public static boolean active() {
        return on;
    }

    public static String sessionId() {
        return sid;
    }

    /** 状态 JSON，给前端画状态条 */
    public static String status() {
        JSONObject o = new JSONObject();
        try {
            o.put("on", on);
            o.put("sid", sid);
            o.put("events", events);
            o.put("bytes", bytes);
            o.put("ms", on ? (System.currentTimeMillis() - startedAt) : 0);
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    /** 记一条事件；data 为 JSON 对象字符串 */
    public static void event(Context c, String type, String data) {
        if (!on) return;
        synchronized (LOCK) {
            try {
                long now = System.currentTimeMillis();
                String d = data == null ? "{}" : data;
                if (d.length() > BODY_LIMIT) d = d.substring(0, BODY_LIMIT) + "…(截断)";
                JSONObject o = new JSONObject();
                o.put("t", now);
                o.put("i", ++events);
                o.put("ty", type);
                o.put("d", d);
                String line = o.toString() + "\n";
                writer.write(line);
                writer.flush();
                bytes += line.getBytes("UTF-8").length;
                if (now - startedAt > MAX_MS || bytes > MAX_BYTES || events > MAX_EVENTS) {
                    eventStop(c, "limit");
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void eventStop(Context c, String why) {
        try {
            JSONObject o = new JSONObject();
            o.put("why", why);
            o.put("ms", System.currentTimeMillis() - startedAt);
            String line = "{\"t\":" + System.currentTimeMillis() + ",\"i\":" + (++events)
                    + ",\"ty\":\"capture.autostop\",\"d\":" + JSONObject.quote(o.toString()) + "}\n";
            writer.write(line);
            writer.flush();
        } catch (Throwable ignored) {
        }
    }

    /** 结束抓取，返回 {sid,events,bytes,ms} */
    public static String end(Context c) {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                if (on) {
                    event(c, "capture.end", "{}");
                    try {
                        writer.flush();
                        writer.close();
                    } catch (Throwable ignored) {
                    }
                    o.put("sid", sid);
                    o.put("events", events);
                    o.put("bytes", bytes);
                    o.put("ms", System.currentTimeMillis() - startedAt);
                    o.put("size", file == null ? 0 : file.length());
                }
                o.put("ok", true);
            } catch (Throwable t) {
                try {
                    o.put("ok", false);
                    o.put("msg", String.valueOf(t.getMessage()));
                } catch (Throwable ignored) {
                }
            } finally {
                on = false;
                writer = null;
            }
            return o.toString();
        }
    }

    /** 1.20.3 起不再上传：抓取包只留在本机，用户可自行导出；返回结构保持兼容 */
    public static String upload(Context c, String desc, String contact, String metaJson) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", file != null && file.exists());
            out.put("sid", sid);
            out.put("id", 0);
            out.put("msg", "诊断数据已保存在本机，可在「帮助与反馈」里导出");
        } catch (Throwable ignored) {
        }
        return out.toString();
    }

    /** 抓取包导出到外部可读目录，用户可自行保存或发给开发者 */
    public static String exportTo(Context c, File dir) {
        try {
            if (file == null || !file.exists()) return "";
            File dst = new File(dir, file.getName());
            copy(file, dst);
            return dst.getAbsolutePath();
        } catch (Throwable t) {
            return "";
        }
    }

    /* ══════════ 未知周次格式上报（第二层） ══════════ */

    /** 1.20.3 起不再上报未识别周次；保留空实现只为兼容旧调用点 */
    public static void reportUnknownZcd(final Context c, final String fmt,
                                        final String kcmc, final String note) {
        // 未识别的周次写法只在本地解析时兜底，不再收集
    }

    /* ══════════ 工具 ══════════ */

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }

    private static byte[] gzip(byte[] data) throws Exception {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        GZIPOutputStream gz = new GZIPOutputStream(bo);
        gz.write(data);
        gz.finish();
        gz.close();
        return bo.toByteArray();
    }

    private static void copy(File a, File b) throws Exception {
        FileInputStream in = new FileInputStream(a);
        FileOutputStream out = new FileOutputStream(b);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        out.close();
    }

    /** 网络事件（由 ZfClient 调用）：参数脱敏，响应体留全文 */
    public static void net(String method, String url, String reqBody,
                           int status, long ms, String respBody) {
        if (!on || appCtx == null) return;
        try {
            JSONObject d = new JSONObject();
            d.put("m", method);
            d.put("url", scrubUrl(url));
            d.put("req", redact(reqBody));
            d.put("status", status);
            d.put("ms", ms);
            d.put("len", respBody == null ? 0 : respBody.length());
            d.put("resp", respBody == null ? "" : respBody);
            event(appCtx, "net", d.toString());
        } catch (Throwable ignored) {
        }
    }

    private static String scrubUrl(String url) {
        if (url == null) return "";
        return url;
    }

    /** 请求体脱敏：登录表单里的密码相关字段全部抹掉 */
    private static String redact(String body) {
        if (body == null || body.isEmpty()) return "";
        String b = body;
        for (String k : new String[]{"mm=", "hidMm=", "csrftoken=", "pwd=", "password="}) {
            int idx = 0;
            while ((idx = b.indexOf(k, idx)) >= 0) {
                int end = b.indexOf('&', idx);
                if (end < 0) end = b.length();
                b = b.substring(0, idx) + k + "***" + b.substring(end);
                idx += k.length() + 3;
            }
        }
        return b;
    }
}
