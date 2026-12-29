package com.techgenius.tvoslauncher;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Đọc câu "tìm ..." mà Google Assistant vừa nghe được, đóng Assistant và mở tìm kiếm của launcher.
 * Nói thẳng tên phim cũng tìm; lệnh điều khiển (bật, tắt, mở, tăng...) để Google xử lý.
 */
final class AssistantBridge {
    private static final String TAG = "TvosAsst";
    private static final String KATNISS = "com.google.android.katniss";
    private static final Pattern COMMAND = Pattern.compile(
            "^(?:(?:tìm kiếm|tìm|search for|search)\\s+)+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /** Câu mở đầu bằng các cụm này là lệnh/câu hỏi cho Google, không phải từ khóa tìm kiếm. */
    private static final Pattern FOR_GOOGLE = Pattern.compile(
            "^(?:bật|tắt|mở|đóng|tăng|giảm|dừng|tạm dừng|tiếp tục|phát|chuyển|đặt|hẹn|nhắc|gọi|tua|âm lượng"
                    + "|thời tiết|mấy giờ|bây giờ|hôm nay|ngày mai|xin lỗi|tôi|bạn|thử nói|đang nghe"
                    + "|turn|open|play|pause|stop|set|volume|what|how)(?![\\p{L}]).*",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final long STEP_MS = 150L;
    private static final long STABLE_MS = 500L;
    private static final long MAX_MS = 15_000L;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static Runnable poll;
    private static boolean released;
    private static int nodes;
    private static int hidden;
    private static String lastStats = "";

    private AssistantBridge() {
    }

    static boolean isEnabled(Context c) {
        return c.getSharedPreferences("assistant_bridge", Context.MODE_PRIVATE).getBoolean("on", true);
    }

    static void setEnabled(Context c, boolean on) {
        c.getSharedPreferences("assistant_bridge", Context.MODE_PRIVATE).edit().putBoolean("on", on).apply();
    }

    static void onWindowChanged(final AccessibilityService service, CharSequence pkg) {
        if (pkg != null) Log.i(TAG, "window pkg=" + pkg);
        if (poll != null || !isEnabled(service)) return;
        // Lớp phủ của Assistant có thể chỉ phát WINDOWS_CHANGED (không có tên gói): dò trong danh sách cửa sổ.
        if ((pkg == null || !KATNISS.contentEquals(pkg)) && !readTexts(service, new ArrayList<String>())) return;
        Log.i(TAG, "assistant detected");
        released = false;
        final long start = SystemClock.elapsedRealtime();
        poll = new Runnable() {
            String query;
            String lastSeen = "";
            long since;
            String first = "";
            long lastWindow = start;

            @Override
            public void run() {
                try {
                    step();
                } catch (Throwable t) {
                    // Không để một lỗi làm "kẹt" poll khiến các lần bấm mic sau bị bỏ qua.
                    Log.w(TAG, "poll", t);
                    poll = null;
                }
            }

            private void step() {
                long now = SystemClock.elapsedRealtime();
                List<String> texts = new ArrayList<>();
                if (readTexts(service, texts)) lastWindow = now;
                String seen = texts.toString();
                if (!seen.equals(lastSeen)) {
                    Log.i(TAG, "texts=" + seen);
                    lastSeen = seen;
                }
                String found = queryFrom(texts);
                // Có thêm chữ gợi ý trên màn hình: vẫn nhận dòng đầu nếu nó đang dài dần ra theo lời nói.
                if (found == null && texts.size() > 1) {
                    String head = texts.get(0).trim();
                    String low = head.toLowerCase(java.util.Locale.ROOT);
                    if (!first.isEmpty() && low.startsWith(first) && low.length() > first.length()) {
                        found = queryFrom(java.util.Collections.singletonList(head));
                    } else if (query != null && head.equalsIgnoreCase(query)) {
                        found = query;
                    }
                }
                if (!texts.isEmpty() && first.isEmpty()) first = texts.get(0).trim().toLowerCase(java.util.Locale.ROOT);
                if (found != null && !found.equals(query)) {
                    query = found;
                    since = now;
                }
                // Chữ biến mất trong chốc lát chưa phải là nói xong.
                boolean done = query != null && (now - since >= (released ? 250L : STABLE_MS) || (found == null && now - since >= 500L));
                if (done) {
                    poll = null;
                    closeThenSearch(service, query, 0);
                } else if (now - start > MAX_MS || now - lastWindow > 2000L) {
                    poll = null;
                } else {
                    HANDLER.postDelayed(this, STEP_MS);
                }
            }
        };
        HANDLER.post(poll);
    }

    /** Chỉ theo dõi, không nuốt phím: nhả mic thì không cần đợi lâu nữa. */
    static void onKey(android.view.KeyEvent e) {
        if (poll == null || e == null || e.getAction() != android.view.KeyEvent.ACTION_UP) return;
        int code = e.getKeyCode();
        Log.i(TAG, "key up=" + code);
        if (code == android.view.KeyEvent.KEYCODE_SEARCH || code == android.view.KeyEvent.KEYCODE_ASSIST
                || code == android.view.KeyEvent.KEYCODE_VOICE_ASSIST) {
            released = true;
        }
    }

    /** Từ khóa cần tìm, hoặc null nếu nên để Google xử lý. */
    private static String queryFrom(List<String> texts) {
        for (String t : texts) {
            Matcher m = COMMAND.matcher(Normalizer.normalize(t, Normalizer.Form.NFC).trim());
            if (m.matches()) return m.group(1).trim();
        }
        // Không có chữ "tìm": chỉ nhận khi màn hình có đúng một dòng (câu đang nghe), tránh đọc nhầm thẻ kết quả.
        if (texts.size() != 1) return null;
        String said = Normalizer.normalize(texts.get(0), Normalizer.Form.NFC).trim();
        return said.length() < 2 || FOR_GOOGLE.matcher(said).matches() ? null : said;
    }

    /** Trả về true nếu còn cửa sổ của Assistant. */
    private static boolean readTexts(AccessibilityService service, List<String> out) {
        boolean present = false;
        int windows = 0;
        nodes = 0;
        hidden = 0;
        try {
            // Không nghe sự kiện đổi nội dung nên bộ đệm Trợ năng có thể cũ: xóa trước khi đọc.
            if (android.os.Build.VERSION.SDK_INT >= 33) service.clearCache();
            for (AccessibilityWindowInfo w : service.getWindows()) {
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null || root.getPackageName() == null
                        || !KATNISS.contentEquals(root.getPackageName())) continue;
                present = true;
                windows++;
                root.refresh();
                collect(root, out, 0);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "read windows", e);
        }
        String stats = "windows=" + windows + " nodes=" + nodes + " hidden=" + hidden;
        if (!stats.equals(lastStats)) {
            Log.i(TAG, stats);
            lastStats = stats;
        }
        return present;
    }

    private static void collect(AccessibilityNodeInfo node, List<String> out, int depth) {
        if (node == null || depth > 25 || out.size() >= 40) return;
        nodes++;
        CharSequence text = node.getText();
        if (text != null && text.length() > 0) {
            if (node.isVisibleToUser()) out.add(text.toString());
            else hidden++;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) child.refresh();
            collect(child, out, depth + 1);
        }
    }

