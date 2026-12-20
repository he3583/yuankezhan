package com.kebiao.app;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 检查更新
 * ------------------------------------------------------------
 * 从服务器拉取 update.json，只用来判断「有没有新版本」。
 * 新版本安装包不再从服务器下载，统一跳转到蓝奏云手动获取。
 */
public class UpdateChecker {

    /** 更新服务主地址：Cloudflare R2 静态托管（出站流量免费，永不休眠） */
    public static final String UPDATE_URL =
            "https://pub-43a5fd48547446ac88924d643e39485b.r2.dev/update.json";

    /** 备用源：老服务器（过渡期保留，服务器正式下线后可删） */
    public static final String UPDATE_URL_BAK =
            "http://47.108.60.73/update.json";

    /** 新版本下载页：蓝奏云（手动上传，App 只负责跳转） */
    public static final String DOWNLOAD_PAGE_URL =
            "https://wwarn.lanzouw.com/b01i5zd3gd";

    /** 蓝奏云提取码 */
    public static final String DOWNLOAD_PAGE_CODE = "9fjt";

    public static class UpdateInfo {
        public int versionCode;
        public String versionName;
        public String apkUrl;      // 保留字段，实际不再使用
        public String changelog;
        public boolean force;

        public boolean hasUpdate(int current) {
            return versionCode > current;
        }
    }

    /**
     * 请求 update.json
     * @return 解析后的 UpdateInfo，失败抛异常
     */
    public static UpdateInfo fetch() throws Exception {
        Exception last = null;
        for (String u : new String[]{UPDATE_URL, UPDATE_URL_BAK}) {
            try {
                return fetchFrom(u);
            } catch (Exception e) {
                last = e;
            }
        }
        throw (last == null) ? new Exception("检查更新失败") : last;
    }

    private static UpdateInfo fetchFrom(String urlStr) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent",
                "KebiaoApp/1.20.2 (Android)");
        // 不要 gzip：部分网关会把响应流截断，解压时抛 EOFException
        conn.setRequestProperty("Accept-Encoding", "identity");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("服务器返回 " + code);
            InputStream is = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);

            JSONObject j = new JSONObject(bos.toString("UTF-8"));
            UpdateInfo info = new UpdateInfo();
            info.versionCode = j.optInt("versionCode", 0);
            info.versionName = j.optString("versionName", "");
            info.apkUrl = j.optString("apkUrl", "");
            info.changelog = j.optString("changelog", "");
            info.force = j.optBoolean("force", false);
            return info;
        } finally {
            conn.disconnect();
        }
    }

    /** 打开蓝奏云下载页（新版本安装包手动上传，App 只负责跳转） */
    public static void openDownloadPage(Context ctx) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_PAGE_URL));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            try {
                Intent i2 = new Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_PAGE_URL));
                ctx.startActivity(i2);
            } catch (Exception ignored) {
            }
        }
    }

    /** 兼容旧调用：传入任意 url 也只会跳到蓝奏云 */
    public static void openDownload(Context ctx, String apkUrl) {
        openDownloadPage(ctx);
    }

    /** 直接安装已下载的 APK 文件 */
    public static void installApk(Context ctx, String path) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            Uri uri = Uri.parse(path);
            if (Build.VERSION.SDK_INT >= 24) {
                i.setDataAndType(uri, "application/vnd.android.package-archive");
            } else {
                i.setDataAndType(uri, "application/vnd.android.package-archive");
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(i);
        } catch (Exception e) {
        }
    }
}
