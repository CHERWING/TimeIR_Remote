package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CalendarView;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.NumberPicker;
import android.widget.TimePicker;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.util.Calendar;
import java.util.Locale;

/**
 * 原生 MIUIX 风格控件（不引入 Compose/AndroidX）+ 统一主题系统（v1.7.2）：
 * theme 五值 "system"（跟随系统，默认：深→gauge / 浅→flat）/ "flat" 极简浅色 /
 * "glass" 玻璃拟态渐变 / "gauge" 深色仪表 / "warm" 暖橙；大字开关叠加在任意主题上。
 * 旧 appearance + ac_style 已合并进 theme（首次读取自动迁移），旧 API 保留为派生/映射。
 * 各 Activity 在 onCreate 里先调 applyTheme(this)，再建 UI；颜色字段随主题可变。
 */
public final class Miuix {
    // 当前主题颜色（applyTheme 后生效；默认值即 A 浅色）
    public static int BG = 0xFFF4F5F7;
    public static int CARD = 0xFFFFFFFF;
    public static int TEXT = 0xFF17181C;
    public static int SUB = 0xFF8A8F98;
    public static int BLUE = 0xFF2563EB;
    public static int RED = 0xFFDC2626;
    public static int GREEN = 0xFF16A34A;
    public static int LINE = 0xFFE4E6EA;
    public static int TRACK_OFF = 0xFFD1D5DB;
    /** 主题色填充（主按钮 / OK 键）上的文字颜色。 */
    public static int ON_BLUE = 0xFFFFFFFF;
    /** 玻璃主题为 true：页面背景用 BG_TOP→BG_BOTTOM 竖向渐变；其余主题 false。 */
    public static boolean GRADIENT_BG = false;
    /** 渐变顶色（非玻璃时等于 BG）。 */
    public static int BG_TOP = BG;
    /** 渐变底色（非玻璃时等于 BG）。 */
    public static int BG_BOTTOM = BG;

    public static final String THEME_SYSTEM = "system";
    public static final String THEME_FLAT = "flat";
    public static final String THEME_GLASS = "glass";
    public static final String THEME_GAUGE = "gauge";
    public static final String THEME_WARM = "warm";

    public static final String APPEARANCE_SYSTEM = "system";
    public static final String APPEARANCE_LIGHT = "light";
    public static final String APPEARANCE_DARK = "dark";
    public static final String APPEARANCE_ORANGE = "orange";

    private static final String PREFS = "miuix_appearance";
    private static final String KEY_THEME = "theme";
    private static final String KEY_GLASS_HUE = "glass_hue";
    private static final String KEY_GLASS_DEPTH = "glass_depth";
    private static final String KEY_APPEARANCE = "appearance";
    private static final String KEY_LARGE_TEXT = "large_text";
    private static final String KEY_LAST_DEVICE = "last_device_id";
    private static final String KEY_AC_STYLE = "ac_style";
    private static final String KEY_UNATTENDED_TIP = "unattended_tip_dismissed";
    private static final String POWER_BY_TAG = "miuix_power_by";

    private static boolean darkTheme = false;
    private static boolean largeText = false;

    private Miuix() {}

    // ---------------- 主题 ----------------

    private static boolean isValidTheme(String v) {
        return THEME_SYSTEM.equals(v) || THEME_FLAT.equals(v) || THEME_GLASS.equals(v)
                || THEME_GAUGE.equals(v) || THEME_WARM.equals(v);
    }

    /**
     * 读取主题（五值之一），默认跟随系统。
     * 首次无 theme 值时从旧 appearance + ac_style 迁移并写回：
     * ac_style B→glass、C→gauge、D→warm 优先；否则 appearance dark→gauge、
     * orange→warm、system→system、light/其余→flat。旧默认 system+A 保持 system。
     */
    public static String getTheme(Context c) {
        if (c == null) return THEME_SYSTEM;
        SharedPreferences p = prefs(c);
        String v = p.getString(KEY_THEME, null);
        if (isValidTheme(v)) return v;
        String ac = p.getString(KEY_AC_STYLE, null);
        String migrated;
        if ("B".equals(ac)) {
            migrated = THEME_GLASS;
        } else if ("C".equals(ac)) {
            migrated = THEME_GAUGE;
        } else if ("D".equals(ac)) {
            migrated = THEME_WARM;
        } else {
            String appearance = p.getString(KEY_APPEARANCE, APPEARANCE_SYSTEM);
            if (APPEARANCE_DARK.equals(appearance)) {
                migrated = THEME_GAUGE;
            } else if (APPEARANCE_ORANGE.equals(appearance)) {
                migrated = THEME_WARM;
            } else if (APPEARANCE_SYSTEM.equals(appearance)) {
                migrated = THEME_SYSTEM;
            } else {
                migrated = THEME_FLAT;
            }
        }
        p.edit().putString(KEY_THEME, migrated).apply();
        return migrated;
    }

