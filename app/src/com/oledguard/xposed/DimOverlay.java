package com.oledguard.xposed;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.view.Surface;
import android.view.SurfaceControl;

/**
 * 两个直接挂在显示屏覆盖层下的 SurfaceControl 图层（不是窗口）：
 * - 整屏压暗：纯黑色图层 + 透明度，用于对局亮度封顶和普通应用降亮度；
 * - 按键压暗：半分辨率的遮罩图，放大 2 倍铺满屏幕，只盖住静态按键。
 *
 * 这些图层没有输入通道，不拦截触摸，也不会让游戏收到「被遮挡」标记；
 * 设置了「跳过截图」，用户截图、录屏和本模块自己的采样都看不到它们。
 */
final class DimOverlay {
    private static final int Z_HUD = 1_010_000;
    private static final int Z_GLOBAL = 1_020_000;
    private static final int MAX_FAILURES = 3;

    private final SysApi sys;
    private SurfaceControl global;
    private SurfaceControl hud;
    private Surface hudSurface;
    private int w;
    private int h;
    private int hudW;
    private int hudH;
    private boolean globalShown;
    private boolean hudShown;
    private boolean hudDrawn;
    private boolean skipShot = true;
    private int failures;
    volatile String error;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect dst = new Rect();

    DimOverlay(SysApi sys) {
        this.sys = sys;
    }

    boolean usable() {
        return failures < MAX_FAILURES && sys.layerUsable();
    }

    boolean hudDrawn() {
        return hudDrawn;
    }

    /** 允许重新尝试创建图层（配置变化时调用）。 */
    void clearFailures() {
        failures = 0;
        error = null;
    }

    private void ensure(int w, int h) throws Exception {
        if (w <= 0 || h <= 0) {
            throw new IllegalStateException("屏幕尺寸未知");
        }
        if (global == null) {
            SurfaceControl.Builder b = sys.overlayBuilder(true);
            global = b.setName("OledGuard-Dim").setHidden(true).build();
            try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                t.setLayer(global, Z_GLOBAL);
                sys.setColor(t, global, new float[]{0f, 0f, 0f});
                sys.setSkipScreenshot(t, global, skipShot);
                t.apply();
            }
            globalShown = false;
            this.w = 0;
        }
        if (hud == null || this.w != w || this.h != h) {
            releaseHud();
            hudW = Math.max(1, (w + 1) / 2);
            hudH = Math.max(1, (h + 1) / 2);
            SurfaceControl.Builder b = sys.overlayBuilder(false);
            hud = b.setName("OledGuard-Hud")
                    .setBufferSize(hudW, hudH)
                    .setFormat(PixelFormat.TRANSLUCENT)
                    .setOpaque(false)
                    .setHidden(true)
                    .build();
            try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                t.setLayer(hud, Z_HUD);
                t.setPosition(hud, 0f, 0f);
                t.setScale(hud, w / (float) hudW, h / (float) hudH);
                sys.setSkipScreenshot(t, hud, skipShot);
                t.setCrop(global, new Rect(0, 0, w, h));
                t.apply();
            }
            hudSurface = new Surface(hud);
            hudDrawn = false;
            hudShown = false;
            this.w = w;
            this.h = h;
        }
    }

    /** 整屏黑色图层的不透明度，0 表示隐藏。 */
    void setGlobalAlpha(int w, int h, float alpha) {
        if (!usable()) {
            return;
        }
        try {
            if (alpha <= 0.003f) {
                if (global != null && globalShown) {
                    try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                        t.setVisibility(global, false);
                        t.apply();
                    }
                }
                globalShown = false;
                return;
            }
            ensure(w, h);
            try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                t.setAlpha(global, Math.min(alpha, 0.9f));
                if (!globalShown) {
                    t.setVisibility(global, true);
                }
                t.apply();
            }
            globalShown = true;
        } catch (Throwable t) {
            fail("整屏压暗层", t);
        }
    }

    /** 把 cols×rows 的遮罩画到按键层上（不改变显示状态）。 */
    boolean drawHud(int w, int h, Bitmap mask) {
        if (!usable() || mask == null) {
            return false;
        }
        try {
            ensure(w, h);
            Canvas c = hudSurface.lockCanvas(null);
            try {
                c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                dst.set(0, 0, c.getWidth(), c.getHeight());
                c.drawBitmap(mask, null, dst, paint);
            } finally {
                hudSurface.unlockCanvasAndPost(c);
            }
            hudDrawn = true;
            return true;
        } catch (Throwable t) {
            fail("按键压暗层", t);
            return false;
        }
    }

    /** 按键层整体不透明度倍率（用于淡入淡出），0 表示隐藏。 */
    void setHudAlpha(float alpha) {
        if (hud == null) {
            return;
        }
        try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
            if (alpha <= 0.003f || !hudDrawn) {
                if (hudShown) {
                    t.setVisibility(hud, false);
                    t.apply();
                }
                hudShown = false;
                return;
            }
            t.setAlpha(hud, Math.min(1f, alpha));
            if (!hudShown) {
                t.setVisibility(hud, true);
            }
            t.apply();
            hudShown = true;
        } catch (Throwable t) {
            fail("按键压暗层", t);
        }
    }

    /** 测试时关闭「跳过截图」，方便用 adb screencap 检查图层位置。 */
    void setSkipScreenshot(boolean skip) {
        skipShot = skip;
        try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
            if (global != null) {
                sys.setSkipScreenshot(t, global, skip);
            }
            if (hud != null) {
                sys.setSkipScreenshot(t, hud, skip);
            }
            t.apply();
        } catch (Throwable ignored) {
            // 不影响显示
        }
    }

    void invalidateHud() {
        hudDrawn = false;
    }

    private void releaseHud() {
        if (hudSurface != null) {
            hudSurface.release();
            hudSurface = null;
        }
        if (hud != null) {
            try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                t.reparent(hud, null);
                t.apply();
            } catch (Throwable ignored) {
                // 尽力而为
            }
            hud.release();
            hud = null;
        }
        hudShown = false;
        hudDrawn = false;
    }

    void release() {
        releaseHud();
        if (global != null) {
            try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                t.reparent(global, null);
                t.apply();
            } catch (Throwable ignored) {
                // 尽力而为
            }
            global.release();
            global = null;
        }
        globalShown = false;
        w = 0;
        h = 0;
    }

    private void fail(String what, Throwable t) {
        failures++;
        error = what + "：" + SysApi.describe(t);
        L.e(what + "出错（第 " + failures + " 次）", t);
        try {
            release();
        } catch (Throwable ignored) {
            // 尽力而为
        }
    }
}
