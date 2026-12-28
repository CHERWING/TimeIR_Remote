package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.cherwin.miremotecontrol.Standalone.sched.AlarmScheduler;
import com.cherwin.miremotecontrol.Standalone.update.UpdateChecker;

/**
 * 设置页（v1.7.2 重设计）：权限警告（缺权限才显示，置顶）、外观（主题色板点选 /
 * 跟随系统 / 玻璃背景颜色 / 大字）、数据（导入/日志）、关于（检查更新/版本）。
 * 分组卡片 + 彩色图标方块行；全部颜色走 Miuix 字段跟随主题（玻璃时半透明卡白字）。
 * 旧「主题」弹窗行与「遥控页样式」行已删除，主题改色板直选。
 * 底部 POWER BY：Miuix.page() 自动追加，但 render() 会 removeAllViews，
 * 故每次 render 末尾调 Miuix.appendPowerBy(box, this) 补回（只此一处，不重复）。
 */
public class SettingsActivity extends Activity {
    private LinearLayout box;
    private ScrollView page;
    /** 上次渲染时权限警告卡是否显示；onResume 仅在变化时重渲染，避免滚动位置被重置。 */
    private boolean warnShown;

    // 玻璃颜色区控件引用（拖动时原地更新，不 recreate 以免打断拖动）；非玻璃主题时为 null。
    private View[] glassDots;
    private TextView[] glassDotLabels;
    private TextView glassValueLabel;
    private SeekBar hueBar;
    private SeekBar depthBar;
    /** 主题色板中玻璃拟态的预览圆底（拖色相时同步渐变）。 */
    private View glassSwatchBase;