    /** 设置主题（非法值按 system 处理，与旧 setAppearance 行为一致）。 */
    public static void setTheme(Context c, String theme) {
        if (c == null) return;
        String v = isValidTheme(theme) ? theme : THEME_SYSTEM;
        // 同步写回旧键，保证降级旧版 / 直接读旧键的代码看到一致状态；旧 getter 本身走派生。
        prefs(c).edit()
                .putString(KEY_THEME, v)
                .putString(KEY_APPEARANCE, appearanceOf(v))
                .putString(KEY_AC_STYLE, acStyleOf(resolve(v, c)))
                .apply();
    }

    private static String resolve(String theme, Context c) {
        if (!THEME_SYSTEM.equals(theme)) return theme;
        if (c == null) return THEME_FLAT;
        int night = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES ? THEME_GAUGE : THEME_FLAT;
    }

    /** 实际生效主题："flat"/"glass"/"gauge"/"warm"（system 按系统深浅：深→gauge，浅→flat）。 */
    public static String resolvedTheme(Context c) {
        return resolve(getTheme(c), c);
    }

    private static String appearanceOf(String theme) {
        if (THEME_GAUGE.equals(theme)) return APPEARANCE_DARK;
        if (THEME_WARM.equals(theme)) return APPEARANCE_ORANGE;
        if (THEME_SYSTEM.equals(theme)) return APPEARANCE_SYSTEM;
        return APPEARANCE_LIGHT; // flat / glass
    }

    private static String acStyleOf(String resolved) {
        if (THEME_GLASS.equals(resolved)) return "B";
        if (THEME_GAUGE.equals(resolved)) return "C";
        if (THEME_WARM.equals(resolved)) return "D";
        return "A"; // flat
    }

    // ---------------- 玻璃颜色 ----------------

    /** 玻璃渐变色相 0-359，默认 205。 */
    public static int getGlassHue(Context c) {
        if (c == null) return 205;
        int v = prefs(c).getInt(KEY_GLASS_HUE, 205);
        return ((v % 360) + 360) % 360;
    }

    public static void setGlassHue(Context c, int hue) {
        if (c == null) return;
        prefs(c).edit().putInt(KEY_GLASS_HUE, ((hue % 360) + 360) % 360).apply();
    }

    /** 玻璃渐变深度（中色 HSL 亮度）0-100，默认 62。 */
    public static int getGlassDepth(Context c) {
        if (c == null) return 62;
        return clamp(prefs(c).getInt(KEY_GLASS_DEPTH, 52), 0, 100);
    }

