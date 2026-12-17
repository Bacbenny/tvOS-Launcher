package com.techgenius.tvoslauncher;

import android.app.Application;
import android.os.Looper;
import android.util.Log;

/**
 * Lưới an toàn cho tiến trình Launcher.
 *
 * Một exception không bắt trong luồng nền (Thread/Executor) mặc định giết CẢ tiến trình: TV nháy màn
 * hình đen rồi khởi động lại Home. Ở đây, lỗi phát sinh từ mã của chính app ở luồng NỀN chỉ bị ghi log
 * và luồng đó kết thúc; tiến trình vẫn sống. Lỗi ở luồng chính và lỗi từ luồng hệ thống (ví dụ
 * FinalizerWatchdog) vẫn đi theo xử lý mặc định.
 */
public final class TvApp extends Application {
    private static final String TAG = "tvOSLauncher";
    private static final String OWN_PREFIX = "com.techgenius.tvoslauncher";

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            writeCrash(thread, error);
            try {
                Thread main = Looper.getMainLooper().getThread();
                if (thread != null && thread != main && !isFatal(error) && isFromOurCode(error)) {
                    Log.e(TAG, "Bỏ qua lỗi ở luồng nền \"" + thread.getName() + "\"", error);
                    return;
                }
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    /** Lưu lỗi vào crash-log.txt; quá 200 KB thì ghi lại từ đầu. */
    private synchronized void writeCrash(Thread thread, Throwable error) {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) return;
            java.io.File f = new java.io.File(dir, "crash-log.txt");
            try (java.io.PrintWriter w = new java.io.PrintWriter(
                    new java.io.FileWriter(f, f.length() < 200_000L))) {
                w.println(new java.util.Date() + " [" + (thread != null ? thread.getName() : "?") + "]");
                error.printStackTrace(w);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hết bộ nhớ v.v.: để tiến trình khởi động lại thay vì sống trong trạng thái hỏng. */
    private static boolean isFatal(Throwable t) {
        for (int depth = 0; t != null && depth < 4; depth++, t = t.getCause()) {
            if (t instanceof VirtualMachineError) return true;
        }
        return false;
    }

    private static boolean isFromOurCode(Throwable t) {
        for (int depth = 0; t != null && depth < 4; depth++, t = t.getCause()) {
            for (StackTraceElement el : t.getStackTrace()) {
                if (el.getClassName().startsWith(OWN_PREFIX)) return true;
            }
        }
        return false;
    }
}
