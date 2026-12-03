package com.techgenius.tvoslauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import java.util.Locale;

/**
 * Xiaomi-only recovery for firmware that clears the launcher's Accessibility binding at boot.
 * Other TV brands retain their existing startup and Home-key behavior.
 */
public final class XiaomiHomeRecovery {
    private static final String TAG = "XiaomiHomeRecovery";
    private static final String PREFS_NAME = "xiaomi_home_recovery";
    private static final String KEY_LAST_ACCESSIBILITY_BIND_BOOT_COUNT =
            "last_accessibility_bind_boot_count";

    private XiaomiHomeRecovery() {
    }

    public static boolean isXiaomiDevice() {
        return isXiaomiFamilyValue(Build.MANUFACTURER)
                || isXiaomiFamilyValue(Build.BRAND);
    }

    private static boolean isXiaomiFamilyValue(String value) {
        if (value == null) return false;
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.contains("xiaomi")
                || normalized.contains("mitv")
                || normalized.contains("mi tv")
                || normalized.contains("redmi")
                || "mi".equals(normalized);
    }

    public static boolean shouldCaptureHomeKey(Context context) {
        if (context == null || !isXiaomiDevice()) return false;
        try {
            return context.getResources().getBoolean(R.bool.home_long_press_home);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns true once per Android boot, on the first AccessibilityService bind.
     * This is a fallback for Xiaomi firmware that drops the service binding before the receiver
     * can restore it.
     */
    public static synchronized boolean isFirstAccessibilityBindAfterBoot(Context context) {
        if (context == null || !isXiaomiDevice() || Build.VERSION.SDK_INT < 24) return false;
        try {
            int bootCount = Settings.Global.getInt(
                    context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            if (bootCount < 0) return false;

            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (prefs.getInt(KEY_LAST_ACCESSIBILITY_BIND_BOOT_COUNT, -1) == bootCount) {
                return false;
            }
            return prefs.edit()
                    .putInt(KEY_LAST_ACCESSIBILITY_BIND_BOOT_COUNT, bootCount)
                    .commit();
        } catch (Throwable error) {
            Log.w(TAG, "Could not read or save the boot count", error);
            return false;
        }
    }

    public static void recoverAndLaunch(Context context) {
        if (context == null || !isXiaomiDevice()) return;
        restoreAccessibilityService(context);
        launchMainActivity(context);
    }

    private static void restoreAccessibilityService(Context context) {
        ComponentName component = new ComponentName(context, PowerService.class);
        String serviceName = component.flattenToShortString();

        try {
            String current = Settings.Secure.getString(
                    context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (!containsService(current, component)) {
                String normalized = normalizeServiceList(current);
                String updated = normalized.isEmpty()
                        ? serviceName
                        : normalized + ":" + serviceName;
                if (!Settings.Secure.putString(
                        context.getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        updated)) {
                    Log.w(TAG, "The accessibility service list was not updated");
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not restore the accessibility service list", error);
        }

        try {
            if (Settings.Secure.getInt(
                    context.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    0) != 1) {
                if (!Settings.Secure.putInt(
                        context.getContentResolver(),
                        Settings.Secure.ACCESSIBILITY_ENABLED,
                        1)) {
                    Log.w(TAG, "Accessibility could not be enabled");
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not enable Accessibility", error);
        }
    }

    private static String normalizeServiceList(String current) {
        if (current == null) return "";
        String normalized = current.trim();
        if (normalized.isEmpty() || "null".equalsIgnoreCase(normalized)) return "";
        return normalized;
    }

    private static boolean containsService(String flattenedList, ComponentName expected) {
        String normalized = normalizeServiceList(flattenedList);
        if (normalized.isEmpty()) return false;
        for (String entry : normalized.split(":")) {
            ComponentName parsed = ComponentName.unflattenFromString(entry.trim());
            if (expected.equals(parsed)) return true;
        }
        return false;
    }

    public static void launchMainActivity(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, MainActivity.class)
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            context.startActivity(intent);
        } catch (Throwable error) {
            Log.w(TAG, "Could not open the launcher", error);
        }
    }
}
