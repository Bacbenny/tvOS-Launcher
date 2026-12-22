package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.VideoView;

import java.util.ArrayList;
import java.util.List;

/**
 * Trình phát IPTV tích hợp: bấm kênh trong popup SPORTS TV là phát toàn màn hình ngay trong launcher.
 * Dùng VideoView của Android (không thêm thư viện). Header riêng (Referer, User-Agent...) được truyền
 * trực tiếp; nếu lỗi thì tự thử lại qua {@link IptvProxy}. Phím trái/phải hoặc CH+/CH- để đổi kênh,
 * Back để thoát.
 */
public final class IptvPlayerActivity extends Activity {

    private static List<NetTvWidget.Channel> playlist = new ArrayList<>();
    private static int startIndex = 0;

    /** NetTvWidget đặt danh sách kênh phát được và vị trí kênh vừa chọn trước khi mở màn hình này. */
    static void setPlaylist(List<NetTvWidget.Channel> list, int index) {
        playlist = new ArrayList<>(list);
        startIndex = Math.max(0, Math.min(index, Math.max(0, list.size() - 1)));
    }

    private static final long PREPARE_TIMEOUT_MS = 25_000L;
    private static final long OVERLAY_MS = 4_000L;

    private VideoView video;
    private ProgressBar spinner;
    private TextView info, message;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int index;
    private int token;            // bỏ qua phản hồi muộn của kênh trước khi đổi kênh
    private boolean triedProxy;

    private final Runnable hideInfo = () -> info.setVisibility(View.GONE);

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(I18n.wrap(base));
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (playlist.isEmpty()) {
            finish();
            return;
        }
        index = Math.max(0, Math.min(startIndex, playlist.size() - 1));

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        video = new VideoView(this);
        root.addView(video, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        spinner = new ProgressBar(this);
        root.addView(spinner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        message = new TextView(this);
        message.setTextColor(Color.WHITE);
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        message.setGravity(Gravity.CENTER);
        message.setPadding(dp(48), 0, dp(48), 0);
        message.setVisibility(View.GONE);
        root.addView(message, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        info = new TextView(this);
        info.setTextColor(Color.WHITE);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        info.setShadowLayer(6f, 0f, 2f, Color.BLACK);
        info.setBackgroundColor(0x88000000);
        info.setPadding(dp(28), dp(18), dp(28), dp(18));
        info.setMaxLines(2);
        info.setEllipsize(android.text.TextUtils.TruncateAt.END);
        root.addView(info, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));
        setContentView(root);

        video.setOnPreparedListener(mp -> {
            handler.removeCallbacks(timeout);
            spinner.setVisibility(View.GONE);
            message.setVisibility(View.GONE);
            video.start();
        });
        video.setOnInfoListener((mp, what, extra) -> {
            if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                spinner.setVisibility(View.VISIBLE);
            } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END
                    || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                spinner.setVisibility(View.GONE);
            }
            return false;
        });
        video.setOnCompletionListener(mp -> showError("Luồng đã kết thúc"));
        video.setOnErrorListener((MediaPlayer mp, int what, int extra) -> {
            handleError();
            return true;
        });
        video.requestFocus();
        play(index);
    }

    private final Runnable timeout = this::handleError;

    private NetTvWidget.Channel current() {
        return playlist.get(index);
    }

    private void showInfo() {
        NetTvWidget.Channel ch = current();
        info.setText(ch.name + "    (" + (index + 1) + "/" + playlist.size() + ")");
        info.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideInfo);
        handler.postDelayed(hideInfo, OVERLAY_MS);
    }

    private void play(int i) {
        index = i;
        triedProxy = false;
        showInfo();
        start(false);
    }

    private void start(boolean viaProxy) {
        final NetTvWidget.Channel ch = current();
        final int t = ++token;
        handler.removeCallbacks(timeout);
        message.setVisibility(View.GONE);
        spinner.setVisibility(View.VISIBLE);
        video.stopPlayback();
        handler.postDelayed(timeout, PREPARE_TIMEOUT_MS);
        final boolean hasHeaders = ch.headers != null && !ch.headers.isEmpty();
        if (!viaProxy) {
            Uri uri = Uri.parse(ch.url);
            if (hasHeaders) video.setVideoURI(uri, ch.headers);
            else video.setVideoURI(uri);
        } else {
            // Proxy cục bộ mở socket nên làm ngoài luồng giao diện.
            new Thread(() -> {
                final String u = IptvProxy.wrap(ch.url, ch.headers);
                handler.post(() -> {
                    if (t == token && !isFinishing()) video.setVideoURI(Uri.parse(u));
                });
            }, "iptv-player-proxy").start();
        }
    }

    private void handleError() {
        handler.removeCallbacks(timeout);
        NetTvWidget.Channel ch = current();
        boolean hasHeaders = ch.headers != null && !ch.headers.isEmpty();
        if (!triedProxy && hasHeaders) {
            triedProxy = true;
            start(true);
            return;
        }
        showError("Không phát được kênh này\nTrận có thể chưa bắt đầu hoặc luồng đã hết hạn. "
                + "Thử đổi kênh, hoặc chọn VLC trong Cài đặt nếu luồng không được hỗ trợ.");
    }

    private void showError(String text) {
        spinner.setVisibility(View.GONE);
        message.setText(text + "\n\n◄ ►  đổi kênh      Back  thoát");
        message.setVisibility(View.VISIBLE);
        showInfo();
    }

    private void switchChannel(int delta) {
        if (playlist.size() <= 1) {
            showInfo();
            return;
        }
        play((index + delta + playlist.size()) % playlist.size());
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                switchChannel(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                switchChannel(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                showInfo();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (video.isPlaying()) video.pause();
                else video.start();
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                NetTvWidget.requestReopen(); // Quay lại -> hiện lại popup SPORTS TV
                return super.onKeyDown(keyCode, event);
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    /** Về màn hình chính hoặc chuyển app thì dừng hẳn, tránh phát nền. */
    @Override
    protected void onStop() {
        super.onStop();
        if (!isChangingConfigurations()) finish();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (video != null) video.stopPlayback();
        super.onDestroy();
    }
}
