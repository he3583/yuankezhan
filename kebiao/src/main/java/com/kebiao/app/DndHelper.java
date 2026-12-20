package com.kebiao.app;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Build;

/**
 * 静音控制工具
 * -----------------------------------------------------------------
 * Android 不允许普通应用修改铃声/通知音量（只有系统/root 可以），
 * 所以主方案是「勿扰模式（DND）」，降级方案是「媒体音量静音」。
 */
public class DndHelper {

    public static final String PREF = "kebiao_prefs";
    public static final String KEY_AUTO_SILENT = "auto_silent";
    public static final String KEY_MODE = "silent_mode";      // dnd | media | off
    public static final String KEY_APPLIED = "silent_applied"; // 是否已静音（用于恢复）

    private final Context ctx;
    private final SharedPreferences sp;

    public DndHelper(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.sp = this.ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /* ══════════════════════════════════
       开关
       ══════════════════════════════════ */
    public boolean isAutoSilentEnabled() {
        return sp.getBoolean(KEY_AUTO_SILENT, false);
    }

    public void setAutoSilentEnabled(boolean on) {
        sp.edit().putBoolean(KEY_AUTO_SILENT, on).apply();
    }

    /** 静音模式：dnd=勿扰(默认) / media=媒体静音 / off=不静音 */
    public String getMode() {
        return sp.getString(KEY_MODE, "dnd");
    }

    public void setMode(String mode) {
        sp.edit().putString(KEY_MODE, mode).apply();
    }

    /* ══════════════════════════════════
       勿扰权限
       ══════════════════════════════════ */
    public boolean canUseDnd() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return false;
        return nm.isNotificationPolicyAccessGranted();
    }

    public boolean isDndActive() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return false;
        return nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL;
    }

    /* ══════════════════════════════════
       静音 / 恢复
       ══════════════════════════════════ */
    private static final int SAVED_MEDIA_VOLUME_KEY = 1;

    /**
     * 开启静音。返回实际使用的方式描述，失败返回 null。
     */
    public String mute() {
        if (isApplied()) return getAppliedMethod();

        // 优先勿扰
        if (canUseDnd() && !"media".equals(getMode())) {
            try {
                NotificationManager nm = ctx.getSystemService(NotificationManager.class);
                if (nm != null && !isDndActive()) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                    sp.edit().putBoolean(KEY_APPLIED, true)
                            .putString("applied_method", "dnd").apply();
                    return "dnd";
                } else if (nm != null) {
                    // 已经是勿扰，记录下来但不改回去
                    sp.edit().putBoolean(KEY_APPLIED, true)
                            .putString("applied_method", "dnd_preexisting").apply();
                    return "dnd_preexisting";
                }
            } catch (Exception ignored) {
            }
        }

        // 降级：媒体音量静音
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                sp.edit().putInt("saved_media_vol", cur).apply();
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
                sp.edit().putBoolean(KEY_APPLIED, true)
                        .putString("applied_method", "media").apply();
                return "media";
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** 解除静音 */
    public void unmute() {
        String method = sp.getString("applied_method", "");
        try {
            if ("dnd".equals(method)) {
                NotificationManager nm = ctx.getSystemService(NotificationManager.class);
                if (nm != null) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
                }
            } else if ("media".equals(method)) {
                int saved = sp.getInt("saved_media_vol", -1);
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null && saved >= 0) {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0);
                }
            }
            // dnd_preexisting：本来就是我们之外开的勿扰，不动它
        } catch (Exception ignored) {
        }
        sp.edit().putBoolean(KEY_APPLIED, false).remove("applied_method").apply();
    }

    public boolean isApplied() {
        return sp.getBoolean(KEY_APPLIED, false);
    }

    public String getAppliedMethod() {
        return sp.getString("applied_method", "");
    }

    /** 静音方式的中文描述 */
    public String describeMethod(String method) {
        if (method == null) return "静音失败";
        switch (method) {
            case "dnd": return "已开启勿扰";
            case "dnd_preexisting": return "已是勿扰状态";
            case "media": return "已静音媒体音量";
            default: return "已静音";
        }
    }
}
