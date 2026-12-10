package com.oledguard.xposed;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.media.Image;
import android.media.ImageReader;
import android.os.UserHandle;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceControl;

import com.oledguard.Keys;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * 系统内部接口的反射封装。方法名和签名已对照一加 13 / ColorOS 17（Android 17）的
 * framework.jar、services.jar 核对过；同时兼容 Android 14~16 的旧类名。
 * 每组接口单独初始化，某一组不可用时只停用对应功能，并把原因写进 err* 字段。
 */
final class SysApi {
    /** 一次亮度读数。 */
    static final class Bri {
        float value;
        float min;
        float max;
        float norm;
        float pct;
        int hbmMode;
        boolean aboveMax;
        String src = "";
    }

    /** 一帧低分辨率截图（ARGB 像素）。 */
    static final class Frame {
        int w;
        int h;
        int[] argb = new int[0];
    }

    private final Context ctx;
    private final ClassLoader cl;
    final DisplayManager dm;
    final ActivityManager am;

    // 窗口管理
    private Object wmLock;
    private Object root;
    private Method mGetDisplayContent;
    private Method mGetSurfaceControl;
    private Method mMakeOverlay;
    private Object dc0;
    // 显示管理（内部接口）
    private Object dmi;
    private Method mSetOffsets;
    private Method mSettingMin;
    private Method mSettingMax;
    // 亮度
    private Method mGetBrightnessInfo;
    private Field fBri;
    private Field fMin;
    private Field fMax;
    private Field fHbm;
    // 截屏
    private Method mCaptureLayers;
    private Method mGetHb;
    private Method mGetCs;
    private Method mAttachQueue;
    // 图层
    private Method mSetSkip;
    private Method mSetColorLayer;
    private Method mSetCallsite;
    private Method mSetColor;
    private UserHandle userCurrent;

    volatile String errWms;
    volatile String errOffsets;
    volatile String errBrightness;
    volatile String errCapture;
    volatile String errLayer;
    volatile String readback = "";

    private final Frame frame = new Frame();

    SysApi(Context ctx, ClassLoader cl) {
        this.ctx = ctx;
        this.cl = cl;
        this.dm = ctx.getSystemService(DisplayManager.class);
        this.am = ctx.getSystemService(ActivityManager.class);
    }

    void init() {
        try {
            initWms();
        } catch (Throwable t) {
            errWms = describe(t);
            L.e("窗口管理接口不可用", t);
        }
        try {
            initDisplayInternal();
        } catch (Throwable t) {
            errOffsets = describe(t);
            L.e("整屏偏移接口不可用", t);
        }
        try {
            initBrightness();
        } catch (Throwable t) {
            errBrightness = describe(t);
            L.e("亮度接口不可用", t);
        }
        try {
            initCapture();
        } catch (Throwable t) {
            errCapture = describe(t);
            L.e("截屏接口不可用", t);
        }
        try {
            initLayer();
        } catch (Throwable t) {
            errLayer = describe(t);
            L.e("图层接口不可用", t);
        }
        try {
            userCurrent = (UserHandle) UserHandle.class.getField("CURRENT").get(null);
        } catch (Throwable t) {
            userCurrent = UserHandle.getUserHandleForUid(0);
        }
    }

    String summary() {
        return "wms=" + ok(errWms) + " offsets=" + ok(errOffsets) + " brightness=" + ok(errBrightness)
                + " capture=" + ok(errCapture) + " layer=" + ok(errLayer)
                + " skipScreenshot=" + (mSetSkip != null);
    }

    private static String ok(String err) {
        return err == null ? "ok" : "ERR";
    }

    // ---------------- 初始化 ----------------

