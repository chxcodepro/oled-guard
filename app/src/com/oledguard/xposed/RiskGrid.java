package com.oledguard.xposed;

import android.graphics.Bitmap;

import java.util.Arrays;

/**
 * 把屏幕切成 20×20 像素的格子，统计每格「又亮又不变」累计了多少秒（heat）。
 *
 * - 亮度取格内各像素 R/G/B 最大值的平均（看最亮的子像素，OLED 是按子像素老化的）。
 * - 和上一次采样相比变化小于 STABLE_DELTA 算「静止」；静止且够亮就累加时间。
 * - 有变化时按 0.5 倍速扣减而不是清零：技能冷却这类间歇变化的按键仍会被识别出来。
 */
final class RiskGrid {
    static final int CELL_PX = 20;
    private static final float STABLE_DELTA = 0.04f;

    final int w;
    final int h;
    final int cols;
    final int rows;
    final int n;

    private final float[] cur;
    private final float[] prev;
    private final float[] heat;
    private final int[] sum;
    private final int[] cnt;
    private boolean hasPrev;
    private float changedFraction;

    private final int[] maskPx;
    private Bitmap mask;
    private int maskHash;
    int maskCells;

    RiskGrid(int w, int h) {
        this.w = w;
        this.h = h;
        this.cols = Math.max(1, (w + CELL_PX - 1) / CELL_PX);
        this.rows = Math.max(1, (h + CELL_PX - 1) / CELL_PX);
        this.n = cols * rows;
        cur = new float[n];
        prev = new float[n];
        heat = new float[n];
        sum = new int[n];
        cnt = new int[n];
        maskPx = new int[n];
    }

    /** 把一帧低分辨率截图汇总到格子里。 */
    void ingest(SysApi.Frame f) {
        Arrays.fill(sum, 0);
        Arrays.fill(cnt, 0);
        int fw = f.w;
        int fh = f.h;
        int[] px = f.argb;
        for (int y = 0; y < fh; y++) {
            int base = Math.min(rows - 1, y * rows / fh) * cols;
            int off = y * fw;
            for (int x = 0; x < fw; x++) {
                int p = px[off + x];
                int r = (p >> 16) & 0xff;
                int g = (p >> 8) & 0xff;
                int b = p & 0xff;
                int m = r > g ? (r > b ? r : b) : (g > b ? g : b);
                int ci = base + Math.min(cols - 1, x * cols / fw);
                sum[ci] += m;
                cnt[ci]++;
            }
        }
        for (int i = 0; i < n; i++) {
            cur[i] = cnt[i] > 0 ? sum[i] / (255f * cnt[i]) : 0f;
        }
    }

    /**
     * 用最近一次 ingest 的结果更新累计时间。cellThr 为格子算「亮」的门槛（0~1），
     * maxHeat 为累计上限（秒），防止画面变了以后压暗要很久才退。
     */
    void update(float dt, float cellThr, float maxHeat) {
        if (!hasPrev) {
            System.arraycopy(cur, 0, prev, 0, n);
            hasPrev = true;
            changedFraction = 0f;
            return;
        }
        int changed = 0;
        for (int i = 0; i < n; i++) {
            float l = cur[i];
            float d = Math.abs(l - prev[i]);
            if (d < STABLE_DELTA) {
                if (l >= cellThr) {
                    heat[i] = Math.min(maxHeat, heat[i] + dt);
                } else {
                    heat[i] = Math.max(0f, heat[i] - dt * 0.25f);
                }
            } else {
                changed++;
                heat[i] = Math.max(0f, heat[i] - dt * 0.5f);
            }
            prev[i] = l;
        }
        changedFraction = changed / (float) n;
    }

    /** 没有采样时（亮度不高）慢慢衰减。 */
    void decay(float dt) {
        for (int i = 0; i < n; i++) {
            heat[i] = Math.max(0f, heat[i] - dt * 0.25f);
        }
        changedFraction = 0f;
    }

    void reset() {
        Arrays.fill(heat, 0f);
        hasPrev = false;
        changedFraction = 0f;
        maskHash = 0;
        maskCells = 0;
    }

    /** 最近一次采样里发生变化的格子比例（用来判断用户是否在操作普通应用）。 */
    float changedFraction() {
        return changedFraction;
    }

    int count(float thrSec) {
        int c = 0;
        for (int i = 0; i < n; i++) {
            if (heat[i] >= thrSec) {
                c++;
            }
        }
        return c;
    }

    float fraction(float thrSec) {
        return count(thrSec) / (float) n;
    }

    float maxHeat() {
        float m = 0f;
        for (int i = 0; i < n; i++) {
            m = Math.max(m, heat[i]);
        }
        return m;
    }

    /**
     * 生成压暗遮罩：累计时间 ≥ thrSec 的格子用 cellAlpha，相邻一圈用一半，
     * 放大时双线性插值会让边缘变柔和。返回遮罩是否有变化。
     */
    boolean buildMask(float thrSec, float cellAlpha) {
        int a1 = Math.round(cellAlpha * 255f);
        int a2 = Math.round(cellAlpha * 0.5f * 255f);
        int hot = 0;
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                int i = y * cols + x;
                int a;
                if (heat[i] >= thrSec) {
                    a = a1;
                    hot++;
                } else if (neighborHot(x, y, thrSec)) {
                    a = a2;
                } else {
                    a = 0;
                }
                maskPx[i] = a << 24;
            }
        }
        maskCells = hot;
        return commitMask();
    }

    /** 测试用：屏幕中间一块。 */
    void buildTestMask(float alpha) {
        int a = Math.round(alpha * 255f);
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                boolean in = x >= cols / 4 && x < cols * 3 / 4 && y >= rows / 4 && y < rows * 3 / 4;
                maskPx[y * cols + x] = in ? a << 24 : 0;
            }
        }
        maskHash = 0;
        commitMask();
    }

    /** 强制下次 buildMask 认为有变化（例如压暗层被测试画面覆盖过）。 */
    void invalidateMask() {
        maskHash = 0;
    }

    Bitmap mask() {
        return mask;
    }

    private boolean neighborHot(int x, int y, float thrSec) {
        for (int dy = -1; dy <= 1; dy++) {
            int yy = y + dy;
            if (yy < 0 || yy >= rows) {
                continue;
            }
            for (int dx = -1; dx <= 1; dx++) {
                int xx = x + dx;
                if ((dx == 0 && dy == 0) || xx < 0 || xx >= cols) {
                    continue;
                }
                if (heat[yy * cols + xx] >= thrSec) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean commitMask() {
        int hash = 1;
        for (int i = 0; i < n; i++) {
            hash = 31 * hash + maskPx[i];
        }
        if (hash == maskHash && mask != null) {
            return false;
        }
        maskHash = hash == 0 ? 1 : hash;
        if (mask == null) {
            mask = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888);
        }
        mask.setPixels(maskPx, 0, cols, 0, 0, cols, rows);
        return true;
    }
}
