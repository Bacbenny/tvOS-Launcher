package com.techgenius.tvoslauncher;

import android.content.ComponentName;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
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
    /** Google's own YouTube for Android TV is the same Cobalt app and shows the same picker. */
    static final String PKG_YT = "com.google.android.youtube.tv";
    /** The app of the launch being watched (the launcher opens either one, by the Settings choice or by what is installed). */
    private static volatile String activePkg = PKG;

    private static boolean isTarget(String p) {
        return PKG.equals(p) || PKG_YT.equals(p);
    }
    private static final String PREFS = "tvos_voice";
    private static final String KEY = "tizentube_skip_profile";
    private static final String KEY_SEEN = "tizentube_session_seen";
    private static final String TAG = "TvosMic";
    /** Shows each decision as a short on-screen message so it can be read without logcat. Set false when done. */
    private static final boolean DEBUG_TOAST = true;
    private static final long WARM_MS = 90_000L;   // in front this recently: probably still running
    private static final long WARM_EXTRA_MS = 3_000L; // a warm start gets longer before we trust "nothing plays"
    private static final int MAX_SEND_FAILS = 3;
    // First profile of the picker, as a fraction of the screen (3 entries: profile, kids, add account).
    // Entries are centred and about 0.177 of the screen width apart, so with N entries the first sits at
    // 0.5 - (N-1)/2 * 0.177.
    private static final float TAP_X = 0.323f;
    private static final float TAP_Y = 0.50f;

    private static final long VOICE_WINDOW_MS = 180_000L;  // a search this recent counts as a voice search
    private static final long FIRST_PRESS_MS = 5_000L;     // earliest moment the picker can be assumed
    private static final long SECOND_PRESS_GAP_MS = 8_000L; // after the first press, if still not playing
    private static final long GIVE_UP_MS = 45_000L;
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
    private static volatile boolean pressFailed;
    private static volatile boolean stopWatching;
    private static volatile boolean undoPress;
    private static long nextCheckAt;
    private static int sendFails;
    private static String lastSkipReason = "";

    private TizenProfileSkip() { }

    private static void say(final Context c, final String msg) {
        Log.d(TAG, "tizentube: " + msg);
        if (!DEBUG_TOAST || c == null) return;
        final Context a = c.getApplicationContext();
        H.post(new Runnable() {
            @Override public void run() {
                try { android.widget.Toast.makeText(a, "YouTube: " + msg, android.widget.Toast.LENGTH_LONG).show(); }
                catch (Throwable ignored) { }
            }
        });
    }

    /** On by default; stored under the key "tizentube_skip_profile" of the "tvos_voice" preferences. */
    static boolean enabled(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true);
    }

    static void setEnabled(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply();
    }

    /** Called by the accessibility service whenever an app comes to the front. */
    static void noteForeground(String pkg) {
        if (isTarget(pkg)) lastFgAt = SystemClock.uptimeMillis();
    }

    /** A phrase was just spoken (to the launcher or through the Assistant). */
    static void markVoice() {
        lastVoiceAt = SystemClock.uptimeMillis();
    }

    /** Called for every intent the launcher starts: acts only for TizenTube after a recent voice search. */
    static void onLaunch(Context c, android.content.Intent i) {
        onLaunch(c, i, null);
    }

    /** @param resolvedPkg the package the intent resolves to when it carries neither package nor component. */
    static void onLaunch(Context c, android.content.Intent i, String resolvedPkg) {
        if (c == null || i == null) return;
        String pkg = i.getPackage();
        if (pkg == null && i.getComponent() != null) pkg = i.getComponent().getPackageName();
        if (pkg == null) pkg = resolvedPkg;
        if (!isTarget(pkg)) return;
        activePkg = pkg;
        if (lastVoiceAt == 0 || SystemClock.uptimeMillis() - lastVoiceAt > VOICE_WINDOW_MS) {
            say(c, "mở không qua tìm kiếm giọng nói gần đây nên không tự chọn tài khoản");
            return;
        }
        if (!enabled(c)) { say(c, "tính năng tự chọn tài khoản đang tắt"); return; }
        if (!PowerService.canTap() && !LocalAdb.canInjectKeys(c)) {
            say(c, "không gửi được phím OK: Local ADB chưa pair"
                    + (LocalAdb.getAdbMode(c) == LocalAdb.ADB_MODE_SECURE_CLOSE && LocalAdb.isPaired(c)
                    ? ", launcher đang ở Secure Mode nhưng chưa có quyền WRITE_SECURE_SETTINGS. Vào Cài đặt > chế độ ADB > chọn Persistent (hoặc cấp lại quyền)"
                    : ""));
            return;
        }
        arm(c.getApplicationContext());
    }

    private static void arm(Context c) {
        app = c;
        armedAt = SystemClock.uptimeMillis();
        // In front a moment ago = most likely still running, so it will not show the picker again.
        warmAtArm = lastFgAt > 0 && armedAt - lastFgAt < WARM_MS;
        lastPressAt = 0;
        presses = 0;
        sendFails = 0;
        pressFailed = false;
        stopWatching = false;
        undoPress = false;
        nextCheckAt = 0;
        lastSkipReason = "";
        Log.d(TAG, "tizentube: armed for " + activePkg + " (warm=" + warmAtArm + ", adbMode=" + LocalAdb.getAdbMode(c)
                + ", paired=" + LocalAdb.isPaired(c) + ", writeSecure=" + LocalAdb.hasWriteSecureSettings(c)
                + ", usbAdbOn=" + LocalAdb.isUsbAdbSettingEnabled(c) + ", canTap=" + PowerService.canTap() + ")");
        final int gen = ++generation;
        H.removeCallbacksAndMessages(null);
        // Secure Close mode keeps ADB off: switch it on now so it is ready by the time the picker shows.
        final Context ac = c;
        new Thread(new Runnable() {
            @Override public void run() {
                // With WRITE_SECURE_SETTINGS the real OK key is the dependable route, so get adbd ready now
                // (Android 9: no Wireless debugging). Without it, or with ADB unavailable, a tap is used.
                if (LocalAdb.hasWriteSecureSettings(ac) || !PowerService.canTap()) LocalAdb.prepareTemp(ac);
            }
        }, "tizentube-adb-open").start();
        H.postDelayed(new Runnable() {
            @Override public void run() {
                if (gen != generation) return;
                if (!stopWatching && tick(gen)) {
                    H.postDelayed(this, TICK_MS);
                } else {
                    final Context cc = app;
                    new Thread(new Runnable() {
                        @Override public void run() { LocalAdb.tempCloseAdb(cc); }
                    }, "tizentube-adb-close").start();
                }
            }
        }, 2_000L);
    }

    /** @return true to keep watching. */
    private static boolean tick(int gen) {
        Context c = app;
        if (c == null) return false;
        long now = SystemClock.uptimeMillis();
        long elapsed = now - armedAt;
        if (elapsed > GIVE_UP_MS) {
            if (presses == 0) {
                say(c, "hết 45 giây mà chưa bấm lần nào. Lý do cuối: "
                        + (lastSkipReason.isEmpty() ? "Trợ năng không báo TizenTube ở trước màn hình" : lastSkipReason));
            }
            return false;
        }

        // TizenTube takes a moment to come up after the launch. The accessibility service reports the app in
        // front only when a window changes, so after an overlay it can be stale: past 10 seconds the real focus
        // is asked from the system through ADB (in the press thread) instead of giving up without a word.
        final String fg = PowerService.lastForegroundAppPackage;
        final boolean fgSure = activePkg.equals(fg);
        if (!fgSure) {
            if (elapsed < 10_000L) return true;
            if (!LocalAdb.canInjectKeys(c)) {
                skip(c, "Trợ năng báo app đang ở trước là '" + fg + "' chứ không phải TizenTube, và không có ADB để kiểm tra lại");
                return true;
            }
        }

        // A press that could not be delivered does not count: try again on the next tick.
        if (pressFailed) {
            pressFailed = false;
            if (presses > 0) presses--;
            lastPressAt = 0;
            if (++sendFails >= MAX_SEND_FAILS) {
                say(c, "gửi phím OK qua ADB thất bại " + sendFails + " lần, bỏ cuộc");
                return false;
            }
        }

        // The previous video can still be "playing" for several seconds after the new link arrived, before
        // TizenTube restarts and shows the picker. So "playing" is not final: look again a little later.
        if (undoPress) {
            undoPress = false;
            if (presses > 0) presses--;
            nextCheckAt = now + 3_000L;
        }
        if (now < nextCheckAt) return true;

        Boolean playing = isPlaying(c);
        if (Boolean.TRUE.equals(playing)) {
            nextCheckAt = now + 2_000L;
            skip(c, "đang có video phát (có thể là video cũ), chờ xem màn hình chọn tài khoản có hiện không");
            return true;
        }

        long firstAt = playing == null ? FIRST_PRESS_MS + 1_000L : FIRST_PRESS_MS;
        if (warmAtArm) firstAt += WARM_EXTRA_MS;
        boolean due = presses == 0
                ? elapsed >= firstAt
                : presses == 1 && (playing != null || LocalAdb.canInjectKeys(c) || PowerService.canTap())
                        && now - lastPressAt >= SECOND_PRESS_GAP_MS;
        if (!due) return true;

        presses++;
        lastPressAt = now;
        pressSelect(c, playing, warmAtArm, !fgSure);
        // Keep watching (cheap) so that a press that failed to send is retried, and a second one can follow
        // when playback is readable. Without a way to see playback, one press is all we dare (see "due").
        return true;
    }

    private static void skip(Context c, String why) {
        if (!why.equals(lastSkipReason)) {
            lastSkipReason = why;
            say(c, why);
        }
    }

    private static void pressSelect(final Context c, final Boolean playingNow, final boolean warm,
                                    final boolean verifyFocus) {
        final int n = presses;
        new Thread(new Runnable() {
            @Override public void run() {
                if (verifyFocus) {
                    Boolean f = LocalAdb.adbFocusIsPackage(c, activePkg);
                    if (!Boolean.TRUE.equals(f)) {
                        skip(c, "chưa xác nhận được TizenTube đang ở trước màn hình (Trợ năng báo '"
                                + PowerService.lastForegroundAppPackage + "', ADB: " + f + ")");
                        undoPress = true;
                        return;
                    }
                    Log.d(TAG, "tizentube: Trợ năng báo lệch nhưng ADB xác nhận TizenTube đang ở trước");
                }
                // MediaSessionManager unreadable (null): ask the system through ADB instead.
                Boolean pb = playingNow;
                if (pb == null) {
                    pb = LocalAdb.adbPlaybackState(c, activePkg);
                    Log.d(TAG, "tizentube: playback read through ADB: " + pb);
                }
                if (Boolean.TRUE.equals(pb)) {
                    // Maybe the old video, not yet replaced: do not give up, look again shortly.
                    skip(c, "đang có video phát (có thể là video cũ), chờ xem màn hình chọn tài khoản có hiện không");
                    undoPress = true;
                    return;
                }
                if (pb == null && warm) {
                    say(c, "TizenTube vừa mở và không đọc được trạng thái phát, không bấm để khỏi dừng video");
                    stopWatching = true;
                    return;
                }
                boolean sent = false;
                // Real key through ADB first when the launcher can open ADB by itself (certain to work in Cobalt);
                // the tap goes first otherwise, and is the second attempt after a key.
                boolean keyFirst = LocalAdb.hasWriteSecureSettings(c) && LocalAdb.canInjectKeys(c);
                boolean tryTap = keyFirst ? n >= 2 : n == 1;
                if (tryTap && PowerService.canTap()) {
                    // In-process, like the FallbackHome escape: tap the first profile through accessibility.
                    sent = PowerService.tapAtFraction(TAP_X, TAP_Y);
                    say(c, sent ? "đã chạm vào tài khoản đầu tiên" : "không chạm được (chưa bật quyền cử chỉ cho dịch vụ trợ năng)");
                    if (sent) return;
                }
                say(c, "gửi OK chọn tài khoản (lần " + n + ")");
                try {
                    // Blocking variant: opens ADB for a moment in Secure Close mode, reports real success.
                    sent = LocalAdb.sendKeyEventSync(c, KeyEvent.KEYCODE_DPAD_CENTER);
                } catch (Throwable t) {
                    Log.w(TAG, "tizentube: ADB key failed: " + t);
                }
                if (!sent) {
                    try {
                        new android.app.Instrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
                        sent = true;
                    } catch (Throwable t) {
                        Log.w(TAG, "tizentube: Instrumentation key failed: " + t);
                    }
                }
                if (!sent) pressFailed = true;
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
                if (mc == null || !activePkg.equals(mc.getPackageName())) continue;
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
            Log.w(TAG, "tizentube: cannot read media sessions (notification access not granted): " + e.getMessage());
            return null;  // notification access not granted
        } catch (Throwable t) {
            return null;
        }
    }
}
