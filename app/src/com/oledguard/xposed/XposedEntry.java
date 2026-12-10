package com.oledguard.xposed;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed 入口。作用域只声明「系统框架」（旧版 API 的包名写 android）。
 *
 * 本模块不 hook 任何系统方法：只在 system_server 里起一个后台线程，
 * 开机完成后调用系统内部接口做整屏微移、截图分析和压暗图层，
 * 不往王者荣耀等应用进程里注入任何代码。
 */
public final class XposedEntry implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;
        try {
            // 只在 system_server 里运行（这个类只存在于 services.jar）
            Class.forName("com.android.server.SystemServer", false, cl);
        } catch (Throwable notSystemServer) {
            return;
        }
        try {
            Boot.start(cl);
        } catch (Throwable t) {
            L.e("启动失败", t);
        }
    }
}
