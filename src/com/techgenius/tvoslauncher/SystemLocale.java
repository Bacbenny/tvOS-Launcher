package com.techgenius.tvoslauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;
import android.util.Log;

import java.util.Locale;

/**
 * Xiaomi China TVs: Google's voice screen takes its language from the system language, not from the
 * app. When the user picks Vietnamese in the launcher, set the system language to vi-US (the
 * combination verified to give Vietnamese recognition) once the CHANGE_CONFIGURATION permission has
 * been granted over ADB.
 */
final class SystemLocale {
    private static final String TAG = "SystemLocale";
    private static final String PREFS = "system_locale";
    private static final String KEY_PENDING = "pending";
    private static final String KEY_TRIES = "tries";
    private static final String PERMISSION = "android.permission.CHANGE_CONFIGURATION";
    private static final String TARGET_TAG = "vi-US";
    private static final int MAX_TRIES = 3;

    private SystemLocale() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The user picked a language in the launcher. Only Vietnamese on a Xiaomi China TV changes the system. */
    static void request(Context c, String lang) {
        if (c == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return; // LocaleList needs API 24
        if (I18n.LANG_VI.equals(lang) && LocalAdb.isMiTvChina(c)) {
            prefs(c).edit().putBoolean(KEY_PENDING, true).putInt(KEY_TRIES, 0).apply();
            applyPending(c);
        } else {
            prefs(c).edit().putBoolean(KEY_PENDING, false).apply();
        }
    }

    /** Applies the requested language as soon as the permission is available. Safe to call often. */
    static void applyPending(Context c) {
        if (c == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        final Context app = c.getApplicationContext();
        SharedPreferences sp = prefs(app);
        if (!sp.getBoolean(KEY_PENDING, false)) return;
        if (app.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) return;
        final Locale want = Locale.forLanguageTag(TARGET_TAG);
        Locale cur = Resources.getSystem().getConfiguration().getLocales().get(0);
        // Already Vietnamese (any region): nothing to change.
        if (want.getLanguage().equals(cur.getLanguage())) {
            sp.edit().putBoolean(KEY_PENDING, false).apply();
            return;
        }
        int tries = sp.getInt(KEY_TRIES, 0);
        if (tries >= MAX_TRIES) {
            sp.edit().putBoolean(KEY_PENDING, false).apply();
            return;
        }
        sp.edit().putInt(KEY_TRIES, tries + 1).apply();
        new Thread(() -> {
            try {
                setSystemLocale(want);
                prefs(app).edit().putBoolean(KEY_PENDING, false).apply();
                Log.i(TAG, "system language set to " + TARGET_TAG);
            } catch (Throwable t) {
                Log.w(TAG, "could not set the system language", t);
            }
        }, "system-locale").start();
    }

    private static void setSystemLocale(Locale want) throws Exception {
        Class<?> iam = Class.forName("android.app.IActivityManager");
        Object am;
        try {
            am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        } catch (Throwable t) {
            am = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null);
        }
        Configuration cfg = new Configuration((Configuration) iam.getMethod("getConfiguration").invoke(am));
        cfg.setLocales(new LocaleList(want));
        Configuration.class.getField("userSetLocale").setBoolean(cfg, true);
        iam.getMethod("updatePersistentConfiguration", Configuration.class).invoke(am, cfg);
    }
}
