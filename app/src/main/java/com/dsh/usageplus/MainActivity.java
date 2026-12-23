package com.dsh.usageplus;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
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
import android.widget.FrameLayout;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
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
    private int displayFilter = UsageStore.DISPLAY_ALL;
    private LinearLayout scopeRow;
    private TextView[] scopeButtons;
    private final int[] scopeValues = {UsageStore.DISPLAY_ALL, UsageStore.DISPLAY_MAIN,
            UsageStore.DISPLAY_SECONDARY};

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
        updateScopeRowVisibility();
        updateScopeButtons();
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
        root.addView(buildScopeRow());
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

    private View buildScopeRow() {
        scopeRow = new LinearLayout(this);
        scopeRow.setOrientation(LinearLayout.HORIZONTAL);
        scopeRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 4));
        String[] labels = {"全部", "主屏", "副屏"};
        scopeButtons = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int value = scopeValues[i];
            TextView button = Ui.text(this, labels[i], 12f, Ui.SUB, true);
            button.setGravity(Gravity.CENTER);
            button.setPadding(0, Ui.dp(this, 7), 0, Ui.dp(this, 7));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                params.leftMargin = Ui.dp(this, 8);
            }
            button.setOnClickListener(v -> {
                if (displayFilter != value) {
                    displayFilter = value;
                    updateScopeButtons();
                    reload();
                }
            });
            scopeRow.addView(button, params);
            scopeButtons[i] = button;
        }
        updateScopeRowVisibility();
        updateScopeButtons();
        return scopeRow;
    }

    private void updateScopeRowVisibility() {
        if (scopeRow != null) {
            scopeRow.setVisibility(Settings.secondaryView(this) ? View.VISIBLE : View.GONE);
        }
    }

    private void updateScopeButtons() {
        if (scopeButtons == null) {
            return;
        }
        for (int i = 0; i < scopeButtons.length; i++) {
            boolean selected = displayFilter == scopeValues[i];
            scopeButtons[i].setTextColor(selected ? Color.WHITE : Ui.SUB);
            scopeButtons[i].setBackground(selected
                    ? Ui.rounded(this, Ui.ACCENT, 12)
                    : Ui.rounded(this, Ui.CARD, 12));
        }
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
     * @param includeLive when true the still-open segments are added to their apps and to the
     *                    wall-clock total, so the numbers keep ticking every second.
     */
    private void reload(boolean includeLive) {
        long now = System.currentTimeMillis();
        long start = Format.startOfDay(now);
        long end = Format.addDays(start, 1);

        List<UsageStore.Row> rows = store.rows(start, end, displayFilter);
        boolean includeSystem = Settings.includeSystem(this);

        List<UsageStore.Row> visible = new ArrayList<>();
        java.util.Set<String> visiblePkgs = new java.util.HashSet<>();
        for (UsageStore.Row row : rows) {
            boolean self = row.pkg.equals(getPackageName());
            if (!includeSystem && !self && isSystemPackage(row.pkg)) {
                continue;
            }
            visible.add(row);
            visiblePkgs.add(row.pkg);
        }

        List<long[]> intervals = new ArrayList<>();
        for (String[] interval : store.intervalRows(start, end, displayFilter)) {
            if (!visiblePkgs.contains(interval[0])) {
                continue;
            }
            intervals.add(new long[]{Long.parseLong(interval[1]), Long.parseLong(interval[2])});
        }

        java.util.Map<String, Long> liveExtra = new java.util.HashMap<>();
        boolean liveAdded = false;
        if (includeLive) {
            for (Live live : readLives()) {
                if (!matchesDisplay(live.display) || live.start <= 0 || live.start >= now) {
                    continue;
                }
                int scope = live.display == 0
                        ? UsageStore.DISPLAY_MAIN : UsageStore.DISPLAY_SECONDARY;
                if (live.start <= store.lastEnd(live.pkg, scope)) {
                    continue;
                }
                long elapsed = Math.min(now, end) - live.start;
                if (elapsed <= 0 || elapsed > 12L * 3600 * 1000) {
                    continue;
                }
                boolean self = live.pkg.equals(getPackageName());
                if (includeSystem || self || !isSystemPackage(live.pkg)) {
                    intervals.add(new long[]{live.start, live.start + elapsed});
                    Long previous = liveExtra.get(live.pkg);
                    liveExtra.put(live.pkg, (previous == null ? 0L : previous) + elapsed);
                    liveAdded = true;
                }
            }
        }

        for (UsageStore.Row row : visible) {
            Long extra = liveExtra.get(row.pkg);
            if (extra != null && extra > 0) {
                row.ms += extra;
                row.live = true;
            }
        }

        long total = UsageStore.unionMs(intervals);
        lastRows = visible;
        lastTotal = total;
        adapter.setData(visible, total);
        if (liveAdded) {
            totalView.setTextSize(30f);
            totalView.setText(Format.durationSeconds(total));
        } else {
            totalView.setTextSize(38f);
            totalView.setText(Format.duration(total));
        }
        String caption = visible.size() + " 个应用 · " + Format.date(now) + " "
                + Format.weekday(now);
        if (displayFilter == UsageStore.DISPLAY_MAIN) {
            caption = caption + " · 主屏";
        } else if (displayFilter == UsageStore.DISPLAY_SECONDARY) {
            caption = caption + " · 副屏";
        }
        if (liveAdded) {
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

    private static final class Live {
        String pkg;
        long start;
        int display;
    }

    private boolean matchesDisplay(int display) {
        if (displayFilter == UsageStore.DISPLAY_MAIN) {
            return display == 0;
        }
        if (displayFilter == UsageStore.DISPLAY_SECONDARY) {
            return display != 0;
        }
        return true;
    }

    private List<Live> readLives() {
        List<Live> out = new ArrayList<>();
        try {
            SharedPreferences prefs = Settings.prefs(this);
            long contact = prefs.getLong(Protocol.PREF_LAST_CONTACT, 0);
            long now = System.currentTimeMillis();
            if (contact == 0 || now - contact > 24L * 3600 * 1000) {
                return out;
            }
            JSONObject status = new JSONObject(prefs.getString(Protocol.PREF_HOOK_STATUS, "{}"));
            JSONArray lives = status.optJSONArray("lives");
            if (lives == null) {
                return out;
            }
            for (int i = 0; i < lives.length(); i++) {
                JSONObject item = lives.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                Live live = new Live();
                live.pkg = item.optString("p", "");
                live.start = item.optLong("s", 0);
                live.display = item.optInt("d", 0);
                if (!live.pkg.isEmpty()) {
                    out.add(live);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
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
                JSONArray lives = object.optJSONArray("lives");
                if (lives != null && lives.length() > 0) {
                    StringBuilder names = new StringBuilder();
                    for (int i = 0; i < lives.length() && i < 2; i++) {
                        String pkg = lives.optJSONObject(i) == null
                                ? "" : lives.optJSONObject(i).optString("p", "");
                        if (pkg.isEmpty()) {
                            continue;
                        }
                        if (names.length() > 0) {
                            names.append("、");
                        }
                        names.append(adapter.label(pkg));
                    }
                    if (names.length() > 0) {
                        live = " · 正在统计 " + names;
                    }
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
        LinearLayout content = sheetRoot();
        content.addView(sheetTitle("设置", "统计口径与显示范围"));

        Switch interactive = sheetSwitch(Settings.requireInteractive(this));
        content.addView(settingRow("仅统计亮屏且已解锁的时间",
                "关闭后只要应用在前台就计时（含锁屏、息屏）", interactive));

        Switch includeSystem = sheetSwitch(Settings.includeSystem(this));
        content.addView(settingRow("在列表中包含系统应用",
                "只影响列表显示，统计数据始终完整记录", includeSystem));

        Switch liveRefresh = sheetSwitch(Settings.liveRefresh(this));
        content.addView(settingRow("按秒刷新（实时计时）",
                "每秒刷新并累加当前会话；关闭则只在切回页面时刷新", liveRefresh));

        Switch secondaryView = sheetSwitch(Settings.secondaryView(this));
        content.addView(settingRow("副屏独立统计（可切换查看）",
                "主界面出现全部 / 主屏 / 副屏切换；总时长按时间去重", secondaryView));

        Switch procEvents = sheetSwitch(Settings.procEvents(this));
        content.addView(settingRow("记录进程行为",
                "每 3 秒采样 AMS 进程表：启动/退出/importance 变化，并用于进程被杀时立即收尾",
                procEvents));

        final Dialog[] holder = new Dialog[1];
        TextView clear = Ui.text(this, "清空全部统计数据", 13f, 0xFFE0574A, true);
        clear.setPadding(Ui.dp(this, 4), Ui.dp(this, 14), 0, 0);
        clear.setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            confirmClear();
        });
        content.addView(clear);

        content.addView(sheetFooter("取消", "保存", Ui.ACCENT,
                () -> {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                },
                () -> {
                    Settings.setRequireInteractive(this, interactive.isChecked());
                    Settings.setIncludeSystem(this, includeSystem.isChecked());
                    Settings.setLiveRefresh(this, liveRefresh.isChecked());
                    Settings.setSecondaryView(this, secondaryView.isChecked());
                    Settings.setProcEvents(this, procEvents.isChecked());
                    if (!secondaryView.isChecked()) {
                        displayFilter = UsageStore.DISPLAY_ALL;
                    }
                    updateScopeRowVisibility();
                    updateScopeButtons();
                    try {
                        Intent intent = new Intent(Protocol.ACTION_SETTINGS);
                        intent.putExtra(Protocol.EXTRA_SETTINGS, Settings.toJson(this));
                        sendBroadcast(intent, Protocol.PERM_CMD);
                    } catch (Throwable ignored) {
                    }
                    scheduleTick();
                    reload();
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                }));

        holder[0] = showSheet(content);
    }

    private void confirmClear() {
        LinearLayout content = sheetRoot();
        content.addView(sheetTitle("清空统计", "删除后无法恢复"));
        TextView message = Ui.text(this,
                "将删除本机保存的全部使用记录，包括主屏与副屏的统计。",
                12f, Ui.SUB, false);
        message.setPadding(0, 0, 0, Ui.dp(this, 2));
        content.addView(message);

        final Dialog[] holder = new Dialog[1];
        content.addView(sheetFooter("取消", "清空", 0xFFE0574A,
                () -> {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                },
                () -> {
                    store.clearAll();
                    Settings.prefs(this).edit()
                            .remove(Protocol.PREF_LAST_CONTACT)
                            .remove(Protocol.PREF_HOOK_STATUS)
                            .apply();
                    scheduleTick();
                    reload();
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                }));
        holder[0] = showSheet(content);
    }

    private void showDetail(UsageStore.Row row) {
        LinearLayout content = sheetRoot();

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        int size = Ui.dp(this, 42);
        head.addView(icon, new LinearLayout.LayoutParams(size, size));
        icon.setImageDrawable(adapter.icon(row.pkg));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setPadding(Ui.dp(this, 12), 0, 0, 0);
        names.addView(Ui.text(this, adapter.label(row.pkg), 17f, Ui.TEXT, true));
        TextView today = Ui.text(this, "今日 " + Format.duration(row.ms) + " · "
                + row.sessions + " 次", 12f, Ui.SUB, false);
        today.setPadding(0, Ui.dp(this, 3), 0, 0);
        names.addView(today);
        head.addView(names, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(head);

        TextView caption = Ui.text(this, "近 7 天", 12f, Ui.SUB, true);
        caption.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 8));
        content.addView(caption);

        WeekChartView chart = new WeekChartView(this);
        long todayStart = Format.startOfDay(System.currentTimeMillis());
        long[] series = store.weekSeries(row.pkg, todayStart, displayFilter);
        String[] labels = new String[7];
        for (int i = 0; i < 7; i++) {
            long day = Format.addDays(todayStart, i - 6);
            labels[i] = i == 6 ? "今天" : Format.weekday(day).replace("周", "");
        }
        chart.setData(series, labels);
        content.addView(chart, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 150)));

        long weekTotal = 0;
        for (long value : series) {
            weekTotal += value;
        }
        TextView sum = Ui.text(this, "7 天合计 " + Format.duration(weekTotal),
                12f, Ui.SUB, false);
        sum.setPadding(0, Ui.dp(this, 10), 0, 0);
        content.addView(sum);

        final Dialog[] holder = new Dialog[1];
        content.addView(sheetFooter("关闭", null, Ui.ACCENT,
                () -> {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                }, null));
        holder[0] = showSheet(content);
    }

    private void showDiagnostics() {
        SharedPreferences prefs = Settings.prefs(this);
        long last = prefs.getLong(Protocol.PREF_LAST_CONTACT, 0);
        String status = prefs.getString(Protocol.PREF_HOOK_STATUS, "{}");
        String text;
        try {
            JSONObject object = new JSONObject(status == null ? "{}" : status);
            StringBuilder builder = new StringBuilder();
            builder.append("模块版本  ").append(Protocol.VERSION_NAME).append('\n');
            builder.append("最后同步  ")
                    .append(last > 0 ? Format.date(last) + " " + Format.clockSeconds(last) : "从未")
                    .append('\n');
            builder.append("Hook 安装  ").append(object.optLong("installedAt", 0) > 0
                    ? Format.clockSeconds(object.optLong("installedAt")) : "-").append('\n');
            builder.append("收到事件  ").append(object.optLong("events", 0)).append('\n');
            builder.append("已生成片段  ").append(object.optLong("tracked", 0)).append('\n');
            builder.append("待发送  ").append(object.optLong("pending", 0)).append('\n');
            builder.append("Hook 错误  ")
                    .append(object.optString("error", "").isEmpty() ? "无"
                            : object.optString("error", "")).append('\n');
            boolean hasActivityHook = object.has("activityHook");
            boolean hasUsageHooks = object.has("usageStatsHooks");
            boolean activityHook = object.optBoolean("activityHook", false);
            int usageHooks = object.optInt("usageStatsHooks", 0);
            if (!hasActivityHook && !hasUsageHooks) {
                builder.append("Hook 健康  运行中的 Hook 较旧，重启后显示\n");
            } else {
                builder.append("Activity Hook  ")
                        .append(hasActivityHook ? (activityHook ? "已安装" : "未安装") : "未知")
                        .append(" · UsageStats Hook ")
                        .append(hasUsageHooks ? usageHooks + " 个" : "未知").append('\n');
                if (!hasActivityHook) {
                    builder.append("  ↳ 运行中的 Hook 较旧，重启后刷新状态\n");
                } else if (!activityHook) {
                    builder.append("  ↳ 副屏归因可能不准；多为系统升级后 ActivityTaskManagerService 方法变化\n");
                }
                if (!hasUsageHooks) {
                    builder.append("  ↳ 运行中的 Hook 较旧，重启后刷新状态\n");
                } else if (usageHooks == 0 && object.optLong("installedAt", 0) > 0) {
                    builder.append("  ↳ 屏幕/锁屏事件可能漏记；请复查 UsageStatsService 方法名\n");
                }
            }
            if (object.has("sdk") && object.optInt("sdk", 0) > 0) {
                builder.append("系统  Android SDK ").append(object.optInt("sdk", 0));
                String fp = object.optString("fingerprint", "");
                if (!fp.isEmpty()) builder.append(" · ").append(fp);
                builder.append('\n');
            }
            if (object.has("recentErrors")) {
                String recentErrors = object.optString("recentErrors", "");
                builder.append("最近异常  ")
                        .append(recentErrors.isEmpty() ? "无" : "\n" + recentErrors)
                        .append('\n');
            } else {
                builder.append("最近异常  未知（运行中的 Hook 较旧）\n");
            }
            builder.append("进程事件  ").append(object.optLong("procEvents", 0)).append('\n');
            long procAt = object.optLong("procAt", 0);
            builder.append("进程快照  ").append(object.optInt("procCount", 0)).append(" 个")
                    .append(procAt > 0 ? " · " + Format.clockSeconds(procAt) : "").append('\n');
            builder.append("仅亮屏解锁计数  ")
                    .append(Settings.requireInteractive(this) ? "是" : "否").append('\n');
            builder.append("统计范围  系统框架(android)").append('\n');
            builder.append("数据库  ").append(getDatabasePath("usage.db").getAbsolutePath());
            builder.append("\n\n最近进程行为：\n");
            UsageStore store = new UsageStore(this);
            try {
                JSONArray events = store.recentProcEvents(12);
                if (events.length() == 0) {
                    builder.append("  暂无（重启模块后开始采集）");
                } else {
                    for (int i = 0; i < events.length(); i++) {
                        JSONObject e = events.optJSONObject(i);
                        if (e == null) {
                            continue;
                        }
                        int type = e.optInt("t", 0);
                        String label = type == 1 ? "启动" : type == 2 ? "退出" : "状态";
                        builder.append("  ").append(Format.clockSeconds(e.optLong("ts", 0)))
                                .append("  ").append(label).append("  ")
                                .append(e.optString("p", ""))
                                .append("  ").append(e.optString("n", ""))
                                .append("  pid ").append(e.optInt("pid", 0));
                        if (type == 3) {
                            builder.append("  imp ").append(e.optInt("oimp", -1))
                                    .append("→").append(e.optInt("imp", -1));
                        }
                        builder.append('\n');
                    }
                }
            } finally {
                store.close();
            }
            text = builder.toString();
        } catch (Throwable t) {
            text = String.valueOf(t);
        }

        LinearLayout content = sheetRoot();
        content.addView(sheetTitle("诊断", "Hook 与数据状态"));
        ScrollView scroll = new ScrollView(this);
        TextView body = Ui.text(this, text, 12f, Ui.SUB, false);
        body.setLineSpacing(Ui.dp(this, 4), 1f);
        scroll.addView(body);
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 240)));

        final Dialog[] holder = new Dialog[1];
        content.addView(sheetFooter("关闭", null, Ui.ACCENT,
                () -> {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                }, null));
        holder[0] = showSheet(content);
    }

    // --------------------------------------------------------------- sheet UI

    private LinearLayout sheetRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Ui.rounded(this, Ui.CARD, 22));
        int pad = Ui.dp(this, 20);
        root.setPadding(pad, Ui.dp(this, 18), pad, Ui.dp(this, 12));
        return root;
    }

    private View sheetTitle(String title, String subtitle) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, 0, 0, Ui.dp(this, 16));
        box.addView(Ui.text(this, title, 18f, Ui.TEXT, true));
        if (subtitle != null) {
            TextView sub = Ui.text(this, subtitle, 11f, Ui.SUB, false);
            sub.setPadding(0, Ui.dp(this, 4), 0, 0);
            box.addView(sub);
        }
        return box;
    }

    private Switch sheetSwitch(boolean checked) {
        Switch toggle = new Switch(this);
        toggle.setChecked(checked);
        toggle.setShowText(false);
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{}
        };
        toggle.setThumbTintList(new ColorStateList(states, new int[]{Ui.ACCENT, 0xFFC7CBD5}));
        toggle.setTrackTintList(new ColorStateList(states,
                new int[]{Ui.withAlpha(Ui.ACCENT, 90), 0xFFE8EBF2}));
        return toggle;
    }

    private View settingRow(String title, String desc, CompoundButton control) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(this, 14);
        row.setPadding(pad, Ui.dp(this, 12), pad, Ui.dp(this, 12));
        row.setBackground(Ui.rounded(this, 0xFFF6F7FB, 16));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Ui.text(this, title, 14f, Ui.TEXT, true));
        if (desc != null) {
            TextView description = Ui.text(this, desc, 11f, Ui.SUB, false);
            description.setPadding(0, Ui.dp(this, 3), 0, 0);
            description.setLineSpacing(Ui.dp(this, 2), 1f);
            texts.addView(description);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(control);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = Ui.dp(this, 8);
        row.setLayoutParams(params);
        return row;
    }

    private View sheetFooter(String negative, String positive, int positiveColor,
                             Runnable onNegative, Runnable onPositive) {
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        footer.setPadding(0, Ui.dp(this, 16), 0, 0);

        if (negative != null) {
            TextView cancel = Ui.text(this, negative, 14f, Ui.SUB, false);
            cancel.setPadding(Ui.dp(this, 16), Ui.dp(this, 10),
                    Ui.dp(this, 16), Ui.dp(this, 10));
            cancel.setOnClickListener(v -> {
                if (onNegative != null) {
                    onNegative.run();
                }
            });
            footer.addView(cancel);
        }
        if (positive != null) {
            TextView confirm = Ui.text(this, positive, 14f, Color.WHITE, true);
            confirm.setGravity(Gravity.CENTER);
            confirm.setPadding(Ui.dp(this, 22), Ui.dp(this, 10),
                    Ui.dp(this, 22), Ui.dp(this, 10));
            confirm.setBackground(Ui.rounded(this, positiveColor, 14));
            confirm.setOnClickListener(v -> {
                if (onPositive != null) {
                    onPositive.run();
                }
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.leftMargin = Ui.dp(this, 8);
            footer.addView(confirm, params);
        }
        return footer;
    }

    private Dialog showSheet(LinearLayout content) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);
        dialog.setCanceledOnTouchOutside(true);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.45f;
            window.setAttributes(params);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            int width = Math.min(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                    Ui.dp(this, 480));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.CENTER);
        }
        dialog.show();
        return dialog;
    }
}
