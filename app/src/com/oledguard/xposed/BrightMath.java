package com.oledguard.xposed;

/** 亮度换算：系统亮度条（伽马刻度）和线性亮度互转，以及压暗比例到图层不透明度的换算。 */
final class BrightMath {
    // 与 AOSP BrightnessUtils 相同的 HLG 曲线常数，系统亮度条就是按这条曲线显示的
    private static final float R = 0.5f;
    private static final float A = 0.17883277f;
    private static final float B = 0.28466892f;
    private static final float C = 0.55991073f;
    /** 叠加图层在伽马编码空间混合，用 2.2 近似把「亮度降低比例」换成黑色图层的不透明度。 */
    private static final double BLEND_GAMMA = 2.2;

    private BrightMath() {
    }

    /** 线性亮度（0~1）→ 亮度条位置（0~1）。 */
    static float linearToGamma(float v) {
        float n = v * 12f;
        if (n <= 1f) {
            return (float) (Math.sqrt(Math.max(0f, n)) * R);
        }
        return (float) (A * Math.log(n - B) + C);
    }

    /** 亮度条位置（0~1）→ 线性亮度（0~1）。 */
    static float gammaToLinear(float g) {
        float n;
        if (g <= R) {
            float t = g / R;
            n = t * t;
        } else {
            n = (float) Math.exp((g - C) / A) + B;
        }
        return n / 12f;
    }

    /** 要让画面亮度降低 dim（0~1）所需的黑色图层不透明度。 */
    static float alphaForDim(float dim) {
        if (dim <= 0f) {
            return 0f;
        }
        float d = Math.min(dim, 0.9f);
        return (float) (1.0 - Math.pow(1.0 - d, 1.0 / BLEND_GAMMA));
    }
}
