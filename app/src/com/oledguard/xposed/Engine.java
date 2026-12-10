package com.oledguard.xposed;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Point;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;

import com.oledguard.Keys;

/**
 * 防烧屏引擎，跑在 system_server 里的独立线程上（所有方法都在同一个 Handler 线程执行）。
 *
 * 每个采样周期：
 * 1. 读屏幕尺寸/方向、实际亮度、前台应用；
 * 2. 亮度达到门槛时低分辨率截一次屏，更新风险网格；
 * 3. 按场景决定整屏压暗、按键压暗的目标值，再慢慢渐变过去；
 * 4. 到时间就整屏微移 1 像素（不受亮度门槛限制）。
 */
final class Engine {
    private static final float CAPTURE_SCALE = 0.2f;
    private static final int MAX_ERRORS = 20;
    private static final int MAX_CAPTURE_FAILS = 5;
    private static final long RAMP_MS = 200;
    private static final int TEST_SHIFT_PX = 40;

    private final Context ctx;
    private final Handler h;
    private final SysApi sys;
    private final Config cfg;
    private final DimOverlay overlay;
    private final PowerManager pm;

    private SensorManager sensors;
    private Sensor lightSensor;
    private boolean lightRegistered;
    private float lux = -1f;

    private boolean interactive;
    private long lastTick;
    private int dispW;
    private int dispH;
    private int rotation = -1;
    private RiskGrid grid;

    // 亮度与场景
    private final SysApi.Bri bri = new SysApi.Bri();
    private boolean briOk;
    private boolean high;
    private boolean outdoor;
    private boolean game;
    private String fg = "";
    private float gameHighSec;
    private boolean reminded;

    // 整屏微移
    private int shiftX;
    private int shiftY;
    private int dirX = 1;
    private int dirY = 1;
    private long lastShift;
    private boolean shiftApplied;

    // 压暗：g* 是整屏亮度降低比例（0~1，亮度意义），h* 是按键层整体不透明度倍率
    private float gCur;
    private float gTarget;
    private float hCur;
    private float hTarget;
    private boolean rampPosted;
    private int hudCells;

    // 截屏
    private long lastCaptureMs = -1;
    private int captureFails;
    private boolean captureDisabled;

    // 游戏会话统计（秒）
    private String sessPkg;
    private float sessTotal;
    private float sessHigh;
    private float sessCap;
    private float sessHud;
    private int sessMaxCells;

    private boolean testing;
    private int errors;
    private boolean dead;
    private String lastError = "";

    private final Runnable tickRunnable = this::tick;
    private final Runnable rampRunnable = () -> safe("渐变", this::rampStep);

    Engine(Context ctx, ClassLoader cl, Handler h) {
        this.ctx = ctx;
        this.h = h;
        this.sys = new SysApi(ctx, cl);
        this.cfg = new Config(ctx.getContentResolver());
        this.overlay = new DimOverlay(sys);
        this.pm = ctx.getSystemService(PowerManager.class);
    }

    void start() {
        sys.init();
        sensors = ctx.getSystemService(SensorManager.class);
        lightSensor = sensors != null ? sensors.getDefaultSensor(Sensor.TYPE_LIGHT) : null;
        registerReceivers();
        registerObserver();
        if (pm.isInteractive()) {
            onScreenOn();
        }
        L.i("已启动 v" + Keys.MODULE_VERSION + "，" + sys.summary());
    }

    // ---------------- 事件 ----------------

