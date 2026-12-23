package com.techgenius.tvoslauncher;

import android.app.SearchManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.view.KeyEvent;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Voice entry point, local "open app" commands and spoken replies (public Android APIs only). */
final class VoiceCommands {

    private static final String[] VERBS = {
            "mở ứng dụng ", "mở app ", "mở ", "bật ", "khởi động ",
            "open the ", "open ", "launch ", "start "
    };
    // "Mở kênh VTV1": the word "kênh"/"channel" is required, so "mở" alone still means an app.
    private static final String[] CHANNEL_PHRASES = {
            "mở kênh số ", "mở kênh ", "xem kênh số ", "xem kênh ", "bật kênh số ", "bật kênh ",
            "cho tôi xem kênh ", "cho xem kênh ", "chuyển sang kênh số ", "chuyển sang kênh ",
            "chuyển qua kênh ", "chuyển đến kênh ", "chuyển kênh số ", "chuyển kênh ",
            "open channel ", "watch channel ", "play channel ", "switch to channel "
    };
    // "Phát nhạc trẻ", "xem video mèo": a play verb followed by a video word is a YouTube search.
    private static final String[] PLAY_VERBS = {
            "cho tôi xem ", "cho tôi nghe ", "cho xem ", "cho nghe ", "mở ", "phát ", "bật ", "xem ", "nghe ",
            "play ", "watch ", "listen to "
    };
    private static final String[] VIDEO_WORDS = {
            "nhạc", "bài hát", "ca khúc", "karaoke", "remix", "mv", "video", "clip", "vlog",
            "hoạt hình", "lofi", "bolero", "rap", "liveshow", "music", "song", "songs"
    };
    // The two YouTube apps this launcher speaks to: TizenTube, and Google's own YouTube.
    private static final String TIZENTUBE = "io.gh.reisxd.tizentube.cobalt";
    private static final String[] OFFICIAL_YOUTUBE = {"com.google.android.youtube.tv", "com.google.android.youtube"};
    static final String YT_AUTO = "auto", YT_TIZENTUBE = "tizentube", YT_OFFICIAL = "youtube";
    private static final String PREFS = "tvos_voice";
    private static final String KEY_YOUTUBE = "youtube_app";

    // "Thời tiết hôm nay", "mấy giờ rồi": a question is handed to the TV's assistant, not searched.
    private static final String[] QUESTION_PHRASES = {
            "thời tiết", "mấy giờ", "bao nhiêu", "là gì", "là ai", "tại sao", "vì sao", "như thế nào",
            "ở đâu", "khi nào", "nhiệt độ", "tỷ giá", "giá vàng", "ngày mấy", "thứ mấy",
            "weather", "what time", "how much", "how many", "what is", "what's", "who is", "why",
            "where is", "when is", "temperature"
    };
    // Never an assistant: this launcher, and the vendor's own system apps.
    private static final String[] NOT_ASSISTANTS = {
            "android", "com.xiaomi.mitv.settings", "com.xiaomi.mitv.remotecontroller.service",
            "com.xiaomi.mitv.tvplayer", "com.mitv.tvhome", "com.xiaomi.voicecontrol",
            "com.xiaomi.mitv.karaoke.service"
    };
    // The recognizer often hears the Vietnamese "mở" as the English "my" (or "mơ"/"mờ").
    // Only used to open an installed app, never to rewrite a search.
    private static final String[] HOMOPHONES = {"my ", "mơ ", "mờ ", "mo ", "mow ", "more ", "mà "};
    private static final String[] TAILS = {" lên", " đi", " giúp tôi", " cho tôi", " please"};
    // "Tìm phim Avatar", "xem phim Avatar", "search for dune": the verb is not part of the title.
    private static final String[] SEARCH_VERBS = {
            "cho tôi xem ", "cho xem ", "tìm kiếm ", "tra cứu ", "tìm ", "xem ",
            "search for ", "look up ", "show me ", "search ", "find ", "watch "
    };
    private static final String[] SEARCH_NOUNS = {"bộ phim ", "phim ", "movie ", "film ", "show "};

    // Hold to talk: a press shorter than this keeps listening (tap to start, tap again to stop).
    private static final long HOLD_MS = 450L;
    private static volatile long downAt;
    private static volatile boolean ignoreUp;

