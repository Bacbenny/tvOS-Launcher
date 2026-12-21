package com.techgenius.tvoslauncher;

import android.content.ComponentName;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.util.List;

/**
 * TizenTube (YouTube TV) asks "who is watching?" every time it is started from scratch, which blocks the
 * video a voice search just opened. After a voice search opens a video in TizenTube this confirms the
 * profile that is already highlighted (the first one) by sending one OK key through the local ADB.
 *
 * Nothing on screen of TizenTube can be read, so the picker is detected by what it prevents: if
 * TizenTube is in front and no video is playing a few seconds after the launch, the picker is waiting.
 * Once a video plays (the picker was not shown, or it was passed) nothing is sent.
 */
final class TizenProfileSkip {
    static final String PKG = "io.gh.reisxd.tizentube.cobalt";
    private static final String PREFS = "tvos_voice";
    private static final String KEY = "tizentube_skip_profile";
    private static final String KEY_SEEN = "tizentube_session_seen";
    private static final long WARM_MS = 300_000L;  // in front this recently: probably still running

    private static final long VOICE_WINDOW_MS = 180_000L;  // a search this recent counts as a voice search
    private static final long FIRST_PRESS_MS = 5_000L;     // earliest moment the picker can be assumed
    private static final long SECOND_PRESS_GAP_MS = 8_000L; // after the first press, if still not playing
    private static final long GIVE_UP_MS = 30_000L;
    private static final long TICK_MS = 1_500L;

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static volatile long lastVoiceAt;
    private static volatile long lastFgAt;
    private static boolean warmAtArm;
    private static int generation;
    private static long armedAt;
    private static long lastPressAt;
    private static int presses;
    private static Context app;

    private TizenProfileSkip() { }

    /** On by default; stored under the key "tizentube_skip_profile" of the "tvos_voice" preferences. */
    static boolean enabled(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true);
    }

    static void setEnabled(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply();
    }

    /** Called by the accessibility service whenever an app comes to the front. */
    static void noteForeground(String pkg) {
        if (PKG.equals(pkg)) lastFgAt = SystemClock.uptimeMillis();
    }

    /** A phrase was just spoken (to the launcher or through the Assistant). */
    static void markVoice() {
        lastVoiceAt = SystemClock.uptimeMillis();
    }

    /** Called for every intent the launcher starts: acts only for TizenTube after a recent voice search. */
    static void onLaunch(Context c, android.content.Intent i) {
        if (c == null || i == null) return;
        String pkg = i.getPackage();
        if (pkg == null && i.getComponent() != null) pkg = i.getComponent().getPackageName();
        if (!PKG.equals(pkg)) return;
        if (SystemClock.uptimeMillis() - lastVoiceAt > VOICE_WINDOW_MS) return;
        if (!enabled(c)) return;
        arm(c.getApplicationContext());
    }

    private static void arm(Context c) {
        app = c;
        armedAt = SystemClock.uptimeMillis();
        // In front a moment ago = most likely still running, so it will not show the picker again.
        warmAtArm = lastFgAt > 0 && armedAt - lastFgAt < WARM_MS;
        lastPressAt = 0;
        presses = 0;
        final int gen = ++generation;
        H.removeCallbacksAndMessages(null);
        H.postDelayed(new Runnable() {
            @Override public void run() {
                if (gen != generation) return;
                if (tick(gen)) H.postDelayed(this, TICK_MS);
            }
        }, 2_000L);
    }

    /** @return true to keep watching. */
    private static boolean tick(int gen) {
        Context c = app;
        if (c == null) return false;
        long now = SystemClock.uptimeMillis();
        long elapsed = now - armedAt;
        if (elapsed > GIVE_UP_MS) return false;

        // Only while TizenTube is the app in front (it takes a moment to come up after the launch).
        if (!PKG.equals(PowerService.lastForegroundAppPackage)) {
            return elapsed < 10_000L || presses > 0 && elapsed < GIVE_UP_MS;
        }

        Boolean playing = isPlaying(c);
        if (Boolean.TRUE.equals(playing)) return false;  // the video runs: no picker (or it was passed)

        // If TizenTube is not known to publish a playback state, a warm start could look like "no video
        // playing" while it does play: then a press would pause it. Only press when it is not warm.
        if (presses == 0 && warmAtArm && !sessionSeen(c)) return false;

        boolean due = presses == 0
                ? elapsed >= (playing == null ? FIRST_PRESS_MS + 1_000L : FIRST_PRESS_MS)
                : presses == 1 && playing != null && now - lastPressAt >= SECOND_PRESS_GAP_MS;
        if (!due) return true;

        presses++;
        lastPressAt = now;
        android.util.Log.d("TvosMic", "tizentube: confirming the profile (press " + presses + ")");
        pressSelect(c);
        // Without a way to see playback, one press is all we dare.
        return playing != null && presses < 2;
    }

    private static void pressSelect(final Context c) {
        new Thread(new Runnable() {
            @Override public void run() {
                boolean sent = false;
                try {
                    sent = LocalAdb.sendKeyEventViaAdbAsync(c, KeyEvent.KEYCODE_DPAD_CENTER);
                } catch (Throwable ignored) { }
                if (!sent) {
                    try {
                        new android.app.Instrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
                    } catch (Throwable ignored) { }
                }
            }
        }, "tizentube-profile").start();
    }

    private static boolean sessionSeen(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SEEN, false);
    }

    /** TRUE/FALSE if TizenTube's playback state is known, null if it cannot be read. */
    private static Boolean isPlaying(Context c) {
        try {
            MediaSessionManager msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            List<MediaController> list = msm.getActiveSessions(new ComponentName(c, MediaWatchService.class));
            if (list == null) return null;
            for (MediaController mc : list) {
                if (mc == null || !PKG.equals(mc.getPackageName())) continue;
                if (!sessionSeen(c)) {
                    c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SEEN, true).apply();
                }
                PlaybackState s = mc.getPlaybackState();
                if (s == null) continue;
                int st = s.getState();
                if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
                        || st == PlaybackState.STATE_CONNECTING) return Boolean.TRUE;
            }
            return Boolean.FALSE;
        } catch (SecurityException e) {
            return null;  // notification access not granted
        } catch (Throwable t) {
            return null;
        }
    }
}
