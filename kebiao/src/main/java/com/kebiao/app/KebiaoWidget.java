package com.kebiao.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.RemoteViews;

import java.util.Calendar;
import java.util.List;

/**
 * 桌面小组件：第几周 / 正在上的课或下一节课 / 教室节次 / 今天还剩几节
 * ------------------------------------------------------------
 * 刷新时机：数据同步后、开机后、每次上课/下课时间点（精确闹钟链式调度）、
 * 以及系统允许的 30 分钟周期刷新。
 */
public class KebiaoWidget extends AppWidgetProvider {

    public static final String ACTION_TICK = "com.kebiao.app.WIDGET_TICK";
    private static final int REQ_TICK = 4101;

    private static final String[] DOW = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        updateAll(context);
        scheduleTick(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        try {
            if (intent != null && ACTION_TICK.equals(intent.getAction())) {
                updateAll(context);
                scheduleTick(context);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onEnabled(Context context) {
        updateAll(context);
        scheduleTick(context);
    }

    /* ══════════════════════════════════
       刷新
       ══════════════════════════════════ */

    /** 供其它组件调用：立即刷新所有小组件 */
    public static void refresh(Context context) {
        try {
            updateAll(context);
            scheduleTick(context);
        } catch (Throwable ignored) {
        }
    }

    private static void updateAll(Context context) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            ComponentName cn = new ComponentName(context, KebiaoWidget.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            if (ids == null || ids.length == 0) return;

            RemoteViews rv = build(context);

            Intent open = new Intent(context, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(context, 0, open, flags);
            /* 整块可点：根布局 + 每一个子视图都挂上，避免用户点到空白处没反应 */
            rv.setOnClickPendingIntent(R.id.wRoot, pi);
            rv.setOnClickPendingIntent(R.id.wMain, pi);
            rv.setOnClickPendingIntent(R.id.wTitle, pi);
            rv.setOnClickPendingIntent(R.id.wSub, pi);
            rv.setOnClickPendingIntent(R.id.wMore, pi);

            for (int id : ids) mgr.updateAppWidget(id, rv);
        } catch (Throwable t) {
            /* 以前静默吞掉，导致小组件空白时无从查起 */
            android.util.Log.e("KebiaoWidget", "updateAll failed", t);
        }
    }

    private static RemoteViews build(Context context) {
        RemoteViews rv = new RemoteViews(context.getPackageName(), R.layout.widget_kebiao);
        try {
            return buildInner(context, rv);
        } catch (Throwable t) {
            android.util.Log.e("KebiaoWidget", "build failed", t);
            /* 兜底：至少让用户能点开 App，而不是一片空白 */
            rv.setTextViewText(R.id.wTitle, "\u6253\u5f00 App \u67e5\u770b\u8bfe\u8868");
            rv.setTextViewText(R.id.wMain, "\u8bfe\u8868\u6570\u636e\u672a\u540c\u6b65");
            rv.setTextViewText(R.id.wSub, "\u70b9\u4e00\u4e0b\u8fdb\u5165\u5e94\u7528");
            rv.setTextViewText(R.id.wMore, "");
            return rv;
        }
    }

    private static RemoteViews buildInner(Context context, RemoteViews rv) {

        Calendar now = Calendar.getInstance();
        int dow = now.get(Calendar.DAY_OF_WEEK);
        dow = (dow == Calendar.SUNDAY) ? 7 : dow - 1;
        int week = CourseClock.currentWeek();

        rv.setTextViewText(R.id.wTitle,
                "第" + week + "周 · " + DOW[dow] + " · " + (now.get(Calendar.MONTH) + 1)
                        + "/" + now.get(Calendar.DAY_OF_MONTH));

        List<ClassReminder.Item> list = ClassReminder.today(context);
        ClassReminder.Item cur = ClassReminder.current(context);
        ClassReminder.Item next = ClassReminder.next(context);

        if (cur != null) {
            rv.setTextViewText(R.id.wMain, "上课中 · " + safe(cur.name));
            rv.setTextViewText(R.id.wSub, subOf(cur));
        } else if (next != null) {
            long mins = (next.startMs - System.currentTimeMillis()) / 60_000L;
            String pre = mins <= 0 ? "马上" : ("还有 " + (mins < 60 ? (mins + " 分钟")
                    : (mins / 60 + " 小时" + (mins % 60 > 0 ? (mins % 60) + " 分" : ""))));
            rv.setTextViewText(R.id.wMain,
                    "下节 " + CourseClock.fmt(next.startMin) + " · " + safe(next.name));
            rv.setTextViewText(R.id.wSub, pre + " · " + subOf(next));
        } else {
            rv.setTextViewText(R.id.wMain, "今天没有课了 🎉");
            rv.setTextViewText(R.id.wSub, list.isEmpty() ? "今天没课" : "今天的课都上完了");
        }

        // 今天还剩几节
        long nowMs = System.currentTimeMillis();
        int left = 0;
        for (ClassReminder.Item it : list) {
            if (it.startMs > nowMs) left++;
        }
        String more;
        if (list.isEmpty()) {
            more = "打开 App 查看本周课表";
        } else if (left > 0) {
            more = "今天还有 " + left + " 节";
        } else {
            more = "今天的课已全部结束";
        }
        rv.setTextViewText(R.id.wMore, more);
        return rv;
    }

    private static String safe(String s) {
        return (s == null || s.isEmpty()) ? "未命名课程" : s;
    }

    private static String subOf(ClassReminder.Item it) {
        StringBuilder sb = new StringBuilder();
        sb.append("第").append(it.p1);
        if (it.p2 > it.p1) sb.append("-").append(it.p2);
        sb.append("节");
        if (it.room != null && !it.room.isEmpty()) sb.append(" · ").append(it.room);
        return sb.toString();
    }

    /* ══════════════════════════════════
       时间点刷新（上课/下课/零点）
       ══════════════════════════════════ */

    /** 在下一个「上课开始 / 下课 / 零点」时刻刷新一次，然后由 onReceive 再挂下一个 */
    public static void scheduleTick(Context context) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = tickPending(context);
            am.cancel(pi);

            long now = System.currentTimeMillis();
            long best = nextMidnightMs(now);

            List<ClassReminder.Item> list = ClassReminder.today(context);
            for (ClassReminder.Item it : list) {
                long end = it.startMs + (it.endMin - it.startMin) * 60_000L;
                if (it.startMs > now + 2_000 && it.startMs < best) best = it.startMs;
                if (end > now + 2_000 && end < best) best = end;
            }

            boolean exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, best, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, best, pi);
            }
        } catch (Throwable ignored) {
        }
    }

    private static long nextMidnightMs(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.add(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 5);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static PendingIntent tickPending(Context context) {
        Intent i = new Intent(context, KebiaoWidget.class);
        i.setAction(ACTION_TICK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(context, REQ_TICK, i, flags);
    }
}
