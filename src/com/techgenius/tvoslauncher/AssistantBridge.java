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
    private static final long STEP_MS = 200L;
    private static final long STABLE_MS = 1100L;
    private static final long MAX_MS = 15_000L;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static Runnable poll;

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
        final long start = SystemClock.elapsedRealtime();
        poll = new Runnable() {
            String query;
            String lastSeen = "";
            long since;
            long lastWindow = start;

            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                List<String> texts = new ArrayList<>();
                if (readTexts(service, texts)) lastWindow = now;
                String seen = texts.toString();
                if (!seen.equals(lastSeen)) {
                    Log.i(TAG, "texts=" + seen);
                    lastSeen = seen;
                }
                String found = queryFrom(texts);
                if (found != null && !found.equals(query)) {
                    query = found;
                    since = now;
                }
                boolean done = query != null && (now - since >= STABLE_MS || found == null);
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
        try {
            for (AccessibilityWindowInfo w : service.getWindows()) {
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null || root.getPackageName() == null
                        || !KATNISS.contentEquals(root.getPackageName())) continue;
                present = true;
                collect(root, out, 0);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "read windows", e);
        }
        return present;
    }

    private static void collect(AccessibilityNodeInfo node, List<String> out, int depth) {
        if (node == null || depth > 25 || out.size() >= 40) return;
        CharSequence text = node.getText();
        if (node.isVisibleToUser() && text != null && text.length() > 0) out.add(text.toString());
        for (int i = 0; i < node.getChildCount(); i++) collect(node.getChild(i), out, depth + 1);
    }

    private static void closeThenSearch(final AccessibilityService service, final String query, final int tries) {
        if (tries < 3 && readTexts(service, new ArrayList<String>())) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            HANDLER.postDelayed(() -> closeThenSearch(service, query, tries + 1), 350L);
            return;
        }
        Log.i(TAG, "search=" + query);
        try {
            service.startActivity(new Intent(service, SearchOverlayActivity.class)
                    .putExtra("q", query)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (RuntimeException e) {
            Log.w(TAG, "open search", e);
        }
    }
}
