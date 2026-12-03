package de.robv.android.xposed.callbacks;

import android.content.pm.ApplicationInfo;

/** Compile-time stub matching the real Xposed API class layout (never packaged into the APK). */
public abstract class XC_LoadPackage {

    public final class LoadPackageParam {
        public ApplicationInfo appInfo;
        public ClassLoader classLoader;
        public boolean isFirstApplication;
        public String packageName;
        public String processName;
    }
}
