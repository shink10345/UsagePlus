package com.dsh.usageplus;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Main screen: today's real foreground time per app. */
public class MainActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable reloadRunnable = new Runnable() {
        @Override
        public void run() {
            reload();
        }
    };
    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || !Settings.liveRefresh(MainActivity.this)) {
                return;
            }
            reload(true);
            ui.postDelayed(this, 1000);
        }
    };

    private UsageStore store;
    private UsageAdapter adapter;
    private PackageManager pm;
    private ListView listView;
    private TextView totalView;
    private TextView subView;
    private TextView statusView;
    private TextView subtitleView;
    private TextView emptyView;
    private LinearLayout root;

    private long lastTotal;
    private List<UsageStore.Row> lastRows = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pm = getPackageManager();
        store = new UsageStore(this);
        adapter = new UsageAdapter(this, pm);
        buildUi();
        setupWindow();
    }

    @Override
    protected void onResume() {
        super.onResume();
        requestSync();
        reload();
        ui.removeCallbacks(reloadRunnable);
        ui.postDelayed(reloadRunnable, 1000);
        scheduleTick();
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(reloadRunnable);
        ui.removeCallbacks(tickRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        store.close();
        super.onDestroy();
    }

    // ------------------------------------------------------------------- UI

    private void setupWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.setSystemBarsAppearance(
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                            | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                int top;
                int bottom;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets bars =
                            insets.getInsets(WindowInsets.Type.systemBars());
                    top = bars.top;
                    bottom = bars.bottom;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                view.setPadding(0, top, 0, bottom);
                return insets;
            }
        });
    }

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(buildHeader());
        root.addView(buildTotalCard());
        root.addView(buildSectionTitle());

        FrameLayout listContainer = new FrameLayout(this);
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        listContainer.setLayoutParams(listParams);

        listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setVerticalScrollBarEnabled(false);
        listView.setClipToPadding(false);
        listView.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 12));
        listView.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < lastRows.size()) {
                showDetail(lastRows.get(position));
            }
        });
        listContainer.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = Ui.text(this, "", 13f, Ui.FAINT, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setLineSpacing(Ui.dp(this, 6), 1f);
        emptyView.setText("暂无使用数据\n\n在 LSPosed 中启用本模块并重启手机后，\n这里会显示每个应用的真实使用时长");
        emptyView.setVisibility(View.GONE);
        listContainer.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        listView.setEmptyView(emptyView);

        root.addView(listContainer);

        statusView = Ui.text(this, "", 11f, Ui.SUB, false);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(Ui.dp(this, 20), Ui.dp(this, 6),
                Ui.dp(this, 20), Ui.dp(this, 10));
        root.addView(statusView);

        setContentView(root);
    }

    private View buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(this, 20), Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 2));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.text(this, "真实使用时长", 22f, Ui.TEXT, true);
        title.setOnLongClickListener(v -> {
            showDiagnostics();
            return true;
        });
        subtitleView = Ui.text(this, "系统级前台计时 · 亮屏解锁才计入", 11f, Ui.SUB, false);
        subtitleView.setPadding(0, Ui.dp(this, 4), 0, 0);
        titles.addView(title);
        titles.addView(subtitleView);
        header.addView(titles, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView refresh = Ui.text(this, "刷新", 13f, Ui.ACCENT, true);
        refresh.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        refresh.setOnClickListener(v -> {
            requestSync();
            ui.removeCallbacks(reloadRunnable);
            ui.postDelayed(reloadRunnable, 900);
        });
        header.addView(refresh);

        TextView settings = Ui.text(this, "设置", 13f, Ui.ACCENT, true);
        settings.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        settings.setOnClickListener(v -> showSettings());
        header.addView(settings);
        return header;
    }

    private View buildTotalCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(this, 20), Ui.dp(this, 18), Ui.dp(this, 20), Ui.dp(this, 18));
        card.setBackground(Ui.gradient(this, Ui.ACCENT, Ui.ACCENT_SOFT, 20));
        card.setElevation(Ui.dp(this, 6));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 4));
        card.setLayoutParams(params);

        TextView label = Ui.text(this, "今日总使用", 12f, Ui.withAlpha(Color.WHITE, 200), false);
        card.addView(label);
        totalView = Ui.text(this, "0 秒", 38f, Color.WHITE, true);
        totalView.setPadding(0, Ui.dp(this, 6), 0, 0);
        card.addView(totalView);
        subView = Ui.text(this, "", 12f, Ui.withAlpha(Color.WHITE, 200), false);
        subView.setPadding(0, Ui.dp(this, 6), 0, 0);
        card.addView(subView);
        return card;
    }

    private View buildSectionTitle() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 14), Ui.dp(this, 20), Ui.dp(this, 6));
        TextView title = Ui.text(this, "应用使用排行", 13f, Ui.TEXT, true);
        TextView hint = Ui.text(this, "长按标题查看诊断", 10f, Ui.FAINT, false);
        row.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(hint);
        return row;
    }

    // ---------------------------------------------------------------- data

    private void requestSync() {
        try {
            Intent intent = new Intent(Protocol.ACTION_SYNC);
            intent.putExtra(Protocol.EXTRA_SETTINGS, Settings.toJson(this));
            sendBroadcast(intent, Protocol.PERM_CMD);
        } catch (Throwable ignored) {
        }
    }

    private void scheduleTick() {
        ui.removeCallbacks(tickRunnable);
        if (Settings.liveRefresh(this)) {
            ui.postDelayed(tickRunnable, 1000);
        }
    }

    private void reload() {
        reload(Settings.liveRefresh(this));
    }

    /**
     * @param includeLive when true the still-open segment of the currently used app is added
     *                    to its total, so the number keeps ticking every second.
     */
    private void reload(boolean includeLive) {
        long now = System.currentTimeMillis();
        long start = Format.startOfDay(now);
        long end = Format.addDays(start, 1);
        List<UsageStore.Row> rows = store.rows(start, end);

        boolean includeSystem = Settings.includeSystem(this);
        List<UsageStore.Row> visible = new ArrayList<>();
        long total = 0;
        long liveAdded = 0;
        for (UsageStore.Row row : rows) {
            boolean self = row.pkg.equals(getPackageName());
            if (!includeSystem && !self && isSystemPackage(row.pkg)) {
                continue;
            }
            if (includeLive) {
                long extra = liveElapsed(row.pkg, row.lastEnd, now);
                if (extra > 0) {
                    row.ms += extra;
                    row.live = true;
                    liveAdded += extra;
                }
            }
            visible.add(row);
            total += row.ms;
        }

        lastRows = visible;
        lastTotal = total;
        adapter.setData(visible, total);
        if (liveAdded > 0) {
            totalView.setTextSize(30f);
            totalView.setText(Format.durationSeconds(total));
        } else {
            totalView.setTextSize(38f);
            totalView.setText(Format.duration(total));
        }
        String caption = visible.size() + " 个应用 · " + Format.date(now) + " " + Format.weekday(now);
        if (liveAdded > 0) {
            caption = caption + " · 实时";
        }
        subView.setText(caption);
        if (subtitleView != null) {
            subtitleView.setText(Settings.requireInteractive(this)
                    ? "系统级前台计时 · 亮屏解锁才计入"
                    : "系统级前台计时 · 前台即计入（含锁屏/息屏）");
        }
        updateStatusLine(now);
    }

    /** Milliseconds of the not-yet-persisted live segment for {@code pkg}, or 0. */
    private long liveElapsed(String pkg, long lastStoredEnd, long now) {
        try {
            SharedPreferences prefs = Settings.prefs(this);
            long contact = prefs.getLong(Protocol.PREF_LAST_CONTACT, 0);
            if (contact == 0 || now - contact > 24L * 3600 * 1000) {
                return 0;
            }
            JSONObject status = new JSONObject(prefs.getString(Protocol.PREF_HOOK_STATUS, "{}"));
            if (!pkg.equals(status.optString("livePkg", ""))) {
                return 0;
            }
            long liveStart = status.optLong("liveStart", 0);
            if (liveStart <= 0 || liveStart <= lastStoredEnd) {
                return 0;
            }
            long elapsed = now - liveStart;
            return elapsed > 0 && elapsed < 12L * 3600 * 1000 ? elapsed : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private boolean isSystemPackage(String pkg) {
        try {
            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
            return (info.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private void updateStatusLine(long now) {
        SharedPreferences prefs = Settings.prefs(this);
        long last = prefs.getLong(Protocol.PREF_LAST_CONTACT, 0);
        String status = prefs.getString(Protocol.PREF_HOOK_STATUS, "");
        String live = "";
        String error = "";
        try {
            if (status != null && status.length() > 0) {
                JSONObject object = new JSONObject(status);
                String livePkg = object.optString("livePkg", "");
                long liveStart = object.optLong("liveStart", 0);
                if (livePkg.length() > 0 && liveStart > 0 && now - liveStart < 12 * 3600_000L) {
                    live = " · 正在统计 " + adapter.label(livePkg);
                }
                error = object.optString("error", "");
            }
        } catch (Throwable ignored) {
        }

        String text;
        int color;
        if (last > 0 && now - last < 120_000L) {
            text = "● 已连接" + live + " · 同步于 " + Format.clockSeconds(last);
            color = Ui.GREEN;
        } else if (last > 0) {
            text = "● 已连接 · 最后同步 " + Format.date(last) + " " + Format.clock(last);
            color = Ui.SUB;
        } else {
            text = "○ 未连接：请在 LSPosed 中启用本模块并重启手机";
            color = Ui.ORANGE;
        }
        if (error != null && error.length() > 0) {
            text = text + " · hook: " + error;
        }
        statusView.setText(text);
        statusView.setTextColor(color);
    }

    // -------------------------------------------------------------- dialogs

    private void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, Ui.dp(this, 8), pad, 0);

        CheckBox interactive = new CheckBox(this);
        interactive.setText("仅统计亮屏且已解锁的时间");
        interactive.setTextSize(14f);
        interactive.setTextColor(Ui.TEXT);
        interactive.setChecked(Settings.requireInteractive(this));
        interactive.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        box.addView(interactive);

        TextView note = Ui.text(this,
                "关闭后，只要应用处于前台就计时（包括锁屏、息屏）。",
                11f, Ui.SUB, false);
        note.setPadding(Ui.dp(this, 32), 0, 0, Ui.dp(this, 12));
        box.addView(note);

        CheckBox includeSystem = new CheckBox(this);
        includeSystem.setText("在列表中包含系统应用");
        includeSystem.setTextSize(14f);
        includeSystem.setTextColor(Ui.TEXT);
        includeSystem.setChecked(Settings.includeSystem(this));
        includeSystem.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        box.addView(includeSystem);

        TextView note2 = Ui.text(this, "仅影响列表显示，统计数据始终完整记录。",
                11f, Ui.SUB, false);
        note2.setPadding(Ui.dp(this, 32), 0, 0, Ui.dp(this, 4));
        box.addView(note2);

        CheckBox liveRefresh = new CheckBox(this);
        liveRefresh.setText("按秒刷新（实时计时）");
        liveRefresh.setTextSize(14f);
        liveRefresh.setTextColor(Ui.TEXT);
        liveRefresh.setChecked(Settings.liveRefresh(this));
        liveRefresh.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        box.addView(liveRefresh);

        TextView note3 = Ui.text(this, "开启后列表每秒刷新，并把当前正在使用应用的未结算时长实时累加；关闭则只在打开或切回本页时刷新。",
                11f, Ui.SUB, false);
        note3.setPadding(Ui.dp(this, 32), 0, 0, Ui.dp(this, 4));
        box.addView(note3);

        TextView clear = Ui.text(this, "清空全部统计数据", 13f, 0xFFE0574A, true);
        clear.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 4));
        clear.setOnClickListener(v -> confirmClear());
        box.addView(clear);

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("设置")
                .setView(box)
                .setPositiveButton("保存", (dialog, which) -> {
                    Settings.setRequireInteractive(this, interactive.isChecked());
                    Settings.setIncludeSystem(this, includeSystem.isChecked());
                    Settings.setLiveRefresh(this, liveRefresh.isChecked());
                    try {
                        Intent intent = new Intent(Protocol.ACTION_SETTINGS);
                        intent.putExtra(Protocol.EXTRA_SETTINGS, Settings.toJson(this));
                        sendBroadcast(intent, Protocol.PERM_CMD);
                    } catch (Throwable ignored) {
                    }
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("清空统计")
                .setMessage("将删除本机保存的全部使用记录，且无法恢复。")
                .setPositiveButton("清空", (dialog, which) -> {
                    store.clearAll();
                    Settings.prefs(this).edit()
                            .remove(Protocol.PREF_LAST_CONTACT)
                            .remove(Protocol.PREF_HOOK_STATUS)
                            .apply();
                    scheduleTick();
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showDetail(UsageStore.Row row) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, Ui.dp(this, 12), pad, 0);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        int size = Ui.dp(this, 38);
        head.addView(icon, new LinearLayout.LayoutParams(size, size));
        icon.setImageDrawable(adapter.icon(row.pkg));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setPadding(Ui.dp(this, 12), 0, 0, 0);
        names.addView(Ui.text(this, adapter.label(row.pkg), 16f, Ui.TEXT, true));
        names.addView(Ui.text(this, "今日 " + Format.duration(row.ms) + " · " + row.sessions + " 次",
                12f, Ui.SUB, false));
        head.addView(names, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(head);

        TextView caption = Ui.text(this, "近 7 天", 12f, Ui.SUB, true);
        caption.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 8));
        box.addView(caption);

        WeekChartView chart = new WeekChartView(this);
        long todayStart = Format.startOfDay(System.currentTimeMillis());
        long[] series = store.weekSeries(row.pkg, todayStart);
        String[] labels = new String[7];
        for (int i = 0; i < 7; i++) {
            long day = Format.addDays(todayStart, i - 6);
            labels[i] = i == 6 ? "今天" : Format.weekday(day).replace("周", "");
        }
        chart.setData(series, labels);
        box.addView(chart, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 150)));

        long weekTotal = 0;
        for (long value : series) {
            weekTotal += value;
        }
        TextView sum = Ui.text(this, "7 天合计 " + Format.duration(weekTotal),
                12f, Ui.SUB, false);
        sum.setPadding(0, Ui.dp(this, 10), 0, 0);
        box.addView(sum);

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setView(box)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void showDiagnostics() {
        SharedPreferences prefs = Settings.prefs(this);
        long last = prefs.getLong(Protocol.PREF_LAST_CONTACT, 0);
        String status = prefs.getString(Protocol.PREF_HOOK_STATUS, "{}");
        String text;
        try {
            JSONObject object = new JSONObject(status == null ? "{}" : status);
            StringBuilder builder = new StringBuilder();
            builder.append("模块版本: ").append(Protocol.VERSION_NAME).append('\n');
            builder.append("最后同步: ")
                    .append(last > 0 ? Format.date(last) + " " + Format.clockSeconds(last) : "从未")
                    .append('\n');
            builder.append("Hook 安装: ").append(object.optLong("installedAt", 0) > 0
                    ? Format.clockSeconds(object.optLong("installedAt")) : "-").append('\n');
            builder.append("收到事件: ").append(object.optLong("events", 0)).append('\n');
            builder.append("已生成片段: ").append(object.optLong("tracked", 0)).append('\n');
            builder.append("待发送: ").append(object.optLong("pending", 0)).append('\n');
            builder.append("Hook 错误: ")
                    .append(object.optString("error", "").isEmpty() ? "无"
                            : object.optString("error", "")).append('\n');
            builder.append("仅亮屏解锁计数: ")
                    .append(Settings.requireInteractive(this) ? "是" : "否").append('\n');
            builder.append("统计范围: 系统框架(android)").append('\n');
            builder.append("数据库: ").append(getDatabasePath("usage.db").getAbsolutePath());
            text = builder.toString();
        } catch (Throwable t) {
            text = String.valueOf(t);
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("诊断")
                .setMessage(text)
                .setPositiveButton("关闭", null)
                .show();
    }
}
