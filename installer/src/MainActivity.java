package com.techgenius.tvinstaller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.AssetFileDescriptor;
import android.os.Bundle;
import android.widget.*;

import java.io.InputStream;

public class MainActivity extends Activity {
    private static final String PKG = "com.ts.launcher";
    private static final String CLS = "com.techgenius.tvoslauncher";
    private static final String HOME = PKG + "/" + CLS + ".MainActivity";
    private static final String A11Y = PKG + "/" + CLS + ".PowerService";
    private static final String BOOT = PKG + "/" + CLS + ".present.BootRevivalService";
    private static final String MI_HOME = "com.mitv.tvhome";
    private static final String RESOLVE =
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME";

    private TextView log;
    private Button install, restore, scan;
    private EditText ip;
    private volatile boolean busy;

    interface Job { void run(Adb adb) throws Exception; }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setPadding(40, 40, 40, 40);
        ip = new EditText(this);
        ip.setHint("Địa chỉ IP của TV, ví dụ 192.168.1.20");
        ip.setSingleLine(true);
        ip.setText(getPreferences(MODE_PRIVATE).getString("ip", ""));
        install = new Button(this);
        install.setText("Cài đặt launcher");
        restore = new Button(this);
        restore.setText("Khôi phục TV (về Home Xiaomi)");
        scan = new Button(this);
        scan.setText("Quét mạng tìm TV");
        log = new TextView(this);
        log.setText("Bật gỡ lỗi ADB trên TV, cho điện thoại và TV dùng chung Wi-Fi.\n");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(log);
        root.addView(scan);
        root.addView(ip);
        root.addView(install);
        root.addView(restore);
        root.addView(scroll);
        setContentView(root);
        scan.setOnClickListener(v -> scanAndChoose());
        install.setOnClickListener(v -> start(ip, this::doInstall));
        restore.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Gỡ launcher và bật lại Home Xiaomi?")
                .setPositiveButton("Khôi phục", (d, w) -> start(ip, this::doRestore))
                .setNegativeButton("Hủy", null).show());
    }

    /** Mở lại app: tự nối lại TV đã dùng, kể cả khi IP đã đổi. */
    @Override
    protected void onResume() {
        super.onResume();
        if (!busy && !saved("serial").isEmpty()) {
            run(() -> {
                try (Adb adb = connect(saved("ip"))) {
                    say("Đã kết nối " + saved("name") + " (" + saved("ip") + ")");
                }
            });
        }
    }

    interface Work { void run() throws Exception; }

    private void run(Work work) {
        busy = true;
        scan.setEnabled(false);
        install.setEnabled(false);
        restore.setEnabled(false);
        new Thread(() -> {
            try {
                work.run();
            } catch (Exception e) {
                say("Lỗi: " + e.getMessage());
            }
            runOnUiThread(() -> {
                busy = false;
                scan.setEnabled(true);
                install.setEnabled(true);
                restore.setEnabled(true);
            });
        }).start();
    }

    private void start(EditText field, Job job) {
        String host = field.getText().toString().trim();
        if (host.isEmpty() && saved("serial").isEmpty()) { say("Hãy quét mạng hoặc nhập IP của TV."); return; }
        say("Đang kết nối… Nếu TV hỏi, chọn \"Luôn cho phép\".");
        run(() -> {
            for (int attempt = 1; ; attempt++) {
                try (Adb adb = connect(host)) {
                    if (!adb.shell("pm list packages -u " + MI_HOME).contains(MI_HOME)) {
                        say("TV này không phải Xiaomi nội địa. Đã dừng, không thay đổi gì.");
                    } else {
                        job.run(adb);
                    }
                    return;
                } catch (java.io.IOException e) {
                    if (attempt >= 2) throw e;
                    say("Mất kết nối, đang thử lại…");
                }
            }
        });
    }

    private String saved(String key) {
        return getPreferences(MODE_PRIVATE).getString(key, "");
    }

    /** Nối tới IP đã chọn; nếu không được thì quét mạng tìm đúng TV đã nhớ (so số serial). */
    private Adb connect(String host) throws Exception {
        String known = saved("serial");
        boolean sameAsSaved = host.isEmpty() || host.equals(saved("ip"));
        if (!host.isEmpty()) {
            try {
                Adb adb = new Adb(host, getFilesDir(), 90_000);
                String serial = adb.shell("getprop ro.serialno");
                if (!sameAsSaved || known.isEmpty() || serial.equals(known)) {
                    remember(adb, host, serial);
                    return adb;
                }
                adb.close();
            } catch (java.io.IOException e) {
                if (!sameAsSaved || known.isEmpty()) throw e;
            }
        }
        say("Không thấy TV ở địa chỉ cũ, đang quét mạng…");
        for (String other : scanNetwork()) {
            try {
                // Chờ ngắn: TV đã cho phép điện thoại này sẽ trả lời ngay.
                Adb adb = new Adb(other, getFilesDir(), 4_000);
                String serial = adb.shell("getprop ro.serialno");
                if (serial.equals(known)) {
                    remember(adb, other, serial);
                    return adb;
                }
                adb.close();
            } catch (java.io.IOException ignored) {
            }
        }
        throw new java.io.IOException("Không tìm thấy TV. Kiểm tra cùng Wi-Fi và ADB đang bật.");
    }

    private void remember(Adb adb, String host, String serial) throws Exception {
        String name = adb.shell("getprop ro.product.model");
        getPreferences(MODE_PRIVATE).edit().putString("ip", host).putString("serial", serial)
                .putString("name", name).putString("name:" + host, name).apply();
        runOnUiThread(() -> ip.setText(host));
    }

    private void scanAndChoose() {
        say("Đang quét mạng…");
        run(() -> {
            java.util.List<String> found = scanNetwork();
            if (found.isEmpty()) { say("Không thấy TV nào mở ADB trong mạng này."); return; }
            String[] labels = new String[found.size()];
            for (int i = 0; i < labels.length; i++) {
                String name = saved("name:" + found.get(i));
                labels[i] = name.isEmpty() ? found.get(i) : name + "  " + found.get(i);
            }
            runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Chọn TV")
                    .setItems(labels, (d, which) -> {
                        String host = found.get(which);
                        ip.setText(host);
                        say("Đang kết nối " + host + "… Xem hộp thoại trên TV.");
                        run(() -> {
                            try (Adb adb = connect(host)) {
                                say("Đã kết nối " + saved("name"));
                            }
                        });
                    }).show());
        });
    }

    /** Các máy trong dải /24 của điện thoại đang mở cổng ADB 5555. */
    private java.util.List<String> scanNetwork() throws Exception {
        java.util.Set<String> prefixes = new java.util.LinkedHashSet<>();
        for (java.net.NetworkInterface n : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
            if (!n.isUp() || !(n.getName().startsWith("wlan") || n.getName().startsWith("eth")
                    || n.getName().startsWith("ap"))) continue;
            for (java.net.InetAddress a : java.util.Collections.list(n.getInetAddresses())) {
                if (a instanceof java.net.Inet4Address && a.isSiteLocalAddress()) {
                    String s = a.getHostAddress();
                    prefixes.add(s.substring(0, s.lastIndexOf('.') + 1));
                }
            }
        }
        java.util.List<String> found = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(48);
        for (String prefix : prefixes) {
            for (int i = 1; i < 255; i++) {
                String host = prefix + i;
                pool.execute(() -> {
                    try (java.net.Socket s = new java.net.Socket()) {
                        s.connect(new java.net.InetSocketAddress(host, 5555), 700);
                        found.add(host);
                    } catch (java.io.IOException ignored) {
                    }
                });
            }
        }
        pool.shutdown();
        pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS);
        return new java.util.ArrayList<>(found);
    }

    private void doInstall(Adb adb) throws Exception {
        say("Đang gửi launcher sang TV…");
        String result;
        try (AssetFileDescriptor fd = getAssets().openFd("launcher.apk");
             InputStream apk = fd.createInputStream()) {
            result = adb.install(apk, fd.getLength());
        }
        if (!result.contains("Success")) { say("Cài không được: " + result); return; }
        say("Đang cấp quyền…");
        for (String cmd : new String[]{
                "cmd appops set " + PKG + " AUTO_START allow",
                "cmd appops set " + PKG + " APP_AUTO_START allow",
                "cmd appops set " + PKG + " SYSTEM_ALERT_WINDOW allow",
                "pm grant " + PKG + " android.permission.WRITE_SECURE_SETTINGS",
                "pm grant " + PKG + " android.permission.RECORD_AUDIO",
                "cmd notification allow_listener " + BOOT}) {
            adb.shell(cmd);
        }
        String services = adb.shell("settings get secure enabled_accessibility_services");
        if (!services.contains(A11Y)) {
            services = services.isEmpty() || services.equals("null") ? A11Y : services + ":" + A11Y;
            adb.shell("settings put secure enabled_accessibility_services '" + services + "'");
        }
        adb.shell("settings put secure accessibility_enabled 1");
        say("Đang đặt làm màn hình chính…");
        String setHome = "cmd package set-home-activity --user 0 " + HOME;
        String reply = adb.shell(setHome);
        adb.shell("pm disable-user --user 0 " + MI_HOME);
        adb.shell(setHome);
        if (!adb.shell(RESOLVE).contains(PKG + "/")) {
            adb.shell("pm enable " + MI_HOME);
            say("TV không nhận launcher làm Home, đã bật lại Home Xiaomi. Phản hồi: " + reply);
            return;
        }
        adb.shell("input keyevent KEYCODE_HOME");
        say("Xong. Hãy tắt hẳn nguồn TV rồi bật lại để kiểm tra.");
    }

    private void doRestore(Adb adb) throws Exception {
        adb.shell("pm enable " + MI_HOME);
        adb.shell("cmd package install-existing " + MI_HOME);
        if (!adb.shell("pm list packages -e " + MI_HOME).contains(MI_HOME)) {
            say("Chưa bật lại được Home Xiaomi nên giữ nguyên launcher.");
            return;
        }
        adb.shell("pm uninstall " + PKG);
        adb.shell("input keyevent KEYCODE_HOME");
        say("Đã khôi phục Home Xiaomi.");
    }

    private void say(String s) {
        runOnUiThread(() -> log.append(s + "\n"));
    }
}
