package com.kebiao.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import org.json.JSONObject;

/**
 * 上课自动静音前台服务
 * ------------------------------------------------------------
 * 每分钟检查一次当前是否有课：
 *   有课  -> 静音（勿扰优先）
 *   无课  -> 恢复
 * 前台通知常驻，防止被系统回收。
 */
public class SilentService extends Service {

    public static final String CHANNEL_ID = "kebiao_silent";
    public static final int NOTI_ID = 1001;

    private static final long TICK_MS = 60_000L;

    private Handler handler;
    private Runnable tick;
    private DndHelper dnd;
    private NotificationManager nm;

    /** 外部查询：服务是否在跑 */
    public static boolean running = false;

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        dnd = new DndHelper(this);
        nm = getSystemService(NotificationManager.class);
        handler = new Handler(Looper.getMainLooper());
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTI_ID, buildNotification("正在监控课表", "等待上课…"));

        if (tick != null) handler.removeCallbacks(tick);
        tick = new Runnable() {
            @Override
            public void run() {
                check();
                handler.postDelayed(this, TICK_MS);
            }
        };
        handler.post(tick);

        return START_STICKY;
    }

    /* ══════════════════════════════════
       核心：检测 + 切换
       ══════════════════════════════════ */
    private void check() {
        try {
            // 用户关了总开关 -> 恢复并停服
            if (!dnd.isAutoSilentEnabled()) {
                dnd.unmute();
                stopSelf();
                return;
            }

            JSONObject data = loadData();

            // 课表数据缺失 -> 明确提示，而不是假装"今天没课"
            if (data == null) {
                updateNotification("等待课表数据", "请打开 App 登录或刷新一次课表");
                return;
            }

            String cls = CourseClock.currentClass(data);

            if (cls != null && !cls.isEmpty()) {
                if (!dnd.isApplied()) {
                    String method = dnd.mute();
                    String desc = dnd.describeMethod(method);
                    updateNotification("上课中 · " + cls, desc + " · 下课后自动恢复");
                } else {
                    updateNotification("上课中 · " + cls, "已静音 · 下课后自动恢复");
                }
            } else {
                if (dnd.isApplied()) {
                    dnd.unmute();
                    updateNotification("已恢复铃声", "当前没有课");
                } else {
                    int next = CourseClock.nextClassStart(data);
                    String sub = (next >= 0)
                            ? "下一节 " + CourseClock.fmt(next) + " 开始"
                            : "今天没有课了";
                    updateNotification("等待上课…", sub);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private JSONObject loadData() {
        CourseClock.loadSections(this);
        SharedPreferences sp = getSharedPreferences(DndHelper.PREF, Context.MODE_PRIVATE);
        String raw = sp.getString("kb_data", null);
        if (raw == null) return null;
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    /* ══════════════════════════════════
       通知
       ══════════════════════════════════ */
    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "课表自动静音", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("上课自动开启勿扰，下课后恢复");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String title, String text) {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        return b.setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_lock_silent_mode)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void updateNotification(String title, String text) {
        try {
            nm.notify(NOTI_ID, buildNotification(title, text));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        if (handler != null && tick != null) handler.removeCallbacks(tick);
        try {
            if (dnd != null) dnd.unmute();
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
