package com.techgenius.tvoslauncher;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

final class NetTvWidget {
    static final String PKG = "ar.tvplayer.tv";
    static final String APP_NAME = "TiviMate";
    static final String ACTIVITY = null; // dùng màn hình khởi động mặc định
    static final String LINE1 = "VTV1  ·  VTV2  ·  VTV3  ·  VTV4  ·  VTV5";
    static final String LINE2 = "VTV6  ·  VTV7  ·  VTV8  ·  VTV9  ·  HTV7";

    private NetTvWidget() {}

    private static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private static boolean installed(Context c) {
        try { c.getPackageManager().getApplicationInfo(PKG, 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    static View createCard(final MainActivity a) {
        final boolean ok = installed(a);
        FrameLayout card = (FrameLayout) HomeDashboard.createBaseGlassCard(a, 0xFFE11D48);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(16);
        View dot = new View(a);
        head.addView(dot, new LinearLayout.LayoutParams(dp(a, 6), dp(a, 6)));
        TextView title = new TextView(a);
        HomeDashboard.styleUnifiedWidgetHeader(a, dot, title, "Truyền hình");
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView tag = new TextView(a);
        tag.setText(ok ? APP_NAME : "CHƯA CÀI");
        tag.setTextColor(ok ? 0xFFFFB4C0 : 0x99FFFFFF);
        tag.setTextSize(2, 8.5f);
        tag.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        head.addView(tag);
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));

        TextView l1 = new TextView(a);
        l1.setText(LINE1);
        l1.setTextColor(0xFFFFFFFF);
        l1.setTextSize(2, 10.5f);
        l1.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        l1.setSingleLine(true);
        l1.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(-1, -2);
        p1.topMargin = dp(a, 4);
        col.addView(l1, p1);

        TextView l2 = new TextView(a);
        l2.setText(LINE2);
        l2.setTextColor(0xCCFFFFFF);
        l2.setTextSize(2, 9.5f);
        l2.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        l2.setSingleLine(true);
        l2.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(-1, -2);
        p2.topMargin = dp(a, 2);
        col.addView(l2, p2);

        TextView foot = new TextView(a);
        foot.setText(ok ? "Mở " + APP_NAME : APP_NAME + " chưa được cài đặt");
        foot.setTextColor(ok ? 0xB8FFFFFF : 0xFFFFB4C0);
        foot.setTextSize(2, 8.8f);
        foot.setSingleLine(true);
        foot.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(-1, -2);
        p3.topMargin = dp(a, 3);
        col.addView(foot, p3);

        card.addView(col, new FrameLayout.LayoutParams(-1, -1));
        card.setOnClickListener(v -> open(a));
        return card;
    }

    // TiviMate là ứng dụng riêng cho TV (leanback) nên thử getLeanbackLaunchIntentForPackage trước.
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
