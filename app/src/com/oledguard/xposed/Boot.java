package com.oledguard.xposed;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/** 在 system_server 里等开机完成，再在独立线程上启动引擎，不占用系统线程。 */
final class Boot {
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    private Boot() {
    }

    static void start(ClassLoader cl) {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                // 最多等 1 小时开机完成
                for (int i = 0; i < 720 && !"1".equals(sysProp("sys.boot_completed")); i++) {
                    Thread.sleep(5000);
                }
                // 开机完成后再等一会儿，避开开机高峰
                Thread.sleep(15000);
                Context ctx = systemContext();
                HandlerThread ht = new HandlerThread("OledGuard", Process.THREAD_PRIORITY_BACKGROUND);
                // 保险：本线程即使有漏掉的异常，也只结束本线程，不会让 system_server 崩溃重启
                ht.setUncaughtExceptionHandler((th, e) -> L.e("引擎线程异常退出，本次开机内停用", e));
                ht.start();
                Handler h = new Handler(ht.getLooper());
                h.post(() -> {
                    try {
                        new Engine(ctx, cl, h).start();
                    } catch (Throwable e) {
                        L.e("引擎启动失败", e);
                    }
                });
            } catch (Throwable e) {
                L.e("等待开机失败", e);
            }
        }, "OledGuard-boot");
        t.setUncaughtExceptionHandler((th, e) -> L.e("启动线程异常退出", e));
        t.setDaemon(true);
        t.start();
    }

    static String sysProp(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Method m = c.getMethod("get", String.class);
            return (String) m.invoke(null, key);
        } catch (Throwable t) {
            return "";
        }
    }

    private static Context systemContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("currentActivityThread").invoke(null);
        return (Context) at.getMethod("getSystemContext").invoke(thread);
    }
}
