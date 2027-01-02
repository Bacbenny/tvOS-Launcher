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
    private Button install, restore;

    interface Job { void run(Adb adb) throws Exception; }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setPadding(40, 40, 40, 40);
        EditText ip = new EditText(this);
        ip.setHint("Địa chỉ IP của TV, ví dụ 192.168.1.20");
        ip.setSingleLine(true);
        ip.setText(getPreferences(MODE_PRIVATE).getString("ip", ""));
        install = new Button(this);
        install.setText("Cài đặt launcher");
        restore = new Button(this);
        restore.setText("Khôi phục TV (về Home Xiaomi)");
        log = new TextView(this);
        log.setText("Bật gỡ lỗi ADB trên TV, cho điện thoại và TV dùng chung Wi-Fi.\n");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(log);
        root.addView(ip);
        root.addView(install);
        root.addView(restore);
        root.addView(scroll);
        setContentView(root);
        install.setOnClickListener(v -> start(ip, this::doInstall));
        restore.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Gỡ launcher và bật lại Home Xiaomi?")
                .setPositiveButton("Khôi phục", (d, w) -> start(ip, this::doRestore))
                .setNegativeButton("Hủy", null).show());
    }

    private void start(EditText ip, Job job) {
        String host = ip.getText().toString().trim();
        if (host.isEmpty()) { say("Hãy nhập IP của TV."); return; }
        getPreferences(MODE_PRIVATE).edit().putString("ip", host).apply();
        install.setEnabled(false);
        restore.setEnabled(false);
        say("Đang kết nối… Nếu TV hỏi, chọn \"Luôn cho phép\".");
        new Thread(() -> {
            try (Adb adb = new Adb(host, getFilesDir())) {
                if (!adb.shell("pm list packages -u " + MI_HOME).contains(MI_HOME)) {
                    say("TV này không phải Xiaomi nội địa. Đã dừng, không thay đổi gì.");
                } else {
                    job.run(adb);
                }
            } catch (Exception e) {
                say("Lỗi: " + e.getMessage());
            }
            runOnUiThread(() -> { install.setEnabled(true); restore.setEnabled(true); });
        }).start();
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
