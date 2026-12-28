package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.cherwin.miremotecontrol.Standalone.data.DeviceStore;
import com.cherwin.miremotecontrol.Standalone.sched.AlarmScheduler;
import com.cherwin.miremotecontrol.Standalone.update.UpdateChecker;

/**
 * 时控红外遥控启动分发（v1.7.1 去首页）：不再有设备列表/网格首页。
 * 有设备直接进 RemoteActivity（上次用的设备优先，无记录/已删则第一个）并 finish 自身，
 * 返回键不会回到空首页；无设备才停留在本页显示空状态（添加设备 / 设置入口）。
 * 添加设备完成回本页（AddDevice/Match 带 stay_home + CLEAR_TOP）同样走分发：
 * stay_home 不再有意义，一律忽略，有设备就进遥控页。
 */
public class MainActivity extends Activity {
    /** 橙色只给添加（与暖橙主题主色同值；Miuix 无独立 ORANGE 字段）。 */
    private static final int ORANGE = 0xFFF06414;

    /** 启动静默检查更新：每进程只查一次。 */
    private static boolean silentUpdateChecked;

    private LinearLayout box;
    /** 已分发去遥控页，避免 onCreate/onResume/onNewIntent 重复跳转。 */
    private boolean dispatched;

    /**
     * 静默检查更新（每进程一次，有新版才弹窗）。
     * 本页有设备时立即 finish 分发，弹窗挂在本页会被 UpdateChecker 的
     * isFinishing 守卫丢弃，故有设备时不在这里查；空状态页停留时由本页触发，
     * 有设备时请 RemoteActivity 在 onCreate 里调一次本方法（守卫保证只查一次）。
     */
    public static void maybeSilentUpdateCheck(Activity activity) {
        if (activity == null || silentUpdateChecked
                || activity.isFinishing() || activity.isDestroyed()) return;
        silentUpdateChecked = true;
        UpdateChecker.check(activity, true);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        AlarmScheduler.scheduleNext(this);
        if (dispatchToRemoteIfHasDevice()) return;
        buildEmptyPage();
        maybeSilentUpdateCheck(this);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // 空状态页存活时添加设备完成以 CLEAR_TOP 回到本页：有设备立即分发。
        dispatchToRemoteIfHasDevice();
    }

    @Override protected void onResume() {
        super.onResume();
        if (dispatched) return;
        // 从添加设备返回（未走 CLEAR_TOP 时）/ 从设置返回：已有设备自动进遥控页。
        if (dispatchToRemoteIfHasDevice()) return;
        // 仍无设备：主题可能在设置页变了，重建空状态页。
        Miuix.applyTheme(this);
        buildEmptyPage();
    }

    /**
     * 有设备则进遥控页并 finish 自身，返回 true；无设备返回 false。
     * 目标设备：上次用的（Miuix.getLastDeviceId）仍存在则用它，否则第一个设备。
     */
    private boolean dispatchToRemoteIfHasDevice() {
        if (dispatched) return true;
        DeviceStore ds = DeviceStore.get(this);
        if (ds.devices.isEmpty()) return false;
        DeviceStore.Device target = ds.find(Miuix.getLastDeviceId(this));
        if (target == null) target = ds.devices.get(0);
        dispatched = true;
        Intent i = new Intent(this, RemoteActivity.class);
        i.putExtra("deviceId", target.id);
        startActivity(i);
        finish();
        return true;
    }

    /** 无设备空状态页：标题 + 还没有遥控器卡片 + 橙色添加大按钮 + 设置入口。 */
    private void buildEmptyPage() {
        box = Miuix.vbox(this);
        android.widget.ScrollView page = Miuix.page(this, box);
        page.setFillViewport(false);
        setContentView(page);
        renderEmpty();
    }

