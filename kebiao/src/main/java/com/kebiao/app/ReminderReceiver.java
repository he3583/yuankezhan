package com.kebiao.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 上课提醒闹钟的接收器：响一次通知，然后把下一个闹钟挂上。
 */
public class ReminderReceiver extends BroadcastReceiver {

    public static final String ACTION_FIRE = "com.kebiao.app.REMINDER_FIRE";

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (!ClassReminder.isEnabled(context)) return;

            // 用「现在之后最近的一节课」来出通知，避免闹钟延迟后播报错课
            ClassReminder.Item it = null;
            long now = System.currentTimeMillis();
            for (int d = 0; d <= 1 && it == null; d++) {
                for (ClassReminder.Item x : ClassReminder.coursesOn(context, d)) {
                    long fireAt = x.startMs - ClassReminder.minutes(context) * 60_000L;
                    // 允许闹钟晚到（待机唤醒可能延迟），但不提醒未来还早的课
                    long late = now - fireAt;
                    if (late >= -60_000L && late <= 20 * 60_000L) {
                        it = x;
                        break;
                    }
                }
            }
            if (it != null) notify(context, it);
        } catch (Throwable ignored) {
        }
        // 链式调度下一个
        ClassReminder.reschedule(context);
        // 顺便刷一下桌面小组件（时间变了）
        KebiaoWidget.refresh(context);
    }

    private void notify(Context context, ClassReminder.Item it) {
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    ClassReminder.CHANNEL_ID, "上课提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("上课前提醒：课程、教室、时间");
            ch.setShowBadge(true);
            nm.createNotificationChannel(ch);
        }

        int pre = ClassReminder.minutes(context);
        String title = pre > 0
                ? (pre + " 分钟后上课 · " + it.name)
                : ("现在上课 · " + it.name);

        StringBuilder sb = new StringBuilder();
        sb.append("第").append(it.p1);
        if (it.p2 > it.p1) sb.append("-").append(it.p2);
        sb.append("节 ").append(CourseClock.fmt(it.startMin)).append("-")
                .append(CourseClock.fmt(it.endMin));
        if (it.room != null && !it.room.isEmpty()) sb.append(" · ").append(it.room);
        if (it.teacher != null && !it.teacher.isEmpty()) sb.append(" · ").append(it.teacher);

        Intent open = new Intent(context, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(context, 0, open, flags);

        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(context, ClassReminder.CHANNEL_ID)
                : new Notification.Builder(context);
        b.setContentTitle(title)
                .setContentText(sb.toString())
                .setStyle(new Notification.BigTextStyle().bigText(sb.toString()))
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setDefaults(Notification.DEFAULT_ALL);
        try {
            nm.notify(ClassReminder.NOTI_ID, b.build());
        } catch (Throwable ignored) {
        }
    }
}
