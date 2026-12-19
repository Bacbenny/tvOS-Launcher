package com.techgenius.tvoslauncher;

import android.content.Context;
import android.content.Intent;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.view.KeyEvent;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;

/** Voice entry point, local "open app" commands and spoken replies (public Android APIs only). */
final class VoiceCommands {

    private static final String[] VERBS = {
            "mở ứng dụng ", "mở app ", "mở ", "bật ", "khởi động ",
            "open the ", "open ", "launch ", "start "
    };
    // The recognizer often hears the Vietnamese "mở" as the English "my" (or "mơ"/"mờ").
    // Only used to open an installed app, never to rewrite a search.
    private static final String[] HOMOPHONES = {"my ", "mơ ", "mờ ", "mo ", "mow ", "more ", "mà "};
    private static final String[] TAILS = {" lên", " đi", " giúp tôi", " cho tôi", " please"};

    // Hold to talk: a press shorter than this keeps listening (tap to start, tap again to stop).
    private static final long HOLD_MS = 450L;
    private static long downAt;
    private static boolean ignoreUp;

    private static TextToSpeech tts;
    private static boolean ttsReady;
    private static String pending;

    private VoiceCommands() { }

    static boolean isVoiceKey(int code) {
        return code == KeyEvent.KEYCODE_SEARCH
                || code == KeyEvent.KEYCODE_VOICE_ASSIST
                || code == KeyEvent.KEYCODE_ASSIST;
    }

    /**
     * Same, but also the mic button of remotes that send it as an ordinary key. The Xiaomi Bluetooth
     * voice remote ("小米蓝牙语音遥控器") sends F5; F5 is only treated as the mic when it comes from a
     * voice remote, so a keyboard's F5 is left alone.
     */
    static boolean isVoiceKey(KeyEvent ev) {
        if (ev == null) return false;
        if (isVoiceKey(ev.getKeyCode())) return true;
        // F5 (Linux scan code 63) from a voice remote. Some ROMs deliver it as KEYCODE_UNKNOWN, so
        // the scan code counts as well as the key code.
        boolean f5 = ev.getKeyCode() == KeyEvent.KEYCODE_F5
                || ((ev.getKeyCode() == KeyEvent.KEYCODE_UNKNOWN || ev.getKeyCode() == 0) && ev.getScanCode() == 63);
        if (!f5) return false;
        return fromVoiceRemote(ev);
    }

