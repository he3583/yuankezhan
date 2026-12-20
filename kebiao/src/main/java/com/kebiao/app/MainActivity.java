package com.kebiao.app;

import android.annotation.SuppressLint;
import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_WEATHER_LOC = 710;
    private boolean pendingWeatherAt = false;

    private WebView webView;
    private LinearLayout loadingOverlay;
    private TextView loadingText;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ZfClient client = new ZfClient();
    private ZzrvtcClient zzClient = new ZzrvtcClient();
    /** 仅内存保存，用于教务会话过期后自动重新登录（不落盘） */
    private volatile String lastSid = "";
    private volatile String lastPwd = "";
    /** 当前登录的学校："zf" = 陕西能源（正方），"zz" = 郑州铁大（webvpn + 青果） */
    private volatile String lastSchool = "";

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.webview);
        loadingOverlay = findViewById(R.id.loadingOverlay);
        loadingText = findViewById(R.id.loadingText);
        Capture.init(this);
        // 用户自定义作息要在任何课程时间判断之前加载
        CourseClock.loadSections(this);

        // 调试包开启 WebView 远程调试（release 不生效），便于用 CDP 注入数据做交互验证
        if (BuildConfig.DEBUG) {
            try {
                android.webkit.WebView.setWebContentsDebuggingEnabled(true);
            } catch (Throwable ignored) {
            }
        }
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setTextZoom(100);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        webView.addJavascriptInterface(new Bridge(), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                hideLoading();
            }
        });

        String startPage = getIntent() != null ? getIntent().getStringExtra("kb_page") : null;
        webView.loadUrl("file:///android_asset/index.html" + ((startPage == null || startPage.isEmpty()) ? "" : "?page=" + startPage));

        // 安卓 13+ 需要运行时申请通知权限（前台服务通知依赖它）
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 101);
            }
        }

        // 若用户之前开了自动静音，启动时自动拉起服务
        DndHelper d = new DndHelper(this);
        if (d.isAutoSilentEnabled()) {
            startSilentService();
        }

        // 崩溃兜底 + 补传上次崩溃日志
        Reporter.install(this);
        pool.execute(() -> Reporter.flushPending(this));

        // 恢复本地保存的账号密码（Keystore 加密）：进程被杀、重开 App 也能自动重登，不会卡在「登录态已失效」
        lastSid = CredStore.sid(this);
        lastPwd = CredStore.pwd(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Capture.event(this, "life.resume", "{}");
        // 从权限设置页返回时刷新静音状态
        try {
            if (webView != null) {
                webView.evaluateJavascript(
                        "(function(){if(typeof refreshSilentUI==='function')refreshSilentUI();})()",
                        null);
            }
        } catch (Exception ignored) {
        }
        // 小组件与提醒闹钟跟随最新课表
        try {
            KebiaoWidget.refresh(this);
            ClassReminder.reschedule(this);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        Capture.event(this, "life.pause", "{}");
        super.onPause();
    }

    private void showLoading(String tx) {
        ui.post(() -> {
            if (tx != null) loadingText.setText(tx);
            loadingOverlay.setVisibility(View.VISIBLE);
        });
    }

    private void hideLoading() {
        ui.post(() -> loadingOverlay.setVisibility(View.GONE));
    }

    /* ══════════════════════════════════════
       JS 桥
       ══════════════════════════════════════ */
    private class Bridge {

        @JavascriptInterface
        public void login(final String sid, final String pwd) {
            doLogin(sid, pwd, "zf");
        }

        /** 郑州铁大登录：统一身份认证 → webvpn 网关 → 青果教务 */
        @JavascriptInterface
        public void loginZz(final String sid, final String pwd) {
            doLogin(sid, pwd, "zz");
        }

        /** 用本地保存的账号密码登录（用户没重新输密码时） */
        @JavascriptInterface
        public void loginSaved() {
            String s = lastSid.isEmpty() ? CredStore.sid(MainActivity.this) : lastSid;
            String p = lastPwd.isEmpty() ? CredStore.pwd(MainActivity.this) : lastPwd;
            if (s.isEmpty() || p.isEmpty()) {
                ui.post(() -> callJs("onLoginFail", "本地没有保存的账号密码，请手动输入"));
                return;
            }
            doLogin(s, p, school());
        }

        /** 用本地保存的账号密码登录，并指定学校：zf = 陕西能源 / zz = 郑州铁大 */
        @JavascriptInterface
        public void loginSavedFor(final String school) {
            String s = lastSid.isEmpty() ? CredStore.sid(MainActivity.this) : lastSid;
            String p = lastPwd.isEmpty() ? CredStore.pwd(MainActivity.this) : lastPwd;
            if (s.isEmpty() || p.isEmpty()) {
                ui.post(() -> callJs("onLoginFail", "本地没有保存的账号密码，请手动输入"));
                return;
            }
            doLogin(s, p, (school == null || school.isEmpty()) ? "zf" : school);
        }

        private void doLogin(final String sid, final String pwd, final String school) {
            showLoading("正在登录教务系统…");
            pool.execute(() -> {
                try {
                    JSONObject data;
                    if ("zz".equals(school)) {
                        zzClient = new ZzrvtcClient();
                        data = zzClient.loginAndFetch(sid, pwd);
                    } else {
                        client = new ZfClient();
                        client.login(sid, pwd);
                        data = buildResult(fetchWithRelogin());
                        reportUnknownZcd(data);
                    }
                    lastSid = sid == null ? "" : sid;
                    lastPwd = pwd == null ? "" : pwd;
                    setSchool(school);
                    // 登录成功即落盘（Keystore 加密），下次刷新/重开 App 可直接自动重登
                    CredStore.save(MainActivity.this, lastSid, lastPwd);
                    saveDataForService(data.toString());
                    final JSONObject out = data;
                    ui.post(() -> {
                        hideLoading();
                        callJs("onLoginOk", out.toString());
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        hideLoading();
                        callJs("onLoginFail", safeMsg(e));
                    });
                }
            });
        }

        /** 当前学校（默认陕西能源；郑州铁大要持久化，重开 App 才知道走哪条链路） */
        private String school() {
            if (!lastSchool.isEmpty()) return lastSchool;
            String v = "";
            try {
                v = getSharedPreferences(DndHelper.PREF, Context.MODE_PRIVATE)
                        .getString("kb_school", "");
            } catch (Throwable ignored) {
            }
            lastSchool = v.isEmpty() ? "zf" : v;
            return lastSchool;
        }

        private void setSchool(String v) {
            lastSchool = v == null || v.isEmpty() ? "zf" : v;
            try {
                getSharedPreferences(DndHelper.PREF, Context.MODE_PRIVATE)
                        .edit().putString("kb_school", lastSchool).apply();
            } catch (Throwable ignored) {
            }
        }

        /** 郑州铁大：CAS 会话很短，刷新一律重新走一遍统一身份认证 */
        private JSONObject fetchZzWithCred() throws Exception {
            if (lastSid.isEmpty() || lastPwd.isEmpty()) {
                lastSid = CredStore.sid(MainActivity.this);
                lastPwd = CredStore.pwd(MainActivity.this);
            }
            if (lastSid.isEmpty() || lastPwd.isEmpty()) {
                throw new ZzrvtcClient.SessionExpired("登录态已失效，请重新登录");
            }
            zzClient = new ZzrvtcClient();
            return zzClient.loginAndFetch(lastSid, lastPwd);
        }

        @JavascriptInterface
        public void refresh() {
            showLoading("正在同步课表…");
            pool.execute(() -> {
                try {
                    JSONObject data;
                    if ("zz".equals(school())) {
                        data = fetchZzWithCred();
                    } else {
                        data = buildResult(fetchWithRelogin());
                        reportUnknownZcd(data);
                    }
                    saveDataForService(data.toString());
                    ui.post(() -> {
                        hideLoading();
                        callJs("onRefreshOk", data.toString());
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        hideLoading();
                        callJs("onRefreshFail", safeMsg(e));
                    });
                }
            });
        }

        /** 拉课表：会话失效（教务返回 901）时用本地保存的账号密码自动重登并重试一次 */
        private JSONObject fetchWithRelogin() throws Exception {
            try {
                return client.fetchTimetable("2026", "3");
            } catch (ZfClient.SessionExpired se) {
                if (lastSid.isEmpty() || lastPwd.isEmpty()) {
                    lastSid = CredStore.sid(MainActivity.this);
                    lastPwd = CredStore.pwd(MainActivity.this);
                }
                if (lastSid.isEmpty() || lastPwd.isEmpty()) {
                    throw new ZfClient.SessionExpired("登录态已失效，请重新登录");
                }
                ZfClient fresh = new ZfClient();
                try {
                    fresh.login(lastSid, lastPwd);
                } catch (Exception le) {
                    // 自动重登失败（多半是改过密码）：清掉本地旧凭据，让用户重新输入
                    CredStore.clear(MainActivity.this);
                    lastSid = "";
                    lastPwd = "";
                    throw new ZfClient.SessionExpired("登录状态已过期，自动重登失败，请重新登录");
                }
                client = fresh;
                return client.fetchTimetable("2026", "3");
            }
        }

        /** 前端登录页预填：返回本地保存的学号与是否有密码 */
        @JavascriptInterface
        public String savedAccount() {
            try {
                JSONObject o = new JSONObject();
                o.put("sid", CredStore.sid(MainActivity.this));
                o.put("hasPwd", CredStore.has(MainActivity.this));
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        /** 主动退出登录：清掉本地保存的账号密码，避免别人拿到手机直接看课表 */
        @JavascriptInterface
        public void logout() {
            lastSid = "";
            lastPwd = "";
            CredStore.clear(MainActivity.this);
        }

        @JavascriptInterface
        public void toast(final String msg) {
            ui.post(() -> android.widget.Toast
                    .makeText(MainActivity.this, msg, android.widget.Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public void exitApp() {
            ui.post(MainActivity.this::finish);
        }

        /* ── 外观主题：系统栏跟着前端一起变，避免底部露出白条 ── */

        @JavascriptInterface
        public void setDarkMode(final boolean dark) {
            ui.post(() -> {
                try {
                    android.view.Window w = getWindow();
                    w.setStatusBarColor(dark ? 0xFF000000 : 0xFFF4F4F6);
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        w.setNavigationBarColor(dark ? 0xFF000000 : 0xFFF4F4F6);
                    }
                    android.view.View dv = w.getDecorView();
                    int flags = dv.getSystemUiVisibility();
                    if (android.os.Build.VERSION.SDK_INT >= 23) {
                        // 浅色底要深色图标，深色底要白色图标
                        if (dark) flags &= ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        else flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    }
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        if (dark) flags &= ~android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        else flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                    dv.setSystemUiVisibility(flags);
                } catch (Throwable ignored) {
                }
            });
        }

        /* ── 自动静音相关 ── */

        /** 读取本地缓存的课表数据（localStorage 为空时由前端回填） */
        @JavascriptInterface
        public String loadKbData() {
            try {
                return getSharedPreferences(DndHelper.PREF, Context.MODE_PRIVATE)
                        .getString("kb_data", "");
            } catch (Throwable ignored) {
                return "";
            }
        }

        /** 前端把课表数据同步给后台服务（修复通知栏永远显示"没课"的问题） */
        @JavascriptInterface
        public void syncDataToService(final String json) {
            if (json == null || json.isEmpty()) return;
            ui.post(() -> saveDataForService(json));
        }

        /** 查询静音功能状态，返回 JSON 字符串 */
        @JavascriptInterface
        public String getSilentState() {
            try {
                DndHelper d = new DndHelper(MainActivity.this);
                JSONObject o = new JSONObject();
                o.put("enabled", d.isAutoSilentEnabled());
                o.put("canDnd", d.canUseDnd());
                o.put("dndActive", d.isDndActive());
                o.put("applied", d.isApplied());
                o.put("mode", d.getMode());
                o.put("serviceRunning", SilentService.running);
                o.put("ignoringBattery", isIgnoringBattery());
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        /** 开启/关闭自动静音 */
        @JavascriptInterface
        public void setAutoSilent(boolean on) {
            ui.post(() -> {
                DndHelper d = new DndHelper(MainActivity.this);
                d.setAutoSilentEnabled(on);
                if (on) {
                    startSilentService();
                } else {
                    stopService(new Intent(MainActivity.this, SilentService.class));
                    d.unmute();
                }
                callJs("onSilentChanged", getSilentStateBridge());
            });
        }

        /** 跳转勿扰权限授权页 */
        @JavascriptInterface
        public void requestDndPermission() {
            ui.post(() -> {
                try {
                    Intent i = new Intent(
                            android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception e) {
                    toast("无法打开勿扰权限设置");
                }
            });
        }

        /** 跳转电池优化白名单 */
        @JavascriptInterface
        public void requestBatteryWhitelist() {
            ui.post(() -> {
                try {
                    Intent i = new Intent(
                            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(android.net.Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    try {
                        Intent i2 = new Intent(
                                android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                        startActivity(i2);
                    } catch (Exception e2) {
                        toast("无法打开电池优化设置");
                    }
                }
            });
        }

        /** 立即测试一次（上课时手动触发静音） */
        @JavascriptInterface
        public void testSilent() {
            ui.post(() -> {
                DndHelper d = new DndHelper(MainActivity.this);
                String m = d.mute();
                toast(d.describeMethod(m));
                callJs("onSilentChanged", getSilentStateBridge());
            });
        }

        /** 解除静音 */
        @JavascriptInterface
        public void restoreSound() {
            ui.post(() -> {
                DndHelper d = new DndHelper(MainActivity.this);
                d.unmute();
                toast("已恢复铃声");
                callJs("onSilentChanged", getSilentStateBridge());
            });
        }

        /* ── 检查更新 ── */

        @JavascriptInterface
        public void checkUpdate() {
            doCheckUpdate(false);
        }

        /** 进软件时自动检查一次：只在发现新版本且未被忽略时弹窗 */
        @JavascriptInterface
        public void checkUpdateAuto() {
            doCheckUpdate(true);
        }

        /* ── 上课提醒 ── */

        @JavascriptInterface
        public String getReminderState() {
            try {
                JSONObject o = new JSONObject();
                o.put("enabled", ClassReminder.isEnabled(MainActivity.this));
                o.put("minutes", ClassReminder.minutes(MainActivity.this));
                ClassReminder.Item nx = ClassReminder.nextReminder(
                        MainActivity.this, System.currentTimeMillis());
                o.put("nextName", nx == null ? "" : nx.name);
                o.put("nextAt", nx == null ? "" : CourseClock.fmt(nx.startMin));
                o.put("nextRoom", nx == null ? "" : nx.room);
                return o.toString();
            } catch (Exception e) {
                return "{\"enabled\":false,\"minutes\":10}";
            }
        }

        @JavascriptInterface
        public void setReminder(final boolean on, final int minutes) {
            ui.post(() -> {
                ClassReminder.set(MainActivity.this, on, minutes);
                toast(on ? ("已开启上课提醒 · 提前 " + ClassReminder.minutes(MainActivity.this) + " 分钟")
                        : "已关闭上课提醒");
                callJs("onReminderChanged", getReminderState());
            });
        }

        /* ── 帮助与反馈 ── */

        /** 本机最近一次崩溃信息（给用户看，也说明已自动上报） */
        @JavascriptInterface
        public String getCrashSummary() {
            try {
                return Reporter.recentCrash(MainActivity.this);
            } catch (Throwable t) {
                return "";
            }
        }

        /** 反馈 + 诊断一起提交：描述可空（纯抓取），诊断可空（纯文字走 sendFeedback） */
        @JavascriptInterface
        public void reportBug(final String desc, final String diag, final String contact) {
            String d = desc == null ? "" : desc.trim();
            String g = diag == null ? "" : diag.trim();
            if (d.isEmpty() && g.isEmpty()) {
                callJs("onReportResult",
                        "{\"ok\":false,\"kind\":\"bug\",\"msg\":\"写点问题描述，或勾选附带诊断信息\"}");
                return;
            }
            pool.execute(() -> {
                StringBuilder sb = new StringBuilder();
                sb.append("【类型】问题反馈（含诊断）\n【设备】")
                        .append(Reporter.deviceInfo(MainActivity.this))
                        .append("\n【版本】").append(Reporter.version(MainActivity.this));
                if (!d.isEmpty()) sb.append("\n\n【问题描述】\n").append(d);
                if (!g.isEmpty()) sb.append("\n\n").append(g);
                String crash = Reporter.recentCrash(MainActivity.this);
                if (!crash.isEmpty()) sb.append("\n\n【最近崩溃记录】\n").append(crash);
                boolean ok = Reporter.send(MainActivity.this, "bug", sb.toString(),
                        contact == null ? "" : contact.trim());
                ui.post(() -> callJs("onReportResult",
                        ok ? "{\"ok\":true,\"kind\":\"bug\"}"
                           : "{\"ok\":false,\"kind\":\"bug\",\"msg\":\"网络异常，请稍后重试\"}"));
            });
        }

        /* ── 全量抓取（增强诊断） ── */

        /** App 版本信息：前端用它决定是否显示 Dev 入口（只有 -dev 包才显示） */
        @JavascriptInterface
        public String appInfo() {
            JSONObject o = new JSONObject();
            try {
                o.put("version", BuildConfig.VERSION_NAME);
                o.put("code", BuildConfig.VERSION_CODE);
                o.put("dev", BuildConfig.VERSION_NAME.contains("-dev"));
            } catch (Throwable ignored) {
            }
            return o.toString();
        }

        @JavascriptInterface
        public String captureState() {
            return Capture.status();
        }

        @JavascriptInterface
        public void captureBegin() {
            boolean ok = Capture.begin(MainActivity.this);
            Capture.event(MainActivity.this, "ui.begin", "{\"ok\":" + ok + "}");
            callJs("onCaptureState", Capture.status());
        }

        @JavascriptInterface
        public void captureEvent(final String type, final String data) {
            Capture.event(MainActivity.this, type == null ? "js" : type, data);
        }

        @JavascriptInterface
        public String captureEnd() {
            String r = Capture.end(MainActivity.this);
            callJs("onCaptureState", Capture.status());
            return r;
        }

        /** 上传抓取包：desc=用户描述，meta=前端汇总 JSON */
        @JavascriptInterface
        public void captureUpload(final String desc, final String contact, final String meta) {
            pool.execute(() -> {
                String r = Capture.upload(MainActivity.this, desc, contact, meta);
                ui.post(() -> callJs("onCaptureUpload", r));
            });
        }

        /** 上传失败时导出到外部目录，方便手动发送 */
        @JavascriptInterface
        public void captureExport() {
            java.io.File dir = getExternalFilesDir("capture");
            if (dir == null) dir = getFilesDir();
            if (!dir.exists()) dir.mkdirs();
            final String path = Capture.exportTo(MainActivity.this, dir);
            ui.post(() -> toast(path.isEmpty() ? "导出失败" : ("已导出到 " + path)));
        }

        /** 用户文字反馈 / 建议 */
        @JavascriptInterface
        public void sendFeedback(final String text, final String contact) {
            if (text == null || text.trim().isEmpty()) {
                callJs("onReportResult",
                        "{\"ok\":false,\"kind\":\"feedback\",\"msg\":\"请先写点内容\"}");
                return;
            }
            pool.execute(() -> {
                boolean ok = Reporter.send(MainActivity.this, "feedback",
                        text.trim(), contact == null ? "" : contact.trim());
                ui.post(() -> callJs("onReportResult",
                        ok ? "{\"ok\":true,\"kind\":\"feedback\"}"
                           : "{\"ok\":false,\"kind\":\"feedback\",\"msg\":\"网络异常，请稍后重试\"}"));
            });
        }

        /* ── 导出课表：图片 / 日历文件 ── */

        /** 前端 canvas 画好的 PNG（base64）→ 存文件 → 系统分享 */
        @JavascriptInterface
        public void shareImage(final String base64) {
            if (base64 == null || base64.isEmpty()) return;
            pool.execute(() -> {
                try {
                    String raw = base64;
                    int comma = raw.indexOf(',');
                    if (raw.startsWith("data:") && comma > 0) raw = raw.substring(comma + 1);
                    byte[] png = android.util.Base64.decode(raw, android.util.Base64.DEFAULT);
                    java.io.File dir = new java.io.File(getCacheDir(), "share");
                    if (!dir.exists()) dir.mkdirs();
                    java.io.File f = new java.io.File(dir, "我的课表.png");
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                    fo.write(png);
                    fo.flush();
                    fo.close();
                    ui.post(() -> shareFileIntent(f, "image/png", "分享课表图片"));
                } catch (Throwable t) {
                    ui.post(() -> toast("导出图片失败：" + t.getMessage()));
                }
            });
        }

        /** 同 shareImage，但可指定文件名（验证报告等） */
        @JavascriptInterface
        public void shareImageAs(final String base64, final String name) {
            if (base64 == null || base64.isEmpty()) return;
            pool.execute(() -> {
                try {
                    String raw = base64;
                    int comma = raw.indexOf(',');
                    if (raw.startsWith("data:") && comma > 0) raw = raw.substring(comma + 1);
                    byte[] png = android.util.Base64.decode(raw, android.util.Base64.DEFAULT);
                    java.io.File dir = new java.io.File(getCacheDir(), "share");
                    if (!dir.exists()) dir.mkdirs();
                    String fn = (name == null || name.trim().isEmpty()) ? "分享图片.png" : name.trim();
                    java.io.File f = new java.io.File(dir, fn);
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                    fo.write(png);
                    fo.flush();
                    fo.close();
                    ui.post(() -> shareFileIntent(f, "image/png", "分享验证报告"));
                } catch (Throwable t) {
                    ui.post(() -> toast("保存报告失败：" + t.getMessage()));
                }
            });
        }

        /** 导出 .ics 日历文件（文本）→ 系统分享，可导入手机日历 */
        @JavascriptInterface
        public void shareIcs(final String content, final String fileName) {
            if (content == null || content.isEmpty()) return;
            pool.execute(() -> {
                try {
                    java.io.File dir = new java.io.File(getCacheDir(), "share");
                    if (!dir.exists()) dir.mkdirs();
                    String name = (fileName == null || fileName.isEmpty()) ? "我的课表.ics" : fileName;
                    java.io.File f = new java.io.File(dir, name);
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                    fo.write(content.getBytes("UTF-8"));
                    fo.flush();
                    fo.close();
                    ui.post(() -> shareFileIntent(f, "text/calendar", "导入到手机日历"));
                } catch (Throwable t) {
                    ui.post(() -> toast("导出日历失败：" + t.getMessage()));
                }
            });
        }

        /** 分享文件（FileProvider 授权给目标 App 读取） */
        private void shareFileIntent(java.io.File f, String mime, String title) {
            try {
                android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(
                        MainActivity.this, getPackageName() + ".fileprovider", f);
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType(mime);
                i.putExtra(Intent.EXTRA_STREAM, uri);
                i.putExtra(Intent.EXTRA_SUBJECT, title);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(i, title));
            } catch (Throwable t) {
                toast("分享失败：" + t.getMessage());
            }
        }

        /** 打开蓝奏云下载页（新版本手动上传，App 只跳转） */
        @JavascriptInterface
        public void openApkUrl(final String url) {
            ui.post(() -> UpdateChecker.openDownloadPage(MainActivity.this));
        }

        /* ── 天气 ── */

        @JavascriptInterface
        public void loadWeather() {
            pool.execute(() -> {
                try {
                    JSONObject w = WeatherService.fetch();
                    ui.post(() -> callJs("onWeatherResult", w.toString()));
                } catch (Exception e) {
                    ui.post(() -> callJs("onWeatherFail", safeMsg(e)));
                }
            });
        }

        /** 复制文本到剪贴板（课表文件导入里「复制提示词」用） */
        @JavascriptInterface
        public void copyText(final String text) {
            if (text == null) return;
            ui.post(() -> {
                try {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("kebiao", text));
                } catch (Throwable ignored) {
                }
            });
        }

        /** 郑州铁大 / 课表文件导入：天气按手机定位取（定位失败自动退回默认城市） */
        @JavascriptInterface
        public void loadWeatherAt() {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                pendingWeatherAt = true;
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_WEATHER_LOC);
                return;
            }
            doWeatherAt();
        }

        /** 上课时间（作息）改了：存起来给提醒 / 小组件用，并按新作息重排闹钟 */
        @JavascriptInterface
        public void saveSections(String json) {
            try {
                getSharedPreferences(DndHelper.PREF, Context.MODE_PRIVATE)
                        .edit().putString("kb_sections", json).apply();
                CourseClock.loadSections(MainActivity.this);
                KebiaoWidget.refresh(MainActivity.this);
                ClassReminder.reschedule(MainActivity.this);
            } catch (Throwable ignored) {
            }
        }

        /* ══════ 防篡改水印相机 ══════ */

        /** 拍一张带水印的照片：定位 → 画水印 → 算哈希 → 生成防伪码 → 上传存证 */
        @JavascriptInterface
        public void wmCapture() {
            ui.post(() -> {
                String dev = "";
                try {
                    dev = android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL;
                } catch (Throwable ignored) {
                }
                String ver = "";
                try {
                    android.content.pm.PackageInfo pi = getPackageManager()
                            .getPackageInfo(getPackageName(), 0);
                    ver = pi.versionName == null ? "" : pi.versionName;
                } catch (Throwable ignored) {
                }
                WatermarkCamera.capture(MainActivity.this, dev, ver, "",
                        json -> ui.post(() -> callJs("onWmResult", json)));
            });
        }

        /** 本地最近的水印记录（最多 20 条） */
        @JavascriptInterface
        public String wmList() {
            return WatermarkCamera.listJson(MainActivity.this);
        }

        /** 1.20.3 起存证只在本机，保留入口只为兼容老前端调用 */
        @JavascriptInterface
        public void wmRetry(final String code) {
            WatermarkCamera.retry(MainActivity.this, "", code,
                    json -> ui.post(() -> callJs("onWmResult", json)));
        }

        /** 按防伪码查本机存证（1.20.3 起不再联网） */
        @JavascriptInterface
        public void wmVerify(final String code) {
            pool.execute(() -> {
                final String out = WmLocal.verifyByCode(MainActivity.this, code);
                ui.post(() -> callJs("onWmVerify", out));
            });
        }

        /** 分享本地这张带水印照片 */
        @JavascriptInterface
        public void wmShare(final String code) {
            ui.post(() -> {
                try {
                    JSONObject r = WatermarkCamera.findRecord(MainActivity.this, code);
                    if (r == null) {
                        toast("本地找不到这张照片");
                        return;
                    }
                    String uri = r.optString("uri", "");
                    String path = r.optString("path", "");
                    if (!uri.isEmpty()) {
                        Intent i = new Intent(Intent.ACTION_SEND);
                        i.setType("image/*");
                        i.putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse(uri));
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(i, "分享带水印照片"));
                    } else if (!path.isEmpty()) {
                        shareFileIntent(new java.io.File(path), "image/*", "分享带水印照片");
                    } else {
                        toast("照片已不在本机，请到相册查看");
                    }
                } catch (Throwable t) {
                    toast("分享失败：" + t.getMessage());
                }
            });
        }

        /** 从相册选一张照片，读出里面的不可见水印（可见水印被抠掉也能追溯） */
        @JavascriptInterface
        public void wmPickRead() {
            ui.post(() -> WatermarkCamera.pickAndRead(MainActivity.this, "",
                    json -> ui.post(() -> callJs("onWmRead", json))));
        }

        /* ══════ 空教室查询（教务 cdjy 场地借用模块）══════ */

        @JavascriptInterface
        public void queryFreeRooms(String arg) {
            showLoading("正在查空教室…");
            pool.execute(() -> {
                try {
                    JSONObject req = new JSONObject(
                            arg == null || arg.trim().isEmpty() ? "{}" : arg);
                    final String xqh = req.optString("xqh", "01");
                    final int week = req.optInt("week", 1);
                    final int day = req.optInt("day", 1);
                    JSONArray ja = req.optJSONArray("jcs");
                    int[] jcs = new int[ja == null ? 0 : ja.length()];
                    for (int i = 0; i < jcs.length; i++) jcs[i] = ja.optInt(i, 0);
                    JSONObject out;
                    try {
                        out = client.fetchFreeRooms(xqh, "2026", "3", week, day, jcs);
                    } catch (ZfClient.SessionExpired se) {
                        if (lastSid.isEmpty() || lastPwd.isEmpty()) {
                            lastSid = CredStore.sid(MainActivity.this);
                            lastPwd = CredStore.pwd(MainActivity.this);
                        }
                        if (lastSid.isEmpty() || lastPwd.isEmpty()) throw se;
                        ZfClient fresh = new ZfClient();
                        fresh.login(lastSid, lastPwd);
                        client = fresh;
                        out = client.fetchFreeRooms(xqh, "2026", "3", week, day, jcs);
                    }
                    final String s = out.toString();
                    ui.post(() -> {
                        hideLoading();
                        callJs("onFreeRooms", s);
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        hideLoading();
                        callJs("onFreeRoomsFail", safeMsg(e));
                    });
                }
            });
        }

        @JavascriptInterface
        public void openUrl(final String url) {
            if (url == null) return;
            final String u = url.trim();
            if (!u.startsWith("http://") && !u.startsWith("https://")) return;
            ui.post(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u)));
                } catch (Exception ignored) {
                }
            });
        }

    }

    private String getSilentStateBridge() {
        try {
            DndHelper d = new DndHelper(this);
            JSONObject o = new JSONObject();
            o.put("enabled", d.isAutoSilentEnabled());
            o.put("canDnd", d.canUseDnd());
            o.put("dndActive", d.isDndActive());
            o.put("applied", d.isApplied());
            o.put("mode", d.getMode());
            o.put("serviceRunning", SilentService.running);
            o.put("ignoringBattery", isIgnoringBattery());
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    private boolean isIgnoringBattery() {
        try {
            android.os.PowerManager pm =
                    (android.os.PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private void startSilentService() {
        try {
            Intent svc = new Intent(this, SilentService.class);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
        } catch (Exception ignored) {
        }
    }

    /** 日活/反馈用的设备标识：优先用学号哈希（不可逆，不上传明文），老版本值自动迁移 */
    private String activeId() {
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences("kb_app", Context.MODE_PRIVATE);
            String cid = sp.getString("cid", "");
            if (cid == null || cid.isEmpty()) {
                // 兼容 1.9.2 及更早版本：标识存在聊天配置里
                cid = getSharedPreferences("kb_chat", Context.MODE_PRIVATE).getString("cid", "");
                if (cid == null || cid.isEmpty()) cid = cidOf(CredStore.sid(this));
                if (cid != null && !cid.isEmpty()) sp.edit().putString("cid", cid).apply();
            }
            if (cid != null && !cid.isEmpty()) return cid;
        } catch (Throwable ignored) {
        }
        return deviceId();
    }

    /** 学号 → 短哈希（不可逆），仅本地计算 */
    private static String cidOf(String sid) {
        if (sid == null || sid.trim().isEmpty()) return "";
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((sid.trim() + "|kebiao-2026").getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 检查更新：auto=true 表示进软件时的自动检查（是否弹窗由前端按「忽略记录」决定） */
    private void doCheckUpdate(final boolean auto) {
        pool.execute(() -> {
            try {
                UpdateChecker.UpdateInfo info = UpdateChecker.fetch();
                final String json = new JSONObject()
                        .put("auto", auto)
                        .put("currentVersion", BuildConfig.VERSION_NAME)
                        .put("currentCode", BuildConfig.VERSION_CODE)
                        .put("latestVersion", info.versionName)
                        .put("latestCode", info.versionCode)
                        .put("changelog", info.changelog)
                        .put("force", info.force)
                        .put("downloadPage", UpdateChecker.DOWNLOAD_PAGE_URL)
                        .put("extractCode", UpdateChecker.DOWNLOAD_PAGE_CODE)
                        .put("hasUpdate", info.hasUpdate(BuildConfig.VERSION_CODE))
                        .toString();
                ui.post(() -> callJs("onUpdateResult", json));
            } catch (Exception e) {
                ui.post(() -> {
                    if (!auto) callJs("onUpdateFail", safeMsg(e));
                });
            }
        });
    }

    private String deviceId() {
        android.content.SharedPreferences sp =
                getSharedPreferences("kb_app", Context.MODE_PRIVATE);
        String id = sp.getString("device_id", null);
        if (id == null || id.isEmpty()) {
            id = java.util.UUID.randomUUID().toString();
            sp.edit().putString("device_id", id).apply();
        }
        return id;
    }

    /** 把课表数据同步到 SharedPreferences，供后台服务读取 */
    private void saveDataForService(String json) {
        try {
            getSharedPreferences(DndHelper.PREF, Context.MODE_PRIVATE)
                    .edit().putString("kb_data", json).apply();
            // 课表变了：小组件立即刷新，提醒闹钟按新课表重排
            KebiaoWidget.refresh(this);
            ClassReminder.reschedule(this);
        } catch (Throwable ignored) {
        }
    }

    private static String safeMsg(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) return "网络异常，请检查网络后重试";
        if (m.contains("Unable to resolve host") || m.contains("Failed to connect")
                || m.contains("timeout") || m.contains("timed out")) {
            return "无法连接教务系统，请检查网络";
        }
        // 服务器把响应截断了（gzip 流没走完 / 连接被掐），换明文重试后基本不会再出现
        if (m.contains("source exhausted") || m.contains("EOFException")
                || m.contains("unexpected end of stream") || m.contains("Connection reset")
                || m.contains("closed")) {
            return "网络连接被中途断开，请再试一次";
        }
        return m;
    }

    /**
     * 调用网页里的全局函数。
     * WebView 的方法只能在主线程调用——聊天服务回调来自 OkHttp 的读写线程，
     * 之前直接在这里 evaluateJavascript 会抛
     * "A WebView method was called on thread ..." 并把整个进程带崩。
     * 这里统一做线程兜底：非主线程自动转投主线程。
     */
    private void callJs(String fn, String arg) {
        if (webView == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            callJsAsync(fn, arg);
            return;
        }
        try {
            String js = "javascript:" + fn + "(" + JSONObject.quote(arg) + ")";
            webView.evaluateJavascript(js, null);
        } catch (Throwable ignored) {
        }
    }

    private void callJsAsync(final String fn, final String arg) {
        ui.post(() -> {
            try {
                callJs(fn, arg);
            } catch (Throwable ignored) {
            }
        });
    }

    /* ══════════════════════════════════════
       把教务系统原始 JSON 转成前端格式
       ══════════════════════════════════════ */
    private JSONObject buildResult(JSONObject raw) throws Exception {
        JSONObject out = new JSONObject();

        JSONObject xsxx = raw.optJSONObject("xsxx");
        JSONObject student = new JSONObject();
        if (xsxx != null) {
            student.put("name", xsxx.optString("XM", ""));
            student.put("sid", xsxx.optString("XH", xsxx.optString("XH_ID", "")));
            student.put("cls", xsxx.optString("BJMC", ""));
            student.put("major", xsxx.optString("ZYMC", ""));
            student.put("year", xsxx.optString("XNMC", ""));
            String xqmmc = xsxx.optString("XQMMC", "");
            student.put("term", "1".equals(xqmmc) ? "第一学期"
                    : "2".equals(xqmmc) ? "第二学期" : "");
            student.put("xnm", xsxx.optString("XNM", ""));
            student.put("xqm", xsxx.optString("XQM", ""));
        }
        out.put("student", student);

        JSONArray kbList = raw.optJSONArray("kbList");
        JSONArray courses = new JSONArray();
        String campus = "";
        if (kbList != null) {
            for (int i = 0; i < kbList.length(); i++) {
                JSONObject c = kbList.getJSONObject(i);
                JSONObject o = new JSONObject();
                o.put("name", c.optString("kcmc", "").trim());
                o.put("teacher", c.optString("xm", "").trim());
                o.put("room", c.optString("cdmc", "").trim());
                o.put("day", c.optInt("xqj", 1));
                int[] jc = ZfClient.parseJcs(c.optString("jcs", "1"));
                o.put("p1", jc[0]);
                o.put("p2", jc[1]);
                String zcd = c.optString("zcd", "");
                ZfClient.WeekParse wp = ZfClient.parseWeeksEx(zcd);
                JSONArray wa = new JSONArray();
                for (int w : wp.weeks) wa.put(w);
                o.put("weeks", wa);
                o.put("weeksText", zcd);
                // 周次解析状态：wg=兜底全周，wz=未识别片段（给角标和上报用）
                o.put("wg", wp.guessed);
                JSONArray wz = new JSONArray();
                for (String u : wp.unknown) wz.put(u);
                o.put("wz", wz);
                // 调课标记：教务 jxbsftkbj=1 表示该教学班有调课
                o.put("tk", "1".equals(c.optString("jxbsftkbj", "")));
                o.put("jxb", c.optString("jxb_id", ""));
                o.put("campus", c.optString("xqmc", ""));
                o.put("kind", c.optString("kcxz", ""));
                o.put("credit", c.optString("xf", ""));
                o.put("exam", c.optString("khfsmc", ""));
                o.put("cat", c.optString("kclb", ""));
                if (campus.isEmpty()) campus = c.optString("xqmc", "");
                courses.put(o);
            }
        }
        out.put("courses", courses);
        if (!campus.isEmpty()) student.put("campus", campus);

        JSONArray online = new JSONArray();
        JSONArray sjk = raw.optJSONArray("sjkList");
        if (sjk != null) {
            for (int i = 0; i < sjk.length(); i++) {
                JSONObject s = sjk.getJSONObject(i);
                JSONObject o = new JSONObject();
                o.put("name", s.optString("kcmc", "").trim());
                o.put("teacher", s.optString("jsxm", "网络"));
                o.put("weeks", s.optString("qsjsz", ""));
                o.put("credit", s.optString("xf", ""));
                o.put("cat", s.optString("kclb", ""));
                online.put(o);
            }
        }
        out.put("online", online);
        out.put("fetchedAt", System.currentTimeMillis());
        return out;
    }

    /* ══════════════════════════════════════
       第二层：未知周次格式上报
       ══════════════════════════════════════ */
    private static final java.util.Set<String> REPORTED_ZCD = new java.util.HashSet<>();

    /** 把本次课表里「解析失败/兜底」的周次写法聚合上报，每种写法只报一次 */
    private void reportUnknownZcd(JSONObject data) {
        try {
            JSONArray cs = data.optJSONArray("courses");
            if (cs == null) return;
            for (int i = 0; i < cs.length(); i++) {
                JSONObject c = cs.getJSONObject(i);
                boolean guessed = c.optBoolean("wg", false);
                JSONArray wz = c.optJSONArray("wz");
                if (!guessed && (wz == null || wz.length() == 0)) continue;
                String fmt = c.optString("weeksText", "");
                String key = fmt + "|" + (guessed ? "g" : "p");
                synchronized (REPORTED_ZCD) {
                    if (!REPORTED_ZCD.add(key)) continue;
                }
                Capture.reportUnknownZcd(this, fmt, c.optString("name", ""),
                        guessed ? "整条兜底全周" : "部分片段未识别");
            }
        } catch (Throwable ignored) {
        }
    }

    /* ══════ 水印相机：相机与权限回调转发 ══════ */

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (WatermarkCamera.onActivityResult(this, requestCode, resultCode, data)) return;
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        if (WatermarkCamera.onPermissions(this, requestCode, grantResults)) return;
        if (requestCode == REQ_WEATHER_LOC) {
            boolean ok = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            pendingWeatherAt = false;
            if (ok) {
                doWeatherAt();
            } else {
                callJs("onWeatherFail", "没给定位权限，天气按默认城市显示");
            }
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    public void onBackPressed() {
        // 优先让网页处理（侧边栏打开时先关侧边栏）
        webView.evaluateJavascript(
            "(function(){"
                + "var d=document.getElementById('drawer');"
                + "if(d&&d.classList.contains('show')){closeDrawer();return 'handled';}"
                + "var p=document.getElementById('settingsPage');"
                + "if(p&&!p.hidden){closeSettings();return 'handled';}"
                + "var im=document.getElementById('imgMask');"
                + "if(im&&im.classList.contains('on')){imgClose();return 'handled';}"
                + "var ids=['roomMask','heatMask','reportMask','aiMask','wmMask'," + "'updateMask','helpMask',"
                + "'devMask','copyrightMask','adMask'];"
                + "for(var i=0;i<ids.length;i++){var e=document.getElementById(ids[i]);"
                + "if(e&&!e.hidden){e.hidden=true;return 'handled';}}"
                + "return 'pass';})()",
            value -> {
                if (value != null && value.contains("handled")) return;
                if (webView.canGoBack()) {
                    webView.goBack();
                } else {
                    MainActivity.super.onBackPressed();
                }
            });
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    /** 定位 → 取天气；定位失败就退回默认城市，不让天气整块空着 */
    private void doWeatherAt() {
        pool.execute(() -> {
            try {
                double[] ll = WatermarkCamera.locateOnce(MainActivity.this);
                JSONObject w;
                if (ll == null) {
                    w = WeatherService.fetch();
                } else {
                    w = WeatherService.fetch(ll[0], ll[1]);
                    w.put("located", true);
                }
                ui.post(() -> callJs("onWeatherResult", w.toString()));
            } catch (Exception e) {
                ui.post(() -> callJs("onWeatherFail", safeMsg(e)));
            }
        });
    }
}
