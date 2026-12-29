package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.hardware.ConsumerIrManager;
import android.os.Bundle;
import android.os.VibratorManager;
import android.os.Vibrator;
import android.os.VibrationEffect;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.cherwin.miremotecontrol.Standalone.core.AcConfiguration;
import com.cherwin.miremotecontrol.Standalone.core.AcExtraFunction;
import com.cherwin.miremotecontrol.Standalone.core.AcModeDefinition;
import com.cherwin.miremotecontrol.Standalone.core.AcState;
import com.cherwin.miremotecontrol.Standalone.core.DeviceDefinition;
import com.cherwin.miremotecontrol.Standalone.core.FixedIrDecoder;
import com.cherwin.miremotecontrol.Standalone.core.KkAcLuaEncoder;
import com.cherwin.miremotecontrol.Standalone.core.RemoteCatalog;
import com.cherwin.miremotecontrol.Standalone.core.RemoteCommand;
import com.cherwin.miremotecontrol.Standalone.core.RemoteDefinition;
import com.cherwin.miremotecontrol.Standalone.core.RemoteSummary;
import com.cherwin.miremotecontrol.Standalone.data.ActionSpec;
import com.cherwin.miremotecontrol.Standalone.data.CatalogLoader;
import com.cherwin.miremotecontrol.Standalone.data.DeviceStore;
import com.cherwin.miremotecontrol.Standalone.data.Rule;
import com.cherwin.miremotecontrol.Standalone.data.ScheduleStore;
import com.cherwin.miremotecontrol.Standalone.data.StateStore;
import com.cherwin.miremotecontrol.Standalone.remote.RemoteClient;
import com.cherwin.miremotecontrol.Standalone.remote.RemoteStore;
import com.cherwin.miremotecontrol.Standalone.sched.Occurrences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 遥控页：固定码面板 / 空调状态型面板（主题与样式已合并，Miuix.getAcStyle 按
 * 新主题派生 A=flat / B=glass / C=gauge / D=warm，空调与电视等固定码设备共用）。
 * 统一顶栏（☰ 抽屉 / 设备名+类型·品牌 / ⚙ 设置）+ 随主题配色的定时卡片；
 * 左侧设备抽屉（☰ / 左边缘横滑打开），点设备直接在本页切换，长按重命名/删除。
 * 启动可直达本页（栈底），返回键走默认（回桌面），不 finish 回首页。
 * 局域网远程模式（入口带 remoteExecutorId + remoteDeviceJson）：面板仍按本机码库渲染，
 * 指令经 RemoteClient 发给执行端发射，本机不发红外、不读写本机状态/定时/抽屉。
 */
public class RemoteActivity extends Activity {
    private String deviceId;
    private DeviceStore.Device dev;
    private RemoteDefinition remote;
    private AcConfiguration acConfig;
    private AcState acState;
    private ConsumerIrManager ir;
    private LinearLayout box;
    private ScrollView pageScroll;
    private final Map<String, Boolean> reverse = new HashMap<>();
    private boolean moreOpen = false;
    private boolean digitsOpen = false;
    private boolean acMoreOpen = false;
    private Vibrator vibrator;
    private String uiSignature = "";
    private DrawerRootLayout rootLayout;
    private TextView headerTitle;
    private TextView headerSub;
    private TextView scheduleSub;
    private boolean emptyState = false;
    private boolean loadingState = false;
    private Throwable loadError;

    // 设备抽屉
    private FrameLayout drawerOverlay;
    private View drawerScrim;
    private LinearLayout drawerPanel;
    private LinearLayout drawerList;
    private boolean drawerOpen = false;
    private int drawerWidthPx = 0;

