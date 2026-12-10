package com.oledguard.xposed;

import android.content.ContentResolver;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;

import com.oledguard.Keys;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 配置：存在 Settings.Global（键名带 oledguard_ 前缀），由系统框架读写。 */
final class Config {
    private final ContentResolver cr;
    private final Map<String, Integer> ints = new HashMap<>();
    private String gamePkgs = Keys.DEF_GAME_PKGS;
    private Set<String> gameSet = new HashSet<>();

    Config(ContentResolver cr) {
        this.cr = cr;
        load();
    }

    void load() {
        for (Keys.Item it : Keys.ITEMS) {
            int v = it.def;
            String s = Settings.Global.getString(cr, Keys.SETTING_PREFIX + it.key);
            if (!TextUtils.isEmpty(s)) {
                try {
                    v = it.clamp(Integer.parseInt(s.trim()));
                } catch (NumberFormatException ignored) {
                    // 非法值用默认值
                }
            }
            ints.put(it.key, v);
        }
        String g = Settings.Global.getString(cr, Keys.SETTING_PREFIX + Keys.GAME_PKGS);
        gamePkgs = g == null ? Keys.DEF_GAME_PKGS : g;
        Set<String> set = new HashSet<>();
        for (String p : gamePkgs.split("[,;\\s]+")) {
            if (!p.isEmpty()) {
                set.add(p);
            }
        }
        gameSet = set;
    }

    int get(String key) {
        Integer v = ints.get(key);
        return v != null ? v : Keys.item(key).def;
    }

    boolean on(String key) {
        return get(key) != 0;
    }

    boolean isGame(String pkg) {
        return pkg != null && gameSet.contains(pkg);
    }

    /** 只写入 Bundle 里出现且有变化的项，取值按范围截断。 */
    void apply(Bundle b) {
        for (Keys.Item it : Keys.ITEMS) {
            if (b.containsKey(it.key)) {
                int v = it.clamp(b.getInt(it.key, it.def));
                if (v != get(it.key)) {
                    Settings.Global.putString(cr, Keys.SETTING_PREFIX + it.key, String.valueOf(v));
                }
            }
        }
        if (b.containsKey(Keys.GAME_PKGS)) {
            String g = b.getString(Keys.GAME_PKGS, "").trim();
            if (!g.equals(gamePkgs)) {
                Settings.Global.putString(cr, Keys.SETTING_PREFIX + Keys.GAME_PKGS, g);
            }
        }
        load();
    }

    void reset() {
        for (Keys.Item it : Keys.ITEMS) {
            Settings.Global.putString(cr, Keys.SETTING_PREFIX + it.key, String.valueOf(it.def));
        }
        Settings.Global.putString(cr, Keys.SETTING_PREFIX + Keys.GAME_PKGS, Keys.DEF_GAME_PKGS);
        load();
    }

    Bundle toBundle() {
        Bundle b = new Bundle();
        for (Keys.Item it : Keys.ITEMS) {
            b.putInt(it.key, get(it.key));
        }
        b.putString(Keys.GAME_PKGS, gamePkgs);
        return b;
    }
}