    public static void setGlassDepth(Context c, int depth) {
        if (c == null) return;
        prefs(c).edit().putInt(KEY_GLASS_DEPTH, clamp(depth, 0, 100)).apply();
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float clampF(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** HSL 转不透明颜色：h 0-360（自动取模），s/l 0-100（自动钳制）。 */
    public static int hslColor(float h, float s, float l) {
        float hh = ((h % 360f) + 360f) % 360f;
        float ss = clampF(s, 0f, 100f) / 100f;
        float ll = clampF(l, 0f, 100f) / 100f;
        float chroma = (1f - Math.abs(2f * ll - 1f)) * ss;
        float x = chroma * (1f - Math.abs((hh / 60f) % 2f - 1f));
        float m = ll - chroma / 2f;
        float r, g, b;
        if (hh < 60f)       { r = chroma; g = x;      b = 0f; }
        else if (hh < 120f) { r = x;      g = chroma; b = 0f; }
        else if (hh < 180f) { r = 0f;     g = chroma; b = x; }
        else if (hh < 240f) { r = 0f;     g = x;      b = chroma; }
        else if (hh < 300f) { r = x;      g = 0f;     b = chroma; }
        else                { r = chroma; g = 0f;     b = x; }
        int ri = Math.round((r + m) * 255f);
        int gi = Math.round((g + m) * 255f);
        int bi = Math.round((b + m) * 255f);
        return 0xFF000000 | (ri << 16) | (gi << 8) | bi;
    }

    /** 玻璃渐变三色（浅/中/深）：色相=hue，饱和 70%，亮度 depth+18/depth/depth-18（钳制）。 */
    public static int[] glassGradientColors(Context c) {
        int hue = getGlassHue(c);
        int depth = getGlassDepth(c);
        return new int[]{
                hslColor(hue, 70f, depth + 18f),
                hslColor(hue, 70f, depth),
                hslColor(hue, 70f, depth - 18f),
        };
    }

    // ---------------- 旧外观 API（派生 / 映射，兼容旧调用） ----------------

    /** 旧外观取值，由 theme 派生：system→system，gauge→dark，warm→orange，flat/glass→light。 */
    public static String getAppearance(Context c) {
        return appearanceOf(getTheme(c));
    }

    /** 旧外观设置，映射到 theme：dark→gauge，orange→warm，light→flat，system/其余→system。 */
    public static void setAppearance(Context c, String appearance) {
        if (c == null) return;
        if (APPEARANCE_DARK.equals(appearance)) {
            setTheme(c, THEME_GAUGE);
        } else if (APPEARANCE_ORANGE.equals(appearance)) {
            setTheme(c, THEME_WARM);
        } else if (APPEARANCE_LIGHT.equals(appearance)) {
            setTheme(c, THEME_FLAT);
        } else {
            setTheme(c, THEME_SYSTEM);
        }
    }

    /** 大字开关（D 版，叠加在任意外观上）。 */
    public static boolean isLargeText(Context c) {
        return c != null && prefs(c).getBoolean(KEY_LARGE_TEXT, false);
    }

    public static void setLargeText(Context c, boolean large) {
        if (c == null) return;
        prefs(c).edit().putBoolean(KEY_LARGE_TEXT, large).apply();
    }

    /** 上一次打开的遥控器设备 id（没有记录时返回 null）。 */
    public static String getLastDeviceId(Context c) {
        return c == null ? null : prefs(c).getString(KEY_LAST_DEVICE, null);
    }

    public static void setLastDeviceId(Context c, String deviceId) {
        if (c == null || deviceId == null) return;
        prefs(c).edit().putString(KEY_LAST_DEVICE, deviceId).apply();
    }

    /** 设备被删除时清掉上次记录，避免启动时跳到不存在的遥控器。 */
    public static void clearLastDeviceIf(Context c, String deviceId) {
        if (c != null && deviceId != null && deviceId.equals(getLastDeviceId(c))) {
            prefs(c).edit().remove(KEY_LAST_DEVICE).apply();
        }
    }

    /** 定时列表页「无人值守小提醒」插画卡是否已被用户关闭（关闭后不再显示）。 */
    public static boolean isUnattendedTipDismissed(Context c) {
        return c != null && prefs(c).getBoolean(KEY_UNATTENDED_TIP, false);
    }

    public static void setUnattendedTipDismissed(Context c, boolean dismissed) {
        if (c == null) return;
        prefs(c).edit().putBoolean(KEY_UNATTENDED_TIP, dismissed).apply();
    }

    /**
     * 遥控页样式（"A" 扁平转盘 / "B" 玻璃拟态 / "C" 深色仪表 / "D" 大数字卡片），
     * 由 resolvedTheme 派生：flat→A，glass→B，gauge→C，warm→D。
     */
    public static String getAcStyle(Context c) {
        return acStyleOf(resolvedTheme(c));
    }

    /** 旧遥控页样式设置，映射回 theme：A→flat，B→glass，C→gauge，D→warm（其余按 A）。 */
    public static void setAcStyle(Context c, String style) {
        if (c == null) return;
        if ("B".equals(style)) {
            setTheme(c, THEME_GLASS);
        } else if ("C".equals(style)) {
            setTheme(c, THEME_GAUGE);
        } else if ("D".equals(style)) {
            setTheme(c, THEME_WARM);
        } else {
            setTheme(c, THEME_FLAT);
        }
    }

    /** 当前是否深色（applyTheme 后有效）。 */
    public static boolean isDarkTheme() { return darkTheme; }

    /** 当前是否大字（applyTheme 后有效）。 */
    public static boolean isLargeText() { return largeText; }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * 按 resolvedTheme + 大字设置刷新全部颜色字段；Context 是 Activity 时同步状态栏/导航栏。
     * 必须在建 UI 之前调用（各 Activity onCreate 开头）。
     */
    public static void applyTheme(Context c) {
        if (c == null) return;
        String resolved = resolvedTheme(c);
        largeText = isLargeText(c);
        boolean dark;
        GRADIENT_BG = false;

        if (THEME_GLASS.equals(resolved)) {
            // 玻璃拟态：渐变背景 + 半透明卡 + 白字（状态栏白字，dark=true）
            int[] g = glassGradientColors(c);
            GRADIENT_BG = true;
            BG_TOP = g[0];
            BG = g[1];
            BG_BOTTOM = g[2];
            CARD = 0x2EFFFFFF;
            TEXT = 0xFFFFFFFF;
            SUB = 0xB3FFFFFF;
            BLUE = 0xFFFFFFFF;
            RED = 0xFFFFB4A2;
            GREEN = 0xFFA7F3D0;
            LINE = 0x59FFFFFF;
            TRACK_OFF = 0x40FFFFFF;
            ON_BLUE = g[2];
            dark = true;
        } else if (THEME_GAUGE.equals(resolved)) {
            // 深色仪表
            BG = 0xFF0D1015;
            CARD = 0xFF161B23;
            TEXT = 0xFFEEF2F7;
            SUB = 0xFF8B95A1;
            BLUE = 0xFF22C3D6;
            RED = 0xFFF87171;
            GREEN = 0xFF34D399;
            LINE = 0xFF262E3A;
            TRACK_OFF = 0xFF2B333E;
            ON_BLUE = 0xFF0B2B30;
            dark = true;
        } else if (THEME_WARM.equals(resolved)) {
            // 暖橙
            BG = 0xFFFAF6EF;
            CARD = 0xFFFFFDF9;
            TEXT = 0xFF241A10;
            SUB = 0xFFA08B74;
            BLUE = 0xFFE86A2A;
            RED = 0xFFD93A2B;
            GREEN = 0xFF3E9B4F;
            LINE = 0xFFF0E4D2;
            TRACK_OFF = 0xFFE8D9C4;
            ON_BLUE = 0xFFFFFFFF;
            dark = false;
        } else {
            // flat 极简浅色
            BG = 0xFFF2F4F7;
            CARD = 0xFFFFFFFF;
            TEXT = 0xFF1A1E24;
            SUB = 0xFF8B95A1;
            BLUE = 0xFF1F6FD0;
            RED = 0xFFDC2626;
            GREEN = 0xFF16A34A;
            LINE = 0xFFE2E8EE;
            TRACK_OFF = 0xFFD1D5DB;
            ON_BLUE = 0xFFFFFFFF;
            dark = false;
        }
        if (!GRADIENT_BG) {
            BG_TOP = BG;
            BG_BOTTOM = BG;
        }
        darkTheme = dark;

        if (largeText) {
            // 大字：高对比覆盖（字号与按钮高度在 text()/按钮工厂里放大）
            if (THEME_GLASS.equals(resolved)) {
                TEXT = 0xFFFFFFFF;
                SUB = 0xE6FFFFFF;
                LINE = 0x80FFFFFF;
            } else if (THEME_GAUGE.equals(resolved)) {
                TEXT = 0xFFFFFFFF;
                SUB = 0xFFC7CBD1;
                LINE = 0xFF454B55;
            } else if (THEME_WARM.equals(resolved)) {
                TEXT = 0xFF1A120A;
                SUB = 0xFF5C4A36;
                LINE = 0xFFDEC9AC;
            } else {
                TEXT = 0xFF000000;
                SUB = 0xFF4B5563;
                LINE = 0xFFC9CDD3;
            }
        }

        if (c instanceof Activity) {
            Window w = ((Activity) c).getWindow();
            if (w != null) {
                w.setStatusBarColor(GRADIENT_BG ? BG_TOP : BG);
                w.setNavigationBarColor(GRADIENT_BG ? BG_BOTTOM : BG);
                View decor = w.getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (Build.VERSION.SDK_INT >= 23) {
                    flags = dark ? (flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                            : (flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    flags = dark ? (flags & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
                            : (flags | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
                }
                decor.setSystemUiVisibility(flags);
            }
        }
    }

    /** 设备类型图标块的分类色（各主题通用，饱和色 + 白字）。 */
    public static int accentFor(int deviceType) {
        switch (deviceType) {
            case 1: return 0xFF2563EB;   // 电视
            case 2: return 0xFF7C3AED;   // 机顶盒
            case 3: return 0xFF0891B2;   // 空调
            case 4: return 0xFFDB2777;   // DVD
            case 6: return 0xFF0D9488;   // 风扇
            case 8: return 0xFFB45309;   // 功放
            case 10: return 0xFF4F46E5;  // 投影仪
            case 11: return 0xFF0284C7;  // 卫星电视
            case 12: return 0xFF9333EA;  // 盒子
            case 13: return 0xFF475569;  // 单反
            case 14: return 0xFFF59E0B;  // 灯泡
            case 15: return 0xFF16A34A;  // 空气净化器
            case 16: return 0xFFEA580C;  // 热水器
            default: return 0xFF64748B;
        }
    }

    private static float scaledSp(float sp) {
        return largeText ? sp * 1.18f : sp;
    }

    // ---------------- 基础控件 ----------------

    public static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable rounded(int color, Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable roundedStroke(int color, Context c, float radiusDp,
                                                 int strokeColor, float strokeDp) {
        GradientDrawable g = rounded(color, c, radiusDp);
        g.setStroke(dp(c, strokeDp), strokeColor);
        return g;
    }

    public static TextView text(Context c, CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(scaledSp(sp));
        t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        return t;
    }

    public static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static ScrollView page(Context c, LinearLayout content) {
        return page(c, content, true);
    }

    /** 页面背景：玻璃时 BG_TOP→BG→BG_BOTTOM 竖向渐变，其余 BG 纯色。 */
    private static GradientDrawable pageBackground() {
        if (GRADIENT_BG) {
            return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{BG_TOP, BG, BG_BOTTOM});
        }
        GradientDrawable g = new GradientDrawable();
        g.setColor(BG);
        return g;
    }

    /** 页面底部署名：小字居中、半透明、字距拉开。 */
    public static TextView powerBy(Context c) {
        TextView t = text(c, "POWER BY CHERWIN", 10, (SUB & 0x00FFFFFF) | 0x99000000, false);
        t.setGravity(Gravity.CENTER);
        if (Build.VERSION.SDK_INT >= 21) t.setLetterSpacing(0.18f);
        t.setTag(POWER_BY_TAG);
        t.setPadding(0, dp(c, 6), 0, dp(c, 2));
        return t;
    }

    /**
     * 在 box 末尾追加 powerBy（带上边距），避免重复：末尾已是署名则跳过；
     * 署名在中间（重渲染时内容加到了它后面）则先移除再加回末尾。
     * removeAllViews 重渲染的页面（如遥控/定时页）每次重建后调用本方法。
     */
    public static void appendPowerBy(LinearLayout box, Context c) {
        if (box == null || c == null) return;
        int n = box.getChildCount();
        if (n > 0 && POWER_BY_TAG.equals(box.getChildAt(n - 1).getTag())) return;
        for (int i = 0; i < n; i++) {
            if (POWER_BY_TAG.equals(box.getChildAt(i).getTag())) {
                box.removeViewAt(i);
                break;
            }
        }
        LinearLayout.LayoutParams lp = lpMatch();
        lp.topMargin = dp(c, 14);
        lp.bottomMargin = dp(c, 4);
        box.addView(powerBy(c), lp);
    }

    public static ScrollView page(Context c, LinearLayout content, boolean includeSystemInsets) {
        ScrollView sv = new ScrollView(c);
        sv.setBackground(pageBackground());
        sv.setFillViewport(true);
        int top = dp(c, 12);
        int bottom = dp(c, 28);
        if (includeSystemInsets) {
            top += systemDimen(c, "status_bar_height", 24);
            bottom += systemDimen(c, "navigation_bar_height", 16);
        }
        content.setPadding(dp(c, 16), top, dp(c, 16), bottom);
        appendPowerBy(content, c);
        sv.addView(content);
        return sv;
    }

    private static int systemDimen(Context c, String name, float fallbackDp) {
        try {
            int id = c.getResources().getIdentifier(name, "dimen", "android");
            if (id > 0) return c.getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) {}
        return dp(c, fallbackDp);
    }

    public static LinearLayout card(Context c) {
        LinearLayout card = vbox(c);
        card.setBackground(roundedStroke(CARD, c, 20, LINE, 1));
        int p = dp(c, 16);
        card.setPadding(p, dp(c, 14), p, dp(c, 14));
        return card;
    }

    public static LinearLayout.LayoutParams lpMatch() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams lpWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams lpWeight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    public static LinearLayout.LayoutParams withTop(Context c, LinearLayout.LayoutParams lp, float marginDp) {
        lp.topMargin = dp(c, marginDp);
        return lp;
    }

    public static Button primary(Context c, String text) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(scaledSp(15));
        b.setTextColor(ON_BLUE);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setBackground(rounded(BLUE, c, 16));
        int h = dp(c, largeText ? 56 : 48);
        b.setMinHeight(h);
        b.setMinimumHeight(h);
        b.setPadding(dp(c, 18), dp(c, 10), dp(c, 18), dp(c, 10));
        if (Build.VERSION.SDK_INT >= 21) b.setStateListAnimator(null);
        return b;
    }

    public static Button secondary(Context c, String text) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(scaledSp(15));
        b.setTextColor(TEXT);
        b.setBackground(roundedStroke(CARD, c, 16, LINE, 1));
        int h = dp(c, largeText ? 54 : 46);
        b.setMinHeight(h);
        b.setMinimumHeight(h);
        b.setPadding(dp(c, 18), dp(c, 9), dp(c, 18), dp(c, 9));
        if (Build.VERSION.SDK_INT >= 21) b.setStateListAnimator(null);
        return b;
    }

    public static Button chip(Context c, String text, boolean danger) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(scaledSp(12));
        int fg = danger ? RED : BLUE;
        b.setTextColor(fg);
        // 玻璃时 fg 为白/浅红，白字压半透明白底对比不足，改半透明深底保可读。
        int chipBg = GRADIENT_BG ? 0x33000000 : ((fg & 0x00FFFFFF) | 0x1F000000);
        b.setBackground(rounded(chipBg, c, 14));
        b.setMinHeight(0);
        b.setMinimumHeight(dp(c, largeText ? 38 : 32));
        b.setPadding(dp(c, 12), dp(c, 4), dp(c, 12), dp(c, 4));
        if (Build.VERSION.SDK_INT >= 21) b.setStateListAnimator(null);
        return b;
    }

    public static TextView section(Context c, String s) {
        TextView t = text(c, s, 13, SUB, false);
        t.setPadding(dp(c, 6), dp(c, 4), dp(c, 6), dp(c, 4));
        return t;
    }

    /** 弹窗 Builder：show() 之后配合 styleDialog(dialog, activity) 套主题。 */
    public static AlertDialog.Builder dialogBuilder(Activity a) {
        return new AlertDialog.Builder(a);
    }

    /** 弹窗背景色：玻璃时用不透明的渐变中色加深版（避免半透卡透字），其余 CARD。 */
    private static int dialogBgColor(Context c) {
        if (!GRADIENT_BG) return CARD;
        int mid = glassGradientColors(c)[1];
        int r = (int) (((mid >> 16) & 0xFF) * 0.5f);
        int g = (int) (((mid >> 8) & 0xFF) * 0.5f);
        int b = (int) ((mid & 0xFF) * 0.5f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /**
     * 弹窗套主题：背景 CARD（玻璃为不透明深色版），递归把弹窗内 TextView 改 TEXT、
     * 按钮改 BLUE、ListView 分隔线 LINE、NumberPicker 数字改 TEXT。
     * 已是主题语义色（SUB/BLUE/RED/GREEN/ON_BLUE）的文字保留，避免冲掉次级层级与危险色；
     * DatePicker/TimePicker/CalendarView 内部自带配色与背景，不递归进去以免改坏。
     * 必须在 show() 之后调用。
     */
    public static void styleDialog(Dialog d, Context c) {
        if (d == null) return;
        Window w = d.getWindow();
        if (w == null) return;
        final Context ctx = c != null ? c : d.getContext();
        GradientDrawable bg = rounded(dialogBgColor(ctx), ctx, 26);
        InsetDrawable inset = new InsetDrawable(bg, dp(ctx, 18), dp(ctx, 10), dp(ctx, 18), dp(ctx, 10));
        w.setBackgroundDrawable(inset);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        recolorDialogContent(w.getDecorView(), ctx);
    }

    private static void recolorDialogContent(final View decor, final Context c) {
        if (decor == null) return;
        recolorView(decor, c);
        // ListView 条目等子 View 要等首次 layout 才生成，layout 后再补一遍（幂等）。
        decor.post(() -> recolorView(decor, c));
        decor.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override public void onGlobalLayout() {
                        decor.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        recolorView(decor, c);
                    }
                });
    }

    private static boolean isSemanticColor(int color) {
        return color == TEXT || color == SUB || color == BLUE || color == RED
                || color == GREEN || color == ON_BLUE;
    }

    private static void recolorView(View v, Context c) {
        if (v == null) return;
        if (v instanceof DatePicker || v instanceof TimePicker || v instanceof CalendarView) {
            return; // 内部配色与自身背景自洽，不动
        }
        if (v instanceof Button) {
            Button b = (Button) v;
            int id = b.getId();
            boolean dialogButton = id == android.R.id.button1 || id == android.R.id.button2
                    || id == android.R.id.button3;
            int cur = b.getCurrentTextColor();
            // 主按钮（ON_BLUE 字）/ 危险 chip（RED 字）保留，其余按钮改 BLUE。
            if (dialogButton || (cur != ON_BLUE && cur != RED)) {
                b.setTextColor(BLUE);
            }
        } else if (v instanceof EditText) {
            EditText e = (EditText) v;
            e.setTextColor(TEXT);
            e.setHintTextColor(SUB);
        } else if (v instanceof TextView) {
            TextView t = (TextView) v;
            if (!isSemanticColor(t.getCurrentTextColor())) {
                t.setTextColor(TEXT);
            }
        }
        if (v instanceof ListView) {
            final ListView lv = (ListView) v;
            lv.setDivider(new ColorDrawable(LINE));
            lv.setDividerHeight(Math.max(1, dp(c, 0.5f)));
            lv.setCacheColorHint(0);
            // 滚动中新生成的条目也要改色（条目池复用时已改过，重复改无害）。
            lv.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override public void onChildViewAdded(View parent, View child) {
                    recolorView(child, c);
                }
                @Override public void onChildViewRemoved(View parent, View child) {}
            });
        }
        if (v instanceof NumberPicker) {
            styleNumberPicker((NumberPicker) v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                recolorView(group.getChildAt(i), c);
            }
        }
    }

    /** NumberPicker 数字改 TEXT：子 EditText 直接改，滚轮数字尽力改（公开 API / 反射）。 */
    private static void styleNumberPicker(NumberPicker np) {
        for (int i = 0; i < np.getChildCount(); i++) {
            View child = np.getChildAt(i);
            if (child instanceof EditText) {
                ((EditText) child).setTextColor(TEXT);
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try { np.setTextColor(TEXT); } catch (Throwable ignored) {}
        }
        try {
            Field f = NumberPicker.class.getDeclaredField("mSelectorWheelPaint");
            f.setAccessible(true);
            Object paint = f.get(np);
            if (paint instanceof Paint) ((Paint) paint).setColor(TEXT);
        } catch (Throwable ignored) {}
        try {
            Field f = NumberPicker.class.getDeclaredField("mSelectionDivider");
            f.setAccessible(true);
            f.set(np, new ColorDrawable(LINE));
        } catch (Throwable ignored) {}
        np.invalidate();
    }

    /** 作为底部圆角弹窗铺开（MIUIX 弹层风格）；玻璃时渐变背景，其余 BG。 */
    public static void bottomSheet(Activity a, float heightPercent) {
        Window w = a.getWindow();
        if (w == null) return;
        GradientDrawable g = pageBackground();
        float r = dp(a, 28);
        g.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        w.setBackgroundDrawable(g);
        int h = (int) (a.getResources().getDisplayMetrics().heightPixels * heightPercent);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, h);
        w.setGravity(Gravity.BOTTOM);
    }

    public interface IntCb { void run(int index); }

    public static AlertDialog list(Activity a, String title, String[] items, IntCb cb) {
        AlertDialog d = dialogBuilder(a)
                .setTitle(title)
                .setItems(items, (dd, which) -> cb.run(which))
                .setNegativeButton("取消", null)
                .create();
        d.show();
        styleDialog(d, a);
        return d;
    }

    public interface TimeCb { void run(int minuteOfDay); }

    /** MIUIX 风格时间选择：两个 NumberPicker 装白卡片。 */
    public static void pickTime(Activity a, String title, int initialMinute, final TimeCb cb) {
        LinearLayout box = row(a);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(a, 8), dp(a, 18), dp(a, 8), dp(a, 8));

        final NumberPicker hour = new NumberPicker(a);
        hour.setMinValue(0);
        hour.setMaxValue(23);
        hour.setValue(((initialMinute % 1440) + 1440) % 1440 / 60);
        hour.setFormatter(v -> String.format(Locale.US, "%02d", v));

        final NumberPicker minute = new NumberPicker(a);
        minute.setMinValue(0);
        minute.setMaxValue(59);
        minute.setValue(((initialMinute % 1440) + 1440) % 1440 % 60);
        minute.setFormatter(v -> String.format(Locale.US, "%02d", v));

        TextView colon = text(a, ":", 26, TEXT, true);
        colon.setPadding(dp(a, 8), 0, dp(a, 8), 0);
        box.addView(hour);
        box.addView(colon);
        box.addView(minute);

        AlertDialog d = dialogBuilder(a)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("确定", (dd, w) -> cb.run(hour.getValue() * 60 + minute.getValue()))
                .setNegativeButton("取消", null)
                .create();
        d.show();
        styleDialog(d, a);
    }

