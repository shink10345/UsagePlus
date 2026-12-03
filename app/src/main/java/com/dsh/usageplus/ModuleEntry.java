package com.dsh.usageplus;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** LSPosed entry point. Only the system_server process ("android") is hooked. */
public class ModuleEntry implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null) {
            return;
        }
        XposedBridge.log("UsagePlus: handleLoadPackage pkg=" + lpparam.packageName
                + " proc=" + lpparam.processName);
        if (!"android".equals(lpparam.packageName)) {
            return;
        }
        // system_server reports itself as process "android"; skip other android:* processes
        if (lpparam.processName != null && !"android".equals(lpparam.processName)) {
            return;
        }
        XposedBridge.log("UsagePlus: loading hook into " + lpparam.processName);
        try {
            HookRuntime.install(lpparam.classLoader);
        } catch (Throwable t) {
            XposedBridge.log("UsagePlus: install failed");
            XposedBridge.log(t);
        }
    }
}
