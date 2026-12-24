package com.techgenius.tvoslauncher.present;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.service.notification.NotificationListenerService;
import com.techgenius.tvoslauncher.PowerService;

/**
 * Hệ thống tự bind NotificationListener khi boot, kể cả khi broadcast boot bị ROM chặn.
 * Không đọc thông báo nào: chỉ dùng để tiến trình sống dậy rồi mở Home.
 */
public class BootRevivalService extends NotificationListenerService {
    private BroadcastReceiver unlockReceiver;

    private final Handler handler = new Handler(Looper.getMainLooper());

    /** Bật lại Trợ năng nếu TV đã tắt nó (cần WRITE_SECURE_SETTINGS). Thử lại vì ROM có thể tắt muộn. */
    private void repairAccessibility() {
        final Context app = getApplicationContext();
        handler.removeCallbacksAndMessages(null);
        for (long delay : new long[]{0L, 30_000L, 90_000L}) {
            handler.postDelayed(() -> {
                UserManager um = (UserManager) app.getSystemService(Context.USER_SERVICE);
                if (um == null || um.isUserUnlocked()) PowerService.onBootOrPackageReplaced(app, false);
            }, delay);
        }
    }

    private static void openHome(Context c) {
        // Chế độ trình chiếu tự khởi động thì để BootReceiver lo, không đè Home lên.
        if (Presenter.enabled(c) && Presenter.startOnBoot(c)) return;
        BootReceiver.triggerFastBootSequenceIfNeeded(c);
    }

    @Override
    public void onListenerConnected() {
        repairAccessibility();
        if (android.os.SystemClock.elapsedRealtime() > 180_000L) return;
        UserManager um = (UserManager) getSystemService(Context.USER_SERVICE);
        if (um == null || um.isUserUnlocked()) {
            openHome(this);
        } else if (unlockReceiver == null) {
            unlockReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    repairAccessibility();
                    openHome(c);
                }
            };
            registerReceiver(unlockReceiver, new IntentFilter(Intent.ACTION_USER_UNLOCKED));
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (unlockReceiver != null) unregisterReceiver(unlockReceiver);
        super.onDestroy();
    }
}
