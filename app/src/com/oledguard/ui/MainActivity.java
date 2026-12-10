package com.oledguard.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.oledguard.Keys;
import com.oledguard.R;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 配置界面：上面是引擎的实时状态和上机测试，下面是分组设置。
 * 改动即时生效（开关立即保存，数字在点「完成」或离开输入框时保存），所有数据都来自系统框架里的引擎。
 */
public class MainActivity extends Activity {
    private static final long POLL_MS = 2000;
    private static final long STALE_MS = 3 * POLL_MS + 1000;
    /** 数字输入框后面的单位列宽度，没有单位的行用同宽占位，保证输入框上下对齐。 */
    private static final int UNIT_DP = 44;

    /** 子项 → 控制它的开关：开关关掉时子项变灰。 */
    private static final String[][] DEPENDS = {
            {Keys.SHIFT_PX, Keys.SHIFT},
            {Keys.SHIFT_SEC, Keys.SHIFT},
            {Keys.NORMAL_DIM2, Keys.NORMAL_DIM},
            {Keys.NORMAL_DIM3, Keys.NORMAL_DIM},
            {Keys.GAME_HUD_PCT, Keys.GAME_HUD},
            {Keys.GAME_CAP_PCT, Keys.GAME_CAP},
    };

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Map<String, Switch> switches = new LinkedHashMap<>();
    private final Map<String, EditText> numbers = new LinkedHashMap<>();
    private final Map<String, View> rows = new HashMap<>();
    private final Map<String, Integer> current = new HashMap<>();
    private final List<View> settingsBlocks = new ArrayList<>();
    private final Map<String, TextView> statusValues = new LinkedHashMap<>();

    private LinearLayout page;
    private GradientDrawable statusDot;
    private TextView statusTitle;
    private TextView statusMeta;
    private LinearLayout statusBody;
    private LinearLayout statusIssues;
    private TextView setupHelp;
    private TextView testShift;
    private TextView testDim;
    private EditText gamesView;
    private String currentGames = Keys.DEF_GAME_PKGS;

    private boolean configLoaded;
    private boolean refillNext;
    private boolean filling;
    private long lastReplyAt;
    private long firstAskAt;
    private long savedHintUntil;

