package com.techgenius.tvoslauncher;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Widget "Sports TV": popup là danh sách kênh lấy từ playlist IPTV (M3U/M3U8) động của người dùng.
 * Danh sách được tải lại khi mở popup, định kỳ ở nền, và lưu cache để dùng khi mất mạng.
 */
final class NetTvWidget {
    // FPT Play vẫn được dùng bởi hàng "tiếp tục xem" (SceneHome / MediaWatchService).
    static final String PKG = "net.fptplay.ottbox";
    static final String APP_NAME = "FPT Play";
    static final String ACTIVITY = null; // dùng màn hình khởi động mặc định

    // ------------------------------------------------------------------ cấu hình
    static final String PREFS = "nettv_iptv";
    static final String K_URL = "url", K_PLAYER = "player", K_TIME = "loaded_at";
    static final String DEFAULT_URL = "https://bongda-1.onrender.com/phalang.m3u";
    /** Giá trị đặc biệt: phát ngay trong launcher bằng IptvPlayerActivity. */
    static final String PLAYER_BUILTIN = "builtin";
    /** Mặc định dùng trình phát tích hợp; có thể đổi sang VLC/Kodi/MX trong Cài đặt. */
    static final String DEFAULT_PLAYER = PLAYER_BUILTIN;
    private static final String CACHE_FILE = "iptv_cache.m3u";
    private static final long MIN_REFRESH_MS = 60_000L;          // mở popup: tải lại nếu bản cũ hơn 1 phút
    private static final long PERIODIC_MS = 30 * 60_000L;        // nền: 30 phút một lần
    private static final int MAX_BYTES = 8 * 1024 * 1024;

    static final class Channel {
        String name, url, group, logo;
        /** Header riêng của luồng (User-Agent, Referer...), rỗng nếu không có. */
        Map<String, String> headers = new LinkedHashMap<>();
    }

    // ------------------------------------------------------------------ trạng thái
    private static volatile List<Channel> channels = new ArrayList<>();
    private static volatile boolean fetching = false;
    private static volatile boolean pendingForce = false;
    private static volatile String lastError = null;
    private static volatile long loadedAt = 0L;
    private static boolean periodicScheduled = false;
    /** Dựng lại thẻ widget trên màn hình chính (đặt khi tạo thẻ). */
    private static Runnable cardBinder = null;
    /** Đặt khi popup đang mở: dựng lại danh sách + dòng trạng thái. */
    private static Runnable dialogUpdater = null;

    /** Bật khi người dùng bấm Quay lại ở trình phát: MainActivity mở lại popup Sports TV thay vì dừng ở màn hình chính. */
    private static volatile boolean reopenRequested = false;
    /** Kênh vừa phát từ popup, để đặt lại tiêu điểm đúng dòng khi mở lại. */
    private static volatile String lastPlayedUrl = null;

    /** Trình phát gọi khi người dùng bấm Quay lại (không gọi khi bấm Home). */
    static void requestReopen() {
        if (lastPlayedUrl != null) reopenRequested = true;
    }

    /** MainActivity.onResume gọi: nếu vừa quay về từ trình phát bằng nút Quay lại thì hiện lại popup. */
    static void reopenIfRequested(final MainActivity a) {
        if (!reopenRequested) return;
        reopenRequested = false;
        a.handler.post(() -> showChannelDialog(a));
    }

    private NetTvWidget() {}

