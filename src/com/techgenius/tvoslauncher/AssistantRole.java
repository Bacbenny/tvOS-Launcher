package com.techgenius.tvoslauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;

/** Makes tvOS Launcher the TV's default assistant, so the remote's mic button opens its voice search. */
public final class AssistantRole {

    private static final String PREFS = "voice_assist";
    private static final String KEY_AUTO_OFF = "auto_off";
    private static final String ROLE = "android.app.role.ASSISTANT";
    /** The TV's own assistant. Only moved aside, never disabled: it also provides the speech recognition. */
    private static final String STOCK = "com.google.android.katniss";

    private AssistantRole() { }

    static String component(Context c) {
        return new ComponentName(c.getPackageName(), VoiceAssistService.class.getName()).flattenToString();
    }

    static boolean isDefault(Context c) {
        if (c == null) return false;
        try {
            String want = component(c);
            String pkg = c.getPackageName();
            android.content.ContentResolver cr = c.getContentResolver();
            for (String key : new String[]{"assistant", "voice_interaction_service"}) {
                String cur = Settings.Secure.getString(cr, key);
                if (cur != null && (cur.equals(want) || cur.startsWith(pkg + "/"))) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** Commands for adb, so they can ride along with "set as Home" and "grant permissions". */
    static List<String> adbCommands(Context c) {
        List<String> cmds = new ArrayList<>();
        String cn = component(c);
        // Same way the launcher takes over Home: take the role from the stock holder, give it to us.
        cmds.add("cmd role remove-role-holder --user 0 " + ROLE + " " + STOCK + " 2>/dev/null");
        cmds.add("cmd role add-role-holder --user 0 " + ROLE + " " + c.getPackageName() + " 2>/dev/null");
        cmds.add("settings put secure assistant " + cn);
        cmds.add("settings put secure voice_interaction_service " + cn);
        return cmds;
    }

    /** Needs WRITE_SECURE_SETTINGS (already requested; granted once through adb). */
    static boolean setViaSecureSettings(Context c) {
        if (c == null || !LocalAdb.hasWriteSecureSettings(c)) return false;
        try {
            String cn = component(c);
            android.content.ContentResolver cr = c.getContentResolver();
            if (!isDefault(c)) {
                String pa = Settings.Secure.getString(cr, "assistant");
                String pv = Settings.Secure.getString(cr, "voice_interaction_service");
                prefs(c).edit().putString("prev_assistant", pa == null ? "" : pa)
                        .putString("prev_vis", pv == null ? "" : pv).apply();
            }
            Settings.Secure.putString(cr, "assistant", cn);
            Settings.Secure.putString(cr, "voice_interaction_service", cn);
        } catch (Throwable t) {
            return false;
        }
        return isDefault(c);
    }

    /** Silent attempt, no UI: called when the service connects and after setup. Off if the user switched back. */
    public static void autoSet(Context c) {
        if (c == null || isDefault(c)) return;
        if (prefs(c).getBoolean(KEY_AUTO_OFF, false)) return;
        setViaSecureSettings(c);
    }

    /** Stop re-applying (e.g. the user picked another assistant on purpose). */
    static void setAutoEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_AUTO_OFF, !on).apply();
    }

    /** Gives the TV's own assistant back (launcher removed or permissions revoked). */
    static void restoreDefault(Context c) {
        if (c == null) return;
        setAutoEnabled(c, false);
        if (!isDefault(c) || !LocalAdb.hasWriteSecureSettings(c)) return;
        try {
            SharedPreferences p = prefs(c);
            android.content.ContentResolver cr = c.getContentResolver();
            String a = p.getString("prev_assistant", "");
            String v = p.getString("prev_vis", "");
            Settings.Secure.putString(cr, "assistant", a.isEmpty() ? null : a);
            Settings.Secure.putString(cr, "voice_interaction_service", v.isEmpty() ? null : v);
        } catch (Throwable ignored) { }
    }

    /** adb fallback for the same thing: back to the TV's default. */
    static List<String> restoreCommands(Context c, boolean wasDefault) {
        List<String> cmds = new ArrayList<>();
        if (!wasDefault) return cmds;
        cmds.add("cmd role remove-role-holder --user 0 " + ROLE + " " + c.getPackageName() + " 2>/dev/null");
        cmds.add("cmd role add-role-holder --user 0 " + ROLE + " " + STOCK + " 2>/dev/null");
        if (isDefault(c)) { // not restored in-process
            cmds.add("settings delete secure assistant");
            cmds.add("settings delete secure voice_interaction_service");
        }
        return cmds;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
