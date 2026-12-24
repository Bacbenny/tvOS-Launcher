package com.techgenius.tvoslauncher.present;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.UserManager;
import android.service.notification.NotificationListenerService;

/**
 * Hệ thống tự bind NotificationListener khi boot, kể cả khi broadcast boot bị ROM chặn.
 * Không đọc thông báo nào: chỉ dùng để tiến trình sống dậy rồi mở Home.
 */
public class BootRevivalService extends NotificationListenerService {
    private BroadcastReceiver unlockReceiver;

    private static void openHome(Context c) {
        // Chế độ trình chiếu tự khởi động thì để BootReceiver lo, không đè Home lên.
        if (Presenter.enabled(c) && Presenter.startOnBoot(c)) return;
        BootReceiver.triggerFastBootSequenceIfNeeded(c);
    }

    @Override
    public void onListenerConnected() {
        if (android.os.SystemClock.elapsedRealtime() > 180_000L) return;
        UserManager um = (UserManager) getSystemService(Context.USER_SERVICE);
        if (um == null || um.isUserUnlocked()) {
            openHome(this);
        } else if (unlockReceiver == null) {
            unlockReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    openHome(c);
                }
            };
            registerReceiver(unlockReceiver, new IntentFilter(Intent.ACTION_USER_UNLOCKED));
        }
    }

    @Override
    public void onDestroy() {
        if (unlockReceiver != null) unregisterReceiver(unlockReceiver);
        super.onDestroy();
    }
}
