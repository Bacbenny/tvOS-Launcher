package com.techgenius.tvoslauncher;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;

/**
 * Chế độ tiết kiệm bộ nhớ: Tự động / Bật / Tắt.
 * Tự động chỉ bật cho TV có RAM tổng khoảng 2 GB trở xuống (hoặc máy báo low-RAM).
 * TV RAM khỏe ở chế độ Tự động giữ nguyên mọi tính năng và hiệu ứng.
 */
final class MemoryMode {
    static final int AUTO = 0;
    static final int ON = 1;
    static final int OFF = 2;

    private static final String PREFS = "memory_mode";
    private static final String KEY_MODE = "mode";
    /** Các TV ghi "2 GB" thường báo khoảng 2,1 GB RAM tổng. */
    private static final long AUTO_THRESHOLD_BYTES = 2_200_000_000L;

    /** Giá trị đã tính sẵn để đọc nhanh, không cần Context (bộ đệm, trường khởi tạo...). */
    static volatile boolean low;
    private static volatile Boolean autoLowCache;

    private MemoryMode() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static int getMode(Context c) {
        if (c == null) return AUTO;
        try {
            int m = prefs(c).getInt(KEY_MODE, AUTO);
            return (m == ON || m == OFF) ? m : AUTO;
        } catch (Throwable t) {
            return AUTO;
        }
    }

    /** Chuyển vòng Tự động -> Bật -> Tắt. */
    static void cycle(Context c) {
        if (c == null) return;
        int next;
        switch (getMode(c)) {
            case AUTO: next = ON; break;
            case ON: next = OFF; break;
            default: next = AUTO; break;
        }
        try {
            prefs(c).edit().putInt(KEY_MODE, next).apply();
        } catch (Throwable ignored) {
        }
        refresh(c);
    }

    private static boolean autoLow(Context c) {
        Boolean cached = autoLowCache;
        if (cached != null) return cached;
        boolean v = false;
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                v = (mi.totalMem > 0 && mi.totalMem <= AUTO_THRESHOLD_BYTES) || am.isLowRamDevice();
            }
        } catch (Throwable ignored) {
        }
        autoLowCache = v;
        return v;
    }

    static boolean isLow(Context c) {
        int m = getMode(c);
        if (m == ON) return true;
        if (m == OFF) return false;
        return c != null && autoLow(c);
    }

    /** Tính lại cờ {@link #low} (gọi lúc khởi động và sau khi người dùng đổi chế độ). */
    static void refresh(Context c) {
        low = isLow(c);
    }

    static String label(Context c) {
        int m = getMode(c);
        if (m == ON) return I18n.resourceString(c, R.string.text_memory_mode_on);
        if (m == OFF) return I18n.resourceString(c, R.string.text_memory_mode_off);
        return I18n.resourceString(c, autoLow(c) ? R.string.text_memory_mode_auto_active
                : R.string.text_memory_mode_auto_inactive);
    }
}