    public interface DateCb { void run(String yyyyMMdd); }

    public static void pickDate(Activity a, String title, String initialYmd, final DateCb cb) {
        Calendar c = Calendar.getInstance();
        if (initialYmd != null) {
            try {
                String[] p = initialYmd.split("-");
                c.set(Integer.parseInt(p[0]), Integer.parseInt(p[1]) - 1, Integer.parseInt(p[2]));
            } catch (Throwable ignored) {}
        }
        DatePickerDialog dp = new DatePickerDialog(a,
                (DatePicker view, int y, int m, int d) ->
                        cb.run(String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d)),
                c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
        dp.setTitle(title);
        dp.show();
        styleDateDialog(dp, a);
    }

    /**
     * 日期选择器：按内容宽度包裹，避免窗口被拉满后右侧留空白；
     * 背景与递归改色同 styleDialog（DatePicker 内部不递归，见 recolorView）。
     */
    public static void styleDateDialog(Dialog d, Context c) {
        if (d == null) return;
        Window w = d.getWindow();
        if (w == null) return;
        final Context ctx = c != null ? c : d.getContext();
        GradientDrawable bg = rounded(dialogBgColor(ctx), ctx, 26);
        w.setBackgroundDrawable(new InsetDrawable(bg, dp(ctx, 18), dp(ctx, 10), dp(ctx, 18), dp(ctx, 10)));
        w.setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        w.setGravity(Gravity.CENTER);
        recolorDialogContent(w.getDecorView(), ctx);
    }