    // 局域网远程模式：控制端经 RemoteClient 把指令发给执行端，本机不发红外
    private boolean remoteMode = false;
    private RemoteStore.Executor executor;
    private String remoteExecutorName = "";
    private JSONObject initialAcStateJson;
    private boolean remoteConnected = true; // 入口刚拉过设备列表先按已连接，onResume 刷新校正
    private int remoteAcSeq = 0; // 空调指令序号：只用最新一条的回包校正，防快速操作被旧回包拉回
    private TextView remoteBannerTitle;
    private TextView remoteBannerSub;
    // 单线程串行发送：连续快速操作（如拖转盘）指令不乱序，状态刷新也排同一队列
    private final ExecutorService remoteExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "RemoteCmd");
        t.setDaemon(true);
        return t;
    });

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        uiSignature = uiSignature();
        // 远程模式入口：remoteExecutorId + remoteDeviceJson（执行端单个设备快照）
        String remoteExecutorId = getIntent().getStringExtra("remoteExecutorId");
        String remoteDeviceJson = getIntent().getStringExtra("remoteDeviceJson");
        remoteMode = remoteExecutorId != null && remoteDeviceJson != null;
        if (!remoteMode) {
            MainActivity.maybeSilentUpdateCheck(this); // 启动直达遥控页时静默检查更新（每进程一次）
        }
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (remoteMode) {
            RemoteClient.configure(RemoteStore.get(this));
            executor = RemoteStore.get(this).findExecutor(remoteExecutorId);
            if (executor == null || !parseRemoteDevice(remoteDeviceJson)) {
                toast("配对信息已失效");
                finish();
                return;
            }
            // 延迟优化：异步探测局域网是否已恢复（成功切回局域网记忆）、
            // 预热云端长连接，均不阻塞进页与第一颗按键。
            RemoteClient.probeLanAsync(executor);
            RemoteClient.prewarmCloud(executor);
        } else {
            deviceId = getIntent().getStringExtra("deviceId");
            dev = DeviceStore.get(this).find(deviceId);
        }
        ir = (ConsumerIrManager) getSystemService(Context.CONSUMER_IR_SERVICE);
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) vibrator = vm.getDefaultVibrator();
            } else {
                vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            }
        } catch (Throwable ignored) {}
        box = Miuix.vbox(this);
        pageScroll = Miuix.page(this, box);
        rootLayout = new DrawerRootLayout(this);
        rootLayout.addView(pageScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        buildDrawerOverlay();
        rootLayout.addView(drawerOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);
        if (remoteMode) {
            loadDevice(); // 远程设备不写 lastDeviceId、不进本机空状态
            return;
        }
        if (dev == null) {
            // 直达本页时可能是栈底：无设备显示空状态，有设备切到第一个，不直接退出
            List<DeviceStore.Device> all = DeviceStore.get(this).devices;
            if (all.isEmpty()) { renderEmpty(); return; }
            dev = all.get(0);
            deviceId = dev.id;
        }
        Miuix.setLastDeviceId(this, deviceId);
        loadDevice();
    }

    @Override protected void onResume() {
        super.onResume();
        // 从设置页回来可能换了主题/玻璃颜色/大字：变了才整页重渲染（不打断滚动位置）
        Miuix.applyTheme(this);
        String sig = uiSignature();
        boolean sigChanged = !sig.equals(uiSignature);
        uiSignature = sig;
        if (sigChanged) rebuildDrawerOverlay(); // 抽屉静态配色跟新主题
        if (syncDeviceAfterReturn()) return;
        if (sigChanged) {
            rerenderCurrent();
            if (remoteMode) refreshRemoteState(false);
            return;
        }
        // applyTheme 把状态栏刷回主题色；glass/gauge 需恢复其面板配色
        Pal p = currentPal();
        setChrome(p.statusBar, p.statusLightIcons);
        // 从定时页/添加设备回来：只刷新定时卡文案与顶栏名称，不整页重渲染
        refreshScheduleCard();
        refreshHeaderText();
        if (remoteMode) refreshRemoteState(false); // 异步校正状态，失败只更新横幅不刷 toast
    }

    /**
     * 从添加设备等页面返回时同步设备：空状态下已有设备（刚添加）切过去；
     * 当前设备已被别处删除则切剩余第一个/空状态。返回 true 表示已处理切换。
     */
    private boolean syncDeviceAfterReturn() {
        if (remoteMode) return false; // 远程设备不在本机列表，不做切本地设备逻辑
        List<DeviceStore.Device> all = DeviceStore.get(this).devices;
        if (emptyState) {
            if (all.isEmpty()) return false;
            DeviceStore.Device target = DeviceStore.get(this).find(Miuix.getLastDeviceId(this));
            switchDevice(target != null ? target : all.get(0));
            return true;
        }
        if (deviceId != null && DeviceStore.get(this).find(deviceId) == null) {
            if (all.isEmpty()) {
                deviceId = null;
                dev = null;
                remote = null;
                acConfig = null;
                acState = null;
                renderEmpty();
            } else {
                switchDevice(all.get(0));
            }
            return true;
        }
        if (deviceId != null) dev = DeviceStore.get(this).find(deviceId);
        return false;
    }

    private String uiSignature() {
        // 主题 / 玻璃色相·深度 / 大字任一变化，返回本页即整页重渲染（含抽屉配色）
        return Miuix.getTheme(this) + "|" + Miuix.getGlassHue(this) + "|" + Miuix.getGlassDepth(this)
                + "|" + Miuix.isLargeText(this) + "|" + Miuix.getAcStyle(this);
    }

    /** 按当前状态重渲染（主题/样式变化、重命名当前设备时用）。 */
    private void rerenderCurrent() {
        if (emptyState) { renderEmpty(); return; }
        if (loadingState) { renderLoading(); return; }
        if (loadError != null) { renderError(loadError); return; }
        if (remote != null && acConfig != null && acState != null) renderAc();
        else if (remote != null) renderFixed();
    }

    /** 当前面板配色：空调/固定码/加载/空状态统一按合并主题派生的样式取色。 */
    private Pal currentPal() {
        return acPal(Miuix.getAcStyle(this));
    }

    @Override public void onBackPressed() {
        if (drawerOpen) {
            closeDrawer(true);
            return;
        }
        // 默认行为：本页可能是栈底（启动直达），finish 后回桌面，不回已删除的首页
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        remoteExec.shutdownNow();
        super.onDestroy();
    }

    /** 读取当前设备码库并渲染对应面板（空调/固定码）；抽屉切换设备也走这里。 */
    private void loadDevice() {
        final String loadId = deviceId;
        final DeviceStore.Device loadDev = dev;
        renderLoading();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final RemoteDefinition rd = CatalogLoader.load(getApplicationContext(), loadDev);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!loadId.equals(deviceId)) return; // 已切到别的设备，丢弃旧结果
                            remote = rd;
                            acConfig = rd.getAcConfiguration();
                            if (acConfig != null) {
                                if (remoteMode) {
                                    // 远程：用入口快照/刷新校正过的状态，不读本机 StateStore
                                    AcState s = acStateFromJson(initialAcStateJson);
                                    acState = s != null ? s : acConfig.createInitialState();
                                } else {
                                    acState = StateStore.get(RemoteActivity.this).load(deviceId, acConfig);
                                }
                                renderAc();
                            } else {
                                renderFixed();
                            }
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (loadId.equals(deviceId)) renderError(t);
                        }
                    });
                }
            }
        }, "StandaloneRemote").start();
    }

    private void addHeader() {
        addHeader(currentPal());
    }

    /** 统一顶栏：左 ☰（抽屉，远程模式为 ‹ 返回） 中 设备名+「类型·品牌」 右 ⚙（设置）。 */
    private void addHeader(Pal p) {
        LinearLayout top = Miuix.row(this);
        top.addView(headerButton(p, remoteMode ? "‹" : "☰", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (remoteMode) finish();
                else openDrawer();
            }
        }));
        LinearLayout tb = Miuix.vbox(this);
        tb.setGravity(Gravity.CENTER);
        headerTitle = Miuix.text(this, "", 21, p.header, true);
        headerTitle.setGravity(Gravity.CENTER);
        headerTitle.setSingleLine(true);
        headerTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tb.addView(headerTitle, Miuix.lpMatch());
        headerSub = Miuix.text(this, "", 12, p.headerSub, false);
        headerSub.setGravity(Gravity.CENTER);
        headerSub.setSingleLine(true);
        headerSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        headerSub.setPadding(0, Miuix.dp(this, 4), 0, 0);
        tb.addView(headerSub, Miuix.lpMatch());
        LinearLayout.LayoutParams tbLp = Miuix.lpWeight();
        tbLp.leftMargin = Miuix.dp(this, 8);
        tbLp.rightMargin = Miuix.dp(this, 8);
        top.addView(tb, tbLp);
        top.addView(headerButton(p, "⚙", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(RemoteActivity.this, SettingsActivity.class));
            }
        }));
        box.addView(top, Miuix.lpMatch());
        refreshHeaderText();
    }

    private TextView headerButton(Pal p, String glyph, View.OnClickListener listener) {
        TextView b = Miuix.text(this, glyph, 19, p.header, false);
        b.setGravity(Gravity.CENTER);
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(p.btn);
        oval.setStroke(Miuix.dp(this, 1), p.btnStroke);
        b.setBackground(oval);
        b.setElevation(Miuix.dp(this, 1));
        int size = Miuix.dp(this, Miuix.isLargeText() ? 48 : 42);
        b.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        b.setOnClickListener(listener);
        return b;
    }

    private void refreshHeaderText() {
        if (headerTitle == null || headerSub == null) return;
        if (dev == null) {
            headerTitle.setText("时控红外遥控");
            headerSub.setText("TimeIR Remote");
            return;
        }
        headerTitle.setText(dev.name == null ? "" : dev.name);
        String brand = dev.brandName == null ? "" : dev.brandName.trim();
        String sub = deviceTypeName(dev.deviceType) + (brand.isEmpty() ? "" : " · " + brand);
        if (remoteMode) sub += " · 远程 · " + executorName();
        headerSub.setText(sub);
    }

    private void openSchedule() {
        Intent i = new Intent(RemoteActivity.this, ScheduleActivity.class);
        i.putExtra("deviceId", deviceId);
        startActivity(i);
    }

    // ---------------- 定时卡片（随主题配色，顶栏下） ----------------

    /** 定时卡/添加圆钮的主题渐变：flat 蓝 / warm 橙 / gauge 深底 / glass 半透明白。 */
    private int[] scheduleGradient(String style) {
        if ("B".equals(style)) return new int[]{withAlpha(Color.WHITE, 0x33), withAlpha(Color.WHITE, 0x26)};
        if ("C".equals(style)) return new int[]{0xFF12262B, 0xFF12262B};
        if ("D".equals(style)) return new int[]{0xFFF08A3C, 0xFFE86A2A};
        return new int[]{0xFF2F8FE8, 0xFF1F6FD0};
    }

    /** 定时卡描边：glass 白描边 / gauge 青边，flat/warm 渐变本身足够醒目不描边（0）。 */
    private int scheduleStroke(String style) {
        if ("B".equals(style)) return withAlpha(Color.WHITE, 0xB3);
        if ("C".equals(style)) return 0xFF22C3D6;
        return 0;
    }

    /** 定时卡文字/图标色：gauge 青字，其余白字（glass 半透明白底上亦白）。 */
    private int scheduleTextColor(String style) {
        return "C".equals(style) ? 0xFF22C3D6 : Color.WHITE;
    }

    /** ◷ 定时任务 / 下次 今天 23:00 关机 · 共 N 个 ›，点进定时页。配色随合并主题。
     *  远程模式此位置改为远程横幅卡（连接状态 + 点击重试/刷新）。 */
    private void addScheduleCard() {
        if (remoteMode) {
            addRemoteBannerCard();
            return;
        }
        remoteBannerTitle = null;
        remoteBannerSub = null;
        String style = Miuix.getAcStyle(this);
        int fg = scheduleTextColor(style);
        LinearLayout card = Miuix.row(this);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                scheduleGradient(style));
        bg.setCornerRadius(Miuix.dp(this, 20));
        int stroke = scheduleStroke(style);
        if (stroke != 0) bg.setStroke(Miuix.dp(this, 1), stroke);
        card.setBackground(bg);
        card.setElevation(Miuix.dp(this, "B".equals(style) ? 0 : ("C".equals(style) ? 1 : 3)));
        card.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 14), Miuix.dp(this, 14), Miuix.dp(this, 14));

        TextView clock = Miuix.text(this, "◷", 22, fg, false);
        clock.setGravity(Gravity.CENTER);
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(withAlpha(fg, "C".equals(style) ? 0x26 : 0x33));
        disc.setStroke(Miuix.dp(this, 1), withAlpha(fg, "C".equals(style) ? 0x80 : 0x59));
        clock.setBackground(disc);
        int discSize = Miuix.dp(this, Miuix.isLargeText() ? 50 : 44);
        card.addView(clock, new LinearLayout.LayoutParams(discSize, discSize));

        LinearLayout texts = Miuix.vbox(this);
        texts.addView(Miuix.text(this, "定时任务", 16, fg, true));
        scheduleSub = Miuix.text(this, "", 13, withAlpha(fg, 0xE6), false);
        scheduleSub.setSingleLine(true);
        scheduleSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        scheduleSub.setPadding(0, Miuix.dp(this, 5), 0, 0);
        texts.addView(scheduleSub);
        LinearLayout.LayoutParams textsLp = Miuix.lpWeight();
        textsLp.leftMargin = Miuix.dp(this, 14);
        card.addView(texts, textsLp);

        card.addView(Miuix.text(this, "›", 26, fg, false));
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSchedule(); }
        });
        box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 14));
        refreshScheduleCard();
    }

    /** 远程横幅卡（占定时卡位置）：远程遥控 · 执行端名 + 连接状态，点击重试/刷新状态。 */
    private void addRemoteBannerCard() {
        scheduleSub = null;
        String style = Miuix.getAcStyle(this);
        int fg = scheduleTextColor(style);
        LinearLayout card = Miuix.row(this);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                scheduleGradient(style));
        bg.setCornerRadius(Miuix.dp(this, 20));
        int stroke = scheduleStroke(style);
        if (stroke != 0) bg.setStroke(Miuix.dp(this, 1), stroke);
        card.setBackground(bg);
        card.setElevation(Miuix.dp(this, "B".equals(style) ? 0 : ("C".equals(style) ? 1 : 3)));
        card.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 14), Miuix.dp(this, 14), Miuix.dp(this, 14));

        TextView discText = Miuix.text(this, "远", 18, fg, true);
        discText.setGravity(Gravity.CENTER);
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(withAlpha(fg, "C".equals(style) ? 0x26 : 0x33));
        disc.setStroke(Miuix.dp(this, 1), withAlpha(fg, "C".equals(style) ? 0x80 : 0x59));
        discText.setBackground(disc);
        int discSize = Miuix.dp(this, Miuix.isLargeText() ? 50 : 44);
        card.addView(discText, new LinearLayout.LayoutParams(discSize, discSize));

        LinearLayout texts = Miuix.vbox(this);
        remoteBannerTitle = Miuix.text(this, "", 16, fg, true);
        remoteBannerTitle.setSingleLine(true);
        remoteBannerTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(remoteBannerTitle);
        remoteBannerSub = Miuix.text(this, "", 13, withAlpha(fg, 0xE6), false);
        remoteBannerSub.setSingleLine(true);
        remoteBannerSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        remoteBannerSub.setPadding(0, Miuix.dp(this, 5), 0, 0);
        texts.addView(remoteBannerSub);
        LinearLayout.LayoutParams textsLp = Miuix.lpWeight();
        textsLp.leftMargin = Miuix.dp(this, 14);
        card.addView(texts, textsLp);

        card.addView(Miuix.text(this, "↻", 22, fg, false));
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (remoteBannerSub != null) remoteBannerSub.setText("正在重试连接…");
                refreshRemoteState(true);
            }
        });
        box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 14));
        updateRemoteBanner();
    }

    private String remoteBannerStatusText() {
        if (!remoteConnected) return "已断开 · 点这里重试连接";
        String channel = RemoteClient.lastChannel(executor);
        return channel.isEmpty()
                ? "已连接 · 点这里刷新状态"
                : "已连接 · " + channel + "通道 · 点这里刷新状态";
    }

    private void updateRemoteBanner() {
        if (remoteBannerTitle != null) {
            remoteBannerTitle.setText("远程遥控 · " + executorName());
        }
        if (remoteBannerSub != null) remoteBannerSub.setText(remoteBannerStatusText());
    }

    private void setRemoteConnected(boolean connected) {
        remoteConnected = connected;
        updateRemoteBanner();
    }

    /** 重算定时卡副标题（onResume 从定时页返回时调用，不整页重渲染）。 */
    private void refreshScheduleCard() {
        if (remoteMode) {
            updateRemoteBanner();
            return;
        }
        if (scheduleSub == null || deviceId == null) return;
        scheduleSub.setText(scheduleSummary());
    }

    private String scheduleSummary() {
        List<Rule> rules = ScheduleStore.get(this).of(deviceId);
        if (rules.isEmpty()) return "还没有定时，点这里添加";
        int enabled = 0;
        long now = System.currentTimeMillis();
        long bestAt = -1L;
        Rule bestRule = null;
        for (Rule r : rules) {
            if (!r.enabled) continue;
            enabled++;
            long at = Occurrences.next(r, now);
            if (at > 0 && r.skipNext) at = Occurrences.next(r, at); // 跳过下一次后才是真正下次
            if (at > 0 && (bestAt < 0 || at < bestAt)) {
                bestAt = at;
                bestRule = r;
            }
        }
        if (bestRule == null) {
            return enabled == 0
                    ? "共 " + rules.size() + " 个 · 已停用，点这里查看"
                    : "共 " + enabled + " 个 · 暂无后续执行";
        }
        return "下次 " + fmtNext(bestAt) + " " + actionBrief(bestRule, bestAt, now)
                + " · 共 " + enabled + " 个";
    }

    /** 最近一次触发对应的动作简述（时间段规则按触发时刻区分开始/结束动作）。 */
    private String actionBrief(Rule r, long at, long now) {
        ActionSpec a = null;
        if (r.kind == Rule.KIND_WINDOW) {
            // 近期触发用 Occurrences 的 which 精确区分开始/结束（远期超出其窗口时按时刻推断）
            for (Occurrences.Occ occ : Occurrences.upcoming(r, now, at)) {
                if (occ.at == at) {
                    a = occ.which == 0 ? r.startAction : r.endAction;
                    break;
                }
            }
        }
        if (a == null && r.kind == Rule.KIND_WINDOW) {
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(at);
            int minute = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
            boolean isStart = minute == ((r.startMin % 1440) + 1440) % 1440;
            boolean isEnd = minute == ((r.endMin % 1440) + 1440) % 1440;
            if (isStart && !isEnd) a = r.startAction;
            else if (isEnd && !isStart) a = r.endAction;
            else a = r.endAction != null ? r.endAction : r.startAction;
        } else if (r.kind != Rule.KIND_WINDOW) {
            a = r.action;
        }
        if (a == null) return "执行";
        if (a.kind == ActionSpec.FIXED_KEY) return "按「" + commandLabelByKey(a.keyName) + "」";
        if (a.kind == ActionSpec.AC_KEEP_ON) return "开机";
        if (a.power == 1) return "关机";
        StringBuilder sb = new StringBuilder("开机");
        sb.append(" ").append(modeName(a.mode));
        if (a.temp > 0) sb.append(" ").append(a.temp).append("℃");
        return sb.toString();
    }

    private String commandLabelByKey(String key) {
        if (key == null || key.isEmpty()) return "按键";
        if (remote != null) {
            for (RemoteCommand c : remote.getCommands()) {
                if (key.equals(c.getKey())) return labelOf(c);
            }
        }
        return com.cherwin.miremotecontrol.Standalone.core.RemoteKeyLabels.labelFor(key);
    }

    /** 与 ScheduleActivity.fmtNext 一致：今天/明天/周X/MM-dd + HH:mm。 */
    private String fmtNext(long epoch) {
        Calendar target = Calendar.getInstance();
        target.setTimeInMillis(epoch);
        long today = Occurrences.startOfDay(System.currentTimeMillis());
        long diff = Math.round((Occurrences.startOfDay(epoch) - today) / 86400000.0);
        String day;
        if (diff == 0) day = "今天";
        else if (diff == 1) day = "明天";
        else if (diff > 1 && diff < 7) {
            String[] w = {"日", "一", "二", "三", "四", "五", "六"};
            day = "周" + w[target.get(Calendar.DAY_OF_WEEK) - 1];
        } else {
            day = String.format(java.util.Locale.US, "%02d-%02d", target.get(Calendar.MONTH) + 1,
                    target.get(Calendar.DAY_OF_MONTH));
        }
        return day + " " + String.format(java.util.Locale.US, "%02d:%02d",
                target.get(Calendar.HOUR_OF_DAY), target.get(Calendar.MINUTE));
    }

    /** 页面底色 + 状态栏/导航栏配色（glass 三色渐变 / gauge 深底 / flat·warm 主题底）。 */
    private void applyPagePal(Pal p) {
        if (p.gradient) {
            pageScroll.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    p.bgColors != null ? p.bgColors : new int[]{p.bgTop, p.bgBottom}));
        } else {
            pageScroll.setBackgroundColor(p.bgTop);
        }
        setChrome(p.statusBar, p.statusLightIcons);
    }

    private void setChrome(int color, boolean lightIcons) {
        Window w = getWindow();
        if (w == null) return;
        w.setStatusBarColor(color);
        w.setNavigationBarColor(color);
        View decor = w.getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (Build.VERSION.SDK_INT >= 23) {
            flags = lightIcons ? (flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                    : (flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            flags = lightIcons ? (flags | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
                    : (flags & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        decor.setSystemUiVisibility(flags);
    }

    private void renderLoading() {
        loadingState = true;
        loadError = null;
        emptyState = false;
        scheduleSub = null;
        remoteBannerTitle = null;
        remoteBannerSub = null;
        Pal p = currentPal();
        applyPagePal(p);
        box.removeAllViews();
        addHeader(p);
        if (remoteMode) addScheduleCard();
        box.addView(Miuix.text(this, "正在读取码库配置…", 14, p.sub, false),
                Miuix.withTop(this, Miuix.lpMatch(), 20));
    }

    private void renderError(Throwable t) {
        loadingState = false;
        loadError = t;
        emptyState = false;
        scheduleSub = null;
        remoteBannerTitle = null;
        remoteBannerSub = null;
        Pal p = currentPal();
        applyPagePal(p);
        box.removeAllViews();
        addHeader(p);
        if (remoteMode) addScheduleCard();
        box.addView(Miuix.text(this, "加载失败：" + t, 14, Miuix.RED, false),
                Miuix.withTop(this, Miuix.lpMatch(), 20));
    }

    /** 无设备空状态（删光设备 / 直达时无设备）：本页内显示，不依赖首页。配色随主题。 */
    private void renderEmpty() {
        emptyState = true;
        loadingState = false;
        loadError = null;
        scheduleSub = null;
        remoteBannerTitle = null;
        remoteBannerSub = null;
        String style = Miuix.getAcStyle(this);
        Pal p = acPal(style);
        applyPagePal(p);
        box.removeAllViews();
        addHeader(p);
        LinearLayout card = Miuix.vbox(this);
        card.setGravity(Gravity.CENTER);
        card.setBackground(Miuix.roundedStroke(p.card, this, 20, p.cardStroke, 1));
        card.setElevation(Miuix.dp(this, "B".equals(style) ? 0 : 1));
        card.setPadding(Miuix.dp(this, 20), Miuix.dp(this, 28), Miuix.dp(this, 20), Miuix.dp(this, 28));
        card.addView(Miuix.text(this, "还没有遥控器", 17, p.text, true));
        TextView sub = Miuix.text(this, "添加第一个设备后，这里就是它的遥控页面。", 13, p.sub, false);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, Miuix.dp(this, 8), 0, 0);
        card.addView(sub);
        TextView plus = Miuix.text(this, "＋", 28, scheduleTextColor(style), false);
        plus.setGravity(Gravity.CENTER);
        GradientDrawable disc = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                scheduleGradient(style));
        disc.setShape(GradientDrawable.OVAL);
        int stroke = scheduleStroke(style);
        if (stroke != 0) disc.setStroke(Miuix.dp(this, 1), stroke);
        plus.setBackground(disc);
        plus.setElevation(Miuix.dp(this, "B".equals(style) ? 0 : 3));
        int size = Miuix.dp(this, 58);
        LinearLayout.LayoutParams plusLp = new LinearLayout.LayoutParams(size, size);
        plusLp.topMargin = Miuix.dp(this, 20);
        card.addView(plus, plusLp);
        TextView label = Miuix.text(this, "添加设备", 14,
                "B".equals(style) ? Color.WHITE : p.activeText, true);
        label.setPadding(0, Miuix.dp(this, 10), 0, 0);
        card.addView(label);
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(RemoteActivity.this, AddDeviceActivity.class));
            }
        });
        box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 16));
        Miuix.appendPowerBy(box, this);
    }

    // ---------------- 空调面板（四样式共用状态/发送，只换渲染） ----------------

    /** 一个功能钮：圆形网格（A/B/C）与列表行（D）共用同一份定义。 */
    private static class FuncItem {
        String glyph;          // 字形图标（fanIcon 时忽略）
        boolean fanIcon;       // 风速用自绘三叶风扇
        String title;
        String value;          // 当前状态，如 自动/开/扫风，可为空
        boolean active;
        boolean enabled = true;
        Runnable action;
    }

    private static class AcFuncs {
        final List<FuncItem> main = new ArrayList<>();
        final List<AcExtraFunction> more = new ArrayList<>();
    }

    private void renderAc() {
        loadingState = false;
        loadError = null;
        emptyState = false;
        String style = Miuix.getAcStyle(this);
        Pal p = acPal(style);
        applyPagePal(p);
        box.removeAllViews();
        addHeader(p);
        addScheduleCard();
        if ("D".equals(style)) {
            renderAcBig(p);
        } else {
            renderAcDial(p, style);
        }
        AcModeDefinition modeDef = acConfig.mode(acState.getMode());
        TextView foot = Miuix.text(this, "模式：" + modeDef.getName()
                        + (modeDef.getTemperatures().isEmpty() ? "" : " · 温度 " + modeDef.getTemperatures().get(0)
                        + "~" + modeDef.getTemperatures().get(modeDef.getTemperatures().size() - 1) + "℃")
                        + " · 频率 " + remote.getFrequency() + "Hz",
                12, p.sub, false);
        foot.setGravity(Gravity.CENTER);
        box.addView(foot, Miuix.withTop(this, Miuix.lpMatch(), 16));
        Miuix.appendPowerBy(box, this);
    }

    /** A flat / B glass / C gauge：转盘 + 圆钮行 + 圆形功能钮网格。 */
    private void renderAcDial(Pal p, String style) {
        boolean powerOn = acState.getPower() == 0;
        List<Integer> temps = acConfig.mode(acState.getMode()).getTemperatures();
        int min = temps.isEmpty() ? 16 : temps.get(0);
        int max = temps.isEmpty() ? 30 : temps.get(temps.size() - 1);
        int temp = acState.getTemperature();

        float widthDp = getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density;
        int dialDp = (int) Math.max(260, Math.min(340, widthDp - 56));
        AcDialView dial = new AcDialView(this);
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(p.dialDisc);
        disc.setStroke(Miuix.dp(this, 1), p.dialDiscStroke);
        dial.setBackground(disc);
        dial.setElevation(Miuix.dp(this, "B".equals(style) ? 0 : 2));
        dial.setColors(p.arcStart, p.arcEnd, p.arcTrack, p.tick, p.dialNum,
                p.dialInner, p.dialInnerStroke, p.centerText, p.centerSub, p.knob);
        dial.setTemperatureRange(min, max, Math.max(min, Math.min(max, temp)), !temps.isEmpty());
        dial.setPowerOn(powerOn);
        String main = !powerOn ? "已关机" : (temp > 0 ? temp + "°" : modeName(acState.getMode()));
        String sub = powerOn
                ? (temp > 0 ? modeName(acState.getMode()) + " · 风速" + fanLabel(acState.getFanSpeed())
                             : "风速" + fanLabel(acState.getFanSpeed()))
                : modeName(acState.getMode()) + " · 点电源开机";
        dial.setCenterText(main, sub);
        dial.setOnTempPickListener(new AcDialView.OnTempPickListener() {
            @Override public void onTempPicked(int temperature) { setTemperature(temperature); }
        });
        LinearLayout dialRow = Miuix.row(this);
        dialRow.setGravity(Gravity.CENTER);
        dialRow.addView(dial, new LinearLayout.LayoutParams(Miuix.dp(this, dialDp), Miuix.dp(this, dialDp)));
        box.addView(dialRow, Miuix.withTop(this, Miuix.lpMatch(), 10));

        // − / 电源 / 模式 / ＋ 圆钮行
        LinearLayout controls = Miuix.row(this);
        controls.addView(circleControl(p, "−", 26, p.btn, p.btnStroke, p.btnText, "降温",
                new Runnable() { @Override public void run() { stepTemperature(-1); } }), Miuix.lpWeight());
        controls.addView(circleControl(p, "◉", 21,
                powerOn ? Miuix.RED : p.btn, powerOn ? Miuix.RED : p.btnStroke,
                powerOn ? Color.WHITE : p.sub, powerOn ? "关机" : "开机",
                new Runnable() { @Override public void run() { togglePower(); } }), Miuix.lpWeight());
        controls.addView(circleControl(p, modeName(acState.getMode()), 14, p.btn, p.btnStroke, p.btnText, "模式",
                new Runnable() { @Override public void run() { cycleMode(); } }), Miuix.lpWeight());
        controls.addView(circleControl(p, "＋", 22, p.btn, p.btnStroke, p.btnText, "升温",
                new Runnable() { @Override public void run() { stepTemperature(1); } }), Miuix.lpWeight());
        box.addView(controls, Miuix.withTop(this, Miuix.lpMatch(), 16));

        AcFuncs funcs = buildFuncItems();
        addFuncGrid(p, funcs.main);
        if (acMoreOpen && !funcs.more.isEmpty()) {
            LinearLayout card = funcCard(p);
            addExtraRows(card, p, funcs.more);
            box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 10));
        }
    }

    /** D warm 大数字卡片：大温度 + 滑动条 + 模式 chip 行 + 功能列表行（橙走主题字段）。 */
    private void renderAcBig(Pal p) {
        boolean powerOn = acState.getPower() == 0;
        List<Integer> temps = acConfig.mode(acState.getMode()).getTemperatures();
        int temp = acState.getTemperature();

        LinearLayout card = Miuix.vbox(this);
        card.setBackground(Miuix.roundedStroke(p.card, this, 24, p.cardStroke, 1));
        card.setPadding(Miuix.dp(this, 20), Miuix.dp(this, 18), Miuix.dp(this, 20), Miuix.dp(this, 18));
        LinearLayout topRow = Miuix.row(this);
        LinearLayout left = Miuix.vbox(this);
        final TextView big = new TextView(this);
        big.setText(temp > 0 ? temp + "°" : "--°");
        big.setTextSize(Miuix.isLargeText() ? 68 : 76);
        big.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        big.setTextColor(powerOn ? p.text : p.sub);
        big.setIncludeFontPadding(false);
        left.addView(big);
        TextView sub = Miuix.text(this, modeName(acState.getMode())
                + " · 风速" + fanLabel(acState.getFanSpeed())
                + " · 风向" + windLabel(acState.getWindDirection()), 13, p.sub, false);
        sub.setPadding(0, Miuix.dp(this, 8), 0, 0);
        left.addView(sub);
        topRow.addView(left, Miuix.lpWeight());
        LinearLayout right = Miuix.vbox(this);
        right.setGravity(Gravity.END);
        TextView powerChip = Miuix.text(this, powerOn ? "关机" : "开机", 14,
                powerOn ? Miuix.RED : p.onAccent, true);
        powerChip.setBackground(Miuix.rounded(powerOn ? withAlpha(Miuix.RED, 0x1F) : p.accent, this, 14));
        powerChip.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 9), Miuix.dp(this, 16), Miuix.dp(this, 9));
        powerChip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePower(); }
        });
        right.addView(powerChip);
        TextView stateText = Miuix.text(this, powerOn ? "已开机" : "已关机", 12, p.sub, false);
        stateText.setPadding(0, Miuix.dp(this, 8), Miuix.dp(this, 2), 0);
        right.addView(stateText);
        topRow.addView(right, Miuix.lpWrap());
        card.addView(topRow, Miuix.lpMatch());

        // 滑动条调温：拖动预览大数字，松手发送
        LinearLayout sliderRow = Miuix.row(this);
        sliderRow.addView(smallStep(p, "−", new Runnable() {
            @Override public void run() { stepTemperature(-1); }
        }));
        final SeekBar seek = new SeekBar(this);
        seek.setMax(Math.max(0, temps.size() - 1));
        int idx = temps.indexOf(temp);
        seek.setProgress(idx < 0 ? 0 : idx);
        GradientDrawable trackBg = Miuix.rounded(Miuix.TRACK_OFF, this, 3);
        trackBg.setSize(-1, Miuix.dp(this, 6));
        GradientDrawable trackFg = Miuix.rounded(p.accent, this, 3);
        trackFg.setSize(-1, Miuix.dp(this, 6));
        LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{
                trackBg, new ClipDrawable(trackFg, Gravity.START, ClipDrawable.HORIZONTAL)});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        seek.setProgressDrawable(layers);
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(Color.WHITE);
        thumb.setStroke(Miuix.dp(this, 2), p.accent);
        thumb.setSize(Miuix.dp(this, 24), Miuix.dp(this, 24));
        seek.setThumb(thumb);
        seek.setPadding(Miuix.dp(this, 12), Miuix.dp(this, 12), Miuix.dp(this, 12), Miuix.dp(this, 12));
        if (temps.isEmpty()) {
            seek.setEnabled(false);
            seek.setAlpha(0.35f);
        }
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && progress >= 0 && progress < temps.size()) {
                    big.setText(temps.get(progress) + "°");
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                int progress = sb.getProgress();
                if (progress < 0 || progress >= temps.size()) return;
                int picked = temps.get(progress);
                setTemperature(picked);
                // 发送失败时 applyAc 不重渲染，把预览数字恢复成实际状态
                if (acState.getTemperature() != picked) renderAc();
            }
        });
        LinearLayout.LayoutParams seekLp = Miuix.lpWeight();
        seekLp.leftMargin = Miuix.dp(this, 6);
        seekLp.rightMargin = Miuix.dp(this, 6);
        sliderRow.addView(seek, seekLp);
        sliderRow.addView(smallStep(p, "＋", new Runnable() {
            @Override public void run() { stepTemperature(1); }
        }));
        card.addView(sliderRow, Miuix.withTop(this, Miuix.lpMatch(), 14));
        box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 10));

        // 模式 chip 行：点选直达
        LinearLayout chips = Miuix.row(this);
        List<AcModeDefinition> modes = acConfig.getModes();
        for (int i = 0; i < modes.size(); i++) {
            final AcModeDefinition def = modes.get(i);
            boolean selected = def.getValue() == acState.getMode();
            TextView chip = Miuix.text(this, modeName(def.getValue()), 14,
                    selected ? p.onAccent : p.text, selected);
            chip.setGravity(Gravity.CENTER);
            chip.setBackground(selected ? Miuix.rounded(p.accent, this, 16)
                    : Miuix.roundedStroke(p.card, this, 16, p.cardStroke, 1));
            chip.setPadding(Miuix.dp(this, 4), Miuix.dp(this, 11), Miuix.dp(this, 4), Miuix.dp(this, 11));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchModeTo(def); }
            });
            LinearLayout.LayoutParams lp = Miuix.lpWeight();
            if (i > 0) lp.leftMargin = Miuix.dp(this, 8);
            chips.addView(chip, lp);
        }
        box.addView(chips, Miuix.withTop(this, Miuix.lpMatch(), 12));

        // 功能列表行
        AcFuncs funcs = buildFuncItems();
        LinearLayout listCard = funcCard(p);
        for (int i = 0; i < funcs.main.size(); i++) {
            if (i > 0) listCard.addView(divider(p));
            listCard.addView(listRow(p, funcs.main.get(i)));
        }
        if (acMoreOpen && !funcs.more.isEmpty()) {
            listCard.addView(divider(p));
            addExtraRows(listCard, p, funcs.more);
        }
        box.addView(listCard, Miuix.withTop(this, Miuix.lpMatch(), 12));
    }

    // ---- 功能钮定义（顺序：风速/上下扫风/左右扫风/屏显/强劲/定时/睡眠/更多） ----

    private AcFuncs buildFuncItems() {
        AcFuncs out = new AcFuncs();
        AcExtraFunction lrWind = null, display = null, turbo = null, sleep = null;
        for (AcExtraFunction f : acConfig.getExtraFunctions()) {
            if (!f.isAvailable(acState.getPower(), acState.getMode())) continue;
            String name = extraName(f);
            if (lrWind == null && "左右扫风".equals(name)) lrWind = f;
            else if (display == null && ("显示".equals(name) || "屏显".equals(name))) display = f;
            else if (turbo == null && "强劲".equals(name)) turbo = f;
            else if (sleep == null && "睡眠".equals(name)) sleep = f;
            else out.more.add(f);
        }

        FuncItem fan = new FuncItem();
        fan.fanIcon = true;
        fan.title = "风速";
        fan.value = fanLabel(acState.getFanSpeed());
        fan.active = acState.getFanSpeed() > 0;
        fan.enabled = !acConfig.mode(acState.getMode()).getFanSpeeds().isEmpty();
        fan.action = new Runnable() { @Override public void run() { cycleFan(); } };
        out.main.add(fan);

        FuncItem wind = new FuncItem();
        wind.glyph = "↕";
        wind.title = "上下扫风";
        wind.value = windLabel(acState.getWindDirection());
        wind.active = acState.getWindDirection() == 0;
        wind.enabled = acConfig.getWindDirections() != null && !acConfig.getWindDirections().isEmpty();
        wind.action = new Runnable() { @Override public void run() { cycleWind(); } };
        out.main.add(wind);

        if (lrWind != null) out.main.add(extraItem(lrWind, "↔", "左右扫风"));
        if (display != null) out.main.add(extraItem(display, "屏", "屏显"));
        if (turbo != null) out.main.add(extraItem(turbo, "强", "强劲"));

        FuncItem schedule = new FuncItem();
        schedule.glyph = "时";
        schedule.title = "定时";
        schedule.value = "";
        schedule.action = new Runnable() { @Override public void run() { openSchedule(); } };
        out.main.add(schedule);

        if (sleep != null) out.main.add(extraItem(sleep, "眠", "睡眠"));

        if (!out.more.isEmpty()) {
            FuncItem more = new FuncItem();
            more.glyph = "⋯";
            more.title = acMoreOpen ? "收起" : "更多";
            more.value = "";
            more.active = acMoreOpen;
            more.action = new Runnable() {
                @Override public void run() { acMoreOpen = !acMoreOpen; renderAc(); }
            };
            out.main.add(more);
        }
        return out;
    }

    private FuncItem extraItem(final AcExtraFunction f, String glyph, String title) {
        FuncItem item = new FuncItem();
        item.glyph = glyph;
        item.title = title;
        item.value = extraStateLabel(f);
        item.active = extraCurrent(f) != 0;
        item.action = new Runnable() { @Override public void run() { extraAction(f); } };
        return item;
    }

    private int extraCurrent(AcExtraFunction f) {
        return acState.getExtraStates().containsKey(f.getFunctionId())
                ? acState.getExtraStates().get(f.getFunctionId()) : f.getDefaultState();
    }

    private String extraStateLabel(AcExtraFunction f) {
        return (f.getStates() != null && f.getStates().size() <= 1)
                ? "切换" : extraLabel(f.getFunctionId(), extraCurrent(f));
    }

    // ---- 空调动作（与原面板完全一致的发送逻辑） ----

    private void togglePower() {
        applyAc(acState.withPower(acState.getPower() == 0 ? 1 : 0), 1);
    }

    private void cycleMode() {
        applyMode(acConfig.nextMode(acState.getMode()));
    }

    private void switchModeTo(AcModeDefinition next) {
        if (next.getValue() == acState.getMode()) return;
        applyMode(next);
    }

    private void applyMode(AcModeDefinition next) {
        int temp = acConfig.defaultTemperature(next);
        int fan = next.getFanSpeeds().isEmpty() ? -1
                : (next.getFanSpeeds().contains(acState.getFanSpeed()) ? acState.getFanSpeed()
                : next.getFanSpeeds().get(0));
        applyAc(acState.withMode(next.getValue(), temp, fan), 2);
    }

    private void cycleFan() {
        List<Integer> list = acConfig.mode(acState.getMode()).getFanSpeeds();
        if (list == null || list.isEmpty()) { toast("当前模式不支持风速调节"); return; }
        int next = AcConfiguration.nextValue(list, acState.getFanSpeed());
        applyAc(acState.withFanSpeed(next), 5);
    }

    private void cycleWind() {
        List<Integer> list = acConfig.getWindDirections();
        if (list == null || list.isEmpty()) { toast("该型号不支持风向调节"); return; }
        int next = AcConfiguration.nextValue(list, acState.getWindDirection());
        applyAc(acState.withWindDirection(next), next == 0 ? 6 : 7);
    }

    private void extraAction(final AcExtraFunction f) {
        if (f.getFunctionId() == 9 || f.getFunctionId() == 10) {
            pickTimerValue(f);
            return;
        }
        int next = AcConfiguration.nextValue(f.getStates(), extraCurrent(f));
        applyAc(acState.withExtraState(f.getFunctionId(), next), f.getFunctionId());
    }

    private void stepTemperature(int dir) {
        AcModeDefinition modeDef = acConfig.mode(acState.getMode());
        List<Integer> temps = modeDef.getTemperatures();
        if (temps == null || temps.isEmpty()) { toast("当前模式不支持温度调节"); return; }
        int cur = acState.getTemperature();
        int idx = temps.indexOf(cur);
        if (idx < 0) idx = 0;
        int nextIdx = Math.max(0, Math.min(temps.size() - 1, idx + dir));
        int selected = temps.get(nextIdx);
        if (selected == cur) { toast(dir < 0 ? "已是最低温度" : "已是最高温度"); return; }
        applyAc(acState.withTemperature(selected), selected > cur ? 3 : 4);
    }

    /** 转盘点按/滑动条松手直达温度（吸附到型号支持的最近档位）。 */
    private void setTemperature(int target) {
        List<Integer> temps = acConfig.mode(acState.getMode()).getTemperatures();
        if (temps == null || temps.isEmpty()) { toast("当前模式不支持温度调节"); return; }
        int selected = temps.get(0);
        for (int t : temps) {
            if (Math.abs(t - target) < Math.abs(selected - target)) selected = t;
        }
        int cur = acState.getTemperature();
        if (selected == cur) return;
        applyAc(acState.withTemperature(selected), selected > cur ? 3 : 4);
    }

    // ---- 空调小部件 ----

    /** 圆钮 + 下方小字标签（−/电源/模式/＋）。 */
    private LinearLayout circleControl(Pal p, String glyph, float glyphSp, int bg, int stroke,
                                       int glyphColor, String label, final Runnable action) {
        LinearLayout cell = Miuix.vbox(this);
        cell.setGravity(Gravity.CENTER);
        FrameLayout circle = new FrameLayout(this);
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(bg);
        oval.setStroke(Miuix.dp(this, 1), stroke);
        circle.setBackground(oval);
        circle.setElevation(Miuix.dp(this, 1));
        TextView g = Miuix.text(this, glyph, glyphSp, glyphColor, true);
        g.setGravity(Gravity.CENTER);
        circle.addView(g, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int size = Miuix.dp(this, Miuix.isLargeText() ? 62 : 56);
        cell.addView(circle, new LinearLayout.LayoutParams(size, size));
        TextView t = Miuix.text(this, label, 11.5f, p.sub, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Miuix.dp(this, 6), 0, 0);
        cell.addView(t);
        cell.setPadding(0, Miuix.dp(this, 2), 0, Miuix.dp(this, 2));
        cell.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        return cell;
    }

    private TextView smallStep(Pal p, String glyph, final Runnable action) {
        TextView tv = Miuix.text(this, glyph, 22, p.text, false);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(p.btn);
        oval.setStroke(Miuix.dp(this, 1), p.btnStroke);
        tv.setBackground(oval);
        int size = Miuix.dp(this, 42);
        tv.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        tv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        return tv;
    }

    /** 圆形功能钮网格（4 列）。 */
    private void addFuncGrid(Pal p, List<FuncItem> items) {
        for (int i = 0; i < items.size(); i += 4) {
            LinearLayout row = Miuix.row(this);
            row.setGravity(Gravity.TOP);
            for (int j = 0; j < 4; j++) {
                if (i + j < items.size()) {
                    row.addView(funcCell(p, items.get(i + j)), Miuix.lpWeight());
                } else {
                    row.addView(spacer(), Miuix.lpWeight());
                }
            }
            box.addView(row, Miuix.withTop(this, Miuix.lpMatch(), i == 0 ? 14 : 8));
        }
    }

    private LinearLayout funcCell(Pal p, final FuncItem item) {
        LinearLayout cell = Miuix.vbox(this);
        cell.setGravity(Gravity.CENTER);
        FrameLayout circle = new FrameLayout(this);
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(item.active ? p.activeBg : p.btn);
        oval.setStroke(Miuix.dp(this, 1), item.active ? p.accent : p.btnStroke);
        circle.setBackground(oval);
        int iconColor = item.active ? p.activeText : p.btnText;
        if (item.fanIcon) {
            FanIconView fan = new FanIconView(this, iconColor);
            int s = Miuix.dp(this, 27);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(s, s, Gravity.CENTER);
            circle.addView(fan, lp);
        } else {
            TextView g = Miuix.text(this, item.glyph, 19, iconColor, true);
            g.setGravity(Gravity.CENTER);
            circle.addView(g, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        int size = Miuix.dp(this, Miuix.isLargeText() ? 60 : 54);
        cell.addView(circle, new LinearLayout.LayoutParams(size, size));
        String label = item.value == null || item.value.isEmpty()
                ? item.title : item.title + "·" + item.value;
        TextView t = Miuix.text(this, label, 11.5f, p.text, false);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(2);
        t.setPadding(Miuix.dp(this, 2), Miuix.dp(this, 6), Miuix.dp(this, 2), 0);
        cell.addView(t);
        cell.setPadding(0, Miuix.dp(this, 2), 0, Miuix.dp(this, 2));
        if (!item.enabled) cell.setAlpha(0.4f);
        cell.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { item.action.run(); }
        });
        return cell;
    }

    private LinearLayout funcCard(Pal p) {
        LinearLayout card = Miuix.vbox(this);
        card.setBackground(Miuix.roundedStroke(p.card, this, 20, p.cardStroke, 1));
        card.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 6), Miuix.dp(this, 6), Miuix.dp(this, 6));
        return card;
    }

    private View divider(Pal p) {
        View v = new View(this);
        v.setBackgroundColor(p.cardStroke);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Miuix.dp(this, 0.7f)));
        lp.leftMargin = Miuix.dp(this, 62);
        lp.rightMargin = Miuix.dp(this, 8);
        v.setLayoutParams(lp);
        return v;
    }

    /** 功能列表行：图标圆 + 名称 + 当前状态 + ›。 */
    private LinearLayout listRow(Pal p, final FuncItem item) {
        LinearLayout row = Miuix.row(this);
        row.setPadding(Miuix.dp(this, 10), Miuix.dp(this, 10), Miuix.dp(this, 10), Miuix.dp(this, 10));
        FrameLayout circle = new FrameLayout(this);
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(item.active ? p.activeBg : p.btn);
        oval.setStroke(Miuix.dp(this, 1), item.active ? p.accent : p.btnStroke);
        circle.setBackground(oval);
        int iconColor = item.active ? p.activeText : p.btnText;
        if (item.fanIcon) {
            FanIconView fan = new FanIconView(this, iconColor);
            int s = Miuix.dp(this, 21);
            circle.addView(fan, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
        } else {
            TextView g = Miuix.text(this, item.glyph, 15, iconColor, true);
            g.setGravity(Gravity.CENTER);
            circle.addView(g, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        int size = Miuix.dp(this, 40);
        row.addView(circle, new LinearLayout.LayoutParams(size, size));
        TextView title = Miuix.text(this, item.title, 15, p.text, false);
        title.setPadding(Miuix.dp(this, 12), 0, 0, 0);
        row.addView(title, Miuix.lpWeight());
        if (item.value != null && !item.value.isEmpty()) {
            row.addView(Miuix.text(this, item.value, 13, item.active ? p.activeText : p.sub, false));
        }
        TextView arrow = Miuix.text(this, "›", 18, p.sub, false);
        arrow.setPadding(Miuix.dp(this, 8), 0, 0, Miuix.dp(this, 2));
        row.addView(arrow);
        if (!item.enabled) row.setAlpha(0.4f);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { item.action.run(); }
        });
        return row;
    }

    /** 「更多」展开：其余 extras 原列表（timer 类走 pickTimerValue，其余循环 nextValue）。 */
    private void addExtraRows(LinearLayout card, Pal p, List<AcExtraFunction> extras) {
        for (int i = 0; i < extras.size(); i++) {
            final AcExtraFunction f = extras.get(i);
            if (i > 0) card.addView(divider(p));
            FuncItem item = new FuncItem();
            String name = extraName(f);
            item.glyph = name.isEmpty() ? "•" : name.substring(0, 1);
            item.title = name;
            item.value = extraStateLabel(f);
            item.active = extraCurrent(f) != 0;
            item.action = new Runnable() { @Override public void run() { extraAction(f); } };
            card.addView(listRow(p, item));
        }
    }

    private void applyAc(AcState candidate, int functionId) {
        buzz();
        if (remoteMode) { applyAcRemote(candidate, functionId); return; }
        try {
            if (ir == null || !ir.hasIrEmitter()) throw new IllegalStateException("本机没有红外发射器");
            AcState normalized = acConfig.normalizeState(candidate, functionId);
            int[] pattern = KkAcLuaEncoder.encode(acConfig, normalized, functionId);
            android.util.Log.i("Standalone", "ac send fid=" + functionId + " len=" + pattern.length
                    + " p=" + normalized.getPower() + " m=" + normalized.getMode()
                    + " t=" + normalized.getTemperature() + " f=" + normalized.getFanSpeed()
                    + " ex12=" + normalized.getExtraStates().get(12)
                    + " ex131=" + normalized.getExtraStates().get(131));
            ir.transmit(remote.getFrequency(), pattern);
            acState = normalized;
            StateStore.get(this).save(deviceId, acState);
            renderAc();
        } catch (Throwable t) {
            toast("发送失败：" + t.getMessage());
        }
    }

    // ---------------- 固定码面板（电视等，四样式与空调 ac_style 联动） ----------------

    /**
     * A flat（圆钮+大圆方向盘，OK 走主题蓝）/ B glass（自定义渐变+毛玻璃圆钮）/
     * C gauge（永远深底青 OK）/ D warm 大卡片（方格按键+卡片方向区+音量/频道卡，OK 走主题橙）。
     * 按键分类/映射/展开/置灰/发送逻辑与原面板一致，只换渲染；缺失按键占位灰保持版式整齐。
     */
    private void renderFixed() {
        loadingState = false;
        loadError = null;
        emptyState = false;
        String style = Miuix.getAcStyle(this);
        Pal p = acPal(style);
        boolean big = "D".equals(style);
        applyPagePal(p);
        box.removeAllViews();
        addHeader(p);
        addScheduleCard();

        if (!remote.isSendable()) {
            LinearLayout info = Miuix.vbox(this);
            info.setBackground(Miuix.roundedStroke(p.card, this, 20, p.cardStroke, 1));
            info.setElevation(Miuix.dp(this, 1));
            int pad = Miuix.dp(this, 16);
            info.setPadding(pad, Miuix.dp(this, 14), pad, Miuix.dp(this, 14));
            info.addView(Miuix.text(this, "固定码遥控", 16, p.text, true));
            TextView meta = Miuix.text(this, "频率 " + remote.getFrequency() + " Hz · 按键 "
                    + remote.getCommands().size() + " 个", 12, p.sub, false);
            meta.setPadding(0, Miuix.dp(this, 6), 0, 0);
            info.addView(meta);
            box.addView(info, Miuix.withTop(this, Miuix.lpMatch(), 12));
            box.addView(Miuix.text(this, "⚠ 该型号暂不可发送：" + remote.getUnavailableReason(),
                    14, Miuix.RED, false), Miuix.withTop(this, Miuix.lpMatch(), 14));
            Miuix.appendPowerBy(box, this);
            return;
        }

        RemoteCommand cPower = null, cMute = null, cHome = null, cBack = null, cMenu = null;
        RemoteCommand cInput = null, cTvAv = null, cExit = null, cDisplay = null, cInfo = null;
        RemoteCommand cUp = null, cDown = null, cLeft = null, cRight = null, cOk = null;
        RemoteCommand cVolUp = null, cVolDown = null, cChUp = null, cChDown = null;
        List<RemoteCommand> digits = new ArrayList<>();
        List<RemoteCommand> commons = new ArrayList<>();
        List<RemoteCommand> more = new ArrayList<>();

        for (RemoteCommand cmd : remote.getCommands()) {
            String k = cmd.getKey() == null ? "" : cmd.getKey().toLowerCase(java.util.Locale.ROOT);
            String t = labelOf(cmd);
            String tk = t.toLowerCase(java.util.Locale.ROOT);
            if (!cmd.isEnabled()) { more.add(cmd); continue; }
            if (k.equals("power") || tk.equals("电源")) { if (cPower == null) cPower = cmd; else more.add(cmd); }
            else if (k.equals("mute") || tk.contains("静音")) { if (cMute == null) cMute = cmd; else more.add(cmd); }
            else if (k.equals("home") || tk.equals("主页")) { if (cHome == null) cHome = cmd; else more.add(cmd); }
            else if (k.equals("back") || tk.equals("返回")) { if (cBack == null) cBack = cmd; else more.add(cmd); }
            else if (k.equals("menu") || tk.equals("菜单")) { if (cMenu == null) cMenu = cmd; else more.add(cmd); }
            else if (k.equals("input") || tk.equals("信号源")) { if (cInput == null) cInput = cmd; else more.add(cmd); }
            else if (k.equals("tv_av") || tk.contains("电视/av")) { if (cTvAv == null) cTvAv = cmd; else more.add(cmd); }
            else if (k.equals("exit") || tk.equals("退出")) { if (cExit == null) cExit = cmd; else more.add(cmd); }
            else if (k.equals("info") || tk.equals("信息")) { if (cInfo == null) cInfo = cmd; else more.add(cmd); }
            else if (k.equals("display") || tk.equals("显示")) { if (cDisplay == null) cDisplay = cmd; else more.add(cmd); }
            else if (k.equals("up") || tk.equals("向上")) { if (cUp == null) cUp = cmd; else more.add(cmd); }
            else if (k.equals("down") || tk.equals("向下")) { if (cDown == null) cDown = cmd; else more.add(cmd); }
            else if (k.equals("left") || tk.equals("向左")) { if (cLeft == null) cLeft = cmd; else more.add(cmd); }
            else if (k.equals("right") || tk.equals("向右")) { if (cRight == null) cRight = cmd; else more.add(cmd); }
            else if (k.equals("ok") || tk.equals("确认") || tk.equals("确定")) { if (cOk == null) cOk = cmd; else more.add(cmd); }
            else if (k.equals("vol+") || tk.contains("音量增加") || tk.contains("音量+")) { if (cVolUp == null) cVolUp = cmd; else more.add(cmd); }
            else if (k.equals("vol-") || tk.contains("音量降低") || tk.contains("音量-")) { if (cVolDown == null) cVolDown = cmd; else more.add(cmd); }
            else if (k.equals("ch+") || tk.contains("频道增加") || tk.contains("频道+")) { if (cChUp == null) cChUp = cmd; else more.add(cmd); }
            else if (k.equals("ch-") || tk.contains("频道降低") || tk.contains("频道-")) { if (cChDown == null) cChDown = cmd; else more.add(cmd); }
            else if (isDigit(k, t)) digits.add(cmd);
            else if (isCommonKey(k, tk)) commons.add(cmd);
            else more.add(cmd);
        }
        // 槽位没用上的已捕获按键（电视/AV、退出、信息、显示）进「更多」，不丢失
        if (cInput != null && cTvAv != null) more.add(cTvAv);
        if (cMenu != null && cExit != null) more.add(cExit);
        if (cInfo != null) more.add(cInfo);
        if (cDisplay != null) more.add(cDisplay);

        // ===== 顶部圆钮/方格：电源 / 信号源 / 菜单 / 主页 =====
        LinearLayout row1 = Miuix.row(this);
        row1.setGravity(Gravity.TOP);
        addFixedKey(row1, p, big, cPower, "◉", "电源", Miuix.RED);
        addFixedKey(row1, p, big, cInput != null ? cInput : cTvAv, "↔",
                cInput != null ? "信号源" : (cTvAv != null ? "电视/AV" : "信号源"), p.btnText);
        addFixedKey(row1, p, big, cMenu != null ? cMenu : cExit, "☰",
                cMenu != null ? "菜单" : (cExit != null ? "退出" : "菜单"), p.btnText);
        addFixedKey(row1, p, big, cHome, "⌂", "主页", p.btnText);
        box.addView(row1, Miuix.withTop(this, Miuix.lpMatch(), 14));

        // ===== 中央大圆方向盘（OK 主色填充：A 主题蓝 / B 白 / C 青 / D 主题橙，均走 Pal） =====
        box.addView(dpad(p, big, cUp, cDown, cLeft, cRight, cOk),
                Miuix.withTop(this, Miuix.lpMatch(), 14));

        // ===== 音量 / 频道摇杆（D 为卡片） =====
        LinearLayout rockers = Miuix.row(this);
        rockers.setGravity(Gravity.TOP);
        rockers.addView(makeRocker(p, big, "VOL", "音量", cVolUp, cVolDown), Miuix.lpWeight());
        rockers.addView(makeRocker(p, big, "CH", "频道", cChUp, cChDown), leftMarginWeight(10));
        box.addView(rockers, Miuix.withTop(this, Miuix.lpMatch(), 14));

        // ===== 底部圆钮/方格：返回 / 静音 / 数字 / 更多 =====
        int otherCount = more.size() + commons.size();
        LinearLayout row2 = Miuix.row(this);
        row2.setGravity(Gravity.TOP);
        addFixedKey(row2, p, big, cBack, "↩", "返回", p.btnText);
        addFixedKey(row2, p, big, cMute, "✕", "静音", p.btnText);
        addFixedKeyAction(row2, p, big, "123", "数字", digitsOpen,
                digits.isEmpty() ? null : new View.OnClickListener() {
                    @Override public void onClick(View v) { digitsOpen = !digitsOpen; renderFixed(); }
                });
        addFixedKeyAction(row2, p, big, "⋯", moreOpen ? "收起" : "更多", moreOpen,
                otherCount == 0 ? null : new View.OnClickListener() {
                    @Override public void onClick(View v) { moreOpen = !moreOpen; renderFixed(); }
                });
        box.addView(row2, Miuix.withTop(this, Miuix.lpMatch(), 14));

        // 数字键面板
        if (digitsOpen && !digits.isEmpty()) {
            java.util.Collections.sort(digits, new java.util.Comparator<RemoteCommand>() {
                @Override public int compare(RemoteCommand a, RemoteCommand b) { return digitOf(a) - digitOf(b); }
            });
            box.addView(sectionLabel(p, "数字"), Miuix.withTop(this, Miuix.lpMatch(), 16));
            List<RemoteCommand> ordered = new ArrayList<>();
            for (int n = 1; n <= 9; n++) for (RemoteCommand c : digits) if (digitOf(c) == n) { ordered.add(c); break; }
            for (int i = 0; i < ordered.size(); i += 3) {
                LinearLayout row = Miuix.row(this);
                for (int j = 0; j < 3; j++) {
                    LinearLayout.LayoutParams lp = j == 0 ? Miuix.lpWeight() : leftMarginWeight(8);
                    if (i + j < ordered.size()) row.addView(makeKeyButton(p, ordered.get(i + j)), lp);
                    else row.addView(spacer(), lp);
                }
                box.addView(row, Miuix.withTop(this, Miuix.lpMatch(), 6));
            }
            RemoteCommand zero = null;
            for (RemoteCommand c : digits) if (digitOf(c) == 0) { zero = c; break; }
            if (zero != null) {
                LinearLayout row = Miuix.row(this);
                row.addView(spacer(), Miuix.lpWeight());
                row.addView(makeKeyButton(p, zero), leftMarginWeight(8));
                row.addView(spacer(), leftMarginWeight(8));
                box.addView(row, Miuix.withTop(this, Miuix.lpMatch(), 6));
            }
        }

        // 更多按键
        if (otherCount > 0 && moreOpen) {
            box.addView(sectionLabel(p, "更多按键 · " + otherCount),
                    Miuix.withTop(this, Miuix.lpMatch(), 16));
            List<RemoteCommand> all = new ArrayList<>();
            all.addAll(commons);
            all.addAll(more);
            java.util.Collections.sort(all, new java.util.Comparator<RemoteCommand>() {
                @Override public int compare(RemoteCommand a, RemoteCommand b) {
                    int ra = com.cherwin.miremotecontrol.Standalone.core.RemoteKeyLabels.sortRank(a.getKey());
                    int rb = com.cherwin.miremotecontrol.Standalone.core.RemoteKeyLabels.sortRank(b.getKey());
                    if (ra != rb) return Integer.compare(ra, rb);
                    return labelOf(a).compareToIgnoreCase(labelOf(b));
                }
            });
            addGrid(p, all, 3, 6);
        }

        TextView foot = Miuix.text(this, "频率 " + remote.getFrequency() + "Hz · 按键 "
                + remote.getCommands().size() + " 个", 12, p.sub, false);
        foot.setGravity(Gravity.CENTER);
        box.addView(foot, Miuix.withTop(this, Miuix.lpMatch(), 16));
        Miuix.appendPowerBy(box, this);
    }

    private TextView sectionLabel(Pal p, String text) {
        TextView t = Miuix.text(this, text, 13, p.sub, false);
        t.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 4), Miuix.dp(this, 6), Miuix.dp(this, 4));
        return t;
    }

    /** 固定码按键槽位：cmd 为空时置灰占位。 */
    private void addFixedKey(LinearLayout row, Pal p, boolean big, final RemoteCommand cmd,
                             String glyph, String label, int glyphColor) {
        addFixedKeyAction(row, p, big, glyph, label, false,
                cmd == null ? null : new View.OnClickListener() {
                    @Override public void onClick(View v) { sendCommand(cmd); }
                }, glyphColor);
    }

    private void addFixedKeyAction(LinearLayout row, Pal p, boolean big, String glyph, String label,
                                   boolean active, View.OnClickListener listener) {
        addFixedKeyAction(row, p, big, glyph, label, active, listener, p.btnText);
    }

    /** A/B/C 圆钮+下方标签；D 方格卡片（字形上、文字下）。 */
    private void addFixedKeyAction(LinearLayout row, Pal p, boolean big, String glyph, String label,
                                   boolean active, View.OnClickListener listener, int glyphColor) {
        LinearLayout cell = Miuix.vbox(this);
        cell.setGravity(Gravity.CENTER);
        int gColor = active ? p.activeText : glyphColor;
        TextView g = Miuix.text(this, glyph, glyph.length() > 1 ? 16 : (big ? 22 : 20), gColor, true);
        g.setGravity(Gravity.CENTER);
        TextView t = Miuix.text(this, label, big ? 13 : 12,
                active ? p.activeText : (glyphColor == Miuix.RED ? Miuix.RED : p.text), false);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (big) {
            cell.setBackground(Miuix.roundedStroke(active ? p.activeBg : p.card, this, 18,
                    active ? p.accent : p.cardStroke, 1));
            cell.setElevation(Miuix.dp(this, 1));
            cell.setPadding(Miuix.dp(this, 4), Miuix.dp(this, 14), Miuix.dp(this, 4), Miuix.dp(this, 14));
            cell.setMinimumHeight(Miuix.dp(this, Miuix.isLargeText() ? 86 : 78));
            cell.addView(g);
            t.setPadding(0, Miuix.dp(this, 7), 0, 0);
            cell.addView(t);
        } else {
            FrameLayout circle = new FrameLayout(this);
            GradientDrawable oval = new GradientDrawable();
            oval.setShape(GradientDrawable.OVAL);
            oval.setColor(active ? p.activeBg : p.btn);
            oval.setStroke(Miuix.dp(this, 1), active ? p.accent : p.btnStroke);
            circle.setBackground(oval);
            circle.setElevation(Miuix.dp(this, 1));
            circle.addView(g, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            int size = Miuix.dp(this, Miuix.isLargeText() ? 62 : 56);
            cell.addView(circle, new LinearLayout.LayoutParams(size, size));
            t.setPadding(Miuix.dp(this, 2), Miuix.dp(this, 7), Miuix.dp(this, 2), 0);
            cell.addView(t, Miuix.lpMatch());
        }
        cell.setPadding(cell.getPaddingLeft(), Math.max(cell.getPaddingTop(), Miuix.dp(this, 2)),
                cell.getPaddingRight(), Math.max(cell.getPaddingBottom(), Miuix.dp(this, 2)));
        if (listener != null) {
            cell.setOnClickListener(listener);
        } else {
            cell.setAlpha(0.35f);
        }
        LinearLayout.LayoutParams lp = Miuix.lpWeight();
        if (row.getChildCount() > 0) lp.leftMargin = Miuix.dp(this, big ? 10 : 8);
        row.addView(cell, lp);
    }

    /** 大圆方向盘；D 套一层卡片。缺失方向/OK 占位灰。 */
    private View dpad(Pal p, boolean big, RemoteCommand up, RemoteCommand down,
                      RemoteCommand left, RemoteCommand right, final RemoteCommand okCmd) {
        int discDp = big ? 232 : 248;
        FrameLayout pad = new FrameLayout(this);
        TextView disc = new TextView(this);
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(p.dialDisc);
        oval.setStroke(Miuix.dp(this, 1), p.dialDiscStroke);
        disc.setBackground(oval);
        disc.setElevation(Miuix.dp(this, "B".equals(Miuix.getAcStyle(this)) ? 0 : 2));
        pad.addView(disc, new FrameLayout.LayoutParams(
                Miuix.dp(this, discDp), Miuix.dp(this, discDp), Gravity.CENTER));
        pad.addView(padArrow(p, "↑", up), padLp(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 56));
        pad.addView(padArrow(p, "↓", down), padLp(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 56));
        pad.addView(padArrow(p, "←", left), padLp(Gravity.START | Gravity.CENTER_VERTICAL, 56));
        pad.addView(padArrow(p, "→", right), padLp(Gravity.END | Gravity.CENTER_VERTICAL, 56));
        TextView ok = new TextView(this);
        ok.setText("OK");
        ok.setTextSize(Miuix.isLargeText() ? 24 : 20);
        ok.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        ok.setTextColor(p.onAccent);
        ok.setGravity(Gravity.CENTER);
        GradientDrawable okBg = new GradientDrawable();
        okBg.setShape(GradientDrawable.OVAL);
        okBg.setColor(p.accent);
        okBg.setStroke(Miuix.dp(this, 1), p.accent);
        ok.setBackground(okBg);
        if (okCmd != null) {
            ok.setElevation(Miuix.dp(this, 3));
            ok.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { sendCommand(okCmd); }
            });
        } else {
            ok.setAlpha(0.35f);
        }
        int okDp = big ? 88 : 92;
        pad.addView(ok, new FrameLayout.LayoutParams(
                Miuix.dp(this, okDp), Miuix.dp(this, okDp), Gravity.CENTER));

        LinearLayout holder = Miuix.row(this);
        holder.setGravity(Gravity.CENTER);
        holder.addView(pad, new LinearLayout.LayoutParams(
                Miuix.dp(this, discDp), Miuix.dp(this, discDp)));
        if (!big) return holder;
        LinearLayout card = Miuix.vbox(this);
        card.setBackground(Miuix.roundedStroke(p.card, this, 24, p.cardStroke, 1));
        card.setElevation(Miuix.dp(this, 1));
        card.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 18), Miuix.dp(this, 16), Miuix.dp(this, 18));
        card.addView(holder, Miuix.lpMatch());
        return card;
    }

    private FrameLayout.LayoutParams padLp(int gravity, int sizeDp) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Miuix.dp(this, sizeDp), Miuix.dp(this, sizeDp), gravity);
        int m = Miuix.dp(this, 8);
        lp.setMargins(m, m, m, m);
        return lp;
    }

    private TextView padArrow(Pal p, String glyph, final RemoteCommand cmd) {
        TextView tv = new TextView(this);
        tv.setText(glyph);
        tv.setTextSize(Miuix.isLargeText() ? 26 : 22);
        tv.setTextColor(p.btnText);
        tv.setGravity(Gravity.CENTER);
        if (cmd != null) {
            tv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { sendCommand(cmd); }
            });
        } else {
            tv.setAlpha(0.25f);
        }
        return tv;
    }

    /** 音量/频道：A/B/C 横向 −/标签/+ 摇杆卡；D 标题在上、−/+ 方钮在下的大卡。 */
    private LinearLayout makeRocker(Pal p, boolean big, String label, String subLabel,
                                    RemoteCommand up, RemoteCommand down) {
        if (big) {
            LinearLayout card = Miuix.vbox(this);
            card.setBackground(Miuix.roundedStroke(p.card, this, 20, p.cardStroke, 1));
            card.setElevation(Miuix.dp(this, 1));
            card.setPadding(Miuix.dp(this, 12), Miuix.dp(this, 12), Miuix.dp(this, 12), Miuix.dp(this, 12));
            TextView title = Miuix.text(this, subLabel + " " + label, 15, p.text, true);
            title.setGravity(Gravity.CENTER);
            card.addView(title, Miuix.lpMatch());
            LinearLayout steps = Miuix.row(this);
            steps.addView(rockerStep(p, "−", down, true), Miuix.lpWeight());
            steps.addView(rockerStep(p, "＋", up, true), leftMarginWeight(10));
            card.addView(steps, Miuix.withTop(this, Miuix.lpMatch(), 10));
            if (up == null && down == null) card.setAlpha(0.45f);
            return card;
        }
        LinearLayout card = Miuix.row(this);
        card.setGravity(Gravity.CENTER);
        card.setBackground(Miuix.roundedStroke(p.card, this, 20, p.cardStroke, 1));
        card.setElevation(Miuix.dp(this, 1));
        card.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 10), Miuix.dp(this, 6), Miuix.dp(this, 10));
        card.addView(rockerStep(p, "−", down, false), Miuix.lpWeight());
        LinearLayout mid = Miuix.vbox(this);
        mid.setGravity(Gravity.CENTER);
        TextView name = Miuix.text(this, label, 15, p.text, true);
        name.setGravity(Gravity.CENTER);
        mid.addView(name);
        TextView sub = Miuix.text(this, subLabel, 11, p.sub, false);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, Miuix.dp(this, 3), 0, 0);
        mid.addView(sub);
        card.addView(mid, Miuix.lpWeight());
        card.addView(rockerStep(p, "＋", up, false), Miuix.lpWeight());
        if (up == null && down == null) card.setAlpha(0.45f);
        return card;
    }

    private TextView rockerStep(Pal p, String glyph, final RemoteCommand cmd, boolean big) {
        TextView tv = Miuix.text(this, glyph, 24, p.text, false);
        tv.setGravity(Gravity.CENTER);
        if (big) {
            tv.setBackground(Miuix.roundedStroke(p.btn, this, 16, p.btnStroke, 1));
            tv.setPadding(0, Miuix.dp(this, 10), 0, Miuix.dp(this, 10));
        } else {
            tv.setPadding(0, Miuix.dp(this, 8), 0, Miuix.dp(this, 8));
        }
        if (cmd != null) {
            tv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { sendCommand(cmd); }
            });
        } else {
            tv.setAlpha(0.3f);
        }
        return tv;
    }

    /** 数字/更多展开区的按键（配色随样式；不可用置灰不可点）。 */
    private TextView makeKeyButton(Pal p, final RemoteCommand cmd) {
        TextView b = Miuix.text(this, labelOf(cmd), 14, p.text, false);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setBackground(Miuix.roundedStroke(p.card, this, 16, p.cardStroke, 1));
        b.setElevation(Miuix.dp(this, 1));
        b.setMinimumHeight(Miuix.dp(this, Miuix.isLargeText() ? 54 : 48));
        b.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 13), Miuix.dp(this, 6), Miuix.dp(this, 13));
        if (!cmd.isEnabled()) {
            b.setAlpha(0.4f);
        } else {
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { sendCommand(cmd); }
            });
        }
        return b;
    }

    private void addGrid(Pal p, List<RemoteCommand> items, int cols, int topDp) {
        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = Miuix.row(this);
            for (int j = 0; j < cols; j++) {
                LinearLayout.LayoutParams lp = j == 0 ? Miuix.lpWeight() : leftMarginWeight(8);
                if (i + j < items.size()) row.addView(makeKeyButton(p, items.get(i + j)), lp);
                else row.addView(spacer(), lp);
            }
            box.addView(row, Miuix.withTop(this, Miuix.lpMatch(), topDp));
        }
    }

    private String labelOf(RemoteCommand cmd) {
        // 统一走 RemoteKeyLabels 全表；标题本身是中文时优先标题
        String t = cmd.getTitle() != null ? cmd.getTitle() : "";
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch >= 0x4e00 && ch <= 0x9fff) return t;
        }
        if (cmd.getKey() != null && !cmd.getKey().isEmpty()) {
            return com.cherwin.miremotecontrol.Standalone.core.RemoteKeyLabels.labelFor(cmd.getKey());
        }
        return t.isEmpty() ? "按键" : t;
    }

    private boolean isDigit(String k, String t) {
        if (t != null && t.matches("[0-9]")) return true;
        return k.matches("(num)?[0-9]");
    }

    private int digitOf(RemoteCommand c) {
        String t = labelOf(c);
        if (t != null && t.matches("[0-9]")) return Integer.parseInt(t);
        String k = c.getKey() == null ? "" : c.getKey().toLowerCase(java.util.Locale.ROOT);
        k = k.replace("num", "");
        try { return Integer.parseInt(k); } catch (Throwable e) { return 99; }
    }

    private boolean isCommonKey(String k, String tk) {
        return k.equals("home") || tk.equals("主页") || k.equals("back") || tk.equals("返回")
                || k.equals("menu") || tk.equals("菜单") || k.equals("input") || tk.contains("信号源")
                || k.equals("tv_av") || tk.contains("电视/av") || k.equals("exit") || tk.equals("退出")
                || k.equals("info") || tk.equals("信息") || k.equals("display") || tk.equals("显示");
    }

    private View spacer() {
        return new View(this);
    }

    private LinearLayout.LayoutParams leftMarginWeight(int dp) {
        LinearLayout.LayoutParams lp = Miuix.lpWeight();
        lp.leftMargin = Miuix.dp(this, dp);
        return lp;
    }

    private void sendCommand(RemoteCommand cmd) {
        buzz();
        if (remoteMode) { sendCommandRemote(cmd); return; }
        try {
            if (ir == null || !ir.hasIrEmitter()) throw new IllegalStateException("本机没有红外发射器");
            String code = cmd.getForwardCode();
            if (cmd.hasReverseCode()) {
                boolean rev = Boolean.TRUE.equals(reverse.get(cmd.getKey()));
                if (rev) code = cmd.getReverseCode();
                reverse.put(cmd.getKey(), !rev);
            }
            int[] pattern = FixedIrDecoder.decode(code);
            if (pattern == null || pattern.length == 0) throw new IllegalStateException("红外码解码失败");
            ir.transmit(remote.getFrequency(), pattern);
            toast((cmd.getTitle() == null ? cmd.getKey() : cmd.getTitle()) + " 已发送");
        } catch (Throwable t) {
            toast("发送失败：" + t.getMessage());
        }
    }

    // ---------------- 局域网远程模式 ----------------

    /** 解析入口 remoteDeviceJson 为 dev/deviceId/初始空调状态；失败返回 false。 */
    private boolean parseRemoteDevice(String json) {
        try {
            JSONObject o = new JSONObject(json);
            DeviceStore.Device d = new DeviceStore.Device();
            d.id = o.optString("id", "");
            if (d.id.isEmpty()) return false;
            d.name = o.optString("name", "");
            d.deviceType = o.optInt("deviceType", -1);
            d.brandId = o.optInt("brandId", -1);
            d.brandName = o.optString("brandName", "");
            d.modelId = o.optString("modelId", "");
            dev = d;
            deviceId = d.id;
            initialAcStateJson = o.optJSONObject("acState");
            remoteExecutorName = executor != null && executor.name != null ? executor.name : "";
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private String executorName() {
        if (remoteExecutorName != null && !remoteExecutorName.trim().isEmpty()) {
            return remoteExecutorName.trim();
        }
        if (executor != null && executor.name != null && !executor.name.trim().isEmpty()) {
            return executor.name.trim();
        }
        return "执行端";
    }

    private void enqueueRemote(Runnable r) {
        try {
            remoteExec.execute(r);
        } catch (Throwable ignored) {
            // 页面已销毁等情况下队列关闭，丢弃即可
        }
    }

    /** 远程空调：normalize 后乐观更新，串行发给执行端，成功用回包状态校正。 */
    private void applyAcRemote(AcState candidate, final int functionId) {
        if (executor == null) {
            setRemoteConnected(false);
            toast("远程发送失败：配对信息已失效");
            return;
        }
        final AcState normalized;
        try {
            normalized = acConfig.normalizeState(candidate, functionId);
        } catch (Throwable t) {
            toast("远程发送失败：" + remoteErrorText(t));
            return;
        }
        acState = normalized;
        renderAc();
        final JSONObject action = acActionJson(normalized);
        final RemoteStore.Executor e = executor;
        final String did = deviceId;
        final int seq = ++remoteAcSeq;
        enqueueRemote(() -> {
            try {
                final JSONObject r = RemoteClient.command(e, did, action, functionId);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    if (r != null && r.optBoolean("ok", false)) {
                        setRemoteConnected(true);
                        // 只有最新一条指令的回包才校正，避免快速连按被旧状态拉回
                        if (seq == remoteAcSeq) {
                            JSONObject st = r.optJSONObject("acState");
                            if (st != null) applyRemoteAcState(st);
                        }
                    } else {
                        setRemoteConnected(false);
                        if (seq == remoteAcSeq) toast("远程发送失败：" + remoteMessage(r));
                    }
                });
            } catch (final Throwable t) {
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    setRemoteConnected(false);
                    if (seq == remoteAcSeq) toast("远程发送失败：" + remoteErrorText(t));
                });
            }
        });
    }

    /** 远程固定码：只发 keyName，正/反码切换由执行端处理。 */
    private void sendCommandRemote(final RemoteCommand cmd) {
        if (executor == null) {
            setRemoteConnected(false);
            toast("远程发送失败：配对信息已失效");
            return;
        }
        ActionSpec a = new ActionSpec();
        a.kind = ActionSpec.FIXED_KEY;
        a.keyName = cmd.getKey() == null ? "" : cmd.getKey();
        final JSONObject action = a.toJson();
        final String label = cmd.getTitle() == null ? cmd.getKey() : cmd.getTitle();
        final RemoteStore.Executor e = executor;
        final String did = deviceId;
        enqueueRemote(() -> {
            try {
                final JSONObject r = RemoteClient.command(e, did, action, 0);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    if (r != null && r.optBoolean("ok", false)) {
                        setRemoteConnected(true);
                        toast(label + " 已发送（远程）");
                    } else {
                        setRemoteConnected(false);
                        toast("远程发送失败：" + remoteMessage(r));
                    }
                });
            } catch (final Throwable t) {
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    setRemoteConnected(false);
                    toast("远程发送失败：" + remoteErrorText(t));
                });
            }
        });
    }

    /**
     * 拉执行端设备列表校正连接状态与空调状态（与指令同一串行队列，不抢序）。
     * userRetry=true 为横幅点击重试，失败 toast；自动刷新失败只更新横幅。
     */
    private void refreshRemoteState(final boolean userRetry) {
        if (!remoteMode || executor == null) return;
        final RemoteStore.Executor e = executor;
        final String did = deviceId;
        final int seqAtStart = remoteAcSeq;
        enqueueRemote(() -> {
            try {
                final JSONObject r = RemoteClient.devices(e);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    if (r == null || !r.optBoolean("ok", false)) {
                        setRemoteConnected(false);
                        if (userRetry) toast("远程连接失败：" + remoteMessage(r));
                        return;
                    }
                    setRemoteConnected(true);
                    String name = r.optString("executorName", "");
                    if (!name.trim().isEmpty() && !name.trim().equals(remoteExecutorName)) {
                        remoteExecutorName = name.trim();
                        refreshHeaderText();
                        updateRemoteBanner();
                    }
                    JSONObject found = null;
                    JSONArray arr = r.optJSONArray("devices");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o != null && did != null && did.equals(o.optString("id", ""))) {
                                found = o;
                                break;
                            }
                        }
                    }
                    if (found == null) {
                        if (userRetry) toast("执行端已无此设备");
                        return;
                    }
                    JSONObject st = found.optJSONObject("acState");
                    // 刷新期间用户又操作过则不回滚乐观状态，等指令回包校正
                    if (st != null && seqAtStart == remoteAcSeq) applyRemoteAcState(st);
                });
            } catch (final Throwable t) {
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    setRemoteConnected(false);
                    if (userRetry) toast("远程连接失败：" + remoteErrorText(t));
                });
            }
        });
    }

    /** 用执行端状态校正本地面板：码库未加载完先存快照，加载时取用；不同才重渲染。 */
    private void applyRemoteAcState(JSONObject st) {
        if (st == null) return;
        initialAcStateJson = st;
        if (acConfig == null || acState == null) return;
        AcState s = acStateFromJson(st);
        if (s != null && !sameAcState(s, acState)) {
            acState = s;
            renderAc();
        }
    }

    /** acState JSON {power,mode,temp,fan,wind,extras} 转 AcState，缺省值取型号初始状态。 */
    private AcState acStateFromJson(JSONObject o) {
        if (o == null) return null;
        AcState base = acConfig != null ? acConfig.createInitialState() : null;
        Map<Integer, Integer> extras = new LinkedHashMap<>();
        if (base != null) extras.putAll(base.getExtraStates());
        JSONObject ex = o.optJSONObject("extras");
        if (ex != null) {
            Iterator<String> it = ex.keys();
            while (it.hasNext()) {
                String k = it.next();
                try {
                    extras.put(Integer.parseInt(k), ex.optInt(k, 0));
                } catch (Throwable ignored) {}
            }
        }
        return new AcState(
                o.optInt("power", base != null ? base.getPower() : 1),
                o.optInt("mode", base != null ? base.getMode() : 0),
                o.optInt("temp", base != null ? base.getTemperature() : 26),
                o.optInt("fan", base != null ? base.getFanSpeed() : 0),
                o.optInt("wind", base != null ? base.getWindDirection() : 0),
                extras);
    }

    private boolean sameAcState(AcState a, AcState b) {
        return a.getPower() == b.getPower()
                && a.getMode() == b.getMode()
                && a.getTemperature() == b.getTemperature()
                && a.getFanSpeed() == b.getFanSpeed()
                && a.getWindDirection() == b.getWindDirection()
                && a.getExtraStates().equals(b.getExtraStates());
    }

    /** 空调完整状态 action（kind=0），结构复用 ActionSpec.toJson()。 */
    private JSONObject acActionJson(AcState s) {
        ActionSpec a = new ActionSpec();
        a.kind = ActionSpec.AC_STATE;
        a.power = s.getPower();
        a.mode = s.getMode();
        a.temp = s.getTemperature();
        a.fan = s.getFanSpeed();
        a.wind = s.getWindDirection();
        JSONObject ex = new JSONObject();
        try {
            for (Map.Entry<Integer, Integer> en : s.getExtraStates().entrySet()) {
                ex.put(String.valueOf(en.getKey()), en.getValue().intValue());
            }
        } catch (Throwable ignored) {}
        a.extras = ex;
        return a.toJson();
    }

    private String remoteMessage(JSONObject r) {
        String m = r == null ? "" : r.optString("message", "");
        return m == null || m.trim().isEmpty() ? "执行端返回失败" : m.trim();
    }

    private String remoteErrorText(Throwable t) {
        String m = t == null ? null : t.getMessage();
        String base = m == null || m.trim().isEmpty() ? "连接失败" : m.trim();
        if (t instanceof RemoteClient.RemoteException) {
            int status = ((RemoteClient.RemoteException) t).status;
            if (status > 0 && !base.contains(String.valueOf(status))) {
                base += "（" + status + "）";
            }
        }
        return base;
    }

    // ---------------- 配色（合并主题：flat / glass / gauge / warm） ----------------

    /** 一套面板配色：顶栏、卡片、圆钮、转盘、状态栏。 */
    private static class Pal {
        int bgTop, bgBottom;
        int[] bgColors; // 非空时整页渐变用此数组（glass 自定义三色）
        boolean gradient;
        int header, headerSub, chipBg, chipText;
        int card, cardStroke, text, sub, accent, onAccent;
        int btn, btnStroke, btnText, activeBg, activeText;
        int dialDisc, dialDiscStroke, dialInner, dialInnerStroke;
        int arcStart, arcEnd, arcTrack, tick, dialNum, centerText, centerSub, knob;
        int statusBar;
        boolean statusLightIcons;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    /** 按模式取弧线渐变色（flat 转盘用，语义色）：制冷蓝、制热橙、送风绿、其余青蓝。 */
    private int[] modeArcColors() {
        int mode = acState == null ? 0 : acState.getMode();
        switch (mode) {
            case 1: return new int[]{0xFFF06414, 0xFFF59E0B};  // 制热橙
            case 3: return new int[]{0xFF16A34A, 0xFF4ADE80};  // 送风绿
            default: return new int[]{0xFF0EA5C9, 0xFF37C8E8}; // 制冷/自动/除湿蓝
        }
    }

    /** 主题配色（flat 蓝 / warm 橙已由 Miuix 主题字段决定，本页不另定色）。 */
    private Pal themePal() {
        Pal p = new Pal();
        p.gradient = Miuix.GRADIENT_BG;
        p.bgTop = Miuix.BG_TOP != 0 ? Miuix.BG_TOP : Miuix.BG;
        p.bgBottom = Miuix.BG_BOTTOM != 0 ? Miuix.BG_BOTTOM : Miuix.BG;
        p.header = Miuix.TEXT;
        p.headerSub = Miuix.SUB;
        p.chipBg = withAlpha(Miuix.BLUE, 0x1F);
        p.chipText = Miuix.BLUE;
        p.card = Miuix.CARD;
        p.cardStroke = Miuix.LINE;
        p.text = Miuix.TEXT;
        p.sub = Miuix.SUB;
        p.accent = Miuix.BLUE;
        p.onAccent = Miuix.ON_BLUE;
        p.btn = Miuix.CARD;
        p.btnStroke = Miuix.LINE;
        p.btnText = Miuix.TEXT;
        p.activeBg = withAlpha(Miuix.BLUE, 0x1F);
        p.activeText = Miuix.BLUE;
        p.dialDisc = Miuix.CARD;
        p.dialDiscStroke = Miuix.LINE;
        p.dialInner = Miuix.BG;
        p.dialInnerStroke = Miuix.LINE;
        int[] arc = modeArcColors();
        p.arcStart = arc[0];
        p.arcEnd = arc[1];
        p.arcTrack = Miuix.LINE;
        p.tick = withAlpha(Miuix.SUB, 0x8C);
        p.dialNum = Miuix.SUB;
        p.centerText = Miuix.TEXT;
        p.centerSub = Miuix.SUB;
        p.knob = Miuix.isDarkTheme() ? Miuix.CARD : Color.WHITE;
        p.statusBar = p.bgTop;
        p.statusLightIcons = !Miuix.isDarkTheme();
        return p;
    }

    /** 合并主题配色：A flat / D warm 走主题字段，B glass 自定义渐变，C gauge 永远深色。 */
    private Pal acPal(String style) {
        if ("B".equals(style)) return glassPal();
        if ("C".equals(style)) return darkGaugePal();
        return themePal();
    }

    /** 三色里最深的一色（glass 白底中心/白钮上的文字色，保证可读）。 */
    private static int darkestOf(int[] colors) {
        int best = colors[0];
        double bestLum = Double.MAX_VALUE;
        for (int c : colors) {
            double lum = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c);
            if (lum < bestLum) { bestLum = lum; best = c; }
        }
        return best;
    }

    /**
     * B 玻璃拟态：整页用用户自定义三色渐变（Miuix.glassGradientColors），
     * 不再按制热/外观强制改色；半透明白圆钮/转盘 + 白色弧 + 中心白色圆，
     * 中心与白钮文字用渐变最深色。
     */
    private Pal glassPal() {
        int[] g = Miuix.glassGradientColors(this);
        if (g == null || g.length < 3) g = new int[]{0xFF0EA5C9, 0xFF2563EB, 0xFF1D4ED8};
        int deep = darkestOf(g);
        Pal p = new Pal();
        p.gradient = true;
        p.bgColors = new int[]{g[0], g[1], g[2]};
        p.bgTop = g[0];
        p.bgBottom = g[2];
        p.header = Color.WHITE;
        p.headerSub = withAlpha(Color.WHITE, 0xB3);
        p.chipBg = withAlpha(Color.WHITE, 0x33);
        p.chipText = Color.WHITE;
        p.card = withAlpha(Color.WHITE, 0x26);
        p.cardStroke = withAlpha(Color.WHITE, 0x40);
        p.text = Color.WHITE;
        p.sub = withAlpha(Color.WHITE, 0xB3);
        p.accent = Color.WHITE;
        p.onAccent = deep;
        p.btn = withAlpha(Color.WHITE, 0x33);
        p.btnStroke = withAlpha(Color.WHITE, 0x59);
        p.btnText = Color.WHITE;
        p.activeBg = Color.WHITE;
        p.activeText = deep;
        p.dialDisc = withAlpha(Color.WHITE, 0x2E);
        p.dialDiscStroke = withAlpha(Color.WHITE, 0x40);
        p.dialInner = Color.WHITE;
        p.dialInnerStroke = Color.WHITE;
        p.arcStart = Color.WHITE;
        p.arcEnd = withAlpha(Color.WHITE, 0xD9);
        p.arcTrack = withAlpha(Color.WHITE, 0x40);
        p.tick = withAlpha(Color.WHITE, 0x8C);
        p.dialNum = withAlpha(Color.WHITE, 0xCC);
        p.centerText = deep;
        p.centerSub = withAlpha(deep, 0xB3);
        p.knob = Color.WHITE;
        p.statusBar = p.bgTop;
        p.statusLightIcons = false;
        return p;
    }

    /** C 深色仪表：永远深色（不随系统/外观反转），BG 0D1015 + 青 22C3D6 弧与刻度。 */
    private Pal darkGaugePal() {
        Pal p = new Pal();
        p.gradient = true;
        p.bgTop = 0xFF0D1015;
        p.bgBottom = 0xFF090C10;
        p.header = 0xFFE9EDF3;
        p.headerSub = 0xFF8FA3B0;
        p.chipBg = withAlpha(0xFF22C3D6, 0x26);
        p.chipText = 0xFF22C3D6;
        p.card = 0xFF141A22;
        p.cardStroke = 0xFF24313F;
        p.text = 0xFFE9EDF3;
        p.sub = 0xFF8FA3B0;
        p.accent = 0xFF22C3D6;
        p.onAccent = 0xFF062A30;
        p.btn = 0xFF161D27;
        p.btnStroke = 0xFF2A3A48;
        p.btnText = 0xFFE9EDF3;
        p.activeBg = withAlpha(0xFF22C3D6, 0x2E);
        p.activeText = 0xFF22C3D6;
        p.dialDisc = 0xFF11161D;
        p.dialDiscStroke = 0xFF22303C;
        p.dialInner = 0xFF0A0E13;
        p.dialInnerStroke = 0xFF22303C;
        p.arcStart = 0xFF22C3D6;
        p.arcEnd = 0xFF37E0C8;
        p.arcTrack = 0xFF1C2E38;
        p.tick = 0xFF2E6B78;
        p.dialNum = 0xFF7FB6C4;
        p.centerText = 0xFFF2F5F8;
        p.centerSub = 0xFF8FA3B0;
        p.knob = 0xFF0D1015;
        p.statusBar = p.bgTop;
        p.statusLightIcons = false;
        return p;
    }

    // ---------------- 设备抽屉 ----------------

    /** 主题变化后重建抽屉（静态配色跟主题），保持关闭状态。 */
    private void rebuildDrawerOverlay() {
        if (rootLayout == null) return;
        if (drawerOverlay != null) rootLayout.removeView(drawerOverlay);
        drawerOpen = false;
        buildDrawerOverlay();
        rootLayout.addView(drawerOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildDrawerOverlay() {
        drawerOverlay = new FrameLayout(this);
        drawerOverlay.setVisibility(View.GONE);
        drawerScrim = new View(this);
        drawerScrim.setBackgroundColor(0x73000000);
        drawerScrim.setAlpha(0f);
        drawerScrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeDrawer(true); }
        });
        drawerOverlay.addView(drawerScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int screenW = getResources().getDisplayMetrics().widthPixels;
        drawerWidthPx = Math.min(Miuix.dp(this, 300), (int) (screenW * 0.82f));
        String style = Miuix.getAcStyle(this);
        Pal p = acPal(style);
        drawerPanel = Miuix.vbox(this);
        if ("B".equals(style) && p.bgColors != null) {
            // glass：自定义渐变半透明底 + 白描边，与遥控页同色系
            int[] glassBg = new int[p.bgColors.length];
            for (int i = 0; i < glassBg.length; i++) glassBg[i] = withAlpha(p.bgColors[i], 0xE6);
            GradientDrawable panelBg = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM, glassBg);
            panelBg.setStroke(Miuix.dp(this, 1), withAlpha(Color.WHITE, 0x59));
            drawerPanel.setBackground(panelBg);
        } else {
            // gauge 深底 / flat·warm 主题卡片色，均走 Pal
            drawerPanel.setBackgroundColor(p.card);
        }
        drawerPanel.setElevation(Miuix.dp(this, 8));
        drawerPanel.setPadding(Miuix.dp(this, 18), Miuix.dp(this, 42),
                Miuix.dp(this, 18), Miuix.dp(this, 24));
        drawerPanel.addView(Miuix.text(this, "时控红外遥控", 20, p.text, true), Miuix.lpMatch());
        TextView headSub = Miuix.text(this, "TimeIR Remote", 12, p.sub, false);
        headSub.setPadding(0, Miuix.dp(this, 6), 0, 0);
        drawerPanel.addView(headSub, Miuix.lpMatch());

        ScrollView listScroll = new ScrollView(this);
        listScroll.setVerticalScrollBarEnabled(false);
        drawerList = Miuix.vbox(this);
        listScroll.addView(drawerList);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        listLp.topMargin = Miuix.dp(this, 12);
        drawerPanel.addView(listScroll, listLp);

        // 添加设备：抽屉下方中间，圆钮配色与定时卡同随主题（flat 蓝/warm 橙/glass 半透明/gauge 青边深底）
        LinearLayout addBox = Miuix.vbox(this);
        addBox.setGravity(Gravity.CENTER);
        addBox.setPadding(0, Miuix.dp(this, 16), 0, 0);
        TextView plus = Miuix.text(this, "＋", 28, scheduleTextColor(style), false);
        plus.setGravity(Gravity.CENTER);
        GradientDrawable disc = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                scheduleGradient(style));
        disc.setShape(GradientDrawable.OVAL);
        int discStroke = scheduleStroke(style);
        if (discStroke != 0) disc.setStroke(Miuix.dp(this, 1), discStroke);
        plus.setBackground(disc);
        plus.setElevation(Miuix.dp(this, "B".equals(style) ? 0 : 3));
        int plusSize = Miuix.dp(this, 58);
        addBox.addView(plus, new LinearLayout.LayoutParams(plusSize, plusSize));
        TextView addLabel = Miuix.text(this, "添加设备", 13,
                "B".equals(style) ? Color.WHITE : p.activeText, true);
        addLabel.setGravity(Gravity.CENTER);
        addLabel.setPadding(0, Miuix.dp(this, 9), 0, 0);
        addBox.addView(addLabel);
        addBox.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                closeDrawer(false);
                startActivity(new Intent(RemoteActivity.this, AddDeviceActivity.class));
            }
        });
        drawerPanel.addView(addBox, Miuix.lpMatch());
        Miuix.appendPowerBy(drawerPanel, this);

        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(
                drawerWidthPx, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START);
        drawerOverlay.addView(drawerPanel, panelLp);
        drawerPanel.setTranslationX(-drawerWidthPx);
    }

    private void rebuildDrawerList() {
        drawerList.removeAllViews();
        String style = Miuix.getAcStyle(this);
        Pal p = acPal(style);
        List<DeviceStore.Device> devices = new ArrayList<>(DeviceStore.get(this).devices);
        if (devices.isEmpty()) {
            drawerList.addView(Miuix.text(this, "暂无设备", 14, p.sub, false));
            return;
        }
        for (final DeviceStore.Device d : devices) {
            boolean current = d.id != null && d.id.equals(deviceId);
            LinearLayout row = Miuix.row(this);
            row.setPadding(Miuix.dp(this, 10), Miuix.dp(this, 10), Miuix.dp(this, 10), Miuix.dp(this, 10));
            if (current) {
                // glass 当前行半透明白（白字可读）；其余用 Pal 激活底（gauge 青/flat 蓝/warm 橙）
                row.setBackground(Miuix.rounded("B".equals(style)
                        ? withAlpha(Color.WHITE, 0x40) : p.activeBg, this, 16));
            }
            TextView icon = Miuix.text(this, typeGlyph(d.deviceType), 18, Color.WHITE, true);
            icon.setGravity(Gravity.CENTER);
            icon.setBackground(Miuix.rounded(Miuix.accentFor(d.deviceType), this, 23));
            int iconSize = Miuix.dp(this, Miuix.isLargeText() ? 50 : 46);
            row.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));
            LinearLayout texts = Miuix.vbox(this);
            TextView name = Miuix.text(this, d.name, 16, p.text, current);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(name);
            String brand = d.brandName == null ? "" : d.brandName.trim();
            TextView sub = Miuix.text(this, deviceTypeName(d.deviceType)
                    + (brand.isEmpty() ? "" : " · " + brand), 12, p.sub, false);
            sub.setPadding(0, Miuix.dp(this, 4), 0, 0);
            texts.addView(sub);
            LinearLayout.LayoutParams textsLp = Miuix.lpWeight();
            textsLp.leftMargin = Miuix.dp(this, 12);
            row.addView(texts, textsLp);
            if (current) {
                row.addView(Miuix.text(this, "✓", 16, "B".equals(style) ? Color.WHITE : p.activeText, true));
            }
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (d.id != null && d.id.equals(deviceId)) {
                        closeDrawer(true);
                    } else {
                        switchDevice(d);
                    }
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    showDeviceMenu(d);
                    return true;
                }
            });
            drawerList.addView(row, Miuix.withTop(this, Miuix.lpMatch(), 4));
        }
    }

    private static String typeGlyph(int t) {
        switch (t) {
            case 1: return "视";
            case 2: return "盒";
            case 3: return "冷";
            case 4: return "碟";
            case 6: return "风";
            case 8: return "放";
            case 10: return "投";
            case 11: return "星";
            case 12: return "盒";
            case 13: return "相";
            case 14: return "灯";
            case 15: return "净";
            case 16: return "热";
            default: return "遥";
        }
    }

    /** 抽屉点选设备：不回首页，直接在本页切换并重新加载面板。 */
    private void switchDevice(DeviceStore.Device d) {
        emptyState = false;
        deviceId = d.id;
        dev = d;
        Miuix.setLastDeviceId(this, deviceId);
        moreOpen = false;
        digitsOpen = false;
        acMoreOpen = false;
        reverse.clear();
        remote = null;
        acConfig = null;
        acState = null;
        closeDrawer(true);
        loadDevice();
    }

    // ---- 设备长按菜单（逻辑迁自 MainActivity.showDeviceMenu/showRenameDialog/confirmDelete） ----

    private void showDeviceMenu(final DeviceStore.Device d) {
        Miuix.list(this, d.name, new String[]{"重命名", "删除"}, new Miuix.IntCb() {
            @Override public void run(int index) {
                if (index == 0) showRenameDialog(d);
                else confirmDelete(d);
            }
        });
    }

    private void showRenameDialog(final DeviceStore.Device d) {
        final EditText input = new EditText(this);
        input.setText(d.name == null ? "" : d.name);
        input.setSelectAllOnFocus(true);
        input.setSingleLine(true);
        input.setTextColor(Miuix.TEXT);
        input.setHint("遥控器名称");
        input.setHintTextColor(Miuix.SUB);
        input.setBackground(Miuix.roundedStroke(Miuix.BG, this, 14, Miuix.LINE, 1));
        int pad = Miuix.dp(this, 14);
        input.setPadding(pad, Miuix.dp(this, 12), pad, Miuix.dp(this, 12));
        LinearLayout wrap = Miuix.vbox(this);
        wrap.setPadding(Miuix.dp(this, 20), Miuix.dp(this, 8), Miuix.dp(this, 20), 0);
        wrap.addView(input, Miuix.lpMatch());
        AlertDialog dialog = Miuix.dialogBuilder(this)
                .setTitle("重命名")
                .setView(wrap)
                .setPositiveButton("保存", (dd, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        toast("名称不能为空");
                        return;
                    }
                    d.name = name;
                    DeviceStore.get(this).save();
                    toast("已重命名");
                    rebuildDrawerList();
                    if (d.id != null && d.id.equals(deviceId)) refreshHeaderText();
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        Miuix.styleDialog(dialog, this);
    }

    private void confirmDelete(final DeviceStore.Device d) {
        AlertDialog dialog = Miuix.dialogBuilder(this)
                .setTitle("删除遥控器「" + d.name + "」？")
                .setMessage("将删除该设备及其当前状态。")
                .setPositiveButton("删除", (dd, w) -> {
                    boolean wasCurrent = d.id != null && d.id.equals(deviceId);
                    DeviceStore.get(this).remove(d.id);
                    Miuix.clearLastDeviceIf(this, d.id);
                    toast("已删除");
                    if (!wasCurrent) {
                        rebuildDrawerList();
                        return;
                    }
                    // 删的是当前设备：切到剩余第一个；删光则本页空状态（不依赖首页）
                    List<DeviceStore.Device> rest = DeviceStore.get(this).devices;
                    if (rest.isEmpty()) {
                        deviceId = null;
                        dev = null;
                        remote = null;
                        acConfig = null;
                        acState = null;
                        closeDrawer(true);
                        renderEmpty();
                    } else {
                        switchDevice(rest.get(0));
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        Miuix.styleDialog(dialog, this);
    }

    /** 设备类型名（与 MainActivity.deviceTypeName 一致，本页自带避免依赖首页）。 */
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

    private void openDrawer() {
        if (remoteMode) return; // 远程模式抽屉不可达（左按钮已改返回、手势已禁用）
        rebuildDrawerList();
        drawerOpen = true;
        drawerOverlay.setVisibility(View.VISIBLE);
        drawerPanel.animate().translationX(0f).setDuration(220).start();
        drawerScrim.animate().alpha(1f).setDuration(220).start();
    }

    private void closeDrawer(boolean animate) {
        drawerOpen = false;
        if (!animate) {
            drawerPanel.animate().cancel();
            drawerScrim.animate().cancel();
            drawerPanel.setTranslationX(-drawerWidthPx);
            drawerScrim.setAlpha(0f);
            drawerOverlay.setVisibility(View.GONE);
            return;
        }
        drawerPanel.animate().translationX(-drawerWidthPx).setDuration(200)
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        if (!drawerOpen) drawerOverlay.setVisibility(View.GONE);
                    }
                }).start();
        drawerScrim.animate().alpha(0f).setDuration(200).start();
    }

    private void setDrawerFraction(float fraction) {
        float f = Math.max(0f, Math.min(1f, fraction));
        if (f > 0f) drawerOverlay.setVisibility(View.VISIBLE);
        drawerPanel.setTranslationX(-drawerWidthPx * (1f - f));
        drawerScrim.setAlpha(f);
    }

    /**
     * 根布局：只拦截「左边缘起始的横滑」（打开抽屉）与抽屉打开时的左滑（关闭），
     * 其余触摸全部放行，不影响页面滚动与按钮。
     */
    private class DrawerRootLayout extends FrameLayout {
        private final int touchSlop;
        private float downX, downY;
        private boolean dragging = false;
        private float startFraction = 0f;

        DrawerRootLayout(Context c) {
            super(c);
            touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (remoteMode) return false; // 远程模式禁用左边缘横滑打开抽屉
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    dragging = false;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (dragging) return true;
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    boolean horizontal = Math.abs(dx) > Math.abs(dy) * 1.5f;
                    if (!drawerOpen && downX <= Miuix.dp(getContext(), 24)
                            && dx > touchSlop && horizontal) {
                        dragging = true;
                        startFraction = 0f;
                        rebuildDrawerList();
                        drawerOverlay.setVisibility(View.VISIBLE);
                        return true;
                    }
                    if (drawerOpen && dx < -touchSlop && horizontal) {
                        dragging = true;
                        startFraction = 1f;
                        return true;
                    }
                    return false;
                default:
                    return false;
            }
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!dragging) return super.onTouchEvent(event);
            float fraction = startFraction + (event.getX() - downX) / Math.max(1, drawerWidthPx);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    setDrawerFraction(fraction);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    if (fraction > 0.45f) openDrawer();
                    else closeDrawer(true);
                    return true;
                default:
                    return true;
            }
        }
    }

    // ---------------- 文案 ----------------

    private String modeName(int mode) {
        switch (mode) {
            case 0: return "制冷";
            case 1: return "制热";
            case 2: return "自动";
            case 3: return "送风";
            case 4: return "除湿";
            default: return "模式" + mode;
        }
    }

    private String fanLabel(int value) {
        switch (value) {
            case -1: case 0: return "自动";
            case 1: return "低风";
            case 2: return "中风";
            case 3: return "高风";
            case 4: return "超强";
            default: return "当前模式不可调";
        }
    }

    private String windLabel(int value) {
        return value == 0 ? "扫风" : "档位 " + value;
    }

    private void pickTimerValue(final AcExtraFunction f) {
        java.util.List<Integer> vals = f.getStates();
        if (vals == null || vals.isEmpty()) { toast("该型号不支持此定时"); return; }
        String[] items = new String[vals.size()];
        for (int i = 0; i < vals.size(); i++) {
            int v = vals.get(i);
            items[i] = v <= 0 ? "关闭定时" : ((v / 60) + " 小时"
                    + (v % 60 == 0 ? "" : (v % 60) + " 分")
                    + "（" + extraLabel(f.getFunctionId(), v) + "）");
        }
        Miuix.list(this, extraName(f), items, new Miuix.IntCb() {
            @Override public void run(int idx) {
                int val = vals.get(idx);
                applyAc(acState.withExtraState(f.getFunctionId(), val), f.getFunctionId());
            }
        });
    }

    private String extraName(AcExtraFunction f) {
        String n = f.getName() == null ? "" : f.getName().trim();
        switch (n) {
            case "Timer On": return "定时开";
            case "Timer Off": return "定时关";
            case "sleep": return "睡眠";
            case "Cleaning": return "清洁";
            case "Cleanse": return "自清洁";
            case "display": return "显示";
            case "ECO": return "节能";
            case "TURBO": return "强劲";
            case "Aux Heat": return "辅热";
            case "Dry": return "除湿";
            case "lr_wind_mode": return "左右扫风";
            case "Light": return "灯光";
            default: return n.isEmpty() ? ("功能" + f.getFunctionId()) : n;
        }
    }

    private String extraLabel(int functionId, int value) {
        if (value == 0) return "关";
        if (value == 1) return "开";
        if (functionId == 9 || functionId == 10) {
            return String.format(java.util.Locale.US, "%02d:%02d", value / 60, value % 60);
        }
        if (value >= 30 && value <= 1440 && value % 10 == 0) {
            return String.format(java.util.Locale.US, "%02d:%02d", value / 60, value % 60);
        }
        return "档" + value;
    }

    private void buzz() {
        try {
            if (vibrator == null || !vibrator.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createOneShot(28, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(28);
            }
        } catch (Throwable ignored) {}
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
