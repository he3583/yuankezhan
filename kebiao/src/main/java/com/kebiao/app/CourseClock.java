package com.kebiao.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * 课程时间判断工具
 * ------------------------------------------------------------
 * 依赖 index.html 写入 localStorage 的 kb_data（由 JS 桥同步到 SharedPreferences）
 */
public class CourseClock {

    /**
     * 作息时间：节次 -> {开始分钟, 结束分钟}
     * ------------------------------------------------------------
     * 每个学校作息不同，用户在「设置 → 上课时间」里自定义，
     * JS 桥 saveSections() 写入 SharedPreferences 的 kb_sections，
     * 这里由 loadSections(Context) 读回来覆盖。默认值是 14 节（含晚课）。
     */
    public static int[][] SECTIONS = defaultSections();

    private static int[][] defaultSections() {
        return new int[][]{
                {8 * 60, 8 * 60 + 45},        // 第1节 08:00-08:45
                {8 * 60 + 55, 9 * 60 + 40},   // 第2节 08:55-09:40
                {10 * 60, 10 * 60 + 45},      // 第3节 10:00-10:45
                {10 * 60 + 55, 11 * 60 + 40}, // 第4节 10:55-11:40
                {13 * 60 + 50, 14 * 60 + 35}, // 第5节 13:50-14:35
                {14 * 60 + 45, 15 * 60 + 30}, // 第6节 14:45-15:30
                {15 * 60 + 40, 16 * 60 + 25}, // 第7节 15:40-16:25
                {16 * 60 + 35, 17 * 60 + 20}, // 第8节 16:35-17:20
                {18 * 60 + 30, 19 * 60 + 15}, // 第9节 18:30-19:15
                {19 * 60 + 25, 20 * 60 + 10}, // 第10节 19:25-20:10
                {20 * 60 + 20, 21 * 60 + 5},  // 第11节 20:20-21:05
                {21 * 60 + 15, 22 * 60},      // 第12节 21:15-22:00
                {22 * 60 + 10, 22 * 60 + 55}, // 第13节 22:10-22:55
                {23 * 60 + 5, 23 * 60 + 50},  // 第14节 23:05-23:50
        };
    }

    /** 从 SharedPreferences 读用户自定义作息；任何异常都退回默认值 */
    public static void loadSections(Context ctx) {
        if (ctx == null) return;
        try {
            String raw = ctx.getSharedPreferences(DndHelper.PREF, Context.MODE_PRIVATE)
                    .getString("kb_sections", null);
            if (raw == null || raw.trim().isEmpty()) {
                SECTIONS = defaultSections();
                return;
            }
            JSONArray a = new JSONArray(raw);
            if (a.length() < 1) {
                SECTIONS = defaultSections();
                return;
            }
            int[][] arr = new int[a.length()][2];
            for (int i = 0; i < a.length(); i++) {
                JSONArray p = a.optJSONArray(i);
                if (p == null || p.length() < 2) {
                    SECTIONS = defaultSections();
                    return;
                }
                arr[i][0] = parseHM(p.optString(0, ""));
                arr[i][1] = parseHM(p.optString(1, ""));
                if (arr[i][0] < 0 || arr[i][1] < 0) {
                    SECTIONS = defaultSections();
                    return;
                }
            }
            SECTIONS = arr;
        } catch (Exception e) {
            SECTIONS = defaultSections();
        }
    }

    /** "08:00" -> 480；格式不对返回 -1 */
    private static int parseHM(String s) {
        try {
            String[] p = s.trim().split(":");
            if (p.length < 2) return -1;
            int h = Integer.parseInt(p[0].trim());
            int m = Integer.parseInt(p[1].trim());
            if (h < 0 || h > 23 || m < 0 || m > 59) return -1;
            return h * 60 + m;
        } catch (Exception e) {
            return -1;
        }
    }

    /** 锚点：第9教学周 周一 = 2026-10-26 */
    public static final int ANCHOR_WEEK = 9;
    public static final int TOTAL_WEEKS = 19;

    private static final long ANCHOR_MONDAY_MS = mondayOf2026_10_26();

    private static long mondayOf2026_10_26() {
        Calendar c = Calendar.getInstance();
        c.set(2026, Calendar.OCTOBER, 26, 0, 0, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** 当前第几教学周 */
    public static int currentWeek() {
        Calendar now = Calendar.getInstance();
        Calendar today = Calendar.getInstance();
        today.set(now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH),
                0, 0, 0);
        today.set(Calendar.MILLISECOND, 0);
        long diff = today.getTimeInMillis() - ANCHOR_MONDAY_MS;
        int w = ANCHOR_WEEK + (int) Math.floor(diff / (7.0 * 24 * 3600 * 1000));
        return Math.max(1, Math.min(TOTAL_WEEKS, w));
    }

    /** 今天是周几：1=周一 ... 7=周日 */
    public static int currentDayOfWeek() {
        int d = Calendar.getInstance().get(Calendar.DAY_OF_WEEK);
        return d == Calendar.SUNDAY ? 7 : d - 1;
    }

    /** 当前分钟数 */
    public static int currentMinuteOfDay() {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
    }

    /**
     * 查询此刻正在上的课
     * @return 课程名，无课返回 null
     */
    public static String currentClass(JSONObject data) {
        if (data == null) return null;
        try {
            JSONArray courses = data.optJSONArray("courses");
            if (courses == null) return null;
            int week = currentWeek();
            int dow = currentDayOfWeek();
            int nowMin = currentMinuteOfDay();

            for (int i = 0; i < courses.length(); i++) {
                JSONObject c = courses.getJSONObject(i);
                if (c.optInt("day") != dow) continue;

                // 周次过滤
                JSONArray weeks = c.optJSONArray("weeks");
                boolean weekHit = false;
                if (weeks != null) {
                    for (int k = 0; k < weeks.length(); k++) {
                        if (weeks.getInt(k) == week) { weekHit = true; break; }
                    }
                }
                if (!weekHit) continue;

                int p1 = c.optInt("p1", 1), p2 = c.optInt("p2", 1);
                if (p1 < 1 || p1 > SECTIONS.length || p2 > SECTIONS.length) continue;
                int start = SECTIONS[p1 - 1][0];
                int end = SECTIONS[p2 - 1][1];
                if (nowMin >= start && nowMin < end) {
                    return c.optString("name", "");
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** 下一节课的开始时间（分钟），无则返回 -1 */
    public static int nextClassStart(JSONObject data) {
        if (data == null) return -1;
        try {
            JSONArray courses = data.optJSONArray("courses");
            if (courses == null) return -1;
            int week = currentWeek();
            int dow = currentDayOfWeek();
            int nowMin = currentMinuteOfDay();
            int best = -1;

            for (int i = 0; i < courses.length(); i++) {
                JSONObject c = courses.getJSONObject(i);
                if (c.optInt("day") != dow) continue;
                JSONArray weeks = c.optJSONArray("weeks");
                boolean hit = false;
                if (weeks != null) {
                    for (int k = 0; k < weeks.length(); k++) {
                        if (weeks.getInt(k) == week) { hit = true; break; }
                    }
                }
                if (!hit) continue;
                int p1 = c.optInt("p1", 1);
                if (p1 < 1 || p1 > SECTIONS.length) continue;
                int start = SECTIONS[p1 - 1][0];
                if (start > nowMin && (best < 0 || start < best)) best = start;
            }
            return best;
        } catch (Exception ignored) {
        }
        return -1;
    }

    public static String fmt(int minutes) {
        return String.format("%02d:%02d", minutes / 60, minutes % 60);
    }
}