    private static void closeThenSearch(final AccessibilityService service, final String query, final int tries) {
        if (tries < 3 && readTexts(service, new ArrayList<String>())) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            // Mở ngay khi Assistant đóng, không chờ đủ 350 ms.
            waitClosed(service, query, tries + 1, SystemClock.elapsedRealtime() + 350L);
            return;
        }
        Log.i(TAG, "search=" + query);
        openSearch(service, query);
        guard(service, query, SystemClock.elapsedRealtime() + 3000L, 2);
    }

    private static void waitClosed(final AccessibilityService service, final String query,
                                   final int tries, final long until) {
        HANDLER.postDelayed(() -> {
            if (SystemClock.elapsedRealtime() < until && readTexts(service, new ArrayList<String>())) {
                waitClosed(service, query, tries, until);
            } else {
                closeThenSearch(service, query, tries);
            }
        }, 60L);
    }

    private static void openSearch(AccessibilityService service, String query) {
        try {
            service.startActivity(new Intent(service, SearchOverlayActivity.class)
                    .putExtra("q", query)
                    .putExtra("now", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (RuntimeException e) {
            Log.w(TAG, "open search", e);
        }
    }

    /** Google có thể mở kết quả của nó muộn, đè lên launcher: đóng rồi mở lại (tối đa vài lần). */
    private static void guard(final AccessibilityService service, final String query,
                              final long until, final int left) {
        HANDLER.postDelayed(() -> {
            if (left <= 0 || SystemClock.elapsedRealtime() > until) return;
            if (!readTexts(service, new ArrayList<String>())) {
                guard(service, query, until, left);
                return;
            }
            Log.i(TAG, "assistant came back");
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            HANDLER.postDelayed(() -> {
                openSearch(service, query);
                guard(service, query, until, left - 1);
            }, 350L);
        }, 400L);
    }
}