    public interface SwitchCb { void onChanged(boolean checked); }

    /** 自绘 MIUIX 开关。 */
    public static class SwitchView extends View {
        private boolean checked;
        private SwitchCb cb;

        public SwitchView(Context c) {
            super(c);
            setClickable(true);
            setFocusable(true);
        }

        public void setChecked(boolean b) {
            checked = b;
            invalidate();
        }

        public boolean isChecked() { return checked; }

        public void setOnSwitchChanged(SwitchCb l) { cb = l; }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(dp(getContext(), 50), dp(getContext(), 30));
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float r = h / 2f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(checked ? BLUE : TRACK_OFF);
            canvas.drawRoundRect(0, 0, w, h, r, r, p);
            float tr = r - dp(getContext(), 2.5f);
            float cx = checked ? w - r : r;
            // 玻璃时开启轨道为白（BLUE），滑块改渐变深色才看得见。
            p.setColor(checked && GRADIENT_BG ? ON_BLUE : Color.WHITE);
            canvas.drawCircle(cx, h / 2f, tr, p);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled()) return false;
            if (event.getAction() == MotionEvent.ACTION_UP) {
                checked = !checked;
                invalidate();
                if (cb != null) cb.onChanged(checked);
                performClick();
            }
            return true;
        }

        @Override public boolean performClick() {
            super.performClick();
            return true;
        }
    }
}
