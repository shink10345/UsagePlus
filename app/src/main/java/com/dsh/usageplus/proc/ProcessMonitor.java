package com.dsh.usageplus.proc;

import android.app.ActivityManager;
import android.app.ActivityManager.RunningAppProcessInfo;
import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * system_server 侧的进程行为采集器。
 *
 * <p>不依赖 Activity 事件：每 3 秒读一次 AMS 的进程表，再用 /proc 补齐 ppid、状态、线程数、
 * RSS、oom_score_adj、启动时间，做前后两份快照的 diff，产出：</p>
 * <ul>
 *   <li>进程启动 / 退出；</li>
 *   <li>importance 类别变化（前台/可见 → 服务 → 缓存）；</li>
 *   <li>某个包最后一个进程退出时回调 {@link Listener#onPackageGone}，让计时立刻收尾。</li>
 * </ul>
 *
 * <p>事件只对普通应用进程（uid >= 10000）生成，系统进程的变化不记录，避免噪音。</p>
 */
public final class ProcessMonitor {

    public interface Listener {
        void onEvent(ProcEvent event);

        void onSnapshot(String json, long at, int count);

        void onPackageGone(String pkg, long ts);
    }

    private static final long INTERVAL_MS = 3000L;
    /** 熄屏时计时已被屏幕门控关闭，采样放宽到 15 秒省电；亮屏后下一轮自动恢复。 */
    private static final long INTERVAL_SCREEN_OFF_MS = 15_000L;
    /** /proc 深字段与全量快照 JSON 每 5 轮刷新一次（约 15 秒），新进程首轮立即深读。 */
    private static final int DEEP_EVERY_TICKS = 5;
    private static final int MAX_EVENTS_PER_TICK = 40;

    private final Context context;
    private final Handler handler;
    private final Listener listener;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
        }
    };

    private final Map<Integer, ProcInfo> last = new HashMap<>();
    private final Map<Integer, Integer> misses = new HashMap<>();
    private final Set<String> lastPkgs = new HashSet<>();
    private boolean enabled = true;
    private boolean started;
    private long tickCount;

    public ProcessMonitor(Context context, Handler handler, Listener listener) {
        this.context = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        this.handler = handler;
        this.listener = listener;
    }

    public synchronized void start() {
        if (started || handler == null) {
            return;
        }
        started = true;
        handler.postDelayed(ticker, 1500L);
    }

    public synchronized void stop() {
        started = false;
        if (handler != null) {
            handler.removeCallbacks(ticker);
        }
    }

    public synchronized void setEnabled(boolean value) {
        if (enabled == value) {
            return;
        }
        enabled = value;
        if (value) {
            start();
        } else {
            stop();
        }
    }

    public synchronized boolean isEnabled() {
        return enabled;
    }

    private void tick() {
        if (!enabled) {
            return;
        }
        try {
            sampleAndDiff();
        } catch (Throwable ignored) {
            // 进程刚好退出、/proc 读失败都是常态；下一轮继续。
        }
        if (started) {
            handler.postDelayed(ticker, screenOn() ? INTERVAL_MS : INTERVAL_SCREEN_OFF_MS);
        }
    }

    private boolean screenOn() {
        try {
            android.os.PowerManager power = (android.os.PowerManager)
                    context.getSystemService(Context.POWER_SERVICE);
            return power == null || power.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void sampleAndDiff() {
        tickCount++;
        boolean deepTick = tickCount % DEEP_EVERY_TICKS == 1;
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) {
            return;
        }
        java.util.List<RunningAppProcessInfo> raws = am.getRunningAppProcesses();
        if (raws == null || raws.size() <= 1) {
            return;
        }
        long now = System.currentTimeMillis();
        // system_server 读 /proc/uptime 会被 SELinux 拒绝；用 elapsedRealtime 估算进程启动时刻。
        long bootMs = SystemClock.elapsedRealtime();
        Map<Integer, ProcInfo> current = new HashMap<>();
        Set<String> pkgs = new HashSet<>();
        for (RunningAppProcessInfo p : raws) {
            if (p == null || p.pid <= 0) {
                continue;
            }
            ProcInfo info = new ProcInfo();
            info.pid = p.pid;
            info.uid = p.uid;
            info.name = clean(p.processName);
            info.importance = p.importance;
            info.pkg = pickPackage(info.name, p.pkgList);
            info.packages = p.pkgList;
            ProcInfo previous = last.get(info.pid);
            if (deepTick || previous == null) {
                readProc(info, bootMs, now);
            } else {
                // 已知进程的深字段变化慢，复用上一轮，省掉每轮 3 个 /proc 文件读取。
                info.copyDeepFrom(previous);
            }
            current.put(info.pid, info);
            addPackages(pkgs, info);
        }
        if (last.isEmpty()) {
            last.putAll(current);
            lastPkgs.addAll(pkgs);
            misses.clear();
            emitSnapshot(current, now);
            return;
        }

        int emitted = 0;
        for (ProcInfo info : current.values()) {
            misses.remove(info.pid);
            ProcInfo old = last.get(info.pid);
            if (old == null) {
                if (trackable(info) && emitted < MAX_EVENTS_PER_TICK) {
                    emit(new ProcEvent(ProcEvent.TYPE_START, now, info, info.importance));
                    emitted++;
                }
            } else if (trackable(info) && old.category() != info.category()
                    && emitted < MAX_EVENTS_PER_TICK) {
                emit(new ProcEvent(ProcEvent.TYPE_STATE, now, info, old.importance));
                emitted++;
            }
        }

        // 进程消失要连续两个采样确认：避免 AMS 临时少返回一条就误报退出。
        Map<Integer, ProcInfo> next = new HashMap<>(current);
        for (ProcInfo old : last.values()) {
            if (current.containsKey(old.pid)) {
                continue;
            }
            int count = misses.getOrDefault(old.pid, 0) + 1;
            if (count < 2) {
                misses.put(old.pid, count);
                next.put(old.pid, old);
            } else {
                misses.remove(old.pid);
                if (trackable(old) && emitted < MAX_EVENTS_PER_TICK) {
                    emit(new ProcEvent(ProcEvent.TYPE_DIED, now, old, old.importance));
                    emitted++;
                }
            }
        }

        // 只有包内所有进程都确认消失后才收尾计时。
        Set<String> nextPkgs = new HashSet<>();
        for (ProcInfo info : next.values()) {
            addPackages(nextPkgs, info);
        }
        for (String pkg : lastPkgs) {
            if (!nextPkgs.contains(pkg)) {
                listener.onPackageGone(pkg, now);
            }
        }

        last.clear();
        last.putAll(next);
        lastPkgs.clear();
        lastPkgs.addAll(nextPkgs);
        // 全量快照 JSON 构建不便宜：深读轮或有事件时才发，其余轮次复用旧快照。
        if (deepTick || emitted > 0) {
            emitSnapshot(current, now);
        }
    }

    private void emit(ProcEvent event) {
        try {
            listener.onEvent(event);
        } catch (Throwable ignored) {
        }
    }

    private void emitSnapshot(Map<Integer, ProcInfo> current, long now) {
        try {
            JSONArray array = new JSONArray();
            for (ProcInfo info : current.values()) {
                if (info.uid < 0) {
                    continue;
                }
                array.put(info.toJson());
            }
            listener.onSnapshot(array.toString(), now, array.length());
        } catch (Throwable ignored) {
        }
    }

    private static boolean trackable(ProcInfo info) {
        return info != null && info.isApp() && info.pkg != null && !info.pkg.isEmpty();
    }

    private static void addPackages(Set<String> target, ProcInfo info) {
        if (info == null || !info.isApp()) {
            return;
        }
        if (info.pkg != null && !info.pkg.isEmpty()) {
            target.add(info.pkg);
        }
        if (info.packages != null) {
            for (String pkg : info.packages) {
                if (pkg != null && !pkg.isEmpty()) {
                    target.add(pkg);
                }
            }
        }
    }

    private static String pickPackage(String name, String[] pkgs) {
        if (pkgs == null || pkgs.length == 0) {
            int colon = name.indexOf(':');
            return colon > 0 ? name.substring(0, colon) : "";
        }
        String base = name;
        int colon = base.indexOf(':');
        if (colon > 0) {
            base = base.substring(0, colon);
        }
        for (String pkg : pkgs) {
            if (pkg != null && pkg.equals(base)) {
                return pkg;
            }
        }
        for (String pkg : pkgs) {
            if (pkg != null && !pkg.isEmpty()) {
                return pkg;
            }
        }
        return "";
    }

    private static void readProc(ProcInfo info, long bootMs, long now) {
        File dir = new File("/proc/" + info.pid);
        try {
            String stat = read(new File(dir, "stat"), 1024).trim();
            int lp = stat.indexOf('(');
            int rp = stat.lastIndexOf(')');
            if (lp >= 0 && rp > lp) {
                String[] rest = stat.substring(rp + 2).split("\\s+");
                if (rest.length > 1) {
                    info.state = rest[0];
                    info.ppid = parseInt(rest[1], -1);
                }
                if (rest.length > 19) {
                    long startTicks = parseLong(rest[19], 0);
                    if (startTicks > 0) {
                        long elapsed = bootMs - startTicks * 10L;
                        if (elapsed >= 0) {
                            info.startEpoch = now - elapsed;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            String status = read(new File(dir, "status"), 4096);
            for (String line : status.split("\n")) {
                if (line.startsWith("Threads:")) {
                    info.threads = parseInt(line.substring(8).trim(), -1);
                } else if (line.startsWith("VmRSS:")) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length > 1) {
                        info.rssKb = parseInt(parts[1], -1);
                    }
                } else if (line.startsWith("Uid:") && info.uid < 0) {
                    String[] parts = line.substring(4).trim().split("\\s+");
                    if (parts.length > 0) {
                        info.uid = parseInt(parts[0], -1);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            String oom = read(new File(dir, "oom_score_adj"), 32).trim();
            info.oomAdj = parseInt(oom, 0);
        } catch (Throwable ignored) {
        }
    }

    private static String read(File file, int max) {
        byte[] buffer = new byte[max];
        try (FileInputStream in = new FileInputStream(file)) {
            int count = in.read(buffer);
            if (count <= 0) {
                return "";
            }
            return new String(buffer, 0, count, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static long parseLong(String value, long fallback) {
        try {
            return Long.parseLong(value.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        value = value.trim();
        return value.length() > 120 ? value.substring(0, 120) + "…" : value;
    }
}