    private void registerReceivers() {
        IntentFilter screen = new IntentFilter();
        screen.addAction(Intent.ACTION_SCREEN_ON);
        screen.addAction(Intent.ACTION_SCREEN_OFF);
        ctx.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                safe("亮灭屏", () -> {
                    if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) {
                        onScreenOn();
                    } else {
                        onScreenOff();
                    }
                });
            }
        }, screen, null, h, Context.RECEIVER_NOT_EXPORTED);

        // 只接受持有 PERM_CONTROL（签名级权限，只有本 App 有）的发送方
        ctx.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                safe("处理命令", () -> onCommand(i));
            }
        }, new IntentFilter(Keys.ACTION_CMD), Keys.PERM_CONTROL, h, Context.RECEIVER_EXPORTED);
    }

    private void registerObserver() {
        ContentObserver o = new ContentObserver(h) {
            @Override
            public void onChange(boolean selfChange) {
                safe("配置变化", () -> {
                    cfg.load();
                    onConfigChanged();
                });
            }
        };
        ContentResolver cr = ctx.getContentResolver();
        for (Keys.Item it : Keys.ITEMS) {
            cr.registerContentObserver(Settings.Global.getUriFor(Keys.SETTING_PREFIX + it.key), false, o);
        }
        cr.registerContentObserver(Settings.Global.getUriFor(Keys.SETTING_PREFIX + Keys.GAME_PKGS), false, o);
    }

    private void onScreenOn() {
        interactive = true;
        lastTick = 0;
        shiftApplied = false; // 息屏期间系统可能把偏移复位了，亮屏后重新设置
        if (cfg.on(Keys.ENABLED) && !dead) {
            registerLight();
            scheduleTick(500);
        }
    }

    private void onScreenOff() {
        interactive = false;
        h.removeCallbacks(tickRunnable);
        unregisterLight();
        endGameSession();
        if (grid != null) {
            grid.reset();
        }
        fg = "";
        game = false;
        reminded = false;
        gameHighSec = 0f;
        clearDimNow();
    }

    private void onConfigChanged() {
        captureDisabled = false;
        captureFails = 0;
        overlay.clearFailures();
        if (!cfg.on(Keys.ENABLED)) {
            disableEffects();
            h.removeCallbacks(tickRunnable);
            unregisterLight();
            return;
        }
        if (!cfg.on(Keys.SHIFT) && shiftApplied) {
            resetOffsets();
        }
        if (interactive && !dead) {
            registerLight();
            scheduleTick(0);
        }
    }

    // ---------------- 主循环 ----------------

    private void scheduleTick(long delayMs) {
        h.removeCallbacks(tickRunnable);
        if (interactive && !dead && cfg.on(Keys.ENABLED)) {
            h.postDelayed(tickRunnable, delayMs);
        }
    }

    private void tick() {
        if (dead || !interactive) {
            return;
        }
        try {
            long now = SystemClock.elapsedRealtime();
            int sample = cfg.get(Keys.SAMPLE_SEC);
            float dt = lastTick == 0 ? sample : Math.min((now - lastTick) / 1000f, sample * 3f);
            lastTick = now;
            if (!testing) {
                updateGeometry();
                readBrightness();
                updateForeground();
                int lim = cfg.get(Keys.OUTDOOR_LUX);
                high = briOk && bri.pct >= cfg.get(Keys.BRIGHT_PCT);
                outdoor = (lim > 0 && lux >= lim) || (briOk && (bri.aboveMax || bri.hbmMode == 1));
                sampleGrid(dt);
                applyPolicy(dt);
                updateSession(dt);
                maybeShift(now);
            }
            errors = 0;
        } catch (Throwable t) {
            onError("采样周期", t);
        } finally {
            scheduleTick(cfg.get(Keys.SAMPLE_SEC) * 1000L);
        }
    }

    private void updateGeometry() {
        Display d = sys.dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (d == null) {
            return;
        }
        Point p = new Point();
        d.getRealSize(p);
        int rot = d.getRotation();
        if (grid == null || p.x != dispW || p.y != dispH || rot != rotation) {
            dispW = p.x;
            dispH = p.y;
            rotation = rot;
            grid = new RiskGrid(dispW, dispH);
            // 尺寸或方向变了：按键遮罩作废，整屏层下次设置时会按新尺寸重建
            hTarget = 0f;
            hCur = 0f;
            overlay.setHudAlpha(0f);
            overlay.invalidateHud();
            if (gCur > 0f) {
                overlay.setGlobalAlpha(dispW, dispH, BrightMath.alphaForDim(gCur));
            }
        }
    }

    private void readBrightness() {
        if (!sys.brightnessUsable()) {
            briOk = false;
            return;
        }
        try {
            briOk = sys.readBrightness(cfg.get(Keys.RAW_MIN), cfg.get(Keys.RAW_MAX), bri);
            sys.errBrightness = null;
        } catch (Throwable t) {
            briOk = false;
            sys.errBrightness = SysApi.describe(t);
        }
    }

    private void updateForeground() {
        String p = sys.foreground();
        boolean newGame = cfg.isGame(p);
        // 前台没变但游戏列表改了，也要重新判断
        if (p.equals(fg) && newGame == game) {
            return;
        }
        if (sessPkg != null && (!newGame || !p.equals(sessPkg))) {
            endGameSession();
        }
        if (newGame && sessPkg == null) {
            startGameSession(p);
        }
        fg = p;
        game = newGame;
        if (grid != null) {
            grid.reset();
        }
        reminded = false;
        gameHighSec = 0f;
    }

    private void sampleGrid(float dt) {
        if (grid == null) {
            return;
        }
        if (!high || captureDisabled || !sys.captureUsable()) {
            grid.decay(dt);
            return;
        }
        long t0 = SystemClock.uptimeMillis();
        SysApi.Frame f = null;
        try {
            f = sys.capture(dispW, dispH, CAPTURE_SCALE);
        } catch (Throwable t) {
            captureFails++;
            sys.errCapture = SysApi.describe(t);
            if (captureFails >= MAX_CAPTURE_FAILS) {
                captureDisabled = true;
                L.e("截屏连续失败，暂停采样（改配置或重启后重试）", t);
            }
        }
        lastCaptureMs = SystemClock.uptimeMillis() - t0;
        if (f == null) {
            grid.decay(dt);
            return;
        }
        captureFails = 0;
        sys.errCapture = null;
        grid.ingest(f);
        grid.update(dt, cfg.get(Keys.CELL_PCT) / 100f, cfg.get(Keys.T3_MIN) * 60f + 60f);
    }

    private void applyPolicy(float dt) {
        if (grid == null) {
            setTargets(0f, 0f);
            return;
        }
        float t1 = cfg.get(Keys.T1_MIN) * 60f;
        float t2 = cfg.get(Keys.T2_MIN) * 60f;
        float t3 = cfg.get(Keys.T3_MIN) * 60f;
        float hotThr = cfg.get(Keys.HOT_PCT) / 100f;
        float g = 0f;
        boolean wantHud = false;

        if (game) {
            // 对局中：只做看不出来或很轻的处理，不弹提醒、不息屏
            if (high) {
                gameHighSec += dt;
            } else {
                gameHighSec = Math.max(0f, gameHighSec - dt * 2f);
            }
            int capPct = cfg.get(Keys.GAME_CAP_PCT);
            if (cfg.on(Keys.GAME_CAP) && high && !outdoor && gameHighSec >= t1 && bri.pct > capPct + 0.5f) {
                float lc = BrightMath.gammaToLinear(capPct / 100f);
                float lp = BrightMath.gammaToLinear(Math.min(1f, bri.pct / 100f));
                if (lp > 0f) {
                    g = Math.max(0f, 1f - lc / lp);
                }
            }
            if (cfg.on(Keys.GAME_HUD) && high) {
                float cellAlpha = BrightMath.alphaForDim(cfg.get(Keys.GAME_HUD_PCT) / 100f);
                boolean changed = grid.buildMask(t2, cellAlpha);
                hudCells = grid.maskCells;
                if (hudCells > 0) {
                    boolean drawn = overlay.hudDrawn();
                    if (changed || !drawn) {
                        drawn = overlay.drawHud(dispW, dispH, grid.mask());
                    }
                    wantHud = drawn;
                }
            } else {
                hudCells = 0;
            }
        } else {
            hudCells = 0;
            // 普通应用：画面大面积变化说明用户在操作或在看视频，清零重新计时
            if (grid.changedFraction() > 0.05f) {
                grid.reset();
            }
            float f2 = grid.fraction(t2);
            float f3 = grid.fraction(t3);
            if (high && f3 >= hotThr && cfg.on(Keys.NORMAL_REMIND) && !reminded) {
                remind();
                reminded = true;
            }
            if (f2 < hotThr * 0.5f) {
                reminded = false;
            }
            if (cfg.on(Keys.NORMAL_DIM) && high && !outdoor) {
                if (f3 >= hotThr) {
                    g = cfg.get(Keys.NORMAL_DIM3) / 100f;
                } else if (f2 >= hotThr) {
                    g = cfg.get(Keys.NORMAL_DIM2) / 100f;
                }
            }
        }
        setTargets(g, wantHud ? 1f : 0f);
    }

    private void remind() {
        Intent i = new Intent(Keys.ACTION_REMIND)
                .putExtra("pkg", fg)
                .putExtra("minutes", cfg.get(Keys.T3_MIN))
                .putExtra("dim", cfg.on(Keys.NORMAL_DIM) && !outdoor ? cfg.get(Keys.NORMAL_DIM3) : 0);
        try {
            sys.sendToApp(i);
        } catch (Throwable t) {
            L.e("发送提醒失败", t);
        }
    }

    // ---------------- 渐变 ----------------

    private void setTargets(float g, float hud) {
        gTarget = g;
        hTarget = hud;
        if (!rampPosted && (gCur != gTarget || hCur != hTarget)) {
            rampPosted = true;
            h.post(rampRunnable);
        }
    }

    private void rampStep() {
        rampPosted = false;
        if (testing) {
            return;
        }
        // 每 200 毫秒一步：整屏加深 1%/秒、恢复 5%/秒；按键层 10 秒淡入、2 秒淡出
        gCur = approach(gCur, gTarget, gTarget > gCur ? 0.002f : 0.01f);
        hCur = approach(hCur, hTarget, hTarget > hCur ? 0.02f : 0.1f);
        overlay.setGlobalAlpha(dispW, dispH, BrightMath.alphaForDim(gCur));
        overlay.setHudAlpha(hCur);
        if (gCur != gTarget || hCur != hTarget) {
            rampPosted = true;
            h.postDelayed(rampRunnable, RAMP_MS);
        }
    }

    private static float approach(float cur, float target, float step) {
        if (cur < target) {
            return Math.min(target, cur + step);
        }
        if (cur > target) {
            return Math.max(target, cur - step);
        }
        return cur;
    }

    /** 立即撤掉所有压暗（息屏、关闭时）。 */
    private void clearDimNow() {
        h.removeCallbacks(rampRunnable);
        rampPosted = false;
        gCur = gTarget = 0f;
        hCur = hTarget = 0f;
        hudCells = 0;
        overlay.setGlobalAlpha(dispW, dispH, 0f);
        overlay.setHudAlpha(0f);
    }

    // ---------------- 整屏微移 ----------------

    private void maybeShift(long now) {
        if (!cfg.on(Keys.SHIFT) || !sys.offsetsUsable()) {
            return;
        }
        if (!shiftApplied) {
            applyOffsets();
            lastShift = now;
            return;
        }
        if (now - lastShift < cfg.get(Keys.SHIFT_SEC) * 1000L) {
            return;
        }
        lastShift = now;
        int r = cfg.get(Keys.SHIFT_PX);
        shiftX = Math.max(-r, Math.min(r, shiftX));
        shiftY = Math.max(-r, Math.min(r, shiftY));
        // 水平方向来回扫，扫到头时垂直方向走一格，每次最多挪 1 像素
        shiftX += dirX;
        if (shiftX > r || shiftX < -r) {
            dirX = -dirX;
            shiftX += 2 * dirX;
            shiftY += dirY;
            if (shiftY > r || shiftY < -r) {
                dirY = -dirY;
                shiftY += 2 * dirY;
            }
        }
        applyOffsets();
    }

    private void applyOffsets() {
        try {
            sys.setOffsets(shiftX, shiftY);
            shiftApplied = true;
        } catch (Throwable t) {
            sys.errOffsets = SysApi.describe(t);
            L.e("整屏偏移失败，已停用微移", t);
        }
    }

    private void resetOffsets() {
        try {
            if (sys.offsetsUsable()) {
                sys.setOffsets(0, 0);
            }
        } catch (Throwable t) {
            L.e("复位偏移失败", t);
        }
        shiftApplied = false;
    }

    // ---------------- 游戏会话 ----------------

    private void startGameSession(String pkg) {
        sessPkg = pkg;
        sessTotal = 0f;
        sessHigh = 0f;
        sessCap = 0f;
        sessHud = 0f;
        sessMaxCells = 0;
    }

    private void updateSession(float dt) {
        if (sessPkg == null || !game) {
            return;
        }
        sessTotal += dt;
        if (high) {
            sessHigh += dt;
        }
        if (gCur > 0.01f) {
            sessCap += dt;
        }
        if (hCur > 0.05f) {
            sessHud += dt;
            sessMaxCells = Math.max(sessMaxCells, hudCells);
        }
    }

    /** 游戏会话结束（切走或息屏）时发一条静默小结，高亮不足 1 分钟就不打扰。 */
    private void endGameSession() {
        if (sessPkg == null) {
            return;
        }
        String pkg = sessPkg;
        sessPkg = null;
        if (sessHigh < 60f) {
            return;
        }
        Intent i = new Intent(Keys.ACTION_SUMMARY)
                .putExtra("pkg", pkg)
                .putExtra("total", Math.round(sessTotal))
                .putExtra("high", Math.round(sessHigh))
                .putExtra("cap", Math.round(sessCap))
                .putExtra("hud", Math.round(sessHud))
                .putExtra("cells", sessMaxCells);
        try {
            sys.sendToApp(i);
        } catch (Throwable t) {
            L.e("发送小结失败", t);
        }
    }

    // ---------------- 光线传感器 ----------------

    private final SensorEventListener lightListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent e) {
            lux = e.values[0];
        }

        @Override
        public void onAccuracyChanged(Sensor s, int accuracy) {
        }
    };

    private void registerLight() {
        if (lightSensor == null || lightRegistered) {
            return;
        }
        try {
            lightRegistered = sensors.registerListener(lightListener, lightSensor,
                    SensorManager.SENSOR_DELAY_NORMAL, h);
        } catch (Throwable t) {
            L.e("注册光线传感器失败", t);
        }
    }

    private void unregisterLight() {
        if (lightRegistered) {
            try {
                sensors.unregisterListener(lightListener);
            } catch (Throwable ignored) {
                // 尽力而为
            }
            lightRegistered = false;
        }
        lux = -1f;
    }

    // ---------------- 关闭与出错 ----------------

    private void disableEffects() {
        try {
            if (shiftApplied) {
                resetOffsets();
            }
            clearDimNow();
            overlay.release();
            if (grid != null) {
                grid.reset();
            }
            endGameSession();
        } catch (Throwable t) {
            L.e("关闭效果时出错", t);
        }
    }

    /** 所有回调入口都走这里：任何异常只记录，不往外抛（外抛会让 system_server 崩溃）。 */
    private void safe(String where, Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            onError(where, t);
        }
    }

    private void onError(String where, Throwable t) {
        errors++;
        lastError = where + "：" + SysApi.describe(t);
        L.e(where + " 出错（连续第 " + errors + " 次）", t);
        if (errors >= MAX_ERRORS) {
            dead = true;
            L.e("连续出错过多，引擎停止运行直到重启", t);
            disableEffects();
        }
    }

    // ---------------- 配置 App 的命令 ----------------

    private void onCommand(Intent i) {
        String cmd = i.getStringExtra(Keys.EXTRA_CMD);
        String msg = "";
        try {
            if (Keys.CMD_SET.equals(cmd)) {
                Bundle b = i.getBundleExtra(Keys.EXTRA_CONFIG);
                if (b != null) {
                    cfg.apply(b);
                    onConfigChanged();
                }
                msg = "已保存";
            } else if (Keys.CMD_RESET.equals(cmd)) {
                cfg.reset();
                onConfigChanged();
                msg = "已恢复默认设置";
            } else if (Keys.CMD_TEST_SHIFT.equals(cmd)) {
                msg = testShift();
            } else if (Keys.CMD_TEST_DIM.equals(cmd)) {
                msg = testDim();
            }
        } catch (Throwable t) {
            msg = "失败：" + SysApi.describe(t);
            L.e("处理命令 " + cmd + " 失败", t);
        }
        try {
            Intent r = new Intent(Keys.ACTION_STATE)
                    .putExtra(Keys.EXTRA_CONFIG, cfg.toBundle())
                    .putExtra(Keys.EXTRA_STATUS, status())
                    .putExtra(Keys.EXTRA_MSG, msg)
                    .putExtra(Keys.EXTRA_CMD, cmd);
            sys.sendToApp(r);
        } catch (Throwable t) {
            L.e("回复配置 App 失败", t);
        }
    }

    private String testShift() throws Exception {
        if (!sys.offsetsUsable()) {
            return "整屏偏移接口不可用：" + sys.errOffsets;
        }
        if (testing) {
            return "上一个测试还没结束";
        }
        testing = true;
        sys.setOffsets(TEST_SHIFT_PX, TEST_SHIFT_PX);
        h.postDelayed(() -> {
            try {
                sys.setOffsets(-TEST_SHIFT_PX, -TEST_SHIFT_PX);
            } catch (Throwable t) {
                L.e("测试偏移失败", t);
            }
        }, 1500);
        h.postDelayed(() -> {
            try {
                sys.setOffsets(shiftApplied ? shiftX : 0, shiftApplied ? shiftY : 0);
            } catch (Throwable t) {
                L.e("测试后复位失败", t);
            }
            testing = false;
        }, 3000);
        return "画面会先往右下、再往左上各挪 " + TEST_SHIFT_PX + " 像素，3 秒后复原";
    }

    private String testDim() {
        if (!overlay.usable()) {
            return "图层接口不可用：" + (overlay.error != null ? overlay.error : sys.errLayer);
        }
        if (testing) {
            return "上一个测试还没结束";
        }
        updateGeometry();
        if (dispW <= 0) {
            return "还不知道屏幕尺寸，亮屏几秒后再试";
        }
        testing = true;
        h.removeCallbacks(rampRunnable);
        rampPosted = false;
        overlay.setSkipScreenshot(false);
        overlay.setHudAlpha(0f);
        overlay.setGlobalAlpha(dispW, dispH, 0.5f);
        h.postDelayed(() -> safe("测试压暗", () -> {
            overlay.setGlobalAlpha(dispW, dispH, 0f);
            RiskGrid g = new RiskGrid(dispW, dispH);
            g.buildTestMask(0.6f);
            if (overlay.drawHud(dispW, dispH, g.mask())) {
                overlay.setHudAlpha(1f);
            }
        }), 2000);
        h.postDelayed(() -> safe("测试压暗", () -> {
            testing = false; // 先复位，后面即使出错引擎也能继续工作
            overlay.setHudAlpha(0f);
            overlay.invalidateHud();
            overlay.setSkipScreenshot(true);
            if (grid != null) {
                grid.invalidateMask();
            }
            gCur = 0f;
            hCur = 0f;
            setTargets(gTarget, hTarget);
        }), 5000);
        return "整屏会先变暗 2 秒，然后屏幕中间一块变暗 3 秒（测试期间截图能截到压暗层）";
    }

    private Bundle status() {
        Bundle s = new Bundle();
        s.putInt("ver", Keys.MODULE_VERSION);
        s.putBoolean("dead", dead);
        s.putString("lastError", lastError);
        s.putBoolean("interactive", interactive);
        s.putBoolean("briOk", briOk);
        s.putFloat("pct", bri.pct);
        s.putFloat("briValue", bri.value);
        s.putFloat("briMin", bri.min);
        s.putFloat("briMax", bri.max);
        s.putString("briSrc", bri.src);
        s.putInt("hbm", bri.hbmMode);
        s.putBoolean("aboveMax", bri.aboveMax);
        s.putFloat("lux", lux);
        s.putBoolean("outdoor", outdoor);
        s.putBoolean("high", high);
        s.putString("fg", fg);
        s.putBoolean("game", game);
        s.putInt("w", dispW);
        s.putInt("h", dispH);
        s.putInt("rot", rotation);
        if (grid != null) {
            s.putInt("cells", grid.n);
            s.putFloat("hot2", grid.fraction(cfg.get(Keys.T2_MIN) * 60f));
            s.putFloat("hot3", grid.fraction(cfg.get(Keys.T3_MIN) * 60f));
            s.putFloat("maxHeat", grid.maxHeat());
        }
        s.putInt("shiftX", shiftX);
        s.putInt("shiftY", shiftY);
        s.putBoolean("shiftOn", shiftApplied);
        s.putFloat("gCur", gCur);
        s.putFloat("gTarget", gTarget);
        s.putFloat("hCur", hCur);
        s.putInt("hudCells", hudCells);
        s.putFloat("gameHighSec", gameHighSec);
        s.putLong("captureMs", lastCaptureMs);
        s.putString("readback", sys.readback);
        s.putBoolean("captureDisabled", captureDisabled);
        s.putBoolean("skipShot", sys.hasSkipScreenshot());
        s.putString("errWms", sys.errWms);
        s.putString("errOffsets", sys.errOffsets);
        s.putString("errBrightness", sys.errBrightness);
        s.putString("errCapture", sys.errCapture);
        s.putString("errLayer", overlay.error != null ? overlay.error : sys.errLayer);
        if (sessPkg != null) {
            s.putFloat("sessTotal", sessTotal);
            s.putFloat("sessHigh", sessHigh);
            s.putFloat("sessCap", sessCap);
            s.putFloat("sessHud", sessHud);
        }
        return s;
    }
}
