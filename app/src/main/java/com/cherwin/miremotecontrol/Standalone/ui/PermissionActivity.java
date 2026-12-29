package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.hardware.ConsumerIrManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.cherwin.miremotecontrol.Standalone.sched.AlarmScheduler;

/**
 * 权限检查页（v1.7.3）：逐项真实检测保证定时准时执行的条件，
 * 未开启项点按直达对应系统设置页，返回（onResume）自动刷新。
 * 必需：精确闹钟 / 电池优化白名单 / 红外发射器；建议：通知权限 / 自启动 / 远程服务保活。
 * 整页颜色走 Miuix 字段跟随五主题；底部 POWER BY 由 page()/appendPowerBy 追加。
 */
public class PermissionActivity extends Activity {
    private LinearLayout box;

    private static final int ORANGE = 0xFFF06414;
    private static final int ORANGE_LIGHT = 0xFFFFB37A; // 玻璃主题下保对比

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        box = Miuix.vbox(this);
        setContentView(Miuix.page(this, box));
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        // 从系统设置返回后刷新全部状态（主题也可能被系统深浅切换影响）
        Miuix.applyTheme(this);
        render();
    }

    // ---------------- 检测（设置页入口小标共用） ----------------

    /** 精确闹钟：API<31 无此限制，视为已开启。 */
    public static boolean exactAlarmOk(Context c) {
        return AlarmScheduler.canExact(c);
    }

    /** 电池优化白名单：检测不到（服务为空）时视为已开启，不误报。 */
    public static boolean batteryOk(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 红外发射器硬件是否存在。 */
    public static boolean irOk(Context c) {
        try {
            ConsumerIrManager ir = (ConsumerIrManager)
                    c.getSystemService(Context.CONSUMER_IR_SERVICE);
            return ir != null && ir.hasIrEmitter();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 通知权限：API<33 无运行时通知权限，视为已开启。 */
    public static boolean notificationOk(Context c) {
        if (Build.VERSION.SDK_INT < 33) return true;
        try {
            return c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * 待处理计数：精确闹钟 / 电池优化 / 通知未开启的项数。
     * 红外是硬件问题无法开启，不计入（单独红色提示）；自启动无法检测，不计入。
     */
    public static int pendingCount(Context c) {
        int n = 0;
        if (!exactAlarmOk(c)) n++;
        if (!batteryOk(c)) n++;
        if (!notificationOk(c)) n++;
        return n;
    }

    /** 首要问题一句话（横幅副标题）；无待处理返回 null。 */
    private String firstProblem() {
        if (!exactAlarmOk(this)) return "精确闹钟未开启，定时可能被系统延迟";
        if (!batteryOk(this)) return "电池优化未放行，后台可能被系统杀掉";
        if (!notificationOk(this)) return "通知权限未开启，收不到定时执行提醒";
        return null;
    }

    // ---------------- 渲染 ----------------

    private void render() {
        box.removeAllViews();
        box.addView(topBar(), Miuix.lpMatch());
        box.addView(banner(), Miuix.withTop(this, Miuix.lpMatch(), 14));

        box.addView(Miuix.section(this, "必需"), Miuix.withTop(this, Miuix.lpMatch(), 16));
        LinearLayout required = groupCard();
        boolean exact = exactAlarmOk(this);
        required.addView(checkRow("◷", 0xFF2563EB, "精确闹钟",
                "到点准时触发定时任务",
                exact ? badge("✓ 已开启", BadgeKind.OK) : badge("去开启 ›", BadgeKind.WARN),
                exact ? null : new View.OnClickListener() {
                    @Override public void onClick(View v) { openExactAlarmSettings(); }
                }), Miuix.lpMatch());
        required.addView(divider());
        boolean battery = batteryOk(this);
        required.addView(checkRow("▭", 0xFF16A34A, "电池优化白名单",
                "防止后台被系统杀掉，锁屏也能发射",
                battery ? badge("✓ 已开启", BadgeKind.OK) : badge("去开启 ›", BadgeKind.WARN),
                battery ? null : new View.OnClickListener() {
                    @Override public void onClick(View v) { openBatterySettings(); }
                }), Miuix.lpMatch());
        required.addView(divider());
        boolean ir = irOk(this);
        required.addView(checkRow("◎", 0xFFDB2777, "红外发射器",
                "本机硬件检测",
                ir ? badge("✓ 可用", BadgeKind.OK) : badge("✕ 不可用", BadgeKind.BAD),
                ir ? null : new View.OnClickListener() {
                    @Override public void onClick(View v) { showIrUnavailable(); }
                }), Miuix.lpMatch());
        box.addView(required, Miuix.withTop(this, Miuix.lpMatch(), 6));

        box.addView(Miuix.section(this, "建议"), Miuix.withTop(this, Miuix.lpMatch(), 16));
        LinearLayout suggested = groupCard();
        boolean notif = notificationOk(this);
        suggested.addView(checkRow("♪", 0xFFF59E0B, "通知权限",
                "定时执行结果提醒",
                notif ? badge("✓ 已开启", BadgeKind.OK) : badge("去开启 ›", BadgeKind.WARN),
                notif ? null : new View.OnClickListener() {
                    @Override public void onClick(View v) { openNotificationSettings(); }
                }), Miuix.lpMatch());
        suggested.addView(divider());
        suggested.addView(checkRow("↻", 0xFF7C3AED, "自启动 / 省电无限制",
                "HyperOS：应用管理 → 时控红外遥控 → 开启「自启动」、"
                        + "省电策略选「无限制」（无法自动检测）",
                badge("去设置 ›", BadgeKind.INFO),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { openAutoStartSettings(); }
                }), Miuix.lpMatch());
        suggested.addView(divider());
        // 远程服务保活：与上面自启动 + 电池白名单两项关联，无法检测，不计 pending
        suggested.addView(checkRow("⇄", 0xFF0891B2, "远程服务保活",
                "开启远程服务时需同时开自启动、电池优化选白名单/省电无限制，"
                        + "否则锁屏或后台可能被系统杀掉、远程指令无响应（无法自动检测）",
                badge("去设置 ›", BadgeKind.INFO),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { openAutoStartSettings(); }
                }), Miuix.lpMatch());
        box.addView(suggested, Miuix.withTop(this, Miuix.lpMatch(), 6));

        // 无人值守常驻简版提醒（定时列表页插画卡关闭后这里仍可看到）
        TextView tip = Miuix.text(this,
                "提醒：无人值守时把手机放在被控设备附近、中间无遮挡，背面朝上放置信号更稳。",
                12, Miuix.SUB, false);
        tip.setGravity(Gravity.CENTER);
        tip.setLineSpacing(0, 1.35f);
        tip.setPadding(Miuix.dp(this, 12), 0, Miuix.dp(this, 12), 0);
        box.addView(tip, Miuix.withTop(this, Miuix.lpMatch(), 16));

        Miuix.appendPowerBy(box, this);
    }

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
        tb.addView(Miuix.text(this, "权限检查", 24, Miuix.TEXT, true));
        TextView sub = Miuix.text(this, "保证定时任务准时执行", 12, Miuix.SUB, false);
        sub.setPadding(0, Miuix.dp(this, 3), 0, 0);
        tb.addView(sub);
        top.addView(tb, Miuix.lpWeight());
        return top;
    }

    /** 顶部横幅：红外不可用红色优先；有待处理橙色汇总；全开绿色。 */
    private LinearLayout banner() {
        boolean ir = irOk(this);
        int pending = pendingCount(this);
        int[] colors;
        String icon, title, subtitle;
        if (!ir) {
            colors = new int[]{0xFFEF4444, 0xFFDC2626};
            icon = "✕";
            title = "本机没有红外发射器";
            subtitle = pending > 0
                    ? "无法发射红外信号；另有 " + pending + " 项权限需要处理"
                    : "无法发射红外信号，定时任务将无法执行";
        } else if (pending > 0) {
            colors = new int[]{0xFFF59E0B, 0xFFEA580C};
            icon = "⚠";
            title = pending + " 项需要处理";
            subtitle = firstProblem();
        } else {
            colors = new int[]{0xFF22C55E, 0xFF16A34A};
            icon = "✓";
            title = "全部正常";
            subtitle = "定时任务可准时执行";
        }
        LinearLayout card = Miuix.row(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, colors);
        bg.setCornerRadius(Miuix.dp(this, 20));
        card.setBackground(bg);
        card.setPadding(Miuix.dp(this, 18), Miuix.dp(this, 16),
                Miuix.dp(this, 18), Miuix.dp(this, 16));
        card.addView(Miuix.text(this, icon, 26, 0xFFFFFFFF, true));
        LinearLayout texts = Miuix.vbox(this);
        texts.setPadding(Miuix.dp(this, 14), 0, 0, 0);
        texts.addView(Miuix.text(this, title, 16, 0xFFFFFFFF, true));
        if (subtitle != null) {
            TextView sub = Miuix.text(this, subtitle, 12, 0xE6FFFFFF, false);
            sub.setPadding(0, Miuix.dp(this, 4), 0, 0);
            texts.addView(sub);
        }
        card.addView(texts, Miuix.lpWeight());
        return card;
    }

    // ---------------- 行 / 徽标 ----------------

    private enum BadgeKind { OK, WARN, BAD, INFO }

    private TextView badge(String text, BadgeKind kind) {
        int fg;
        switch (kind) {
            case OK:   fg = Miuix.GREEN; break;
            case WARN: fg = Miuix.GRADIENT_BG ? ORANGE_LIGHT : ORANGE; break;
            case BAD:  fg = Miuix.RED; break;
            default:   fg = Miuix.SUB; break;
        }
        TextView b = Miuix.text(this, text, 12, fg, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Miuix.rounded((fg & 0x00FFFFFF) | 0x26000000, this, 999));
        b.setPadding(Miuix.dp(this, 11), Miuix.dp(this, 5),
                Miuix.dp(this, 11), Miuix.dp(this, 5));
        return b;
    }

    /** 分组卡片：与设置页一致（CARD 底 + LINE 描边，玻璃时去阴影）。 */
    private LinearLayout groupCard() {
        LinearLayout card = Miuix.card(this);
        card.setPadding(0, 0, 0, 0);
        card.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 20, Miuix.LINE, 1));
        boolean glass = Miuix.THEME_GLASS.equals(Miuix.resolvedTheme(this));
        card.setElevation(glass ? 0 : Miuix.dp(this, 2));
        return card;
    }

    private View divider() {
        View line = new View(this);
        line.setBackgroundColor(Miuix.LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Miuix.dp(this, 1)));
        lp.leftMargin = Miuix.dp(this, 64);
        line.setLayoutParams(lp);
        return line;
    }

    /** 彩色图标方块 + 名称/说明 + 右侧状态徽标。 */
    private LinearLayout checkRow(String glyph, int accent, String title, String subtitle,
                                  View trailing, View.OnClickListener listener) {
        LinearLayout row = Miuix.row(this);
        row.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 13),
                Miuix.dp(this, 16), Miuix.dp(this, 13));
        TextView icon = Miuix.text(this, glyph, 17, accent, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(Miuix.rounded((accent & 0x00FFFFFF) | 0x26000000, this, 10));
        int size = Miuix.dp(this, 36);
        icon.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        row.addView(icon);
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

    // ---------------- 跳转系统设置（逐级兜底） ----------------

    private Uri packageUri() {
        return Uri.parse("package:" + getPackageName());
    }

    private boolean tryStart(Intent intent) {
        try {
            startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void openAppDetails() {
        if (!tryStart(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri()))) {
            Toast.makeText(this, "打开系统设置失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= 31
                && tryStart(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        packageUri()))) {
            return;
        }
        openAppDetails();
    }

    private void openBatterySettings() {
        if (tryStart(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                packageUri()))) {
            return;
        }
        if (tryStart(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) {
            return;
        }
        openAppDetails();
    }

    private void openNotificationSettings() {
        if (Build.VERSION.SDK_INT >= 26) {
            Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            if (tryStart(intent)) return;
        }
        openAppDetails();
    }

    private void openAutoStartSettings() {
        // HyperOS 自启动管理页（不同版本组件名可能不同，逐个尝试）
        Intent component = new Intent();
        component.setComponent(new ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"));
        if (tryStart(component)) return;
        Intent action = new Intent("miui.intent.action.OP_AUTO_START");
        action.addCategory(Intent.CATEGORY_DEFAULT);
        if (tryStart(action)) return;
        openAppDetails();
    }

    private void showIrUnavailable() {
        AlertDialog dialog = Miuix.dialogBuilder(this)
                .setTitle("本机没有红外发射器")
                .setMessage("检测不到红外硬件，无法发射红外信号，遥控与定时任务都无法执行。"
                        + "请确认手机型号是否带红外功能。")
                .setPositiveButton("知道了", null)
                .create();
        dialog.show();
        Miuix.styleDialog(dialog, this);
    }
}