    static boolean fromVoiceRemote(KeyEvent ev) {
        try {
            android.view.InputDevice d = ev.getDevice();
            String n = d == null ? null : d.getName();
            return n != null && (n.contains("语音") || n.toLowerCase(Locale.ROOT).contains("voice"));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Diagnostic: what the launcher receives from a voice remote ("logcat -s TvosMic"). */
    static void logVoiceRemoteKey(KeyEvent ev) {
        try {
            if (ev != null && fromVoiceRemote(ev)) {
                android.util.Log.d("TvosMic", "key=" + ev.getKeyCode() + " (" + KeyEvent.keyCodeToString(ev.getKeyCode())
                        + ") scan=" + ev.getScanCode() + " action=" + ev.getAction()
                        + " device=" + ev.getDevice().getName());
            }
        } catch (Throwable ignored) { }
    }

    /** False when the TV has no speech service at all, so the keys are left to the system. */
    static boolean available(Context c) {
        return SpeechRecognizer.isRecognitionAvailable(c)
                || new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .resolveActivity(c.getPackageManager()) != null;
    }

    /** Opens the search overlay (or reuses the open search) and starts listening. */
    static void start(Context c) {
        if (SearchOverlayActivity.isShowing()) {
            SearchOverlayActivity.listenActive();
            return;
        }
        MainActivity main = MainActivity.activeInstance;
        if (main != null && main.resumed && main.search != null) {
            main.runOnUiThread(() -> {
                if (main.search != null) main.search.listen();
            });
            return;
        }
        AllAppsOverlay.dismiss();
        ControlPanelOverlay.dismiss();
        ControlPanelOverlay.dismissInputsOverlay();
        RecentAppsOverlay.dismiss();
        try {
            c.startActivity(new Intent(c, SearchOverlayActivity.class)
                    .putExtra("voice", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (Throwable ignored) { }
    }

    private static boolean listeningNow() {
        if (SearchOverlayActivity.isListeningActive()) return true;
        MainActivity main = MainActivity.activeInstance;
        return main != null && main.search != null && main.search.listening;
    }

    private static void stopNow() {
        SearchOverlayActivity.stopActive();
        MainActivity main = MainActivity.activeInstance;
        if (main != null && main.search != null) {
            main.runOnUiThread(() -> {
                if (main.search != null) main.search.stopListen();
            });
        }
    }

    /** The mic button went down: start listening, or stop if it was already listening. */
    static void keyDown(Context c) {
        if (listeningNow()) {
            stopNow();
            ignoreUp = true;
            return;
        }
        ignoreUp = false;
        downAt = SystemClock.uptimeMillis();
        start(c);
    }

    /** The mic button came up: after a real hold, stop listening and handle what was said. */
    static void keyUp() {
        if (ignoreUp) {
            ignoreUp = false;
            return;
        }
        if (SystemClock.uptimeMillis() - downAt >= HOLD_MS && listeningNow()) stopNow();
    }

    private static String clean(String s) {
        // Recognizers sometimes add punctuation ("mở, YouTube."): treat it as a space.
        return Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
                .replaceAll("[,.!?;:]", " ").replaceAll("\\s+", " ").trim();
    }

    /** The name after "mở"/"open", or null when the sentence is not an open command. */
    static String target(String spoken) {
        String s = clean(spoken);
        for (String v : VERBS) {
            if (s.startsWith(v)) {
                String name = s.substring(v.length()).trim();
                return name.isEmpty() ? null : name;
            }
        }
        return null;
    }

    private static String homophoneTarget(String spoken) {
        String s = clean(spoken);
        for (String v : HOMOPHONES) {
            if (s.startsWith(v)) {
                String name = s.substring(v.length()).trim();
                return name.isEmpty() ? null : name;
            }
        }
        return null;
    }

    /** The installed app the command names, or null (not a command, no match, or ambiguous). */
    static MainActivity.AppEntry match(String spoken, Map<String, MainActivity.AppEntry> apps) {
        String name = target(spoken);
        if (name == null) name = homophoneTarget(spoken);
        if (name == null || apps == null) return null;
        // After a misheard verb, only an exact app name counts, so a search is never hijacked.
        boolean exactOnly = target(spoken) == null;
        MainActivity.AppEntry e = find(name, apps, exactOnly);
        for (String tail : TAILS) {
            if (e == null && name.endsWith(tail)) {
                e = find(name.substring(0, name.length() - tail.length()), apps, exactOnly);
            }
        }
        return e;
    }

    private static MainActivity.AppEntry find(String name, Map<String, MainActivity.AppEntry> apps, boolean exactOnly) {
        String want = Search.norm(name);
        if (want.isEmpty()) return null;
        MainActivity.AppEntry prefix = null;
        int prefixes = 0;
        for (MainActivity.AppEntry e : apps.values()) {
            if (e == null || e.launch == null || e.label == null || e.key.startsWith("special:")) continue;
            String label = Search.norm(clean(e.label));
            String original = e.defaultLabel == null ? label : Search.norm(clean(e.defaultLabel));
            if (label.equals(want) || original.equals(want)) return e;
            if (!exactOnly && want.length() >= 3 && (label.startsWith(want) || original.startsWith(want))) {
                prefix = e;
                prefixes++;
            }
        }
        return prefixes == 1 ? prefix : null;
    }

    static void speak(Context c, String text) {
        try {
            if (tts != null) {
                if (ttsReady) say(text);
                else pending = text;
                return;
            }
            Context app = c.getApplicationContext();
            Locale locale = I18n.locale(c);
            pending = text;
            tts = new TextToSpeech(app, status -> {
                if (tts == null) return;
                if (status != TextToSpeech.SUCCESS
                        || tts.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
                    release();
                    return;
                }
                ttsReady = true;
                if (pending != null) say(pending);
                pending = null;
            });
        } catch (Throwable ignored) {
            release();
        }
    }

    private static void say(String text) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "voice");
    }

    /** Called before listening, so the microphone does not pick up our own reply. */
    static void silence() {
        pending = null;
        if (tts != null && ttsReady) tts.stop();
    }

    private static void release() {
        if (tts != null) tts.shutdown();
        tts = null;
        ttsReady = false;
        pending = null;
    }
}
