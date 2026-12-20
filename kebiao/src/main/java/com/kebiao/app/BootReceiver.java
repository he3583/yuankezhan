package com.kebiao.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 开机自启：按用户开关拉起「自动静音」服务，并重挂提醒/组件 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // 自动静音
        try {
            DndHelper dnd = new DndHelper(context);
            if (dnd.isAutoSilentEnabled()) {
                start(context, new Intent(context, SilentService.class));
            }
        } catch (Exception ignored) {
        }

        // 上课提醒闹钟（重启后闹钟会被清空，必须重挂）
        try {
            ClassReminder.reschedule(context);
        } catch (Throwable ignored) {
        }

        // 桌面小组件
        try {
            KebiaoWidget.refresh(context);
        } catch (Throwable ignored) {
        }
    }

    private void start(Context context, Intent svc) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(svc);
        } else {
            context.startService(svc);
        }
    }
}
