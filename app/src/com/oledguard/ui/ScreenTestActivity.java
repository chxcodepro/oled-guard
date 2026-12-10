package com.oledguard.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * 找烧屏用的全屏纯色检测页：点一下换下一种颜色，按返回退出。
 * 烧屏是屏幕本身发光变弱，截图看不到，只能用肉眼或另一台相机拍下来看。
 * 中灰最容易看出亮度不均，红绿蓝分别对应三种子像素，偏色说明某种子像素老化更多。
 */
public class ScreenTestActivity extends Activity {
    private static final int[] COLORS = {
            0xFF808080, 0xFF404040, 0xFFFFFFFF, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFF1A1A1A,
    };
    private static final String[] NAMES = {
            "50% 灰：最容易看出烧屏", "25% 灰", "白色", "红色：看红色子像素", "绿色：看绿色子像素",
            "蓝色：看蓝色子像素（老化最快）", "10% 灰：看暗部不均",
    };
    private static final long HINT_MS = 1800;
    /** 亮度拉满的静止纯色本身就伤 OLED，3 分钟没操作自动退出。 */
    private static final long IDLE_EXIT_MS = 3 * 60 * 1000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private TextView hint;
    private int index;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        // 亮度拉满并保持亮屏，暗的地方更容易看出来；离开这个页面就恢复
        lp.screenBrightness = 1f;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(lp);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setDecorFitsSystemWindows(false);

        root = new FrameLayout(this);
        hint = new TextView(this);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        hint.setGravity(Gravity.CENTER);
        int p = dp(14);
        hint.setPadding(p, dp(10), p, dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xB3000000);
        bg.setCornerRadius(dp(14));
        hint.setBackground(bg);
        hint.setTextColor(Color.WHITE);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(hint, hp);
        root.setOnClickListener(v -> show(index + 1));
        setContentView(root);
        show(0);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    private void show(int i) {
        index = i % COLORS.length;
        root.setBackgroundColor(COLORS[index]);
        hint.setText(NAMES[index] + "\n点一下换下一种，按返回退出");
        hint.setVisibility(View.VISIBLE);
        h.removeCallbacksAndMessages(null);
        // 提示几秒后消失，免得它挡住要看的地方
        h.postDelayed(() -> hint.setVisibility(View.GONE), HINT_MS);
        h.postDelayed(this::finish, IDLE_EXIT_MS);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
