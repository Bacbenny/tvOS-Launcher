package com.techgenius.tvoslauncher;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Proxy HTTP cục bộ (127.0.0.1) để gắn header riêng (User-Agent, Referer, Origin, Cookie...) cho luồng IPTV.
 * Các app phát (VLC, Kodi, MX...) không nhận header qua intent, nên launcher phát lại luồng qua proxy này:
 * mỗi yêu cầu lên máy chủ gốc đều mang header đã khai báo. Playlist HLS (.m3u8) được viết lại để
 * phân đoạn và khóa cũng đi qua proxy với cùng header.
 */
final class IptvProxy {
    private static ServerSocket server;
    private static int port;
    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "iptv-proxy");
        t.setDaemon(true);
        return t;
    });
    private static final Map<String, Map<String, String>> SESSIONS =
            new LinkedHashMap<String, Map<String, String>>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Map<String, String>> e) {
                    return size() > 64;
                }
            };
    private static final Pattern URI_ATTR = Pattern.compile("URI=\"([^\"]+)\"");
    private static final int MAX_PLAYLIST = 4 * 1024 * 1024;

    private IptvProxy() {}

    /** Trả về địa chỉ cục bộ để đưa cho app phát. Không có header thì trả nguyên link gốc. Gọi ngoài luồng UI. */
    static String wrap(String upstream, Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return upstream;
        try {
            ensureStarted();
            String token = Integer.toHexString(headers.toString().hashCode());
            synchronized (SESSIONS) {
                SESSIONS.put(token, new LinkedHashMap<>(headers));
            }
            return proxied(token, upstream);
        } catch (Throwable t) {
            return upstream;
        }
    }

    private static synchronized void ensureStarted() throws IOException {
        if (server != null && !server.isClosed()) return;
        final ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        server = ss;
        port = ss.getLocalPort();
        Thread t = new Thread(() -> {
            while (!ss.isClosed()) {
                try {
                    final Socket s = ss.accept();
                    try {
                        POOL.execute(() -> handle(s));
                    } catch (RuntimeException rejected) {
                        try { s.close(); } catch (IOException ignored) { }
                    }
                } catch (IOException e) {
                    break;
                }
            }
            synchronized (IptvProxy.class) {
                if (server == ss) server = null;
            }
        }, "iptv-proxy-accept");
        t.setDaemon(true);
        t.start();
    }

    private static String proxied(String token, String abs) {
        String enc = Base64.encodeToString(abs.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        return "http://127.0.0.1:" + port + "/s/" + token + "/" + enc + extOf(abs);
    }

    /** Giữ đuôi file (.m3u8, .ts, .mp4...) để app phát đoán đúng định dạng. */
    private static String extOf(String url) {
        String p = url;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        int slash = p.lastIndexOf('/');
        int dot = p.lastIndexOf('.');
        if (dot < 0 || dot < slash) return "";
        String ext = p.substring(dot);
        if (ext.length() > 6) return "";
        for (int i = 1; i < ext.length(); i++) {
            if (!Character.isLetterOrDigit(ext.charAt(i))) return "";
        }
        return ext;
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 16384) break;
        }
        return (c == -1 && sb.length() == 0) ? null : sb.toString();
    }

    private static void status(OutputStream out, int code, String msg) throws IOException {
        out.write(("HTTP/1.1 " + code + " " + msg + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
        out.flush();
    }

    private static void handle(Socket s) {
        HttpURLConnection c = null;
        try (Socket sock = s) {
            sock.setSoTimeout(30000);
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();
            String reqLine = readLine(in);
            if (reqLine == null) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0], path = parts[1];
            Map<String, String> reqHeaders = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int i = line.indexOf(':');
                if (i > 0) reqHeaders.put(line.substring(0, i).trim().toLowerCase(Locale.ROOT), line.substring(i + 1).trim());
            }
            if (!path.startsWith("/s/")) { status(out, 404, "Not Found"); return; }
            String rest = path.substring(3);
            int slash = rest.indexOf('/');
            if (slash < 0) { status(out, 400, "Bad Request"); return; }
            String token = rest.substring(0, slash);
            String enc = rest.substring(slash + 1);
            int dot = enc.indexOf('.');
            if (dot >= 0) enc = enc.substring(0, dot);
            String upstream = new String(Base64.decode(enc, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING),
                    java.nio.charset.StandardCharsets.UTF_8);
            Map<String, String> hdrs;
            synchronized (SESSIONS) {
                hdrs = SESSIONS.get(token);
            }
            if (hdrs == null) { status(out, 410, "Gone"); return; }

            String cur = upstream;
            for (int hop = 0; hop < 6; hop++) {
                c = (HttpURLConnection) new URL(cur).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                boolean hasUa = false;
                for (Map.Entry<String, String> e : hdrs.entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                    if (e.getKey().equalsIgnoreCase("User-Agent")) hasUa = true;
                }
                if (!hasUa) c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android TV) tvOSLauncher");
                String range = reqHeaders.get("range");
                if (range != null) c.setRequestProperty("Range", range);
                int code = c.getResponseCode();
                if (code >= 300 && code < 400 && code != 304) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null) break;
                    cur = new URL(new URL(cur), loc).toString();
                    c.disconnect();
                    c = null;
                    continue;
                }
                break;
            }
            if (c == null) { status(out, 502, "Bad Gateway"); return; }

            int code = c.getResponseCode();
            InputStream body = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String ctype = c.getContentType();
            String lc = ctype == null ? "" : ctype.toLowerCase(Locale.ROOT);
            String curPath = cur.indexOf('?') >= 0 ? cur.substring(0, cur.indexOf('?')) : cur;
            boolean playlist = lc.contains("mpegurl") || lc.contains("m3u") || curPath.toLowerCase(Locale.ROOT).endsWith(".m3u8");
            boolean head = "HEAD".equals(method);

            StringBuilder h = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(code == 206 ? "Partial Content" : "OK").append("\r\n");
            if (ctype != null) h.append("Content-Type: ").append(ctype).append("\r\n");
            String cr = c.getHeaderField("Content-Range");
            if (cr != null) h.append("Content-Range: ").append(cr).append("\r\n");
            String ar = c.getHeaderField("Accept-Ranges");
            if (ar != null) h.append("Accept-Ranges: ").append(ar).append("\r\n");
            h.append("Connection: close\r\n");

            if (playlist && body != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = body.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_PLAYLIST) break;
                    bo.write(buf, 0, n);
                }
                byte[] data = bo.toByteArray();
                String text = new String(data, java.nio.charset.StandardCharsets.UTF_8);
                if (text.trim().startsWith("#EXTM3U")) {
                    data = rewrite(text, cur, token).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                }
                h.append("Content-Length: ").append(data.length).append("\r\n\r\n");
                out.write(h.toString().getBytes("ISO-8859-1"));
                if (!head) out.write(data);
                out.flush();
                return;
            }

            String cl = c.getHeaderField("Content-Length");
            if (cl != null) h.append("Content-Length: ").append(cl).append("\r\n");
            h.append("\r\n");
            out.write(h.toString().getBytes("ISO-8859-1"));
            out.flush();
            if (head || body == null) return;
            byte[] buf = new byte[32768];
            int n;
            while ((n = body.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        } catch (Throwable ignored) {
            // trình phát đóng kết nối hoặc máy chủ gốc lỗi: bỏ qua
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String rewrite(String text, String base, String token) {
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\\r?\\n", -1)) {
            String t = line.trim();
            if (t.isEmpty()) {
                sb.append(line);
            } else if (t.startsWith("#")) {
                Matcher m = URI_ATTR.matcher(line);
                StringBuffer b = new StringBuffer();
                while (m.find()) {
                    String ref = m.group(1);
                    String rep = ref.startsWith("data:") ? ref : proxiedRef(token, base, ref);
                    m.appendReplacement(b, Matcher.quoteReplacement("URI=\"" + rep + "\""));
                }
                m.appendTail(b);
                sb.append(b);
            } else {
                sb.append(proxiedRef(token, base, t));
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String proxiedRef(String token, String base, String ref) {
        try {
            return proxied(token, new URL(new URL(base), ref).toString());
        } catch (Exception e) {
            return ref;
        }
    }
}
