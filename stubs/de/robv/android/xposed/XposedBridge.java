package de.robv.android.xposed;

/** 仅供编译的占位类，签名与 Xposed API 82 一致。 */
public final class XposedBridge {
    private XposedBridge() {
    }

    public static void log(String text) {
        throw new UnsupportedOperationException("stub");
    }

    public static void log(Throwable t) {
        throw new UnsupportedOperationException("stub");
    }
}