    private static final int[] GLASS_PRESET_HUES = {205, 265, 330, 150, 28, 180};
    private static final String[] GLASS_PRESET_NAMES = {"蓝", "紫", "粉", "绿", "橙", "青"};

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        box = Miuix.vbox(this);
        page = Miuix.page(this, box);
        page.setFillViewport(false);
        setContentView(page);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        // 从系统权限设置返回后刷新警告卡（已授权则消失）；状态没变不重渲染，保滚动位置。
        if (permissionMissing() != warnShown) {
            Miuix.applyTheme(this);
            render();
        }
    }

    /** 是否缺精确闹钟或电池优化白名单（警告卡显示条件）。 */
    private boolean permissionMissing() {
        if (!AlarmScheduler.canExact(this)) return true;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---------------- 主题判定 ----------------

    private boolean isCurrentTheme(String key) {
        return key.equals(Miuix.getTheme(this));
    }

    private boolean isResolvedTheme(String key) {
        return key.equals(Miuix.resolvedTheme(this));
    }

    private boolean isGlass() {
        return isResolvedTheme(Miuix.THEME_GLASS);
    }

    // ---------------- 渲染 ----------------

    private void render() {
        box.removeAllViews();
        glassDots = null;
        glassDotLabels = null;
        glassValueLabel = null;
        hueBar = null;
        depthBar = null;
        glassSwatchBase = null;

        box.addView(topBar(), Miuix.lpMatch());

        // 权限警告：缺精确闹钟/电池优化白名单才显示，置顶
        LinearLayout warn = permissionWarnCard();
        warnShown = warn != null;
        if (warn != null) {
            box.addView(warn, Miuix.withTop(this, Miuix.lpMatch(), 14));
        }

        // 外观
        box.addView(Miuix.section(this, "外观"), Miuix.withTop(this, Miuix.lpMatch(), 16));
        box.addView(appearanceGroup(), Miuix.withTop(this, Miuix.lpMatch(), 6));

        // 数据
        box.addView(Miuix.section(this, "数据"), Miuix.withTop(this, Miuix.lpMatch(), 16));
        LinearLayout data = groupCard();
        data.addView(iconRow("↓", 0xFF16A34A, "导入已有遥控器",
                "从增强模块导出的文件导入设备与空调定时", chevron(),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        startActivity(new Intent(SettingsActivity.this, ImportActivity.class));
                    }
                }), Miuix.lpMatch());
        data.addView(divider());
        data.addView(iconRow("≡", 0xFF7C3AED, "定时执行日志",
                "查看闹钟触发与红外发送结果", chevron(),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        startActivity(new Intent(SettingsActivity.this, LogActivity.class));
                    }
                }), Miuix.lpMatch());
        box.addView(data, Miuix.withTop(this, Miuix.lpMatch(), 6));

        // 关于
        box.addView(Miuix.section(this, "关于"), Miuix.withTop(this, Miuix.lpMatch(), 16));
        LinearLayout about = groupCard();
        about.addView(iconRow("↑", 0xFF0891B2, "检查更新",
                "当前版本 " + versionName() + " · 点击检查新版本", chevron(),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        UpdateChecker.check(SettingsActivity.this, false);
                    }
                }), Miuix.lpMatch());
        about.addView(divider());
        about.addView(iconRow("i", 0xFF64748B, "版本 " + versionName(),
                "内置码库 · 13 类设备 / 1675 品牌 / 7354 型号", null, null),
                Miuix.lpMatch());
        box.addView(about, Miuix.withTop(this, Miuix.lpMatch(), 6));

        // render 已 removeAllViews（page() 自动追加的 POWER BY 被清掉），末尾补回一份
        Miuix.appendPowerBy(box, this);
    }

    /** 重渲染但保留滚动位置（玻璃滑杆松手 / 预设点选后同步控件颜色用）。 */
    private void renderPreservingScroll() {
        final int y = page == null ? 0 : page.getScrollY();
        render();
        if (page != null) {
            page.post(new Runnable() {
                @Override public void run() { page.setScrollY(y); }
            });
        }
    }

    /** 顶栏：‹ 圆钮 + 标题 + 副标题。 */
    private LinearLayout topBar() {
        LinearLayout top = Miuix.row(this);
        TextView back = Miuix.text(this, "‹", 26, Miuix.TEXT, false);
        back.setGravity(Gravity.CENTER);
        back.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 20, Miuix.LINE, 1));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        int size = Miuix.dp(this, 40);
        top.addView(back, new LinearLayout.LayoutParams(size, size));
        LinearLayout tb = Miuix.vbox(this);
        tb.setPadding(Miuix.dp(this, 12), 0, 0, 0);
        tb.addView(Miuix.text(this, "设置", 24, Miuix.TEXT, true));
        TextView sub = Miuix.text(this, "时控红外遥控 · TimeIR Remote", 12, Miuix.SUB, false);
        sub.setPadding(0, Miuix.dp(this, 3), 0, 0);
        tb.addView(sub);
        top.addView(tb, Miuix.lpWeight());
        return top;
    }

    // ---------------- 外观组 ----------------

    private LinearLayout appearanceGroup() {
        LinearLayout group = groupCard();

        // 主题色板点选
        LinearLayout swatches = Miuix.row(this);
        swatches.setPadding(Miuix.dp(this, 12), Miuix.dp(this, 14),
                Miuix.dp(this, 12), Miuix.dp(this, 14));
        swatches.addView(swatch("极简扁平",
                new int[]{0xFFF1F4F9, 0xFFDCE5F2}, 0xFF2563EB,
                isResolvedTheme(Miuix.THEME_FLAT),
                new Runnable() {
                    @Override public void run() { selectTheme("极简扁平", Miuix.THEME_FLAT); }
                }), swatchLp(true));
        swatches.addView(swatch("玻璃拟态",
                Miuix.glassGradientColors(this), 0xB3FFFFFF,
                isResolvedTheme(Miuix.THEME_GLASS),
                new Runnable() {
                    @Override public void run() { selectTheme("玻璃拟态", Miuix.THEME_GLASS); }
                }), swatchLp(false));
        swatches.addView(swatch("深色仪表",
                new int[]{0xFF232A35, 0xFF10141B}, 0xFF2DD4BF,
                isResolvedTheme(Miuix.THEME_GAUGE),
                new Runnable() {
                    @Override public void run() { selectTheme("深色仪表", Miuix.THEME_GAUGE); }
                }), swatchLp(false));
        swatches.addView(swatch("暖橙卡片",
                new int[]{0xFFFFFBF3, 0xFFF7EAD6}, 0xFFF06414,
                isResolvedTheme(Miuix.THEME_WARM),
                new Runnable() {
                    @Override public void run() { selectTheme("暖橙卡片", Miuix.THEME_WARM); }
                }), swatchLp(false));
        group.addView(swatches, Miuix.lpMatch());

        // 玻璃背景颜色（仅固定选玻璃拟态时显示；跟随系统时不显示）
        if (isCurrentTheme(Miuix.THEME_GLASS)) {
            group.addView(divider());
            group.addView(glassColorSection(), Miuix.lpMatch());
        }

        group.addView(divider());
        group.addView(switchRow("◐", 0xFF7C3AED, "跟随系统",
                "开启后按系统深浅色自动切换",
                isCurrentTheme(Miuix.THEME_SYSTEM),
                new Miuix.SwitchCb() {
                    @Override public void onChanged(boolean checked) {
                        if (checked) {
                            Miuix.setTheme(SettingsActivity.this, Miuix.THEME_SYSTEM);
                        } else {
                            // 关闭 = 固定为当前实际生效的主题
                            Miuix.setTheme(SettingsActivity.this,
                                    Miuix.resolvedTheme(SettingsActivity.this));
                        }
                        Miuix.applyTheme(SettingsActivity.this);
                        recreate();
                    }
                }), Miuix.lpMatch());

        group.addView(divider());
        group.addView(switchRow("A", Miuix.BLUE, "大字模式",
                "字号放大、按钮加高、对比更强",
                Miuix.isLargeText(this),
                new Miuix.SwitchCb() {
                    @Override public void onChanged(boolean checked) {
                        Miuix.setLargeText(SettingsActivity.this, checked);
                        recreate();
                    }
                }), Miuix.lpMatch());
        return group;
    }

    private void selectTheme(String label, String key) {
        if (isCurrentTheme(key)) return;
        Miuix.setTheme(this, key);
        Miuix.applyTheme(this);
        toast("主题已切换为" + label);
        recreate();
    }

    private LinearLayout.LayoutParams swatchLp(boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (!first) lp.leftMargin = Miuix.dp(this, 8);
        return lp;
    }

    /**
     * 一个主题色板卡：预览圆（底渐变 + 中心 accent 圆点）+ 名称。
     * 选中（当前实际生效主题）描边 BLUE、名称加粗。预览色为各主题自身配色，
     * 不随当前主题变；玻璃预览用当前玻璃渐变，拖色相时原地同步。
     */
    private LinearLayout swatch(String name, int[] baseColors, int dotColor,
                                boolean selected, final Runnable onPick) {
        LinearLayout cell = Miuix.vbox(this);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(0, Miuix.dp(this, 10), 0, Miuix.dp(this, 10));
        cell.setBackground(selected
                ? Miuix.roundedStroke(alphaOf(Miuix.BLUE, 0x14), this, 16, Miuix.BLUE, 2)
                : Miuix.roundedStroke(0x00000000, this, 16, Miuix.LINE, 1));
        cell.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onPick.run(); }
        });

        FrameLayout preview = new FrameLayout(this);
        View base = new View(this);
        base.setBackground(ovalGradient(baseColors));
        int previewSize = Miuix.dp(this, 44);
        preview.addView(base, new FrameLayout.LayoutParams(previewSize, previewSize));
        if ("玻璃拟态".equals(name)) glassSwatchBase = base;
        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(dotColor);
        dot.setBackground(dotBg);
        int dotSize = Miuix.dp(this, 18);
        FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dotSize, dotSize);
        dotLp.gravity = Gravity.CENTER;
        preview.addView(dot, dotLp);
        cell.addView(preview, new LinearLayout.LayoutParams(previewSize, previewSize));

        TextView label = Miuix.text(this, name, 12,
                selected ? Miuix.TEXT : Miuix.SUB, selected);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, Miuix.dp(this, 8), 0, 0);
        cell.addView(label, Miuix.lpMatch());
        return cell;
    }

    // ---------------- 玻璃背景颜色 ----------------

    private LinearLayout glassColorSection() {
        LinearLayout section = Miuix.vbox(this);
        section.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 14),
                Miuix.dp(this, 16), Miuix.dp(this, 14));

        LinearLayout head = Miuix.row(this);
        head.addView(Miuix.text(this, "玻璃背景颜色", 15, Miuix.TEXT, false),
                Miuix.lpWeight());
        glassValueLabel = Miuix.text(this, glassValueText(), 12, Miuix.SUB, false);
        head.addView(glassValueLabel);
        section.addView(head, Miuix.lpMatch());

        // 6 预设色圆
        LinearLayout dots = Miuix.row(this);
        glassDots = new View[GLASS_PRESET_HUES.length];
        glassDotLabels = new TextView[GLASS_PRESET_HUES.length];
        for (int i = 0; i < GLASS_PRESET_HUES.length; i++) {
            final int hue = GLASS_PRESET_HUES[i];
            LinearLayout cell = Miuix.vbox(this);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            View dot = new View(this);
            dot.setBackground(presetDotBg(hue, hue == (int) Miuix.getGlassHue(this)));
            int dotSize = Miuix.dp(this, 38);
            cell.addView(dot, new LinearLayout.LayoutParams(dotSize, dotSize));
            glassDots[i] = dot;
            TextView name = Miuix.text(this, GLASS_PRESET_NAMES[i], 11,
                    hue == (int) Miuix.getGlassHue(this) ? Miuix.TEXT : Miuix.SUB,
                    hue == (int) Miuix.getGlassHue(this));
            name.setGravity(Gravity.CENTER);
            name.setPadding(0, Miuix.dp(this, 5), 0, 0);
            cell.addView(name, Miuix.lpMatch());
            glassDotLabels[i] = name;
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (hue == (int) Miuix.getGlassHue(SettingsActivity.this)) return;
                    Miuix.setGlassHue(SettingsActivity.this, hue);
                    Miuix.applyTheme(SettingsActivity.this);
                    refreshPageBackground();
                    renderPreservingScroll();
                }
            });
            dots.addView(cell, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        section.addView(dots, Miuix.withTop(this, Miuix.lpMatch(), 12));

        // 色相滑杆 0-360
        hueBar = slider(360, clamp((int) Miuix.getGlassHue(this), 0, 360), true);
        section.addView(sliderRow("色相", hueBar), Miuix.withTop(this, Miuix.lpMatch(), 10));
        // 深浅滑杆 30-90（SeekBar 无 min 兼容写法：max=60，值=progress+30）
        depthBar = slider(60, clamp((int) Miuix.getGlassDepth(this), 30, 90) - 30, false);
        section.addView(sliderRow("深浅", depthBar), Miuix.withTop(this, Miuix.lpMatch(), 2));
        return section;
    }

    private String glassValueText() {
        return (int) Miuix.getGlassHue(this) + "° · 深浅 " + (int) Miuix.getGlassDepth(this);
    }

    private LinearLayout sliderRow(String label, SeekBar bar) {
        LinearLayout row = Miuix.row(this);
        TextView name = Miuix.text(this, label, 13, Miuix.SUB, false);
        name.setMinWidth(Miuix.dp(this, 36));
        row.addView(name);
        row.addView(bar, Miuix.lpWeight());
        return row;
    }

    /**
     * 玻璃滑杆：拖动中只原地更新（setGlass* + applyTheme + 换页背景渐变），
     * 不 recreate/render，拖动不跳；松手后原地重渲染整页同步控件颜色（保滚动位置）。
     */
    private SeekBar slider(int max, int progress, final boolean isHue) {
        SeekBar bar = new SeekBar(this);
        bar.setMax(max);
        bar.setProgress(progress);
        tintSeekBar(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                if (!fromUser) return;
                if (isHue) {
                    Miuix.setGlassHue(SettingsActivity.this, value);
                } else {
                    Miuix.setGlassDepth(SettingsActivity.this, value + 30);
                }
                Miuix.applyTheme(SettingsActivity.this);
                refreshPageBackground();
                if (glassValueLabel != null) glassValueLabel.setText(glassValueText());
                if (isHue) refreshGlassSelection();
                if (glassSwatchBase != null) {
                    glassSwatchBase.setBackground(
                            ovalGradient(Miuix.glassGradientColors(SettingsActivity.this)));
                }
                tintSeekBar(hueBar);
                tintSeekBar(depthBar);
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                renderPreservingScroll();
            }
        });
        return bar;
    }

    private void tintSeekBar(SeekBar bar) {
        if (bar == null || Build.VERSION.SDK_INT < 21) return;
        ColorStateList tint = ColorStateList.valueOf(Miuix.BLUE);
        bar.setProgressTintList(tint);
        bar.setThumbTintList(tint);
    }

    /** 拖色相时原地刷新预设圆的选中描边/名称（不重渲染）。 */
    private void refreshGlassSelection() {
        if (glassDots == null) return;
        int hue = (int) Miuix.getGlassHue(this);
        for (int i = 0; i < GLASS_PRESET_HUES.length; i++) {
            boolean selected = GLASS_PRESET_HUES[i] == hue;
            glassDots[i].setBackground(presetDotBg(GLASS_PRESET_HUES[i], selected));
            if (glassDotLabels[i] != null) {
                glassDotLabels[i].setTextColor(selected ? Miuix.TEXT : Miuix.SUB);
                glassDotLabels[i].setTypeface(selected
                        ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
        }
    }

    /** 预设色圆：该色相渐变圆，选中白描边。 */
    private GradientDrawable presetDotBg(int hue, boolean selected) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{
                        Color.HSVToColor(new float[]{hue, 0.45f, 0.98f}),
                        Color.HSVToColor(new float[]{hue, 0.75f, 0.72f})});
        g.setShape(GradientDrawable.OVAL);
        if (selected) g.setStroke(Miuix.dp(this, 3), 0xFFFFFFFF);
        return g;
    }

    /** 原地换整页背景为当前玻璃渐变（拖动实时预览），并同步状态栏/导航栏色。 */
    private void refreshPageBackground() {
        int[] colors = Miuix.glassGradientColors(this);
        if (page == null) return;
        if (colors == null || colors.length == 0) {
            page.setBackgroundColor(Miuix.BG);
            return;
        }
        page.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, colors));
        Window w = getWindow();
        if (w != null) {
            w.setStatusBarColor(colors[0]);
            w.setNavigationBarColor(colors[colors.length - 1]);
        }
    }

    private GradientDrawable ovalGradient(int[] colors) {
        int[] safe = (colors == null || colors.length == 0)
                ? new int[]{Miuix.CARD, Miuix.BG} : colors;
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, safe);
        g.setShape(GradientDrawable.OVAL);
        return g;
    }

    // ---------------- 分组卡片 / 行 ----------------

    /** 分组卡片：CARD 底 + LINE 描边，行自带内边距（玻璃时半透明、去阴影）。 */
    private LinearLayout groupCard() {
        LinearLayout card = Miuix.card(this);
        card.setPadding(0, 0, 0, 0);
        card.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 20, Miuix.LINE, 1));
        card.setElevation(isGlass() ? 0 : Miuix.dp(this, 2));
        return card;
    }

    /** 行间分隔线：缩进对齐标题文字（16 内边距 + 36 图标 + 12 间距）。 */
    private View divider() {
        View line = new View(this);
        line.setBackgroundColor(Miuix.LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Miuix.dp(this, 1)));
        lp.leftMargin = Miuix.dp(this, 64);
        line.setLayoutParams(lp);
        return line;
    }

    private TextView chevron() {
        return Miuix.text(this, "›", 22, Miuix.SUB, false);
    }

    /** 彩色图标方块 + 标题/副标题 + 右侧控件 的行。 */
    private LinearLayout iconRow(String glyph, int accent, String title, String subtitle,
                                 View trailing, View.OnClickListener listener) {
        LinearLayout row = Miuix.row(this);
        row.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 13),
                Miuix.dp(this, 16), Miuix.dp(this, 13));
        row.addView(iconSquare(glyph, accent));
        LinearLayout left = Miuix.vbox(this);
        left.setPadding(Miuix.dp(this, 12), 0, Miuix.dp(this, 8), 0);
        left.addView(Miuix.text(this, title, 15, Miuix.TEXT, false));
        if (subtitle != null) {
            TextView sub = Miuix.text(this, subtitle, 12, Miuix.SUB, false);
            sub.setPadding(0, Miuix.dp(this, 3), 0, 0);
            left.addView(sub);
        }
        row.addView(left, Miuix.lpWeight());
        if (trailing != null) row.addView(trailing);
        if (listener != null) row.setOnClickListener(listener);
        return row;
    }

    /** 36dp 圆角图标方块：accent 的 alpha 底 + accent 字形。 */
    private TextView iconSquare(String glyph, int accent) {
        TextView icon = Miuix.text(this, glyph, 17, accent, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(Miuix.rounded(alphaOf(accent, 0x26), this, 10));
        int size = Miuix.dp(this, 36);
        icon.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return icon;
    }

    /** 图标行 + 开关；点整行也可切换。 */
    private LinearLayout switchRow(String glyph, int accent, String title, String subtitle,
                                   boolean checked, final Miuix.SwitchCb cb) {
        final Miuix.SwitchView sw = new Miuix.SwitchView(this);
        sw.setChecked(checked);
        sw.setOnSwitchChanged(cb);
        return iconRow(glyph, accent, title, subtitle, sw, new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean next = !sw.isChecked();
                sw.setChecked(next);
                cb.onChanged(next);
            }
        });
    }

    private static int alphaOf(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    // ---------------- 权限警告卡 ----------------

    /**
     * 锁屏定时权限警告卡（按钮逻辑沿用原实现）：
     * 精确闹钟与忽略电池优化都已授权时返回 null，不显示。
     */
    private LinearLayout permissionWarnCard() {
        boolean exact = AlarmScheduler.canExact(this);
        boolean battery = true;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            battery = pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable ignored) {}
        if (exact && battery) return null;

        LinearLayout warn = Miuix.card(this);
        warn.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 20, Miuix.LINE, 1));
        warn.setElevation(isGlass() ? 0 : Miuix.dp(this, 2));
        warn.addView(Miuix.text(this, "锁屏定时建议开启", 15, Miuix.RED, true));
        TextView ws = Miuix.text(this, "锁屏/后台准点发射红外需要：精确闹钟 + 忽略电池优化。未开启时定时可能被系统延迟。",
                12, Miuix.SUB, false);
        ws.setPadding(0, Miuix.dp(this, 6), 0, 0);
        warn.addView(ws);
        if (!exact) {
            Button go = Miuix.primary(this, "允许精确闹钟（闹钟和提醒）");
            go.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Throwable t) { toast("打开设置失败：" + t); }
                }
            });
            warn.addView(go, Miuix.withTop(this, Miuix.lpMatch(), 10));
        }
        if (!battery) {
            Button bo = Miuix.secondary(this, "加入电池优化白名单");
            bo.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Throwable t) { toast("打开设置失败：" + t); }
                }
            });
            warn.addView(bo, Miuix.withTop(this, Miuix.lpMatch(), 8));
        }
        warn.addView(Miuix.text(this, "小米/HyperOS 还建议：设置 → 应用管理 → 时控红外遥控 → 开启「自启动」、省电策略选「无限制」。",
                12, Miuix.SUB, false), Miuix.withTop(this, Miuix.lpMatch(), 8));
        return warn;
    }

    private String versionName() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
