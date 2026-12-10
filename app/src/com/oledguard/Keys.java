package com.oledguard;

/**
 * 系统框架里的防烧屏引擎和配置 App 共用的常量。
 *
 * 通信方式：
 * - 配置 App → 系统框架：广播 ACTION_CMD（接收方要求发送方持有 PERM_CONTROL，只有本 App 有）。
 * - 系统框架 → 配置 App：定向广播 ACTION_STATE / ACTION_REMIND / ACTION_SUMMARY。
 * - 配置由系统框架写进 Settings.Global（键名带 SETTING_PREFIX 前缀），重启后保留。
 *   紧急关闭：adb shell settings put global oledguard_enabled 0
 */
public final class Keys {
    private Keys() {
    }

    public static final String PKG = "com.oledguard";
    public static final String PERM_CONTROL = PKG + ".permission.CONTROL";

    public static final String ACTION_CMD = PKG + ".action.CMD";
    public static final String ACTION_STATE = PKG + ".action.STATE";
    public static final String ACTION_REMIND = PKG + ".action.REMIND";
    public static final String ACTION_SUMMARY = PKG + ".action.SUMMARY";

    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_CONFIG = "config";
    public static final String EXTRA_STATUS = "status";
    public static final String EXTRA_MSG = "msg";

    public static final String CMD_GET = "get";
    public static final String CMD_SET = "set";
    public static final String CMD_RESET = "reset";
    public static final String CMD_TEST_SHIFT = "test_shift";
    public static final String CMD_TEST_DIM = "test_dim";

    public static final String SETTING_PREFIX = "oledguard_";

    public static final int MODULE_VERSION = 1;

    // ---- 整数配置项的键名 ----
    public static final String ENABLED = "enabled";
    public static final String SHIFT = "shift";
    public static final String SHIFT_PX = "shift_px";
    public static final String SHIFT_SEC = "shift_sec";
    public static final String BRIGHT_PCT = "bright_pct";
    public static final String SAMPLE_SEC = "sample_sec";
    public static final String T1_MIN = "t1_min";
    public static final String T2_MIN = "t2_min";
    public static final String T3_MIN = "t3_min";
    public static final String CELL_PCT = "cell_pct";
    public static final String HOT_PCT = "hot_pct";
    public static final String NORMAL_DIM = "normal_dim";
    public static final String NORMAL_DIM2 = "normal_dim2";
    public static final String NORMAL_DIM3 = "normal_dim3";
    public static final String NORMAL_REMIND = "normal_remind";
    public static final String GAME_HUD = "game_hud";
    public static final String GAME_HUD_PCT = "game_hud_pct";
    public static final String GAME_CAP = "game_cap";
    public static final String GAME_CAP_PCT = "game_cap_pct";
    public static final String OUTDOOR_LUX = "outdoor_lux";
    public static final String RAW_MIN = "raw_min";
    public static final String RAW_MAX = "raw_max";

    // ---- 字符串配置项 ----
    public static final String GAME_PKGS = "game_pkgs";
    public static final String DEF_GAME_PKGS = "com.tencent.tmgp.sgame";

    /**
     * 一个整数配置项：键名、默认值、取值范围、界面上的名称 / 单位 / 说明。
     * 范围为 [0,1] 的是开关。
     */
    public static final class Item {
        public final String key;
        public final int def;
        public final int min;
        public final int max;
        public final String label;
        public final String unit;
        public final String desc;

        Item(String key, int def, int min, int max, String label, String unit, String desc) {
            this.key = key;
            this.def = def;
            this.min = min;
            this.max = max;
            this.label = label;
            this.unit = unit;
            this.desc = desc;
        }

        public boolean isSwitch() {
            return min == 0 && max == 1;
        }

        public int clamp(int v) {
            return Math.max(min, Math.min(max, v));
        }
    }

    public static final Item[] ITEMS = {
            new Item(ENABLED, 1, 0, 1, "防烧屏", "", "关闭后立即撤掉所有微移和压暗"),
            new Item(SHIFT, 1, 0, 1, "开启", "", "所有应用生效，不受亮度门槛限制"),
            new Item(SHIFT_PX, 3, 1, 8, "微移幅度", "像素", "最多偏离原位的距离，每次只挪 1 像素"),
            new Item(SHIFT_SEC, 90, 20, 600, "微移间隔", "秒", ""),
            new Item(BRIGHT_PCT, 90, 50, 100, "高亮门槛", "%", "亮度条达到这个值才开始采样和计时"),
            new Item(SAMPLE_SEC, 5, 2, 30, "采样间隔", "秒", "每隔多久低分辨率截一次屏"),
            new Item(T1_MIN, 5, 1, 120, "一档", "分钟", "游戏里持续高亮这么久后，亮度封顶"),
            new Item(T2_MIN, 15, 1, 240, "二档", "分钟", "格子静止这么久：普通应用降亮度，游戏压暗按键"),
            new Item(T3_MIN, 30, 1, 480, "三档", "分钟", "普通应用再降一级，并提醒一次"),
            new Item(CELL_PCT, 35, 5, 90, "格子亮度门槛", "%", "格子平均亮度达到这个值才算「亮」"),
            new Item(HOT_PCT, 10, 1, 80, "静止占比门槛", "%", "普通应用里，静止格子超过这个比例才处理"),
            new Item(NORMAL_DIM, 1, 0, 1, "整屏降亮度", "", "不会息屏，画面一动就恢复"),
            new Item(NORMAL_DIM2, 15, 0, 60, "二档降低", "%", ""),
            new Item(NORMAL_DIM3, 30, 0, 70, "三档降低", "%", ""),
            new Item(NORMAL_REMIND, 1, 0, 1, "三档时提醒", "", "同一个静止画面只提醒一次"),
            new Item(GAME_HUD, 1, 0, 1, "静态按键压暗", "", "只压暗一直不动的按键区域，边缘柔和过渡"),
            new Item(GAME_HUD_PCT, 15, 5, 50, "按键降低", "%", ""),
            new Item(GAME_CAP, 1, 0, 1, "亮度封顶", "", "户外强光下不封顶"),
            new Item(GAME_CAP_PCT, 90, 50, 100, "封顶值", "%", "按亮度条位置算"),
            new Item(OUTDOOR_LUX, 5000, 0, 200000, "户外豁免", "lux", "环境光超过这个值视为户外，0 为关闭"),
            new Item(RAW_MIN, 6, 0, 100000, "原始亮度下限", "", "状态里的亮度和系统亮度条对不上时再改"),
            new Item(RAW_MAX, 4095, 1, 100000, "原始亮度上限", "", ""),
    };

    public static Item item(String key) {
        for (Item it : ITEMS) {
            if (it.key.equals(key)) {
                return it;
            }
        }
        throw new IllegalArgumentException(key);
    }
}