    private void initWms() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Object wms = sm.getMethod("getService", String.class).invoke(null, "window");
        if (wms == null) {
            throw new IllegalStateException("window 服务为空");
        }
        wmLock = findField(wms.getClass(), "mGlobalLock").get(wms);
        root = findField(wms.getClass(), "mRoot").get(wms);
        mGetDisplayContent = findMethod(root.getClass(), "getDisplayContent", int.class);
        Class<?> dcCls = Class.forName("com.android.server.wm.DisplayContent", false, cl);
        mMakeOverlay = findMethod(dcCls, "makeOverlay");
        mGetSurfaceControl = findMethod(dcCls, "getSurfaceControl");
    }

    private void initDisplayInternal() throws Exception {
        Class<?> dmiCls = Class.forName("android.hardware.display.DisplayManagerInternal");
        Class<?> ls = Class.forName("com.android.server.LocalServices", false, cl);
        dmi = ls.getMethod("getService", Class.class).invoke(null, dmiCls);
        if (dmi == null) {
            throw new IllegalStateException("DisplayManagerInternal 为空");
        }
        mSetOffsets = dmiCls.getMethod("setDisplayOffsets", int.class, int.class, int.class);
        try {
            mSettingMin = dmiCls.getMethod("getScreenBrightnessSettingMinimum");
            mSettingMax = dmiCls.getMethod("getScreenBrightnessSettingMaximum");
        } catch (NoSuchMethodException ignored) {
            // 旧系统没有，亮度换算时退回配置里的原始范围
        }
    }

    private void initBrightness() throws Exception {
        mGetBrightnessInfo = Display.class.getMethod("getBrightnessInfo");
        Class<?> bi = Class.forName("android.hardware.display.BrightnessInfo");
        fBri = bi.getField("brightness");
        fMin = bi.getField("brightnessMinimum");
        fMax = bi.getField("brightnessMaximum");
        fHbm = bi.getField("highBrightnessMode");
    }

    private void initCapture() throws Exception {
        Class<?> sc = null;
        // Android 17 改名为 ScreenCaptureInternal；Android 14~16 叫 ScreenCapture
        for (String n : new String[]{"android.window.ScreenCaptureInternal", "android.window.ScreenCapture"}) {
            try {
                Class<?> c = Class.forName(n);
                c.getMethod("captureLayers", SurfaceControl.class, Rect.class, float.class);
                sc = c;
                break;
            } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                // 试下一个
            }
        }
        if (sc == null) {
            throw new ClassNotFoundException("ScreenCaptureInternal / ScreenCapture");
        }
        mCaptureLayers = sc.getMethod("captureLayers", SurfaceControl.class, Rect.class, float.class);
        Class<?> shb = Class.forName(sc.getName() + "$ScreenshotHardwareBuffer");
        mGetHb = shb.getMethod("getHardwareBuffer");
        mGetCs = shb.getMethod("getColorSpace");
        try {
            mAttachQueue = Surface.class.getMethod("attachAndQueueBufferWithColorSpace",
                    HardwareBuffer.class, ColorSpace.class);
        } catch (NoSuchMethodException ignored) {
            // 只是备用读取路径
        }
        if (wmLock == null) {
            throw new IllegalStateException("依赖窗口管理接口：" + errWms);
        }
    }

    private void initLayer() throws Exception {
        mSetColorLayer = SurfaceControl.Builder.class.getMethod("setColorLayer");
        mSetColor = SurfaceControl.Transaction.class.getMethod("setColor", SurfaceControl.class, float[].class);
        try {
            mSetSkip = SurfaceControl.Transaction.class.getMethod("setSkipScreenshot",
                    SurfaceControl.class, boolean.class);
        } catch (NoSuchMethodException ignored) {
            // 没有时压暗层会出现在截图里
        }
        try {
            mSetCallsite = SurfaceControl.Builder.class.getMethod("setCallsite", String.class);
        } catch (NoSuchMethodException ignored) {
            // 可选
        }
        if (mMakeOverlay == null) {
            throw new IllegalStateException("依赖窗口管理接口：" + errWms);
        }
    }

    // ---------------- 整屏偏移 ----------------

    boolean offsetsUsable() {
        return mSetOffsets != null && errOffsets == null;
    }

    void setOffsets(int x, int y) throws Exception {
        try {
            mSetOffsets.invoke(dmi, Display.DEFAULT_DISPLAY, x, y);
        } catch (InvocationTargetException e) {
            throw unwrap(e);
        }
    }

    // ---------------- 亮度 ----------------

    boolean brightnessUsable() {
        return mGetBrightnessInfo != null;
    }

    /** 读取当前实际亮度并换算成亮度条百分比；失败时返回 false。 */
    boolean readBrightness(int rawMin, int rawMax, Bri out) throws Exception {
        Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (d == null) {
            return false;
        }
        Object info = mGetBrightnessInfo.invoke(d);
        if (info == null) {
            return false;
        }
        float b = fBri.getFloat(info);
        float mn = fMin.getFloat(info);
        float mx = fMax.getFloat(info);
        out.hbmMode = fHbm.getInt(info);
        out.value = b;
        boolean raw = b > 1.001f || mx > 1.001f;
        if (raw && mx <= 1.001f) {
            // ColorOS：亮度值是 6~4095 的原始背光级别，但上下限仍按 0~1 报告
            float smin = -1f;
            float smax = -1f;
            if (mSettingMax != null) {
                try {
                    smin = (Float) mSettingMin.invoke(dmi);
                    smax = (Float) mSettingMax.invoke(dmi);
                } catch (Throwable ignored) {
                    // 用配置值
                }
            }
            if (smax > 1.5f && smax > smin) {
                mn = smin;
                mx = smax;
                out.src = "系统设置范围";
            } else {
                mn = rawMin;
                mx = rawMax;
                out.src = "配置的原始范围";
            }
        } else {
            out.src = "BrightnessInfo";
        }
        out.min = mn;
        out.max = mx;
        float norm = mx > mn ? (b - mn) / (mx - mn) : 0f;
        out.aboveMax = norm > 1.0005f;
        out.norm = Math.max(0f, Math.min(1f, norm));
        out.pct = BrightMath.linearToGamma(out.norm) * 100f;
        return true;
    }

    // ---------------- 前台应用 ----------------

    @SuppressWarnings("deprecation")
    String foreground() {
        List<ActivityManager.RunningTaskInfo> l = am.getRunningTasks(1);
        if (l == null || l.isEmpty()) {
            return "";
        }
        ComponentName c = l.get(0).topActivity;
        return c != null ? c.getPackageName() : "";
    }

    // ---------------- 截屏 ----------------

    boolean captureUsable() {
        return mCaptureLayers != null && errCapture == null;
    }

    private Object displayContent() throws Exception {
        Object dc = dc0;
        if (dc == null) {
            synchronized (wmLock) {
                dc = mGetDisplayContent.invoke(root, Display.DEFAULT_DISPLAY);
            }
            if (dc == null) {
                throw new IllegalStateException("找不到默认显示屏");
            }
            dc0 = dc;
        }
        return dc;
    }

    /** 截取整个默认显示屏（不含设置了跳过截图的压暗层），缩放到 scale 倍后读回像素。 */
    Frame capture(int w, int h, float scale) throws Exception {
        SurfaceControl sc;
        Object dc = displayContent();
        synchronized (wmLock) {
            sc = (SurfaceControl) mGetSurfaceControl.invoke(dc);
        }
        if (sc == null || !sc.isValid()) {
            dc0 = null;
            throw new IllegalStateException("显示屏根图层无效");
        }
        Object shb;
        try {
            shb = mCaptureLayers.invoke(null, sc, new Rect(0, 0, w, h), scale);
        } catch (InvocationTargetException e) {
            throw unwrap(e);
        }
        if (shb == null) {
            return null;
        }
        HardwareBuffer hb = (HardwareBuffer) mGetHb.invoke(shb);
        ColorSpace cs = (ColorSpace) mGetCs.invoke(shb);
        if (hb == null) {
            return null;
        }
        try {
            return readback(hb, cs);
        } finally {
            hb.close();
        }
    }

    private void ensureFrame(int w, int h) {
        if (frame.argb.length < w * h) {
            frame.argb = new int[w * h];
        }
        frame.w = w;
        frame.h = h;
    }

    private Frame readback(HardwareBuffer hb, ColorSpace cs) throws Exception {
        if (!"ImageReader".equals(readback)) {
            try {
                Bitmap hw = Bitmap.wrapHardwareBuffer(hb, cs != null ? cs : ColorSpace.get(ColorSpace.Named.SRGB));
                if (hw != null) {
                    Bitmap sw = hw.copy(Bitmap.Config.ARGB_8888, false);
                    hw.recycle();
                    if (sw != null) {
                        int w = sw.getWidth();
                        int h = sw.getHeight();
                        ensureFrame(w, h);
                        sw.getPixels(frame.argb, 0, w, 0, 0, w, h);
                        sw.recycle();
                        readback = "Bitmap";
                        return frame;
                    }
                }
            } catch (Throwable t) {
                L.w("位图读回失败，改用 ImageReader：" + t);
            }
        }
        if (mAttachQueue == null || hb.getFormat() != HardwareBuffer.RGBA_8888) {
            return null;
        }
        ImageReader ir = ImageReader.newInstance(hb.getWidth(), hb.getHeight(), PixelFormat.RGBA_8888, 1);
        try {
            mAttachQueue.invoke(ir.getSurface(), hb, cs);
            Image img = ir.acquireLatestImage();
            if (img == null) {
                return null;
            }
            try {
                Image.Plane p = img.getPlanes()[0];
                ByteBuffer bb = p.getBuffer();
                int ps = p.getPixelStride();
                int rs = p.getRowStride();
                int w = img.getWidth();
                int h = img.getHeight();
                ensureFrame(w, h);
                int[] px = frame.argb;
                for (int y = 0; y < h; y++) {
                    int row = y * rs;
                    int out = y * w;
                    for (int x = 0; x < w; x++) {
                        int o = row + x * ps;
                        int r = bb.get(o) & 0xff;
                        int g = bb.get(o + 1) & 0xff;
                        int b = bb.get(o + 2) & 0xff;
                        px[out + x] = 0xff000000 | (r << 16) | (g << 8) | b;
                    }
                }
                readback = "ImageReader";
                return frame;
            } finally {
                img.close();
            }
        } finally {
            ir.close();
        }
    }

    // ---------------- 图层 ----------------

    boolean layerUsable() {
        return mSetColorLayer != null && mMakeOverlay != null && errLayer == null;
    }

    boolean hasSkipScreenshot() {
        return mSetSkip != null;
    }

    /** 新建一个挂在显示屏「覆盖层」下的图层构造器，位于所有窗口之上，不接收触摸。 */
    SurfaceControl.Builder overlayBuilder(boolean colorLayer) throws Exception {
        Object dc = displayContent();
        SurfaceControl.Builder b;
        synchronized (wmLock) {
            b = (SurfaceControl.Builder) mMakeOverlay.invoke(dc);
        }
        if (colorLayer) {
            mSetColorLayer.invoke(b);
        }
        if (mSetCallsite != null) {
            mSetCallsite.invoke(b, "OledGuard");
        }
        return b;
    }

    void setColor(SurfaceControl.Transaction t, SurfaceControl sc, float[] rgb) throws Exception {
        mSetColor.invoke(t, sc, rgb);
    }

    void setSkipScreenshot(SurfaceControl.Transaction t, SurfaceControl sc, boolean skip) {
        if (mSetSkip == null) {
            return;
        }
        try {
            mSetSkip.invoke(t, sc, skip);
        } catch (Throwable ignored) {
            // 不影响显示
        }
    }

    // ---------------- 通知配置 App ----------------

    void sendToApp(Intent i) {
        i.setPackage(Keys.PKG);
        i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES | Intent.FLAG_RECEIVER_FOREGROUND);
        ctx.sendBroadcastAsUser(i, userCurrent);
    }

    // ---------------- 反射工具 ----------------

    static Field findField(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // 往父类找
            }
        }
        throw new NoSuchFieldException(c.getName() + "." + name);
    }

    static Method findMethod(Class<?> c, String name, Class<?>... params) throws NoSuchMethodException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                // 往父类找
            }
        }
        throw new NoSuchMethodException(c.getName() + "#" + name);
    }

    static Exception unwrap(InvocationTargetException e) {
        Throwable c = e.getCause();
        if (c instanceof Exception) {
            return (Exception) c;
        }
        return e;
    }

    static String describe(Throwable t) {
        Throwable c = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
        return c.getClass().getSimpleName() + ": " + c.getMessage();
    }
}
