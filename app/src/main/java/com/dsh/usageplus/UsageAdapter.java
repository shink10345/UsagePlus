package com.dsh.usageplus;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** App list rows: icon, name, session info, duration and a proportion bar. */
public class UsageAdapter extends BaseAdapter {

    private static final class Holder {
        ImageView icon;
        TextView name;
        TextView info;
        TextView duration;
        BarView bar;
    }

    private final Context context;
    private final PackageManager pm;
    private final List<UsageStore.Row> rows = new ArrayList<>();
    private final Map<String, Drawable> iconCache = new HashMap<>();
    private final Map<String, String> labelCache = new HashMap<>();
    private long total;

    public UsageAdapter(Context context, PackageManager pm) {
        this.context = context;
        this.pm = pm;
    }

    public void setData(List<UsageStore.Row> data, long totalMs) {
        rows.clear();
        if (data != null) {
            rows.addAll(data);
        }
        total = Math.max(1, totalMs);
        notifyDataSetChanged();
    }

    public String label(String pkg) {
        String cached = labelCache.get(pkg);
        if (cached != null) {
            return cached;
        }
        String label;
        try {
            label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (Throwable t) {
            label = pkg;
        }
        labelCache.put(pkg, label);
        return label;
    }

    public Drawable icon(String pkg) {
        Drawable cached = iconCache.get(pkg);
        if (cached != null) {
            return cached;
        }
        Drawable drawable;
        try {
            drawable = pm.getApplicationIcon(pkg);
        } catch (Throwable t) {
            drawable = context.getDrawable(android.R.drawable.sym_def_app_icon);
        }
        iconCache.put(pkg, drawable);
        return drawable;
    }

    @Override
    public int getCount() {
        return rows.size();
    }

    @Override
    public UsageStore.Row getItem(int position) {
        return rows.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        Holder holder;
        if (convertView == null) {
            convertView = build();
            holder = (Holder) convertView.getTag();
        } else {
            holder = (Holder) convertView.getTag();
        }
        UsageStore.Row row = rows.get(position);
        holder.icon.setImageDrawable(icon(row.pkg));
        holder.name.setText(label(row.pkg));
        holder.info.setText(row.sessions + " 次 · 最近 " + Format.clock(row.lastEnd));
        holder.duration.setText(row.live ? Format.durationSeconds(row.ms) : Format.duration(row.ms));
        holder.bar.setFraction(row.ms / (float) total);
        return convertView;
    }

    private View build() {
        int pad = Ui.dp(context, 12);
        FrameLayout wrapper = new FrameLayout(context);
        wrapper.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrapper.setPadding(0, 0, 0, Ui.dp(context, 8));

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(Ui.rounded(context, Ui.CARD, 16));
        wrapper.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout top = new LinearLayout(context);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(context);
        int iconSize = Ui.dp(context, 40);
        LinearLayout.LayoutParams iconParams =
                new LinearLayout.LayoutParams(iconSize, iconSize);
        top.addView(icon, iconParams);

        LinearLayout middle = new LinearLayout(context);
        middle.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams middleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        middleParams.leftMargin = Ui.dp(context, 12);
        TextView name = Ui.text(context, "", 15f, Ui.TEXT, true);
        TextView info = Ui.text(context, "", 11f, Ui.SUB, false);
        info.setPadding(0, Ui.dp(context, 3), 0, 0);
        middle.addView(name);
        middle.addView(info);
        top.addView(middle, middleParams);

        TextView duration = Ui.text(context, "", 15f, Ui.TEXT, true);
        duration.setGravity(Gravity.END);
        top.addView(duration);

        card.addView(top);

        BarView bar = new BarView(context);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 3));
        barParams.topMargin = Ui.dp(context, 10);
        card.addView(bar, barParams);

        Holder holder = new Holder();
        holder.icon = icon;
        holder.name = name;
        holder.info = info;
        holder.duration = duration;
        holder.bar = bar;
        wrapper.setTag(holder);
        return wrapper;
    }
}