    private void renderEmpty() {
        box.removeAllViews();

        LinearLayout top = Miuix.row(this);
        LinearLayout tb = Miuix.vbox(this);
        tb.addView(Miuix.text(this, "时控红外遥控", 26, Miuix.TEXT, true));
        TextView sub = Miuix.text(this, "TimeIR Remote", 13, Miuix.SUB, false);
        sub.setPadding(0, Miuix.dp(this, 5), 0, 0);
        tb.addView(sub);
        top.addView(tb, Miuix.lpWeight());
        TextView gear = Miuix.text(this, "⚙", 20, Miuix.BLUE, false);
        gear.setGravity(Gravity.CENTER);
        gear.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 21, Miuix.LINE, 1));
        int gearSize = Miuix.dp(this, 42);
        gear.setLayoutParams(new LinearLayout.LayoutParams(gearSize, gearSize));
        gear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSettings(); }
        });
        top.addView(gear);
        box.addView(top, Miuix.lpMatch());

        LinearLayout card = Miuix.card(this);
        card.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 20, Miuix.LINE, 1));
        card.setElevation(Miuix.dp(this, 2));
        card.addView(Miuix.text(this, "还没有遥控器", 17, Miuix.TEXT, true));
        TextView desc = Miuix.text(this,
                "点下面「添加设备」，按 设备类型 → 品牌 → 型号 选型，或逐个匹配按键，即可使用。",
                13, Miuix.SUB, false);
        desc.setPadding(0, Miuix.dp(this, 7), 0, 0);
        card.addView(desc);
        box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 22));

        Button add = new Button(this);
        add.setText("＋ 添加设备");
        add.setAllCaps(false);
        add.setTextSize(Miuix.isLargeText() ? 19 : 16);
        add.setTextColor(Miuix.ON_BLUE);
        add.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        add.setBackground(Miuix.rounded(Miuix.BLUE, this, 16));
        int addH = Miuix.dp(this, Miuix.isLargeText() ? 62 : 56);
        add.setMinHeight(addH);
        add.setMinimumHeight(addH);
        add.setPadding(Miuix.dp(this, 18), Miuix.dp(this, 12),
                Miuix.dp(this, 18), Miuix.dp(this, 12));
        if (Build.VERSION.SDK_INT >= 21) add.setStateListAnimator(null);
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, AddDeviceActivity.class));
            }
        });
        box.addView(add, Miuix.withTop(this, Miuix.lpMatch(), 16));

        Button settings = Miuix.secondary(this, "⚙ 设置");
        settings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSettings(); }
        });
        box.addView(settings, Miuix.withTop(this, Miuix.lpMatch(), 10));

        TextView footer = Miuix.text(this, "内置码库 · 13 类设备 / 1675 品牌 / 7354 型号",
                12, Miuix.SUB, false);
        footer.setGravity(Gravity.CENTER);
        box.addView(footer, Miuix.withTop(this, Miuix.lpMatch(), 20));
        Miuix.appendPowerBy(box, this);
    }

    private void openSettings() {
        startActivity(new Intent(MainActivity.this, SettingsActivity.class));
    }

    /** 设备类型单字图标（RemoteActivity 抽屉有自己的副本，此处保留供复用）。 */
    static String typeGlyph(int t) {
        switch (t) {
            case 1: return "视";   // 电视
            case 2: return "盒";   // 机顶盒
            case 3: return "冷";   // 空调
            case 4: return "碟";   // DVD
            case 6: return "风";   // 风扇
            case 8: return "放";   // 功放
            case 10: return "投";  // 投影仪
            case 11: return "星";  // 卫星电视
            case 12: return "盒";  // 盒子
            case 13: return "相";  // 单反
            case 14: return "灯";  // 灯泡
            case 15: return "净";  // 空气净化器
            case 16: return "热";  // 热水器
            default: return "遥";
        }
    }

    /** 设备类型名（RemoteActivity 顶栏/抽屉在用，勿删）。 */
    static String deviceTypeName(int t) {
        switch (t) {
            case 1: return "电视";
            case 2: return "机顶盒";
            case 3: return "空调";
            case 4: return "DVD";
            case 6: return "风扇";
            case 8: return "功放";
            case 10: return "投影仪";
            case 11: return "卫星电视";
            case 12: return "盒子";
            case 13: return "单反";
            case 14: return "灯泡";
            case 15: return "空气净化器";
            case 16: return "热水器";
            default: return "设备" + t;
        }
    }
}