    private int cText;
    private int cText2;
    private int cAccent;
    private int cWarn;
    private int cError;
    private int cGroup;
    private int cField;
    private int cDivider;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            onState(i);
        }
    };

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            send(Keys.CMD_GET, null);
            checkAlive();
            h.postDelayed(this, POLL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cText = getColor(R.color.text);
        cText2 = getColor(R.color.text2);
        cAccent = getColor(R.color.accent);
        cWarn = getColor(R.color.warn);
        cError = getColor(R.color.error);
        cGroup = getColor(R.color.group);
        cField = getColor(R.color.field);
        cDivider = getColor(R.color.divider);
        for (Keys.Item it : Keys.ITEMS) {
            current.put(it.key, it.def);
        }
        firstAskAt = SystemClock.elapsedRealtime();
        setContentView(buildUi());
        setConnected(false);
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 只接受持有 PERM_CONTROL 的发送方（系统进程）
        registerReceiver(stateReceiver, new IntentFilter(Keys.ACTION_STATE), Keys.PERM_CONTROL, null,
                Context.RECEIVER_EXPORTED);
        firstAskAt = SystemClock.elapsedRealtime();
        h.post(poll);
    }

    @Override
    protected void onPause() {
        // 正在编辑的输入框先提交，再停止通信
        View f = getCurrentFocus();
        if (f != null) {
            f.clearFocus();
        }
        super.onPause();
        h.removeCallbacks(poll);
        unregisterReceiver(stateReceiver);
    }

    // ---------------- 与引擎通信 ----------------

    private void send(String cmd, Bundle config) {
        Intent i = new Intent(Keys.ACTION_CMD).putExtra(Keys.EXTRA_CMD, cmd);
        if (config != null) {
            i.putExtra(Keys.EXTRA_CONFIG, config);
        }
        sendBroadcast(i);
    }

    private void save(String key, int value) {
        current.put(key, value);
        Bundle b = new Bundle();
        b.putInt(key, value);
        send(Keys.CMD_SET, b);
    }

    private void onState(Intent i) {
        lastReplyAt = SystemClock.elapsedRealtime();
        Bundle cfg = i.getBundleExtra(Keys.EXTRA_CONFIG);
        Bundle st = i.getBundleExtra(Keys.EXTRA_STATUS);
        String cmd = i.getStringExtra(Keys.EXTRA_CMD);
        String msg = i.getStringExtra(Keys.EXTRA_MSG);
        setConnected(true);
        if (cfg != null && (!configLoaded || refillNext)) {
            fill(cfg);
            configLoaded = true;
            refillNext = false;
        }
        if (st != null) {
            renderStatus(st, cfg);
        }
        if (!TextUtils.isEmpty(msg)) {
            if (Keys.CMD_SET.equals(cmd)) {
                // 保存成功只在状态区角落轻提示，不弹 Toast 打扰
                savedHintUntil = SystemClock.elapsedRealtime() + 2500;
                statusMeta.setText("已保存");
            } else {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            }
        }
    }

    private void checkAlive() {
        long now = SystemClock.elapsedRealtime();
        if (lastReplyAt == 0 && now - firstAskAt > 3000) {
            setConnected(false);
        } else if (lastReplyAt > 0 && now - lastReplyAt > STALE_MS) {
            statusDot.setColor(cWarn);
            statusTitle.setText("暂时没有响应");
            statusTitle.setTextColor(cWarn);
        }
    }

    // ---------------- 页面结构 ----------------

    private View buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setClipToPadding(false);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(12), dp(8), dp(12), dp(40));
        sv.addView(page);

        TextView title = text("OLED 防烧屏", 28, cText, true);
        title.setPadding(dp(16), dp(28), dp(16), dp(20));
        page.addView(title);

        buildStatus();

        LinearLayout master = group();
        switchRow(master, Keys.ENABLED);

        LinearLayout g;
        g = section("整屏微移");
        switchRow(g, Keys.SHIFT);
        numberRow(g, Keys.SHIFT_PX);
        numberRow(g, Keys.SHIFT_SEC);

        g = section("风险判定");
        numberRow(g, Keys.BRIGHT_PCT);
        numberRow(g, Keys.SAMPLE_SEC);
        numberRow(g, Keys.T1_MIN);
        numberRow(g, Keys.T2_MIN);
        numberRow(g, Keys.T3_MIN);
        numberRow(g, Keys.CELL_PCT);
        numberRow(g, Keys.HOT_PCT);

        g = section("普通应用");
        switchRow(g, Keys.NORMAL_DIM);
        numberRow(g, Keys.NORMAL_DIM2);
        numberRow(g, Keys.NORMAL_DIM3);
        switchRow(g, Keys.NORMAL_REMIND);

        g = section("游戏");
        gamesRow(g);
        switchRow(g, Keys.GAME_HUD);
        numberRow(g, Keys.GAME_HUD_PCT);
        switchRow(g, Keys.GAME_CAP);
        numberRow(g, Keys.GAME_CAP_PCT);
        numberRow(g, Keys.OUTDOOR_LUX);

        g = section("高级");
        numberRow(g, Keys.RAW_MIN);
        numberRow(g, Keys.RAW_MAX);
        actionRow(g, "恢复默认设置", v -> confirmReset());

        LinearLayout tools = section("工具");
        actionRow(tools, "屏幕检查：全屏纯色找烧屏",
                v -> startActivity(new Intent(this, ScreenTestActivity.class)));
        // 工具不依赖模块，不跟随连接状态和总开关变灰
        settingsBlocks.remove(settingsBlocks.size() - 1);
        settingsBlocks.remove(settingsBlocks.size() - 1);

        LinearLayout about = section("使用说明");
        TextView body = text("1. 在 LSPosed 里启用本模块，作用域只勾「系统框架」，然后重启手机。不要勾王者荣耀。\n"
                + "2. 更新模块后也要重启，系统框架里的代码才会换成新版本。\n"
                + "3. 紧急关闭：adb shell settings put global oledguard_enabled 0，立即生效。\n"
                + "4. 运行日志：adb logcat -s OledGuard", 14, cText2, false);
        body.setLineSpacing(0, 1.35f);
        body.setPadding(dp(16), dp(14), dp(16), dp(14));
        body.setTextIsSelectable(true);
        about.addView(body);
        // 说明区不跟随总开关变灰
        settingsBlocks.remove(settingsBlocks.size() - 1);
        settingsBlocks.remove(settingsBlocks.size() - 1);
        return sv;
    }

    /** 状态区：圆点 + 一句话状态，下面两列「名称 — 值」，最后是上机测试按钮。 */
    private void buildStatus() {
        LinearLayout g = group();
        g.setPadding(0, dp(16), 0, dp(12));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), 0, dp(16), dp(8));
        View dot = new View(this);
        statusDot = new GradientDrawable();
        statusDot.setShape(GradientDrawable.OVAL);
        statusDot.setColor(cWarn);
        dot.setBackground(statusDot);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dlp.setMarginEnd(dp(10));
        head.addView(dot, dlp);
        statusTitle = text("正在连接模块", 18, cText, true);
        head.addView(statusTitle, weight());
        statusMeta = text("", 13, cText2, false);
        head.addView(statusMeta);
        g.addView(head);

        statusBody = new LinearLayout(this);
        statusBody.setOrientation(LinearLayout.VERTICAL);
        for (String k : new String[]{"亮度", "环境光", "前台", "整屏微移", "整屏压暗", "按键压暗", "静止格子", "最长静止", "截屏采样"}) {
            statusBody.addView(statusLine(k));
        }
        statusIssues = new LinearLayout(this);
        statusIssues.setOrientation(LinearLayout.VERTICAL);
        statusBody.addView(statusIssues);
        g.addView(statusBody);

        setupHelp = text("请确认：\n1. LSPosed 里启用了本模块，作用域勾选「系统框架」；\n"
                + "2. 启用或更新模块后重启过手机；\n3. 开机后约半分钟模块才会启动。", 14, cText2, false);
        setupHelp.setLineSpacing(0, 1.35f);
        setupHelp.setPadding(dp(36), 0, dp(16), dp(8));
        g.addView(setupHelp);

        LinearLayout tests = new LinearLayout(this);
        tests.setOrientation(LinearLayout.HORIZONTAL);
        tests.setPadding(dp(12), dp(10), dp(12), 0);
        testShift = tonalButton("测试整屏微移", v -> send(Keys.CMD_TEST_SHIFT, null));
        testDim = tonalButton("测试压暗图层", v -> send(Keys.CMD_TEST_DIM, null));
        LinearLayout.LayoutParams a = weight();
        a.setMarginEnd(dp(8));
        tests.addView(testShift, a);
        tests.addView(testDim, weight());
        g.addView(tests);
    }

    private View statusLine(String label) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(dp(36), dp(5), dp(16), dp(5));
        TextView l = text(label, 14, cText2, false);
        r.addView(l, new LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = text("—", 14, cText, false);
        v.setFontFeatureSettings("tnum");
        r.addView(v, weight());
        statusValues.put(label, v);
        return r;
    }

    private LinearLayout group() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        int n = page.getChildCount();
        if (n > 0 && page.getChildAt(n - 1) instanceof LinearLayout) {
            lp.topMargin = dp(12);
        }
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cGroup);
        bg.setCornerRadius(dp(20));
        g.setBackground(bg);
        g.setClipToOutline(true);
        page.addView(g, lp);
        return g;
    }

    private LinearLayout section(String title) {
        TextView t = text(title, 14, cText2, true);
        t.setPadding(dp(16), dp(28), dp(16), dp(8));
        page.addView(t);
        LinearLayout g = group();
        settingsBlocks.add(t);
        settingsBlocks.add(g);
        return g;
    }

    /** 组内第二行起，在行上方加一条从文字起点开始的细分隔线。 */
    private void addRow(LinearLayout g, View row) {
        if (g.getChildCount() > 0) {
            View d = new View(this);
            d.setBackgroundColor(cDivider);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.max(1, dp(1) / 2));
            lp.setMarginStart(dp(16));
            g.addView(d, lp);
        }
        g.addView(row);
    }

    private LinearLayout rowShell() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(56));
        r.setPadding(dp(16), dp(10), dp(12), dp(10));
        return r;
    }

    private LinearLayout labels(Keys.Item it) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(it.label, 16, cText, false));
        if (!it.desc.isEmpty()) {
            TextView d = text(it.desc, 13, cText2, false);
            d.setPadding(0, dp(2), 0, 0);
            col.addView(d);
        }
        return col;
    }

    private void switchRow(LinearLayout g, String key) {
        Keys.Item it = Keys.item(key);
        LinearLayout r = rowShell();
        LinearLayout.LayoutParams lp = weight();
        lp.setMarginEnd(dp(12));
        r.addView(labels(it), lp);
        Switch s = new Switch(this);
        s.setChecked(it.def != 0);
        s.setOnCheckedChangeListener((b, on) -> {
            updateDependents();
            if (!filling) {
                save(key, on ? 1 : 0);
            }
        });
        r.addView(s);
        r.setBackground(ripple());
        r.setOnClickListener(v -> s.toggle());
        addRow(g, r);
        switches.put(key, s);
        rows.put(key, r);
    }

    private void numberRow(LinearLayout g, String key) {
        Keys.Item it = Keys.item(key);
        LinearLayout r = rowShell();
        LinearLayout.LayoutParams lp = weight();
        lp.setMarginEnd(dp(12));
        r.addView(labels(it), lp);

        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setSingleLine(true);
        e.setSelectAllOnFocus(true);
        e.setGravity(Gravity.CENTER);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        e.setTextColor(cText);
        e.setFontFeatureSettings("tnum");
        e.setText(String.valueOf(it.def));
        e.setBackground(fieldBg());
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        e.setMinWidth(dp(72));
        e.setOnEditorActionListener((v, action, ev) -> {
            if (action == EditorInfo.IME_ACTION_DONE) {
                v.clearFocus();
                hideKeyboard(v);
                return true;
            }
            return false;
        });
        e.setOnFocusChangeListener((v, has) -> {
            if (!has) {
                commitNumber(key, e);
            }
        });
        r.addView(e);
        if (!it.unit.isEmpty()) {
            TextView u = text(it.unit, 14, cText2, false);
            u.setPadding(dp(8), 0, 0, 0);
            r.addView(u, new LinearLayout.LayoutParams(dp(UNIT_DP), ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            r.addView(new View(this), new LinearLayout.LayoutParams(dp(UNIT_DP), 1));
        }
        addRow(g, r);
        numbers.put(key, e);
        rows.put(key, r);
    }

    private void gamesRow(LinearLayout g) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(14));
        col.addView(text("按游戏处理的应用", 16, cText, false));
        TextView d = text("填包名，每行一个。这些应用在前台时不弹提醒、不息屏，游戏结束后发一条静默小结。", 13, cText2,
                false);
        d.setPadding(0, dp(2), 0, dp(10));
        col.addView(d);
        gamesView = new EditText(this);
        gamesView.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        gamesView.setMinLines(2);
        gamesView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        gamesView.setTextColor(cText);
        gamesView.setText(Keys.DEF_GAME_PKGS);
        gamesView.setBackground(fieldBg());
        gamesView.setPadding(dp(12), dp(10), dp(12), dp(10));
        gamesView.setOnFocusChangeListener((v, has) -> {
            if (!has) {
                commitGames();
            }
        });
        col.addView(gamesView);
        addRow(g, col);
        rows.put(Keys.GAME_PKGS, col);
    }

    private void actionRow(LinearLayout g, String label, View.OnClickListener l) {
        LinearLayout r = rowShell();
        TextView t = text(label, 16, cAccent, false);
        r.addView(t, weight());
        r.setBackground(ripple());
        r.setOnClickListener(l);
        addRow(g, r);
    }

    // ---------------- 数据 ----------------

    private void commitNumber(String key, EditText e) {
        if (filling) {
            return;
        }
        Keys.Item it = Keys.item(key);
        Integer old = current.get(key);
        int v;
        try {
            v = it.clamp(Integer.parseInt(e.getText().toString().trim()));
        } catch (NumberFormatException ex) {
            v = old != null ? old : it.def;
        }
        String s = String.valueOf(v);
        if (!s.contentEquals(e.getText())) {
            e.setText(s);
            Toast.makeText(this, it.label + " 的范围是 " + it.min + "～" + it.max, Toast.LENGTH_SHORT).show();
        }
        if (old == null || old != v) {
            save(key, v);
        }
    }

    private void commitGames() {
        if (filling) {
            return;
        }
        String g = gamesView.getText().toString().trim().replaceAll("[,;\\s]+", "\n");
        if (!g.equals(currentGames)) {
            currentGames = g;
            Bundle b = new Bundle();
            b.putString(Keys.GAME_PKGS, g);
            send(Keys.CMD_SET, b);
        }
    }

    private void fill(Bundle cfg) {
        filling = true;
        try {
            for (Keys.Item it : Keys.ITEMS) {
                int v = cfg.getInt(it.key, it.def);
                current.put(it.key, v);
                Switch s = switches.get(it.key);
                if (s != null) {
                    s.setChecked(v != 0);
                }
                EditText e = numbers.get(it.key);
                if (e != null && !e.hasFocus()) {
                    e.setText(String.valueOf(v));
                }
            }
            currentGames = cfg.getString(Keys.GAME_PKGS, Keys.DEF_GAME_PKGS).replaceAll("[,;\\s]+", "\n").trim();
            if (!gamesView.hasFocus()) {
                gamesView.setText(currentGames);
            }
        } finally {
            filling = false;
        }
        updateDependents();
    }

    private void confirmReset() {
        new AlertDialog.Builder(this)
                .setTitle("恢复默认设置？")
                .setMessage("所有阈值、开关和游戏列表都会回到初始值。")
                .setNegativeButton("取消", null)
                .setPositiveButton("恢复", (d, w) -> {
                    refillNext = true;
                    send(Keys.CMD_RESET, null);
                })
                .show();
    }

    // ---------------- 状态 ----------------

    /** 没连上模块时：设置区变灰不可改，状态区显示排查步骤。 */
    private void setConnected(boolean on) {
        statusBody.setVisibility(on ? View.VISIBLE : View.GONE);
        setupHelp.setVisibility(on ? View.GONE : View.VISIBLE);
        testShift.setEnabled(on);
        testDim.setEnabled(on);
        testShift.setAlpha(on ? 1f : 0.45f);
        testDim.setAlpha(on ? 1f : 0.45f);
        if (!on) {
            boolean waiting = lastReplyAt == 0 && SystemClock.elapsedRealtime() - firstAskAt <= 3000;
            statusDot.setColor(cWarn);
            statusTitle.setText(waiting ? "正在连接模块" : "没有连上模块");
            statusTitle.setTextColor(cText);
            statusMeta.setText("");
        }
        updateDependents();
    }

    private void updateDependents() {
        boolean connected = lastReplyAt > 0;
        Switch master = switches.get(Keys.ENABLED);
        boolean enabled = connected && (master == null || master.isChecked());
        View masterRow = rows.get(Keys.ENABLED);
        if (masterRow != null) {
            setEnabledDeep(masterRow, connected);
        }
        for (View v : settingsBlocks) {
            setEnabledDeep(v, enabled);
        }
        if (enabled) {
            for (String[] dep : DEPENDS) {
                Switch parent = switches.get(dep[1]);
                View child = rows.get(dep[0]);
                if (parent != null && child != null) {
                    setEnabledDeep(child, parent.isChecked());
                }
            }
        }
    }

    private void setEnabledDeep(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.4f);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                c.setEnabled(on);
                if (c instanceof ViewGroup) {
                    setEnabledChildren((ViewGroup) c, on);
                }
            }
        }
    }

    private void setEnabledChildren(ViewGroup g, boolean on) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            c.setEnabled(on);
            if (c instanceof ViewGroup) {
                setEnabledChildren((ViewGroup) c, on);
            }
        }
    }

    private void renderStatus(Bundle s, Bundle cfg) {
        boolean dead = s.getBoolean("dead");
        boolean awake = s.getBoolean("interactive");
        statusDot.setColor(dead ? cError : cAccent);
        statusTitle.setTextColor(dead ? cError : cText);
        statusTitle.setText(dead ? "引擎已停止，重启手机后恢复" : (awake ? "运行中" : "运行中 · 息屏"));
        if (SystemClock.elapsedRealtime() > savedHintUntil) {
            statusMeta.setText("v" + s.getInt("ver"));
        }

        int thr = cfg != null ? cfg.getInt(Keys.BRIGHT_PCT, 90) : 90;
        boolean high = s.getBoolean("high");
        if (s.getBoolean("briOk")) {
            setValue("亮度", f("%.1f%%", s.getFloat("pct")) + (high ? " · 已达门槛" : f(" · 门槛 %d%%", thr)),
                    high ? cAccent : cText);
        } else {
            setValue("亮度", "读取失败", cError);
        }
        float lux = s.getFloat("lux");
        setValue("环境光", lux < 0 ? "无读数" : f("%.0f lux", lux) + (s.getBoolean("outdoor") ? " · 户外" : ""), cText);
        String fg = s.getString("fg");
        boolean game = s.getBoolean("game");
        setValue("前台", appLabel(fg) + (game ? " · 游戏模式" : ""), game ? cAccent : cText);
        boolean shiftOn = s.getBoolean("shiftOn");
        setValue("整屏微移", shiftOn ? f("生效中 · %+d, %+d 像素", s.getInt("shiftX"), s.getInt("shiftY")) : "未生效",
                shiftOn ? cAccent : cText2);
        float gc = s.getFloat("gCur") * 100;
        float gt = s.getFloat("gTarget") * 100;
        setValue("整屏压暗", gc < 0.5f && gt < 0.5f ? "未触发" : f("降低 %.0f%%，目标 %.0f%%", gc, gt),
                gt >= 0.5f ? cAccent : cText2);
        int cells = s.getInt("hudCells");
        setValue("按键压暗", cells == 0 ? "未触发" : f("%d 格 · 不透明度 %.0f%%", cells, s.getFloat("hCur") * 100),
                cells > 0 ? cAccent : cText2);
        setValue("静止格子", f("二档 %.1f%% · 三档 %.1f%%", s.getFloat("hot2") * 100, s.getFloat("hot3") * 100),
                cText);
        setValue("最长静止", duration(s.getFloat("maxHeat")), cText);
        String rb = s.getString("readback");
        if (s.getBoolean("captureDisabled")) {
            setValue("截屏采样", "连续失败，已暂停", cError);
        } else if (TextUtils.isEmpty(rb)) {
            setValue("截屏采样", "等亮度达到门槛后开始", cText2);
        } else {
            setValue("截屏采样", f("正常 · 每次 %d 毫秒", s.getLong("captureMs")), cText);
        }

        statusIssues.removeAllViews();
        if (s.containsKey("sessTotal")) {
            issue(f("本次游戏 %s，高亮 %s，封顶 %s，按键压暗 %s", duration(s.getFloat("sessTotal")),
                    duration(s.getFloat("sessHigh")), duration(s.getFloat("sessCap")),
                    duration(s.getFloat("sessHud"))), cText2);
        }
        if (!s.getBoolean("skipShot")) {
            issue("系统不支持「跳过截图」，压暗层会出现在截图里", cWarn);
        }
        issueIf("窗口管理接口", s.getString("errWms"));
        issueIf("整屏偏移接口", s.getString("errOffsets"));
        issueIf("亮度接口", s.getString("errBrightness"));
        issueIf("截屏", s.getString("errCapture"));
        issueIf("图层", s.getString("errLayer"));
        if (dead) {
            issue(s.getString("lastError"), cError);
        }
    }

    private void setValue(String key, String value, int color) {
        TextView v = statusValues.get(key);
        if (v != null) {
            v.setText(value);
            v.setTextColor(color);
        }
    }

    private void issueIf(String what, String err) {
        if (!TextUtils.isEmpty(err)) {
            issue(what + "：" + err, cError);
        }
    }

    private void issue(String msg, int color) {
        TextView t = text(msg, 13, color, false);
        t.setPadding(dp(36), dp(6), dp(16), 0);
        statusIssues.addView(t);
    }

    private String appLabel(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return "—";
        }
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable t) {
            return pkg;
        }
    }

    private static String duration(float sec) {
        if (sec < 60) {
            return f("%.0f 秒", sec);
        }
        return f("%.0f 分钟", sec / 60f);
    }

    // ---------------- 小部件 ----------------

    private TextView text(String s, int sp, int color, boolean medium) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (medium) {
            t.setTypeface(Typeface.create(Typeface.DEFAULT, 500, false));
        }
        return t;
    }

    private TextView tonalButton(String label, View.OnClickListener l) {
        TextView b = text(label, 15, cAccent, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(44));
        b.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor((cAccent & 0x00FFFFFF) | 0x1F000000);
        bg.setCornerRadius(dp(14));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadius(dp(14));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf((cAccent & 0x00FFFFFF) | 0x33000000), bg, mask));
        b.setOnClickListener(l);
        return b;
    }

    private GradientDrawable fieldBg() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cField);
        bg.setCornerRadius(dp(10));
        return bg;
    }

    private RippleDrawable ripple() {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        return new RippleDrawable(ColorStateList.valueOf((cText & 0x00FFFFFF) | 0x14000000), null, mask);
    }

    private void hideKeyboard(View v) {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) {
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private static String f(String fmt, Object... args) {
        return String.format(Locale.CHINA, fmt, args);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
