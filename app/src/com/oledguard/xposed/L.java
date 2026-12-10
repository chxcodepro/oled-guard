package com.oledguard.xposed;

import android.util.Log;

import de.robv.android.xposed.XposedBridge;

/** 日志：logcat 标签 OledGuard；错误同时写进 LSPosed 日志。 */
final class L {
    static final String TAG = "OledGuard";

    private L() {
    }

    static void i(String msg) {
        Log.i(TAG, msg);
    }

    static void w(String msg) {
        Log.w(TAG, msg);
    }

    static void e(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        try {
            XposedBridge.log("[OledGuard] " + msg + ": " + Log.getStackTraceString(t));
        } catch (Throwable ignored) {
            // 不在 LSPosed 环境里时没有 XposedBridge
        }
    }
}
