package de.robv.android.xposed.callbacks;

import android.content.pm.ApplicationInfo;

/** 仅供编译的占位类，嵌套类名和字段与 Xposed API 82 一致。 */
public abstract class XC_LoadPackage {
    public static final class LoadPackageParam {
        public String packageName;
        public String processName;
        public ClassLoader classLoader;
        public ApplicationInfo appInfo;
        public boolean isFirstApplication;
    }
}