    private static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private static boolean installed(Context c, String pkg) {
        try { c.getPackageManager().getApplicationInfo(pkg, 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    static String getUrl(Context c) {
        String u = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_URL, DEFAULT_URL);
        return u == null || u.trim().isEmpty() ? DEFAULT_URL : u.trim();
    }

    /** Đổi link playlist: xóa bản lưu cũ để lần mở tới tải list mới. */
    static void setUrl(Context c, String u) {
        u = u == null ? "" : u.trim();
        if (u.isEmpty()) u = DEFAULT_URL;
        if (u.equals(getUrl(c))) return;
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(K_URL, u).remove(K_TIME).apply();
        new File(c.getFilesDir(), CACHE_FILE).delete();
        channels = new ArrayList<>();
        loadedAt = 0L;
        lastError = null;
    }

    static String urlSummary(Context c) {
        String u = getUrl(c);
        try {
            String host = Uri.parse(u).getHost();
            return host != null ? host : u;
        } catch (Exception e) {
            return u;
        }
    }

    static String getPlayer(Context c) {
        String p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_PLAYER, DEFAULT_PLAYER);
        return p == null ? "" : p;
    }

    private static final String[][] PLAYERS = {
        {"Trình phát tích hợp", PLAYER_BUILTIN},
        {"VLC", "org.videolan.vlc"},
        {"Kodi", "org.xbmc.kodi"},
        {"MX Player", "com.mxtech.videoplayer.ad"},
        {"Hỏi mỗi lần", ""},
    };

    static String playerLabel(Context c) {
        String p = getPlayer(c);
        for (String[] pl : PLAYERS) if (pl[1].equals(p)) return pl[0];
        return p.isEmpty() ? "Hỏi mỗi lần" : p;
    }

    static void promptUrlDialog(final Context c, final Runnable onSaved) {
        final EditText et = new EditText(c);
        et.setHint("https://.../danh-sach.m3u");
        et.setText(getUrl(c));
        et.setSingleLine(true);
        AlertDialog ad = new AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Thêm playlist (Sports TV)")
                .setMessage("Nhập link danh sách M3U/M3U8. Widget Sports TV (thẻ ngoài và popup) sẽ tự cập nhật theo danh sách này.")
                .setView(et)
                .setPositiveButton("Lưu", (dlg, w) -> {
                    String v = et.getText() == null ? "" : et.getText().toString().trim();
                    if (!(v.startsWith("http://") || v.startsWith("https://"))) {
                        Toast.makeText(c, "Link phải bắt đầu bằng http:// hoặc https://", Toast.LENGTH_LONG).show();
                        return;
                    }
                    setUrl(c, v);
                    if (onSaved != null) onSaved.run();
                })
                .setNeutralButton("Mặc định", (dlg, w) -> {
                    setUrl(c, DEFAULT_URL);
                    if (onSaved != null) onSaved.run();
                })
                .setNegativeButton("Hủy", null)
                .show();
        Ui.setupDialogEditText(et, ad);
    }

    static void promptPlayerDialog(final Context c, final Runnable onSaved) {
        String cur = getPlayer(c);
        int sel = 0;
        final String[] labels = new String[PLAYERS.length];
        for (int i = 0; i < PLAYERS.length; i++) {
            boolean ok = PLAYERS[i][1].isEmpty() || PLAYER_BUILTIN.equals(PLAYERS[i][1]) || installed(c, PLAYERS[i][1]);
            labels[i] = PLAYERS[i][0] + (ok ? "" : " (chưa cài)");
            if (PLAYERS[i][1].equals(cur)) sel = i;
        }
        new AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Ứng dụng phát kênh IPTV")
                .setSingleChoiceItems(labels, sel, (dlg, which) -> {
                    c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putString(K_PLAYER, PLAYERS[which][1]).apply();
                    dlg.dismiss();
                    if (onSaved != null) onSaved.run();
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    // ------------------------------------------------------------------ phân tích M3U
    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9_-]+)=\"([^\"]*)\"");

    private static String normHeader(String k) {
        String l = k.trim().toLowerCase(Locale.ROOT);
        if (l.equals("user-agent") || l.equals("http-user-agent")) return "User-Agent";
        if (l.equals("referer") || l.equals("referrer") || l.equals("http-referrer") || l.equals("http-referer")) return "Referer";
        if (l.equals("origin") || l.equals("http-origin")) return "Origin";
        if (l.equals("cookie") || l.equals("http-cookie")) return "Cookie";
        return k.trim();
    }

    private static String decodeLoose(String v) {
        if (v.indexOf('%') < 0) return v;
        try { return java.net.URLDecoder.decode(v.replace("+", "%2B"), "UTF-8"); }
        catch (Exception e) { return v; }
    }

    /** Dạng "k=v&k=v" (Kodi stream_headers hoặc phần sau dấu | của link). */
    private static void parseHeaderString(String s, Map<String, String> out) {
        for (String part : s.split("&")) {
            int i = part.indexOf('=');
            if (i <= 0) continue;
            out.put(normHeader(decodeLoose(part.substring(0, i))), decodeLoose(part.substring(i + 1)).trim());
        }
    }

    static List<Channel> parseM3u(String text) {
        List<Channel> out = new ArrayList<>();
        if (text == null) return out;
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        String name = null, group = null, logo = null, extGroup = null;
        Map<String, String> pending = new LinkedHashMap<>();
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF")) {
                name = null; group = null; logo = null;
                Matcher m = ATTR.matcher(line);
                String tvgName = null;
                while (m.find()) {
                    String k = m.group(1).toLowerCase(Locale.ROOT), v = m.group(2).trim();
                    if (k.equals("group-title")) group = v;
                    else if (k.equals("tvg-logo")) logo = v;
                    else if (k.equals("tvg-name")) tvgName = v;
                }
                int comma = line.lastIndexOf(',');
                if (comma >= 0 && comma < line.length() - 1) name = line.substring(comma + 1).trim();
                if (name == null || name.isEmpty()) name = tvgName;
            } else if (line.startsWith("#EXTGRP:")) {
                extGroup = line.substring(8).trim();
            } else if (line.startsWith("#EXTVLCOPT:")) {
                String o = line.substring(11);
                int i = o.indexOf('=');
                if (i > 0) {
                    String k = o.substring(0, i).trim().toLowerCase(Locale.ROOT), v = o.substring(i + 1).trim();
                    if (k.equals("http-user-agent") || k.equals("http-referrer") || k.equals("http-referer")
                            || k.equals("http-origin") || k.equals("http-cookie")) {
                        pending.put(normHeader(k), v);
                    }
                }
            } else if (line.startsWith("#EXTHTTP:")) {
                try {
                    org.json.JSONObject jo = new org.json.JSONObject(line.substring(9).trim());
                    java.util.Iterator<String> it = jo.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        pending.put(normHeader(k), jo.optString(k));
                    }
                } catch (Exception ignored) {
                }
            } else if (line.startsWith("#KODIPROP:")) {
                String o = line.substring(10);
                int i = o.indexOf('=');
                if (i > 0) {
                    String k = o.substring(0, i).trim().toLowerCase(Locale.ROOT);
                    if (k.equals("inputstream.adaptive.stream_headers") || k.equals("inputstream.adaptive.manifest_headers")) {
                        parseHeaderString(o.substring(i + 1), pending);
                    }
                }
            } else if (line.startsWith("#")) {
                continue; // #EXTM3U ...
            } else {
                String u = line;
                int pipe = u.indexOf('|'); // kiểu Kodi: url|User-Agent=...&Referer=...
                if (pipe > 0) {
                    parseHeaderString(u.substring(pipe + 1), pending);
                    u = u.substring(0, pipe);
                }
                if (!(u.startsWith("http://") || u.startsWith("https://") || u.startsWith("rtmp")
                        || u.startsWith("rtsp") || u.startsWith("udp") || u.startsWith("rtp"))) {
                    name = null; pending = new LinkedHashMap<>(); continue;
                }
                Channel ch = new Channel();
                ch.url = u;
                ch.name = (name == null || name.isEmpty()) ? u : name;
                ch.group = group != null && !group.isEmpty() ? group : (extGroup != null ? extGroup : "");
                ch.logo = logo == null ? "" : logo;
                ch.headers = pending;
                out.add(ch);
                name = null; group = null; logo = null;
                pending = new LinkedHashMap<>();
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ tải + cache
    private static String download(String urlStr) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000); // máy chủ miễn phí có thể mất lâu để thức dậy
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android TV) tvOSLauncher");
        try {
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new java.io.IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_BYTES) throw new java.io.IOException("List quá lớn");
                    bo.write(buf, 0, n);
                }
                return bo.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    private static void loadCache(Context c) {
        try {
            File f = new File(c.getFilesDir(), CACHE_FILE);
            if (!f.exists()) return;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            }
            List<Channel> l = parseM3u(bo.toString("UTF-8"));
            if (!l.isEmpty()) {
                channels = l;
                loadedAt = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(K_TIME, f.lastModified());
            }
        } catch (Throwable ignored) {
        }
    }

    private static void saveCache(Context c, String text) {
        try {
            File tmp = new File(c.getFilesDir(), CACHE_FILE + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.getBytes("UTF-8"));
            }
            File dst = new File(c.getFilesDir(), CACHE_FILE);
            if (!tmp.renameTo(dst)) {
                dst.delete();
                tmp.renameTo(dst);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Tải lại playlist ở nền. force=false thì bỏ qua nếu bản hiện có còn mới. */
    static void refresh(final MainActivity a, final boolean force) {
        if (fetching) {
            if (force) pendingForce = true; // đang tải dở (có thể là link cũ): tải lại khi xong
            return;
        }
        if (!force && !channels.isEmpty() && System.currentTimeMillis() - loadedAt < MIN_REFRESH_MS) return;
        fetching = true;
        a.handler.post(NetTvWidget::onChanged);
        final String u = getUrl(a);
        a.io.execute(() -> {
            try {
                String text = download(u);
                List<Channel> l = parseM3u(text);
                if (!u.equals(getUrl(a))) {
                    pendingForce = true; // link đã đổi trong lúc tải: bỏ kết quả cũ
                } else if (l.isEmpty()) {
                    lastError = "Danh sách trống";
                } else {
                    saveCache(a, text);
                    channels = l;
                    loadedAt = System.currentTimeMillis();
                    a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(K_TIME, loadedAt).apply();
                    lastError = null;
                }
            } catch (Throwable t) {
                lastError = "Không tải được danh sách";
            } finally {
                fetching = false;
                final boolean again = pendingForce;
                pendingForce = false;
                a.handler.post(() -> {
                    onChanged();
                    if (again) refresh(a, true);
                });
            }
        });
    }

    private static void schedulePeriodic(final MainActivity a) {
        if (periodicScheduled) return;
        periodicScheduled = true;
        a.handler.postDelayed(new Runnable() {
            @Override public void run() {
                Runnable b = cardBinder; // cập nhật "Còn ... phút" mỗi phút
                if (b != null) b.run();
                a.handler.postDelayed(this, 60_000L);
            }
        }, 60_000L);
        a.handler.postDelayed(new Runnable() {
            @Override public void run() {
                refresh(a, true);
                a.handler.postDelayed(this, PERIODIC_MS);
            }
        }, PERIODIC_MS);
    }

    private static String statusText() {
        if (fetching) return channels.isEmpty() ? "Đang tải danh sách…" : "Đang cập nhật…";
        String time = loadedAt > 0
                ? new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(loadedAt)) : "";
        if (lastError != null) {
            return channels.isEmpty() ? lastError : lastError + " · dùng bản lưu " + time;
        }
        return channels.isEmpty() ? "Chưa có kênh" : "Cập nhật " + time;
    }

    /** Gọi trên luồng giao diện mỗi khi danh sách hoặc trạng thái đổi. */
    private static void onChanged() {
        Runnable b = cardBinder;
        if (b != null) b.run();
        Runnable u = dialogUpdater;
        if (u != null) u.run();
    }

    // ------------------------------------------------------------------ chương trình cho thẻ widget
    private static final java.util.TimeZone VN_TZ = java.util.TimeZone.getTimeZone("Asia/Ho_Chi_Minh");
    /** "15:30 - 09/12 | Tên trận (Giải) | BLV" */
    private static final Pattern PROG = Pattern.compile("^\\s*(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2})/(\\d{1,2})\\s*\\|\\s*(.+?)\\s*$");
    private static final Pattern LEAGUE = Pattern.compile("^(.*?)\\s*\\(([^)]*)\\)\\s*$");

    static final class Prog {
        Channel ch;
        String time = "", date = "", title = "", league = "";
        long startMs = Long.MAX_VALUE;
        boolean live, parsed;
    }

    private static Prog parseProg(Channel ch, long now) {
        Prog p = new Prog();
        p.ch = ch;
        p.live = !isUpcoming(ch);
        String rest = ch.name == null ? "" : ch.name;
        Matcher m = PROG.matcher(rest);
        if (m.matches()) {
            int hh = Integer.parseInt(m.group(1)), mi = Integer.parseInt(m.group(2));
            int dd = Integer.parseInt(m.group(3)), mo = Integer.parseInt(m.group(4));
            p.time = String.format(Locale.ROOT, "%02d:%02d", hh, mi);
            p.date = String.format(Locale.ROOT, "%02d/%02d", dd, mo);
            rest = m.group(5);
            java.util.Calendar cal = java.util.Calendar.getInstance(VN_TZ);
            cal.setTimeInMillis(now);
            int year = cal.get(java.util.Calendar.YEAR);
            cal.clear();
            cal.set(year, mo - 1, dd, hh, mi, 0);
            long t = cal.getTimeInMillis();
            if (t < now - 200L * 86400000L) {
                cal.set(java.util.Calendar.YEAR, year + 1);
                t = cal.getTimeInMillis();
            } else if (t > now + 200L * 86400000L) {
                cal.set(java.util.Calendar.YEAR, year - 1);
                t = cal.getTimeInMillis();
            }
            p.startMs = t;
            p.parsed = true;
        }
        int bar = rest.lastIndexOf('|'); // bỏ phần "| TÊN BLV" ở cuối
        if (bar > 0) rest = rest.substring(0, bar).trim();
        Matcher lm = LEAGUE.matcher(rest);
        if (lm.matches()) {
            p.title = lm.group(1).trim();
            p.league = lm.group(2).trim();
        } else {
            p.title = rest;
        }
        return p;
    }

    /** Đang phát lên trước, sau đó các trận sắp diễn ra theo giờ bắt đầu. Bỏ trận chưa có luồng mà đã quá giờ. */
    private static List<Prog> programs() {
        long now = System.currentTimeMillis();
        List<Prog> live = new ArrayList<>(), soon = new ArrayList<>();
        for (Channel c : channels) {
            Prog p = parseProg(c, now);
            if (p.live) live.add(p);
            else if (!(p.parsed && p.startMs < now - 3L * 3600000L)) soon.add(p);
        }
        java.util.Collections.sort(soon, (x, y) -> Long.compare(x.startMs, y.startMs));
        live.addAll(soon);
        return live;
    }

    private static String untilText(long startMs, long now) {
        long min = (startMs - now) / 60000L;
        if (min <= 0) return "Sắp bắt đầu";
        if (min < 60) return "Còn " + min + " phút";
        if (min < 24 * 60) return "Còn " + (min / 60) + " giờ " + (min % 60) + " phút";
        return "Còn " + (min / (24 * 60)) + " ngày";
    }

    private static String todayDate() {
        SimpleDateFormat f = new SimpleDateFormat("dd/MM", Locale.ROOT);
        f.setTimeZone(VN_TZ);
        return f.format(new Date());
    }

    private static void bindCard(MainActivity a, TextView badge, TextView headline, TextView sub, LinearLayout rows) {
        rows.removeAllViews();
        List<Prog> ps = programs();
        int liveCount = 0;
        for (Prog p : ps) if (p.live) liveCount++;
        badge.setText(liveCount > 0 ? "● " + liveCount + " LIVE" : "");
        if (ps.isEmpty()) {
            headline.setText(fetching ? "Đang tải danh sách…" : "Chưa có chương trình");
            sub.setText(statusText());
            return;
        }
        long now = System.currentTimeMillis();
        String today = todayDate();
        Prog first = ps.get(0);
        if (first.live) {
            headline.setText("Đang phát: " + first.title);
            sub.setText("Trực tiếp" + (first.league.isEmpty() ? (first.time.isEmpty() ? "" : "  ·  từ " + first.time)
                    : "  ·  " + first.league));
        } else {
            headline.setText("Sắp tới: " + first.title);
            String when = first.parsed ? untilText(first.startMs, now) + "  ·  " + first.time
                    + (first.date.equals(today) ? "" : "  ·  " + first.date) : "Chưa bắt đầu";
            sub.setText(when);
        }
        for (int i = 1; i < ps.size() && i <= 2; i++) {
            Prog p = ps.get(i);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            TextView t = new TextView(a);
            if (p.live) {
                t.setText("LIVE");
                t.setTextColor(0xFF4ADE80);
            } else {
                t.setText(p.parsed ? (p.date.equals(today) ? p.time : p.date + " " + p.time) : "—");
                t.setTextColor(0xCCFFD60A);
            }
            t.setTextSize(2, 9f);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            t.setSingleLine(true);
            t.setIncludeFontPadding(false);
            t.setMinWidth(dp(a, 56));
            row.addView(t, new LinearLayout.LayoutParams(-2, -2));

            TextView n = new TextView(a);
            n.setText(p.title);
            n.setTextColor(0xCCFFFFFF);
            n.setTextSize(2, 9.2f);
            n.setTypeface(Ui.font(a, "semibold"));
            n.setSingleLine(true);
            n.setIncludeFontPadding(false);
            n.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));

            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.topMargin = dp(a, 3);
            rows.addView(row, rp);
        }
    }

    // ------------------------------------------------------------------ thẻ trên dashboard
    static View createCard(final MainActivity a) {
        FrameLayout card = (FrameLayout) HomeDashboard.createBaseGlassCard(a, 0xFFE11D48);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout headerRow = new LinearLayout(a);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView header = new TextView(a);
        HomeDashboard.styleUnifiedWidgetHeader(a, null, header, "SPORTS TV");
        headerRow.addView(header, new LinearLayout.LayoutParams(0, -2, 1f));
        final TextView badge = new TextView(a);
        badge.setTextColor(0xFF4ADE80);
        badge.setTextSize(2, 9f);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        badge.setSingleLine(true);
        headerRow.addView(badge, new LinearLayout.LayoutParams(-2, -2));
        col.addView(headerRow, new LinearLayout.LayoutParams(-1, -2));

        final TextView headline = new TextView(a);
        headline.setTextColor(0xFFFFFFFF);
        headline.setTextSize(2, 12.5f);
        headline.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        headline.setSingleLine(true);
        headline.setIncludeFontPadding(false);
        headline.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.topMargin = dp(a, 4);
        col.addView(headline, hp);

        final TextView sub = new TextView(a);
        sub.setTextColor(0xB8FFFFFF);
        sub.setTextSize(2, 9.8f);
        sub.setSingleLine(true);
        sub.setIncludeFontPadding(false);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(sub, new LinearLayout.LayoutParams(-1, -2));

        final LinearLayout rows = new LinearLayout(a);
        rows.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = dp(a, 4);
        col.addView(rows, rlp);

        card.addView(col, new FrameLayout.LayoutParams(-1, -1));
        card.setOnClickListener(v -> showChannelDialog(a));

        final Runnable binder = () -> bindCard(a, badge, headline, sub, rows);
        cardBinder = binder;
        binder.run();

        // Nạp cache ngay (nhanh), rồi tải bản mới ở nền.
        if (channels.isEmpty()) {
            a.io.execute(() -> {
                loadCache(a);
                a.handler.post(() -> {
                    onChanged();
                    refresh(a, false);
                });
            });
        } else {
            refresh(a, false);
        }
        schedulePeriodic(a);
        return card;
    }

    // ------------------------------------------------------------------ popup danh sách kênh
    private static void showChannelDialog(final MainActivity a) {
        final Dialog d = HomeDashboard.createNativeGlassDialog(a);

        LinearLayout panel = HomeDashboard.createModalContainer(a, dp(a, 580));
        LinearLayout headerRow = new LinearLayout(a);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setClipChildren(false);
        headerRow.setClipToPadding(false);

        LinearLayout titleCol = new LinearLayout(a);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(a);
        title.setText("SPORTS TV");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(2, 20f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleCol.addView(title);

        final TextView status = new TextView(a);
        status.setTextColor(0xB8FFFFFF);
        status.setTextSize(2, 10f);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(-1, -2);
        stp.topMargin = dp(a, 2);
        titleCol.addView(status, stp);
        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        // Góc phải: thêm playlist của người dùng. Lưu xong thì thẻ ngoài widget cũng đổi theo.
        TextView addPl = HomeDashboard.createActionPill(a, "+  Thêm playlist");
        addPl.setOnClickListener(v -> promptUrlDialog(a, () -> {
            onChanged();      // xóa danh sách cũ ngay trên thẻ + popup
            refresh(a, true); // tải playlist mới, xong sẽ đồng bộ lại cả thẻ ngoài
        }));
        headerRow.addView(addPl, new LinearLayout.LayoutParams(-2, -2));
        panel.addView(headerRow, new LinearLayout.LayoutParams(-1, -2));

        final LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);

        final Runnable rebuild = new Runnable() {
            @Override public void run() {
                status.setText(statusText());
                View f = col.getFocusedChild();
                int focusIdx = f == null ? -1 : col.indexOfChild(f);
                col.removeAllViews();

                TextView reload = HomeDashboard.createActionPill(a, "↻  Làm mới danh sách");
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
                rl.topMargin = dp(a, 6);
                reload.setOnClickListener(v -> refresh(a, true));
                col.addView(reload, rl);

                List<Channel> list = channels;
                int playedIdx = -1;
                String lastGroup = null;
                for (int i = 0; i < list.size(); i++) {
                    final Channel ch = list.get(i);
                    String g = ch.group == null ? "" : ch.group;
                    if (!g.equals(lastGroup)) {
                        lastGroup = g;
                        if (!g.isEmpty()) {
                            TextView gh = new TextView(a);
                            gh.setText(g.toUpperCase(Locale.getDefault()));
                            gh.setTextColor(0x99FFFFFF);
                            gh.setTextSize(2, 9.5f);
                            gh.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                            LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, -2);
                            gp.topMargin = dp(a, 12);
                            col.addView(gh, gp);
                        }
                    }
                    TextView row = HomeDashboard.createActionPill(a, ch.name);
                    attachLogo(a, row, ch.logo);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                    rlp.topMargin = dp(a, 6);
                    if (focusIdx < 0 && playedIdx < 0 && ch.url != null && ch.url.equals(lastPlayedUrl)) {
                        playedIdx = col.getChildCount(); // vị trí dòng sắp thêm
                    }
                    row.setOnClickListener(v -> {
                        d.dismiss();
                        lastPlayedUrl = ch.url;
                        reopenRequested = false;
                        playChannel(a, ch);
                    });
                    col.addView(row, rlp);
                }

                int target = focusIdx;
                if (target < 0 && playedIdx >= 0) target = playedIdx; // mở lại: về đúng kênh vừa xem
                if (target < 0) target = col.getChildCount() > 1 ? 1 : 0; // lần đầu: kênh đầu tiên
                target = Math.min(target, col.getChildCount() - 1);
                for (int k = target; k >= 0; k--) {
                    View cand = col.getChildAt(k);
                    if (cand.isFocusable()) { cand.post(cand::requestFocus); break; }
                }
            }
        };

        HomeDashboard.addModalScrollList(a, panel, col, 310, 10);
        rebuild.run();
        HomeDashboard.presentNativeGlassDialog(a, d, panel);
        // presentNativeGlassDialog tự đặt listener đóng, nên tự gỡ updater khi popup không còn hiện.
        dialogUpdater = new Runnable() {
            @Override public void run() {
                if (d.isShowing()) rebuild.run();
                else if (dialogUpdater == this) dialogUpdater = null;
            }
        };
        refresh(a, false); // mở popup: tải lại nếu bản đã cũ
    }

    // ------------------------------------------------------------------ logo kênh
    private static final android.util.LruCache<String, Bitmap> LOGOS = new android.util.LruCache<>(96);
    private static final ExecutorService LOGO_POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "iptv-logo");
        t.setDaemon(true);
        return t;
    });

    private static void setLogo(MainActivity a, TextView row, Bitmap b, int sz) {
        float r = b.getWidth() / (float) Math.max(1, b.getHeight());
        int w = r >= 1f ? sz : Math.round(sz * r);
        int h = r >= 1f ? Math.round(sz / r) : sz;
        BitmapDrawable d = new BitmapDrawable(a.getResources(), b);
        d.setBounds(0, 0, Math.max(1, w), Math.max(1, h));
        row.setCompoundDrawables(d, null, null, null);
    }

    /** Thêm logo kênh (tvg-logo) bên trái dòng; tải ở nền, có cache. Tên dài hiện tối đa 2 dòng. */
    private static void attachLogo(final MainActivity a, final TextView row, final String url) {
        row.setMaxLines(2);
        row.setEllipsize(TextUtils.TruncateAt.END);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (url == null || url.isEmpty()) return;
        final int sz = dp(a, 40);
        row.setCompoundDrawablePadding(dp(a, 12));
        Bitmap cached = LOGOS.get(url);
        if (cached != null) {
            setLogo(a, row, cached, sz);
            return;
        }
        ColorDrawable ph = new ColorDrawable(0); // giữ chỗ để các dòng thẳng hàng
        ph.setBounds(0, 0, sz, sz);
        row.setCompoundDrawables(ph, null, null, null);
        row.setTag(url);
        LOGO_POOL.execute(() -> {
            Bitmap b = LOGOS.get(url);
            if (b == null) {
                b = Suggestions.image(a, url, "w300", 160);
                if (b != null) LOGOS.put(url, b);
            }
            final Bitmap fb = b;
            if (fb != null) {
                a.handler.post(() -> {
                    if (url.equals(row.getTag())) setLogo(a, row, fb, sz);
                });
            }
        });
    }

    // ------------------------------------------------------------------ phát kênh
    /** Link dạng /upcoming/ là trận chưa bắt đầu, chưa có luồng thật. */
    private static boolean isUpcoming(Channel ch) {
        return ch.url != null && ch.url.contains("/upcoming/");
    }

    private static void openBuiltIn(MainActivity a, Channel ch) {
        List<Channel> playable = new ArrayList<>();
        int idx = 0;
        for (Channel c : channels) {
            if (isUpcoming(c)) continue;
            if (c.url != null && c.url.equals(ch.url)) idx = playable.size();
            playable.add(c);
        }
        if (playable.isEmpty()) playable.add(ch);
        IptvPlayerActivity.setPlaylist(playable, idx);
        a.startActivity(new Intent(a, IptvPlayerActivity.class));
    }

    private static void playChannel(final MainActivity a, final Channel ch) {
        if (isUpcoming(ch)) {
            Toast.makeText(a, "Trận chưa bắt đầu, chưa có luồng phát", Toast.LENGTH_SHORT).show();
            return;
        }
        if (PLAYER_BUILTIN.equals(getPlayer(a))) {
            openBuiltIn(a, ch);
            return;
        }
        if (ch.headers == null || ch.headers.isEmpty()) {
            launchPlayer(a, ch.name, ch.url);
            return;
        }
        // Luồng cần header riêng: phát qua proxy cục bộ (mở socket nên làm ngoài luồng giao diện).
        a.io.execute(() -> {
            final String u = IptvProxy.wrap(ch.url, ch.headers);
            a.handler.post(() -> launchPlayer(a, ch.name, u));
        });
    }

    private static void launchPlayer(MainActivity a, String name, String url) {
        Uri uri = Uri.parse(url);
        String player = getPlayer(a);
        Intent it = new Intent(Intent.ACTION_VIEW);
        it.setDataAndType(uri, "video/*");
        it.putExtra("title", name);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (!player.isEmpty() && installed(a, player)) {
                it.setPackage(player);
                a.startActivity(it);
            } else {
                Intent chooser = Intent.createChooser(it, name);
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(chooser);
            }
        } catch (ActivityNotFoundException e) {
            Toast.makeText(a, "Chưa có ứng dụng phát video (VLC, Kodi…)", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(a, "Không mở được kênh " + name, Toast.LENGTH_SHORT).show();
        }
    }

    // FPT Play là ứng dụng TV (leanback) nên thử getLeanbackLaunchIntentForPackage trước.
    static void open(MainActivity a) {
        try {
            PackageManager pm = a.getPackageManager();
            Intent it = null;
            if (ACTIVITY != null) {
                it = new Intent();
                it.setClassName(PKG, ACTIVITY);
                if (it.resolveActivity(pm) == null) it = null;
            }
            if (it == null) it = pm.getLeanbackLaunchIntentForPackage(PKG);
            if (it == null) it = pm.getLaunchIntentForPackage(PKG);
            if (it == null) {
                Toast.makeText(a, APP_NAME + " chưa được cài đặt", Toast.LENGTH_SHORT).show();
                return;
            }
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(it);
        } catch (Exception e) {
            Toast.makeText(a, "Không thể mở " + APP_NAME, Toast.LENGTH_SHORT).show();
        }
    }
}
