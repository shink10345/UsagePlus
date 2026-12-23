package com.dsh.usageplus;

import java.util.Locale;

/** 识别“App 进程/provider 还没就绪”的 ContentResolver 异常，避免把它记成模块故障。 */
public final class ProviderWait {

    private ProviderWait() {
    }

    public static boolean isNotReady(Throwable t) {
        while (t != null) {
            String message = t.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("unknown authority")
                        || lower.contains("failed to find provider info")
                        || lower.contains("provider not found")) {
                    return true;
                }
            }
            t = t.getCause();
        }
        return false;
    }
}
