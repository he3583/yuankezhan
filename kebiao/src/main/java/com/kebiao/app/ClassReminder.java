package com.kebiao.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * 上课提醒
 * ------------------------------------------------------------
 * 提前 N 分钟（默认 10）弹通知：课程名 + 教室 + 节次时间。
 * 用 AlarmManager 链式调度：一次只挂一个闹钟，响完再挂下一个，
 * 这样即使 App 没在前台、后台服务没跑，也能准时提醒。
 */
public class ClassReminder {

    public static final String PREF = "kb_remind";
    public static final String K_ENABLED = "enabled";
    public static final String K_MINUTES = "minutes";

    public static final String CHANNEL_ID = "kebiao_remind";
    public static final int NOTI_ID = 3001;
    public static final int REQ_ALARM = 4001;
    public static final int DEFAULT_MINUTES = 10;

    /** 一节课（某一天的具体一节） */
    public static class Item {
        public String name = "";
        public String room = "";
        public String teacher = "";
        public int p1 = 1, p2 = 1;
        public int startMin, endMin;
        public int day;          // 1=周一
        public long startMs;     // 这节课开始的绝对时间
        public int week;
    }

    /* ── 设置项 ── */

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context c) {
        return sp(c).getBoolean(K_ENABLED, false);
    }

    public static int minutes(Context c) {
        int m = sp(c).getInt(K_MINUTES, DEFAULT_MINUTES);
        if (m < 0) m = 0;
        if (m > 60) m = 60;
        return m;
    }

    /** 保存设置；开启时立刻重排闹钟，关闭时撤销 */
    public static void set(Context c, boolean enabled, int minutes) {
        if (minutes < 0) minutes = 0;
        if (minutes > 60) minutes = 60;
        sp(c).edit().putBoolean(K_ENABLED, enabled).putInt(K_MINUTES, minutes).apply();
        if (enabled) reschedule(c);
        else cancel(c);
    }

    /* ── 课表数据 ── */

    public static JSONObject data(Context c) {
        CourseClock.loadSections(c);
        try {
            String raw = c.getSharedPreferences(DndHelper.PREF, Context.MODE_PRIVATE)
                    .getString("kb_data", null);
            if (raw == null) return null;
            return new JSONObject(raw);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int weekOf(Calendar day) {
        Calendar a = Calendar.getInstance();
        a.set(2026, Calendar.OCTOBER, 26, 0, 0, 0);
        a.set(Calendar.MILLISECOND, 0);
        long diff = day.getTimeInMillis() - a.getTimeInMillis();
        int w = CourseClock.ANCHOR_WEEK + (int) Math.floor(diff / (7.0 * 24 * 3600 * 1000));
        return Math.max(1, Math.min(CourseClock.TOTAL_WEEKS, w));
    }

    /** 指定日期（offsetDays 天后）当天的全部课程，按开始时间排序 */
    public static List<Item> coursesOn(Context c, int offsetDays) {
        List<Item> out = new ArrayList<>();
        JSONObject data = data(c);
        if (data == null) return out;
        try {
            Calendar day = Calendar.getInstance();
            day.set(Calendar.HOUR_OF_DAY, 0);
            day.set(Calendar.MINUTE, 0);
            day.set(Calendar.SECOND, 0);
            day.set(Calendar.MILLISECOND, 0);
            day.add(Calendar.DAY_OF_MONTH, offsetDays);
            int week = weekOf(day);
            int dow = day.get(Calendar.DAY_OF_WEEK);
            dow = (dow == Calendar.SUNDAY) ? 7 : dow - 1;

            JSONArray courses = data.optJSONArray("courses");
            if (courses == null) return out;
            for (int i = 0; i < courses.length(); i++) {
                JSONObject o = courses.getJSONObject(i);
                if (o.optInt("day") != dow) continue;
                if (!weekHit(o, week)) continue;
                int p1 = o.optInt("p1", 1), p2 = o.optInt("p2", 1);
                if (p1 < 1 || p1 > 8 || p2 < p1) continue;
                p2 = Math.min(8, p2);
                Item it = new Item();
                it.name = o.optString("name", "");
                it.room = o.optString("room", "");
                it.teacher = o.optString("teacher", "");
                it.p1 = p1;
                it.p2 = p2;
                it.day = dow;
                it.week = week;
                it.startMin = CourseClock.SECTIONS[p1 - 1][0];
                it.endMin = CourseClock.SECTIONS[p2 - 1][1];
                Calendar s = (Calendar) day.clone();
                s.set(Calendar.HOUR_OF_DAY, it.startMin / 60);
                s.set(Calendar.MINUTE, it.startMin % 60);
                it.startMs = s.getTimeInMillis();
                out.add(it);
            }
        } catch (Throwable ignored) {
        }
        out.sort((x, y) -> Integer.compare(x.startMin, y.startMin));
        return out;
    }

    private static boolean weekHit(JSONObject course, int week) {
        JSONArray weeks = course.optJSONArray("weeks");
        if (weeks == null || weeks.length() == 0) return false;
        for (int k = 0; k < weeks.length(); k++) {
            if (weeks.optInt(k, -1) == week) return true;
        }
        return false;
    }

    /** 今天剩下的课 */
    public static List<Item> today(Context c) {
        return coursesOn(c, 0);
    }

    /** 正在上的课（没课返回 null） */
    public static Item current(Context c) {
        long now = System.currentTimeMillis();
        for (Item it : today(c)) {
            if (now >= it.startMs && now < it.startMs + (it.endMin - it.startMin) * 60_000L) {
                return it;
            }
        }
        return null;
    }

    /** 今天还没开始的下一节课 */
    public static Item next(Context c) {
        long now = System.currentTimeMillis();
        for (Item it : today(c)) {
            if (it.startMs > now) return it;
        }
        return null;
    }

    /** 下一次该响的提醒（跨到今天之后最多 7 天） */
    public static Item nextReminder(Context c, long nowMs) {
        int pre = minutes(c) * 60_000;
        for (int d = 0; d <= 7; d++) {
            for (Item it : coursesOn(c, d)) {
                long fireAt = it.startMs - pre;
                if (fireAt > nowMs + 3_000) return it;
            }
        }
        return null;
    }

    /* ── 闹钟 ── */

    public static void cancel(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(pending(c));
        } catch (Throwable ignored) {
        }
    }

    /** 重排下一个提醒闹钟（关掉开关就只撤销） */
    public static void reschedule(Context c) {
        try {
            cancel(c);
            if (!isEnabled(c)) return;
            Item it = nextReminder(c, System.currentTimeMillis());
            if (it == null) return;
            long fireAt = it.startMs - minutes(c) * 60_000L;
            if (fireAt < System.currentTimeMillis() + 1_000) fireAt = System.currentTimeMillis() + 1_000;

            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = pending(c);
            boolean exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pi);
            } else {
                // 没拿到精确闹钟权限：退化成允许待机唤醒的窗口闹钟
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pi);
            }
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent pending(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class);
        i.setAction(ReminderReceiver.ACTION_FIRE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, REQ_ALARM, i, flags);
    }
}