    // The reply engine is freed after a minute of silence: it is only needed right after a command.
    private static final long TTS_IDLE_MS = 60_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable IDLE_RELEASE = VoiceCommands::release;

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
        start(c, false);
    }

    private static void start(Context c, boolean retried) {
        if (PinLock.needsBootUnlock(c)) {
            // Chưa nhập PIN hồ sơ sau khi khởi động: về Home để hỏi PIN, không mở tìm kiếm.
            held = false;
            try {
                c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable ignored) { }
            return;
        }
        if (SearchOverlayActivity.isClosing() && !retried) {
            // The overlay is fading out and would swallow the press: start again once it is gone.
            final Context app = c.getApplicationContext();
            MAIN.postDelayed(() -> start(app, true), 260L);
            return;
        }
        if (SearchOverlayActivity.isShowing() && !SearchOverlayActivity.isClosing()) {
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

    /** Listening was released and only waits for its result: a new press must start listening again. */
    private static boolean finishingNow() {
        if (SearchOverlayActivity.isFinishingActive()) return true;
        MainActivity main = MainActivity.activeInstance;
        return main != null && main.search != null && main.search.finishing();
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

    // The button was released (after a hold) before listening had started, e.g. while the search
    // overlay was still opening: the search screen stops as soon as it is listening.
    private static volatile long earlyReleaseAt;

    /** True once after a hold was released before listening began (valid for a few seconds). */
    static boolean consumeEarlyRelease() {
        long t = earlyReleaseAt;
        earlyReleaseAt = 0;
        return t > 0 && SystemClock.uptimeMillis() - t < 4000L;
    }

    static void clearEarlyRelease() {
        earlyReleaseAt = 0;
    }

    // True while the mic button is held down. The search screen keeps listening (restarting the
    // recognizer when it ends on a pause) until the button is released. Expires after 45 s in case
    // a key-up is ever lost.
    private static volatile boolean held;

    static boolean isHeld() {
        return held && SystemClock.uptimeMillis() - downAt < 45_000L;
    }

    static void holdDown() {
        held = true;
        downAt = SystemClock.uptimeMillis();
    }

    static void holdUp() {
        held = false;
    }

    /** The mic button went down: start listening, or stop if it was already listening. */
    static void keyDown(Context c) {
        earlyReleaseAt = 0;
        if (listeningNow() && !finishingNow()) {
            held = false;
            stopNow();
            ignoreUp = true;
            return;
        }
        ignoreUp = false;
        holdDown();
        start(c);
    }

    /** The mic button came up: after a real hold, stop listening and handle what was said. */
    static void keyUp() {
        held = false;
        if (ignoreUp) {
            ignoreUp = false;
            return;
        }
        if (SystemClock.uptimeMillis() - downAt < HOLD_MS) return;
        if (listeningNow()) stopNow();
        else earlyReleaseAt = SystemClock.uptimeMillis();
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

    /** The channel name after "mở kênh"/"open channel", or null when the sentence is not a channel command. */
    static String channelTarget(String spoken) {
        String s = clean(spoken);
        for (String v : CHANNEL_PHRASES) {
            if (!s.startsWith(v)) continue;
            String name = s.substring(v.length()).trim();
            boolean cut = true;
            while (cut && !name.isEmpty()) {
                cut = false;
                for (String tail : TAILS) {
                    if (name.endsWith(tail)) {
                        name = name.substring(0, name.length() - tail.length()).trim();
                        cut = true;
                    }
                }
            }
            return name.isEmpty() ? null : name;
        }
        return null;
    }

    /** The YouTube query ("nhạc trẻ", "video mèo"...) of a play-music/video command, or null. */
    static String videoTarget(String spoken) {
        String s = clean(spoken);
        for (String v : PLAY_VERBS) {
            if (!s.startsWith(v)) continue;
            String rest = s.substring(v.length()).trim();
            boolean video = false;
            for (String w : VIDEO_WORDS) {
                if (rest.equals(w) || rest.startsWith(w + " ")) {
                    video = true;
                    break;
                }
            }
            if (!video) continue;
            boolean cut = true;
            while (cut && !rest.isEmpty()) {
                cut = false;
                for (String tail : TAILS) {
                    if (rest.endsWith(tail)) {
                        rest = rest.substring(0, rest.length() - tail.length()).trim();
                        cut = true;
                    }
                }
            }
            return rest.isEmpty() ? null : rest;
        }
        return null;
    }

    /**
     * What to search for after a spoken sentence that is not a command: the opening verb
     * ("tìm", "xem phim", "search for") and a trailing "đi"/"please" are dropped. Anything else is
     * searched as it was said.
     */
    static String searchQuery(String spoken) {
        if (spoken == null) return "";
        String original = spoken.toLowerCase(Locale.ROOT).trim();
        String s = clean(spoken);
        String rest = null;
        String open = target(spoken);
        if (open != null) {
            rest = open;
        } else {
            for (String v : SEARCH_VERBS) {
                if (!s.startsWith(v)) continue;
                rest = s.substring(v.length()).trim();
                for (String n : SEARCH_NOUNS) {
                    if (rest.startsWith(n)) {
                        rest = rest.substring(n.length()).trim();
                        break;
                    }
                }
                break;
            }
        }
        if (rest == null) return original;
        boolean cut = true;
        while (cut && !rest.isEmpty()) {
            cut = false;
            for (String tail : TAILS) {
                if (rest.endsWith(tail)) {
                    rest = rest.substring(0, rest.length() - tail.length()).trim();
                    cut = true;
                }
            }
        }
        return rest.isEmpty() ? original : rest;
    }

    /**
     * Picks the best of the recognizer's alternatives. The first one is used unless it is plain
     * text while a later one is a clear command (an installed app, a channel), which is how a
     * misheard "mở" is recovered without rewriting searches.
     */
    static String pickBest(List<String> alternatives, Map<String, MainActivity.AppEntry> apps) {
        if (alternatives == null) return "";
        String first = null;
        for (String a : alternatives) {
            if (a == null || a.trim().isEmpty()) continue;
            if (first == null) first = a.trim();
        }
        if (first == null) return "";
        if (isCommand(first, apps)) return first;
        for (String a : alternatives) {
            if (a == null || a.trim().isEmpty() || a.trim().equals(first)) continue;
            String t = a.trim();
            if (channelTarget(t) != null || (target(t) != null && match(t, apps) != null)) return t;
        }
        return first;
    }

    private static boolean isCommand(String spoken, Map<String, MainActivity.AppEntry> apps) {
        return channelTarget(spoken) != null || videoTarget(spoken) != null || isQuestion(spoken)
                || match(spoken, apps) != null;
    }

    static String youtubeChoice(Context c) {
        String v = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_YOUTUBE, YT_AUTO);
        return YT_TIZENTUBE.equals(v) || YT_OFFICIAL.equals(v) ? v : YT_AUTO;
    }

    /** Settings row: Auto, then TizenTube, then YouTube, then Auto again. */
    static void cycleYoutubeChoice(Context c) {
        String cur = youtubeChoice(c);
        String next = YT_AUTO.equals(cur) ? YT_TIZENTUBE : YT_TIZENTUBE.equals(cur) ? YT_OFFICIAL : YT_AUTO;
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_YOUTUBE, next).apply();
    }

    static String youtubeChoiceLabel(Context c) {
        String v = youtubeChoice(c);
        if (YT_TIZENTUBE.equals(v)) return "TizenTube";
        if (YT_OFFICIAL.equals(v)) return "YouTube";
        return I18n.resourceString(c, R.string.voice_youtube_auto);
    }

    /** The YouTube apps in the order they are tried: the chosen one first, the other as fallback. */
    static List<String> youtubeOrder(Context c) {
        List<String> order = new ArrayList<>();
        if (YT_OFFICIAL.equals(youtubeChoice(c))) {
            for (String p : OFFICIAL_YOUTUBE) order.add(p);
            order.add(TIZENTUBE);
        } else {
            order.add(TIZENTUBE);
            for (String p : OFFICIAL_YOUTUBE) order.add(p);
        }
        return order;
    }

    /**
     * The intent that opens the query in TizenTube or YouTube (whichever is chosen and installed), or
     * null when neither is. Its package is the app to ask the PIN for, if that app is locked.
     */
    static Intent videoIntent(Context c, String query) {
        if (c == null || query == null || query.isEmpty()) return null;
        String url = "https://www.youtube.com/results?search_query=" + Uri.encode(query);
        for (String pkg : youtubeOrder(c)) {
            if (!Suggestions.installed(c, pkg)) continue;
            Intent i = Suggestions.view(url, pkg);
            try {
                if (c.getPackageManager().resolveActivity(i, 0) != null) return i;
            } catch (Throwable ignored) { }
        }
        return null;
    }

    /** True for a spoken question (weather, time, prices...), unless it starts as an explicit search. */
    static boolean isQuestion(String spoken) {
        String s = clean(spoken);
        if (s.startsWith("tìm ") || s.startsWith("search ")) return false;
        String padded = " " + s + " ";
        for (String q : QUESTION_PHRASES) {
            if (padded.contains(" " + q + " ")) return true;
        }
        return false;
    }

    /** The intent that hands the question to an installed assistant / web-search handler, or null. */
    static Intent assistantIntent(Context c, String question) {
        if (c == null || question == null || question.isEmpty()) return null;
        PackageManager pm = c.getPackageManager();
        String[] actions = {RecognizerIntent.ACTION_WEB_SEARCH, Intent.ACTION_WEB_SEARCH};
        for (String action : actions) {
            Intent base = new Intent(action).putExtra(SearchManager.QUERY, question);
            List<ResolveInfo> hits;
            try {
                hits = pm.queryIntentActivities(base, 0);
            } catch (Throwable t) {
                continue;
            }
            for (ResolveInfo ri : hits) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(c.getPackageName()) || isNotAssistant(pkg)) continue;
                return new Intent(base).setPackage(pkg);
            }
        }
        return null;
    }

    private static boolean isNotAssistant(String pkg) {
        for (String p : NOT_ASSISTANTS) if (p.equals(pkg)) return true;
        return false;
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
        // "Bật nhạc" / "mở nhạc trẻ" mean play music, not an app whose name merely starts with "nhạc".
        if (!exactOnly && videoTarget(spoken) != null && !name.startsWith("video") && !name.startsWith("clip")) {
            exactOnly = true;
        }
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
        MAIN.removeCallbacks(IDLE_RELEASE);
        MAIN.postDelayed(IDLE_RELEASE, TTS_IDLE_MS);
    }

    /** Called before listening, so the microphone does not pick up our own reply. */
    static void silence() {
        pending = null;
        if (tts != null && ttsReady) tts.stop();
    }

    private static void release() {
        MAIN.removeCallbacks(IDLE_RELEASE);
        if (tts != null) tts.shutdown();
        tts = null;
        ttsReady = false;
        pending = null;
    }
}
