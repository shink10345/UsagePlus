package android.app;

/** JVM 测试桩：只提供 ProcInfo.category() 用到的常量。 */
public class ActivityManager {
    public static class RunningAppProcessInfo {
        public static final int IMPORTANCE_VISIBLE = 200;
        public static final int IMPORTANCE_SERVICE = 300;
        public static final int IMPORTANCE_CACHED = 400;
    }
}
