package com.techgenius.tvoslauncher.present;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.techgenius.tvoslauncher.MainActivity;
import com.techgenius.tvoslauncher.PowerService;

/**
 * Starts the launcher (or presentation mode) as early as possible when the TV boots up.
 * Supports Direct Boot (LOCKED_BOOT_COMPLETED) and multi-stage foreground re-assertion
 * for Chinese OEM TVs where the stock launcher cannot be disabled and launches at startup.
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String PREF_BOOT = "boot_prefs";
    private static final String KEY_LAUNCH_ON_BOOT = "launch_on_boot";
    private static final java.util.concurrent.atomic.AtomicBoolean BOOT_TRIGGERED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static SharedPreferences getDeviceBootPrefs(Context c) {
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                Context dpCtx = c.createDeviceProtectedStorageContext();
                return dpCtx.getSharedPreferences(PREF_BOOT, Context.MODE_PRIVATE);
            } catch (Throwable ignored) {
            }
        }
        return c.getSharedPreferences(PREF_BOOT, Context.MODE_PRIVATE);
    }

    public static boolean isLaunchOnBootEnabled(Context c) {
        if (c == null) return false;
        try {
            SharedPreferences dp = getDeviceBootPrefs(c);
            if (dp.contains(KEY_LAUNCH_ON_BOOT)) {
                return dp.getBoolean(KEY_LAUNCH_ON_BOOT, false);
            }
        } catch (Throwable ignored) {
        }
        try {
            boolean val = c.getSharedPreferences(PREF_BOOT, Context.MODE_PRIVATE)
                    .getBoolean(KEY_LAUNCH_ON_BOOT, false);
            if (val) {
                getDeviceBootPrefs(c).edit().putBoolean(KEY_LAUNCH_ON_BOOT, true).apply();
            }
            return val;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setLaunchOnBootEnabled(Context c, boolean enabled) {
        if (c == null) return;
        try {
            c.getSharedPreferences(PREF_BOOT, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_LAUNCH_ON_BOOT, enabled)
                    .apply();
        } catch (Throwable ignored) {
        }
        try {
            getDeviceBootPrefs(c)
                    .edit()
                    .putBoolean(KEY_LAUNCH_ON_BOOT, enabled)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    public static void launchHomeImmediately(Context context) {
        if (context == null) return;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return;
        } catch (Throwable ignored) {
        }
        try {
            Context launchCtx = com.techgenius.tvoslauncher.PowerService.getActiveContextOr(context);
            Intent i = new Intent(launchCtx, MainActivity.class);
            i.setAction(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            launchCtx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    public static void triggerFastBootSequenceIfNeeded(Context context) {
        triggerFastBootSequenceIfNeeded(context, false);
    }

    public static void triggerFastBootSequenceIfNeeded(Context context, boolean force) {
        if (context == null || (!force && !isLaunchOnBootEnabled(context))) return;
        // Chỉ chạy chuỗi giành foreground MỘT lần mỗi tiến trình: LOCKED_BOOT/BOOT/USER_UNLOCKED/USER_PRESENT
        // cùng tới trong 150 s đầu sẽ không còn kéo người dùng về Home nhiều lần.
        // Chưa mở khóa (LOCKED_BOOT) thì MainActivity chưa chạy được: không tiêu mất lượt duy nhất,
        // để BOOT_COMPLETED / USER_UNLOCKED / PowerService gọi lại sau.
        if (Build.VERSION.SDK_INT >= 24) {
            android.os.UserManager um = (android.os.UserManager) context.getSystemService(Context.USER_SERVICE);
            if (um != null && !um.isUserUnlocked()) return;
        }
        if (!BOOT_TRIGGERED.compareAndSet(false, true)) return;
        final Context appCtx = context.getApplicationContext();
        launchHomeImmediately(appCtx);
        Handler h = new Handler(Looper.getMainLooper());
        // Multi-stage rapid re-assertion so if an OEM/Chinese TV stock launcher starts slightly later
        // during boot, tvOS Launcher immediately takes the foreground on top of it with zero 5s delay.
        long[] delays = {80L, 250L, 550L, 1000L, 1600L, 2500L, 3800L, 5200L};
        for (long d : delays) {
            h.postDelayed(() -> {
                if (MainActivity.activeInstance == null || !MainActivity.activeInstance.resumed) {
                    launchHomeImmediately(appCtx);
                }
            }, d);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        final String action = intent.getAction();
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        // Không làm việc nặng (SharedPreferences, SQLite, ServerSocket, ADB repair) trên main thread.
        final PendingResult pr = goAsync();
        Thread t = new Thread(() -> {
            try {
                handle(app, action);
            } catch (Throwable ignored) {
            } finally {
                try { if (pr != null) pr.finish(); } catch (Throwable ignored) { }
            }
        }, "boot-recv");
        t.start();
    }

    private static void handle(Context context, String a) {
        boolean isBootEvent = Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a)
                || Intent.ACTION_BOOT_COMPLETED.equals(a)
                || "android.intent.action.QUICKBOOT_POWERON".equals(a)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(a)
                || (Intent.ACTION_USER_UNLOCKED.equals(a) && SystemClock.elapsedRealtime() < 150_000L)
                || (Intent.ACTION_USER_PRESENT.equals(a) && SystemClock.elapsedRealtime() < 150_000L);

        if (!isBootEvent && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            return;
        }
        boolean forceHome = PowerService.onBootOrPackageReplaced(
                context, Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a));
        if (isBootEvent) {
            try {
                if (Presenter.enabled(context) && Presenter.startOnBoot(context)) {
                    Presenter.open(context);
                    Presenter.ensureRunning(context);
                    return;
                }
            } catch (Throwable ignored) {
            }
            if (forceHome || isLaunchOnBootEnabled(context)) {
                triggerFastBootSequenceIfNeeded(context, forceHome);
            }
        }
        try {
            Presenter.ensureRunning(context);
        } catch (Throwable ignored) {
        }
    }
}
