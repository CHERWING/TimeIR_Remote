package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.cherwin.miremotecontrol.Standalone.remote.RemoteClient;
import com.cherwin.miremotecontrol.Standalone.remote.RemoteServer;
import com.cherwin.miremotecontrol.Standalone.remote.RemoteService;
import com.cherwin.miremotecontrol.Standalone.remote.RemoteStore;
import com.cherwin.miremotecontrol.Standalone.remote.WsClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 远程遥控入口页（局域网 + 云端双通道）：本机作为执行端（开关 / 本机地址 /
 * 云端 ID 与主备中继连接状态 / 配对码 / 已配对控制端 / 高级设置主备中继）+ 控制其他设备
 * （已配对执行端在线探测与通道徽标、展开设备列表进远程遥控页、
 * NSD 发现 / 手动 IP 配对 / 云端 ID 配对、定时任务只读查看）。
 * 纯程序化 UI，分组卡片 + 图标行 + 徽标与设置/权限页一致，颜色走 Miuix 字段跟五主题；
 * 所有网络调用（ping/pair/devices/schedules）都在子线程，回到 UI 线程刷新。
 * 无本机设备 / 无红外也能正常使用（纯控制端场景）。
 */
public class RemoteHubActivity extends Activity {
    private LinearLayout box;
    private ScrollView page;
    private boolean destroyed;

    /** 执行端在线状态：id -> 是否在线；无记录 = 探测中。 */
    private final Map<String, Boolean> online = new HashMap<>();
    /** 执行端当前成功通道：id -> 局域网/云端。 */
    private final Map<String, String> onlineChannel = new HashMap<>();
    /** 在线徽标控件引用，探测回来原地更新，避免整页重渲染打断输入。 */
    private final Map<String, TextView> onlineBadges = new HashMap<>();

    // 展开的执行端设备列表状态
    private String expandedId;
    private JSONArray expandedDevices;
    private boolean devicesLoading;
    private String devicesError;

    // 添加远程设备（NSD 发现 + 手动 IP）
    private boolean addExpanded;
    private boolean discovering;
    private String discoveryStatus = "";
    private TextView discoveryStatusView;
    private LinearLayout discoveredBox;
    private String manualIp = "";
    private String manualPort = "";
    private String cloudIdInput = "";
    private String cloudCodeInput = "";
    private final List<Found> found = new ArrayList<>();
    private final List<NsdServiceInfo> pendingResolve = new ArrayList<>();
    private boolean resolving;
    private NsdManager nsdManager;
    private NsdManager.DiscoveryListener discoveryListener;
    private WifiManager.MulticastLock multicastLock;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable discoveryTimeout;

    private static final String SERVICE_TYPE = "_timeir._tcp";
    private static final long DISCOVERY_TIMEOUT_MS = 12000;

    /** NSD 发现到的一个执行端。 */
    private static class Found {
        String serviceName;
        String name;
        String host;
        int port;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        RemoteClient.configure(store());
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        box = Miuix.vbox(this);
        page = Miuix.page(this, box);
        page.setFillViewport(false);
        setContentView(page);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        Miuix.applyTheme(this);
        // 执行端开关开着但服务被系统杀掉时自愈拉起
        try {
            if (store().isExecutorEnabled() && !RemoteService.isRunning()) {
                RemoteService.start(this);
            }
        } catch (Throwable ignored) {}
        renderPreservingScroll();
        probeAll();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        stopDiscovery();
        super.onDestroy();
    }

    private RemoteStore store() {
        return RemoteStore.get(this);
    }

    private boolean uiAlive() {
        return !destroyed && !isFinishing();
    }

    // ---------------- 渲染 ----------------

    private void render() {
        box.removeAllViews();
        onlineBadges.clear();
        discoveryStatusView = null;
        discoveredBox = null;

        box.addView(topBar(), Miuix.lpMatch());

        box.addView(Miuix.section(this, "本机作为执行端"),
                Miuix.withTop(this, Miuix.lpMatch(), 16));
        box.addView(executorCard(), Miuix.withTop(this, Miuix.lpMatch(), 6));
        TextView tip1 = noteText("执行端手机放在被控设备附近、中间无遮挡，背面朝上放置信号更稳；"
                + "局域网通道仅在可信 WiFi 内使用，云端通道走 wss 加密中继。");
        box.addView(tip1, Miuix.withTop(this, Miuix.lpMatch(), 10));

        box.addView(sectionHeader("控制其他设备", "刷新", new View.OnClickListener() {
            @Override public void onClick(View v) {
                renderPreservingScroll();
                probeAll();
                toast("正在探测在线状态…");
            }
        }), Miuix.withTop(this, Miuix.lpMatch(), 16));
        box.addView(controlCard(), Miuix.withTop(this, Miuix.lpMatch(), 6));
        TextView tip2 = noteText("记住上次成功通道直连：同一 WiFi 走局域网，"
                + "不在同一网络直走云端，不再逐个试错等待；"
                + "点执行端展开它的设备列表，点设备即可远程下发指令。");
        box.addView(tip2, Miuix.withTop(this, Miuix.lpMatch(), 10));

        Miuix.appendPowerBy(box, this);
    }

    private void renderPreservingScroll() {
        if (!uiAlive() || box == null) return;
        final int y = page == null ? 0 : page.getScrollY();
        render();
        if (page != null) {
            page.post(new Runnable() {
                @Override public void run() { page.setScrollY(y); }
            });
        }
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
        tb.addView(Miuix.text(this, "远程遥控", 24, Miuix.TEXT, true));
        TextView sub = Miuix.text(this, "局域网 / 云端双通道下发指令", 12, Miuix.SUB, false);
        sub.setPadding(0, Miuix.dp(this, 3), 0, 0);
        tb.addView(sub);
        top.addView(tb, Miuix.lpWeight());
        return top;
    }

    /** 分组标题行：左侧标题 + 右侧小操作 chip。 */
    private LinearLayout sectionHeader(String title, String action,
                                       View.OnClickListener listener) {
        LinearLayout row = Miuix.row(this);
        row.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 4),
                Miuix.dp(this, 2), Miuix.dp(this, 4));
        row.addView(Miuix.text(this, title, 13, Miuix.SUB, false), Miuix.lpWeight());
        if (action != null) {
            Button b = Miuix.chip(this, action, false);
            b.setOnClickListener(listener);
            row.addView(b);
        }
        return row;
    }

    private TextView noteText(String s) {
        TextView t = Miuix.text(this, s, 12, Miuix.SUB, false);
        t.setLineSpacing(0, 1.35f);
        t.setPadding(Miuix.dp(this, 12), 0, Miuix.dp(this, 12), 0);
        return t;
    }

    // ---------------- 本机作为执行端 ----------------

    private LinearLayout executorCard() {
        LinearLayout card = groupCard();
        final boolean enabled = store().isExecutorEnabled();
        boolean running = false;
        try { running = RemoteService.isRunning(); } catch (Throwable ignored) {}

        card.addView(switchRow("⇄", 0xFF0891B2, "开启远程服务",
                enabled
                        ? (running ? "运行中 · 局域网与云端均可配对连接"
                                   : "已开启但服务未运行，关闭再开启可重试")
                        : "开启后其他设备可经局域网/云端远程下发指令",
                enabled,
                new Miuix.SwitchCb() {
                    @Override public void onChanged(boolean checked) {
                        try {
                            store().setExecutorEnabled(checked);
                            if (checked) {
                                RemoteService.start(RemoteHubActivity.this);
                                toast("远程服务已开启");
                            } else {
                                RemoteService.stop(RemoteHubActivity.this);
                                toast("远程服务已关闭");
                            }
                        } catch (Throwable t) {
                            toast("操作失败，请重试");
                        }
                        renderPreservingScroll();
                    }
                }), Miuix.lpMatch());

        if (enabled) {
            card.addView(divider());
            String ip = null;
            try { ip = RemoteServer.localIp(); } catch (Throwable ignored) {}
            boolean hasIp = ip != null && !ip.trim().isEmpty();
            card.addView(iconRow("⌂", 0xFF2563EB, "本机地址",
                    hasIp ? ip.trim() + ":" + RemoteServer.PORT
                          : "未连接 WiFi，连接后其他设备才能找到本机",
                    hasIp ? badge("可连接", Miuix.GREEN)
                          : badge("未连接 WiFi", orange()),
                    null), Miuix.lpMatch());

            card.addView(divider());
            String name = store().executorName();
            if (name == null || name.trim().isEmpty()) name = Build.MODEL;
            card.addView(iconRow("✎", 0xFF7C3AED, "本机名称",
                    name + " · 其他设备配对时看到的名称",
                    chevron(),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) { showRenameDialog(); }
                    }), Miuix.lpMatch());

            card.addView(divider());
            card.addView(pairCodeBlock(), Miuix.lpMatch());

            card.addView(divider());
            boolean relayConfigured = store().hasRelay();
            String cloudState = relayConfigured
                    ? RemoteService.cloudStateText() : "未配置中继";
            String backupUrl = store().backupRelayUrl();
            String primaryUrl = store().primaryRelayUrl();
            String cloudSub = !relayConfigured
                    ? "未配置中继，云端通道未启动；点高级设置填写自建/Worker 中继地址"
                    : "主中继 " + (primaryUrl.isEmpty() ? "未配置"
                                    : primaryUrl + "（"
                                            + RemoteService.cloudPrimaryStateText() + "）")
                    + (backupUrl.isEmpty()
                            ? "\n备中继 未配置（高级设置可填 Worker/自建中继）"
                            : "\n备中继 " + backupUrl
                                    + "（" + RemoteService.cloudBackupStateText() + "）");
            card.addView(iconRow("☁", 0xFF0891B2, "云端通道（主备双连）",
                    cloudSub,
                    badge(cloudState, "已连接".equals(cloudState)
                            ? Miuix.GREEN : orange()),
                    null), Miuix.lpMatch());

            card.addView(divider());
            final String cloudId = store().executorId();
            Button copy = Miuix.chip(this, "复制", false);
            copy.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { copyCloudId(cloudId); }
            });
            card.addView(iconRow("⌘", 0xFF7C3AED, "云端 ID",
                    RemoteStore.formatCloudId(cloudId)
                            + " · 不在同一 WiFi 时用此 ID + 配对码添加",
                    copy,
                    new View.OnClickListener() {
                        @Override public void onClick(View v) { copyCloudId(cloudId); }
                    }), Miuix.lpMatch());
        }

        card.addView(divider());
        boolean backupActive = RemoteStore.RELAY_BACKUP.equals(store().activeRelay());
        card.addView(iconRow("⚙", 0xFF64748B, "高级设置",
                store().hasRelay()
                        ? "当前中继：" + (backupActive ? "备 " : "主 ") + store().relayUrl()
                                + " · 自动故障转移" + (store().autoFailover() ? "开" : "关")
                        : "未配置中继，点此填写自建/Worker 中继地址",
                chevron(),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showRelayDialog(); }
                }), Miuix.lpMatch());

        List<RemoteStore.Controller> controllers = safeControllers();
        if (enabled || !controllers.isEmpty()) {
            card.addView(divider());
            card.addView(subHeader("已配对控制端（" + controllers.size() + "）"),
                    Miuix.lpMatch());
            if (controllers.isEmpty()) {
                card.addView(emptyRow("暂无已配对控制端，在另一台设备上输入上方配对码即可配对"),
                        Miuix.lpMatch());
            } else {
                for (int i = 0; i < controllers.size(); i++) {
                    final RemoteStore.Controller c = controllers.get(i);
                    if (i > 0) card.addView(divider());
                    Button del = Miuix.chip(this, "删除", true);
                    del.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { confirmRemoveController(c); }
                    });
                    String cname = c.name == null || c.name.trim().isEmpty()
                            ? "未命名设备" : c.name;
                    card.addView(iconRow("▣", 0xFF64748B, cname,
                            "最近连接：" + fmtLastSeen(c.lastSeen), del, null),
                            Miuix.lpMatch());
                }
            }
        }
        return card;
    }

    /** 配对码大字块 + 刷新按钮。 */
    private LinearLayout pairCodeBlock() {
        LinearLayout block = Miuix.vbox(this);
        block.setGravity(Gravity.CENTER_HORIZONTAL);
        block.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 14),
                Miuix.dp(this, 16), Miuix.dp(this, 14));
        TextView label = Miuix.text(this, "配对码", 12, Miuix.SUB, false);
        label.setGravity(Gravity.CENTER);
        block.addView(label, Miuix.lpMatch());

        String code = null;
        try { code = store().pairCode(); } catch (Throwable ignored) {}
        if (code == null || code.trim().isEmpty()) code = "------";
        TextView big = Miuix.text(this, code.trim(), 34, Miuix.TEXT, true);
        big.setGravity(Gravity.CENTER);
        big.setTypeface(android.graphics.Typeface.MONOSPACE);
        if (Build.VERSION.SDK_INT >= 21) big.setLetterSpacing(0.35f);
        big.setPadding(Miuix.dp(this, 12), Miuix.dp(this, 6), 0, Miuix.dp(this, 4));
        block.addView(big, Miuix.lpMatch());

        TextView hint = Miuix.text(this, "在控制端添加本机时输入此配对码", 12, Miuix.SUB, false);
        hint.setGravity(Gravity.CENTER);
        block.addView(hint, Miuix.lpMatch());

        Button refresh = Miuix.chip(this, "刷新配对码", false);
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmRefreshPairCode(); }
        });
        LinearLayout.LayoutParams lp = Miuix.lpWrap();
        lp.topMargin = Miuix.dp(this, 10);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        block.addView(refresh, lp);
        return block;
    }

    private void confirmRefreshPairCode() {
        confirm("刷新配对码？",
                "刷新后旧配对码立即失效，新配对需使用新配对码；已配对的控制端不受影响。",
                "刷新", new Runnable() {
                    @Override public void run() {
                        try { store().refreshPairCode(); } catch (Throwable ignored) {}
                        toast("配对码已刷新");
                        renderPreservingScroll();
                    }
                });
    }

    private void confirmRemoveController(final RemoteStore.Controller c) {
        String name = c.name == null || c.name.trim().isEmpty() ? "该设备" : c.name;
        confirm("删除控制端？",
                "删除后「" + name + "」将无法再远程控制本机，需要重新配对才能恢复。",
                "删除", new Runnable() {
                    @Override public void run() {
                        try { store().removeController(c.token); } catch (Throwable ignored) {}
                        toast("已删除");
                        renderPreservingScroll();
                    }
                });
    }

    private void showRenameDialog() {
        final EditText input = dialogInput("本机名称", false);
        String cur = store().executorName();
        if (cur == null || cur.trim().isEmpty()) cur = Build.MODEL;
        input.setText(cur);
        input.setSelection(input.getText().length());
        LinearLayout wrap = dialogWrap(input);
        AlertDialog dialog = Miuix.dialogBuilder(this)
                .setTitle("本机名称")
                .setMessage("其他设备搜索、配对时看到的名称")
                .setView(wrap)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        String name = input.getText().toString().trim();
                        if (name.isEmpty()) {
                            toast("名称不能为空");
                            return;
                        }
                        try { store().setExecutorName(name); } catch (Throwable ignored) {}
                        toast(store().isExecutorEnabled()
                                ? "已保存，重启远程服务后对新配对生效" : "已保存");
                        renderPreservingScroll();
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        Miuix.styleDialog(dialog, this);
    }

    private void copyCloudId(String cloudId) {
        try {
            ClipboardManager cm = (ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("云端 ID",
                        RemoteStore.formatCloudId(cloudId)));
            }
            toast("云端 ID 已复制");
        } catch (Throwable t) {
            toast("复制失败");
        }
    }

    /**
     * 高级设置：主/备中继地址、当前使用中继（手动切换）、自动故障转移开关。
     * 执行端双连主备，控制端用当前选中；自动故障转移开时当前中继连接失败
     * 自动切另一中继。保存后执行端按新配置重连、控制端连接池随配置更新。
     */
    private void showRelayDialog() {
        final boolean[] useBackup = {
                RemoteStore.RELAY_BACKUP.equals(store().activeRelay())};
        final boolean[] autoFailover = {store().autoFailover()};

        LinearLayout wrap = Miuix.vbox(this);
        wrap.setPadding(Miuix.dp(this, 24), Miuix.dp(this, 8),
                Miuix.dp(this, 24), Miuix.dp(this, 4));

        TextView primaryLabel = Miuix.text(this, "主中继地址", 13, Miuix.TEXT, true);
        wrap.addView(primaryLabel, Miuix.lpMatch());
        final EditText primaryInput = styledInput(
                "如 wss://relay.example.com/ws", store().primaryRelayUrl());
        wrap.addView(primaryInput, Miuix.withTop(this, Miuix.lpMatch(), 6));
        TextView primaryHint = Miuix.text(this,
                "无默认中继：填自建/Worker 中继地址，留空不启用云端通道",
                12, Miuix.SUB, false);
        wrap.addView(primaryHint, Miuix.withTop(this, Miuix.lpMatch(), 4));

        TextView backupLabel = Miuix.text(this, "备中继地址（可选）", 13,
                Miuix.TEXT, true);
        wrap.addView(backupLabel, Miuix.withTop(this, Miuix.lpMatch(), 14));
        final EditText backupInput = styledInput(
                "如 wss://relay2.example.com/ws", store().backupRelayUrl());
        wrap.addView(backupInput, Miuix.withTop(this, Miuix.lpMatch(), 6));
        TextView backupHint = Miuix.text(this,
                "Worker/自建中继，留空不启用备中继；自建见仓库 server/README.md，"
                        + "Worker 部署见 server/cloudflare/README.md",
                12, Miuix.SUB, false);
        backupHint.setLineSpacing(0, 1.35f);
        wrap.addView(backupHint, Miuix.withTop(this, Miuix.lpMatch(), 4));

        TextView activeLabel = Miuix.text(this, "当前使用中继（控制端）", 13,
                Miuix.TEXT, true);
        wrap.addView(activeLabel, Miuix.withTop(this, Miuix.lpMatch(), 14));
        LinearLayout activeRow = Miuix.row(this);
        final TextView primaryBtn = relayToggleButton("主中继", !useBackup[0]);
        final TextView backupBtn = relayToggleButton("备中继", useBackup[0]);
        primaryBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                useBackup[0] = false;
                styleRelayToggle(primaryBtn, true);
                styleRelayToggle(backupBtn, false);
            }
        });
        backupBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                useBackup[0] = true;
                styleRelayToggle(primaryBtn, false);
                styleRelayToggle(backupBtn, true);
            }
        });
        activeRow.addView(primaryBtn, Miuix.lpWeight());
        LinearLayout.LayoutParams backupBtnLp = Miuix.lpWeight();
        backupBtnLp.leftMargin = Miuix.dp(this, 8);
        activeRow.addView(backupBtn, backupBtnLp);
        wrap.addView(activeRow, Miuix.withTop(this, Miuix.lpMatch(), 6));

        LinearLayout autoRow = Miuix.row(this);
        LinearLayout autoTexts = Miuix.vbox(this);
        autoTexts.addView(Miuix.text(this, "自动故障转移", 14, Miuix.TEXT, false));
        TextView autoSub = Miuix.text(this,
                "当前中继连不上时自动切另一中继（已发出的指令不重发）",
                12, Miuix.SUB, false);
        autoSub.setLineSpacing(0, 1.35f);
        autoSub.setPadding(0, Miuix.dp(this, 3), Miuix.dp(this, 8), 0);
        autoTexts.addView(autoSub);
        autoRow.addView(autoTexts, Miuix.lpWeight());
        final Miuix.SwitchView autoSwitch = new Miuix.SwitchView(this);
        autoSwitch.setChecked(autoFailover[0]);
        autoSwitch.setOnSwitchChanged(new Miuix.SwitchCb() {
            @Override public void onChanged(boolean checked) {
                autoFailover[0] = checked;
            }
        });
        autoRow.addView(autoSwitch);
        autoRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean next = !autoSwitch.isChecked();
                autoSwitch.setChecked(next);
                autoFailover[0] = next;
            }
        });
        wrap.addView(autoRow, Miuix.withTop(this, Miuix.lpMatch(), 16));

        TextView note = Miuix.text(this,
                "执行端同时连接主、备中继，控制端连任一即可；"
                        + "两台手机请填相同的主备地址。中继只转发，token 校验在执行端。",
                12, Miuix.SUB, false);
        note.setLineSpacing(0, 1.35f);
        wrap.addView(note, Miuix.withTop(this, Miuix.lpMatch(), 12));

        final AlertDialog dialog = Miuix.dialogBuilder(this)
                .setTitle("高级设置 · 主备中继")
                .setView(wrap)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override public void onShow(android.content.DialogInterface d) {
                // 校验不过不关弹窗，保留已输入内容
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener(new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                String primary = primaryInput.getText()
                                        .toString().trim();
                                String backup = backupInput.getText()
                                        .toString().trim();
                                if (!primary.isEmpty()
                                        && !WsClient.isValidUrl(primary)) {
                                    toast("主中继地址不正确，须以 ws:// 或 wss:// 开头");
                                    return;
                                }
                                if (!backup.isEmpty()
                                        && !WsClient.isValidUrl(backup)) {
                                    toast("备中继地址不正确，须以 ws:// 或 wss:// 开头");
                                    return;
                                }
                                if (useBackup[0] && backup.isEmpty()) {
                                    toast("备中继未填写，当前中继只能选主中继");
                                    return;
                                }
                                store().setPrimaryRelayUrl(primary);
                                store().setBackupRelayUrl(backup);
                                store().setActiveRelay(useBackup[0]
                                        ? RemoteStore.RELAY_BACKUP
                                        : RemoteStore.RELAY_PRIMARY);
                                store().setAutoFailover(autoFailover[0]);
                                RemoteClient.configure(store());
                                RemoteService.refreshCloud();
                                dialog.dismiss();
                                toast("中继设置已保存");
                                renderPreservingScroll();
                                probeAll();
                            }
                        });
            }
        });
        dialog.show();
        Miuix.styleDialog(dialog, this);
    }

    /** 当前中继二选一按钮（选中态跟五主题：主题色底纹 + 粗体）。 */
    private TextView relayToggleButton(String text, boolean selected) {
        TextView b = Miuix.text(this, text, 14, Miuix.TEXT, selected);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Miuix.dp(this, 12), Miuix.dp(this, 10),
                Miuix.dp(this, 12), Miuix.dp(this, 10));
        styleRelayToggle(b, selected);
        return b;
    }

    private void styleRelayToggle(TextView b, boolean selected) {
        b.setTypeface(selected
                ? android.graphics.Typeface.DEFAULT_BOLD
                : android.graphics.Typeface.DEFAULT);
        if (selected) {
            b.setTextColor(Miuix.BLUE);
            b.setBackground(Miuix.roundedStroke(
                    alphaOf(Miuix.BLUE, 0x26), this, 12, Miuix.BLUE, 1));
        } else {
            b.setTextColor(Miuix.SUB);
            b.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 12, Miuix.LINE, 1));
        }
    }

    private List<RemoteStore.Controller> safeControllers() {
        try {
            List<RemoteStore.Controller> list = store().controllers();
            return list == null ? new ArrayList<RemoteStore.Controller>() : list;
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    private List<RemoteStore.Executor> safeExecutors() {
        try {
            List<RemoteStore.Executor> list = store().executors();
            return list == null ? new ArrayList<RemoteStore.Executor>() : list;
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    // ---------------- 控制其他设备 ----------------

    private LinearLayout controlCard() {
        LinearLayout card = groupCard();
        List<RemoteStore.Executor> executors = safeExecutors();
        if (executors.isEmpty()) {
            card.addView(emptyRow("尚未配对远程设备，点下方「添加远程设备」搜索局域网设备，"
                            + "或用云端 ID 配对"),
                    Miuix.lpMatch());
        } else {
            for (int i = 0; i < executors.size(); i++) {
                final RemoteStore.Executor e = executors.get(i);
                if (i > 0) card.addView(divider());
                card.addView(executorRow(e), Miuix.lpMatch());
                if (e.id != null && e.id.equals(expandedId)) {
                    card.addView(expandedArea(e), Miuix.lpMatch());
                }
            }
        }

        card.addView(divider());
        card.addView(iconRow("＋", 0xFF16A34A, "添加远程设备",
                addExpanded ? "正在搜索局域网内的执行端…"
                        : "搜索局域网设备、手动 IP 或云端 ID 配对",
                Miuix.text(this, addExpanded ? "⌃" : "›", 20, Miuix.SUB, false),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { toggleAddSection(); }
                }), Miuix.lpMatch());
        if (addExpanded) {
            card.addView(addSection(), Miuix.lpMatch());
        }
        return card;
    }

    private LinearLayout executorRow(final RemoteStore.Executor e) {
        boolean expanded = e.id != null && e.id.equals(expandedId);
        LinearLayout row = Miuix.row(this);
        row.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 13),
                Miuix.dp(this, 16), Miuix.dp(this, 13));
        row.addView(iconSquare("⇄", 0xFF0891B2));
        LinearLayout left = Miuix.vbox(this);
        left.setPadding(Miuix.dp(this, 12), 0, Miuix.dp(this, 8), 0);
        String name = e.name == null || e.name.trim().isEmpty() ? "未命名设备" : e.name;
        left.addView(Miuix.text(this, name, 15, Miuix.TEXT, false));
        String addr = e.hasLan() ? e.host + ":" + e.port
                : "云端 " + RemoteStore.formatCloudId(e.cloudId);
        TextView sub = Miuix.text(this, e.channelKind() + " · " + addr
                + " · 最近连接 " + fmtLastSeen(e.lastSeen), 12, Miuix.SUB, false);
        sub.setPadding(0, Miuix.dp(this, 3), 0, 0);
        left.addView(sub);
        row.addView(left, Miuix.lpWeight());

        TextView badge = onlineBadge(e.id);
        if (e.id != null) onlineBadges.put(e.id, badge);
        row.addView(badge);

        Button del = Miuix.chip(this, "删除", true);
        LinearLayout.LayoutParams delLp = Miuix.lpWrap();
        delLp.leftMargin = Miuix.dp(this, 6);
        del.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmRemoveExecutor(e); }
        });
        row.addView(del, delLp);

        TextView arrow = Miuix.text(this, expanded ? "⌃" : "›", 20, Miuix.SUB, false);
        arrow.setPadding(Miuix.dp(this, 6), 0, 0, 0);
        row.addView(arrow);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (e.id != null && e.id.equals(expandedId)) {
                    expandedId = null;
                    expandedDevices = null;
                    devicesError = null;
                    devicesLoading = false;
                    renderPreservingScroll();
                } else {
                    expandedId = e.id;
                    expandedDevices = null;
                    devicesError = null;
                    renderPreservingScroll();
                    loadDevices(e);
                }
            }
        });
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                confirmRemoveExecutor(e);
                return true;
            }
        });
        return row;
    }

    private TextView onlineBadge(String executorId) {
        Boolean on = executorId == null ? null : online.get(executorId);
        if (on == null) return badge("探测中", Miuix.SUB);
        if (!on) return badge("离线", Miuix.SUB);
        String ch = executorId == null ? null : onlineChannel.get(executorId);
        return badge(ch == null || ch.isEmpty() ? "✓ 在线" : "✓ 在线·" + ch,
                Miuix.GREEN);
    }

    /** 展开区：设备列表 / 加载中 / 失败重试 + 定时任务入口。 */
    private LinearLayout expandedArea(final RemoteStore.Executor e) {
        LinearLayout area = Miuix.vbox(this);
        area.setPadding(Miuix.dp(this, 64), Miuix.dp(this, 2),
                Miuix.dp(this, 16), Miuix.dp(this, 12));

        if (devicesLoading) {
            area.addView(Miuix.text(this, "正在获取设备列表…", 13, Miuix.SUB, false),
                    Miuix.lpMatch());
        } else if (devicesError != null) {
            TextView err = Miuix.text(this, devicesError, 13, Miuix.RED, false);
            err.setLineSpacing(0, 1.35f);
            area.addView(err, Miuix.lpMatch());
            Button retry = Miuix.chip(this, "重试", false);
            retry.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { loadDevices(e); }
            });
            LinearLayout.LayoutParams lp = Miuix.lpWrap();
            lp.topMargin = Miuix.dp(this, 8);
            area.addView(retry, lp);
        } else if (expandedDevices == null || expandedDevices.length() == 0) {
            area.addView(Miuix.text(this, "执行端暂无设备，请先在执行端添加遥控器",
                    13, Miuix.SUB, false), Miuix.lpMatch());
        } else {
            for (int i = 0; i < expandedDevices.length(); i++) {
                JSONObject dev = expandedDevices.optJSONObject(i);
                if (dev == null) continue;
                if (i > 0) area.addView(dividerIn(0));
                area.addView(deviceRow(e, dev), Miuix.lpMatch());
            }
        }

        LinearLayout actions = Miuix.row(this);
        Button schedules = Miuix.chip(this, "查看定时任务", false);
        schedules.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSchedules(e); }
        });
        actions.addView(schedules);
        Button refresh = Miuix.chip(this, "刷新设备", false);
        LinearLayout.LayoutParams rlp = Miuix.lpWrap();
        rlp.leftMargin = Miuix.dp(this, 8);
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loadDevices(e); }
        });
        actions.addView(refresh, rlp);
        area.addView(actions, Miuix.withTop(this, Miuix.lpMatch(), 10));
        return area;
    }

    private LinearLayout deviceRow(final RemoteStore.Executor e, final JSONObject dev) {
        int type = dev.optInt("deviceType", 0);
        LinearLayout row = Miuix.row(this);
        row.setPadding(0, Miuix.dp(this, 10), 0, Miuix.dp(this, 10));
        row.addView(iconSquare(MainActivity.typeGlyph(type), Miuix.accentFor(type)));
        LinearLayout left = Miuix.vbox(this);
        left.setPadding(Miuix.dp(this, 12), 0, Miuix.dp(this, 8), 0);
        String name = dev.optString("name", "");
        if (name.trim().isEmpty()) name = MainActivity.deviceTypeName(type);
        left.addView(Miuix.text(this, name, 15, Miuix.TEXT, false));
        String sub = deviceSubtitle(dev, type);
        if (!sub.isEmpty()) {
            TextView subView = Miuix.text(this, sub, 12, Miuix.SUB, false);
            subView.setPadding(0, Miuix.dp(this, 3), 0, 0);
            left.addView(subView);
        }
        row.addView(left, Miuix.lpWeight());
        row.addView(chevron());
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent intent = new Intent(RemoteHubActivity.this, RemoteActivity.class);
                intent.putExtra("remoteExecutorId", e.id);
                intent.putExtra("remoteDeviceJson", dev.toString());
                startActivity(intent);
            }
        });
        return row;
    }

    /** 设备副标题：类型 · 品牌，空调附当前状态（如 制冷 26° / 已关机）。 */
    private String deviceSubtitle(JSONObject dev, int type) {
        StringBuilder sb = new StringBuilder(MainActivity.deviceTypeName(type));
        String brand = dev.optString("brandName", "");
        if (!brand.trim().isEmpty()) sb.append(" · ").append(brand.trim());
        if (dev.optBoolean("isAc", type == 3)) {
            String state = acStateText(dev.optJSONObject("acState"));
            if (!state.isEmpty()) sb.append(" · ").append(state);
        }
        return sb.toString();
    }

    /** 空调状态 JSON 容错格式化：power 0 开 / 1 关（或布尔），mode 0制冷1制热2自动3送风4除湿。 */
    private String acStateText(JSONObject state) {
        if (state == null) return "";
        boolean off;
        if (state.has("power")) {
            Object p = state.opt("power");
            if (p instanceof Boolean) {
                off = !((Boolean) p);
            } else {
                off = state.optInt("power", 0) != 0;
            }
        } else {
            off = false;
        }
        if (off) return "已关机";
        String[] modes = {"制冷", "制热", "自动", "送风", "除湿"};
        int mode = state.optInt("mode", -1);
        StringBuilder sb = new StringBuilder();
        if (mode >= 0 && mode < modes.length) sb.append(modes[mode]);
        int temp = state.optInt("temperature", state.optInt("temp", 0));
        if (temp > 0) {
            if (sb.length() > 0) sb.append(" ");
            sb.append(temp).append("°");
        }
        return sb.toString();
    }

    private void confirmRemoveExecutor(final RemoteStore.Executor e) {
        String name = e.name == null || e.name.trim().isEmpty() ? "该设备" : e.name;
        String addr = e.hasLan() ? e.host + ":" + e.port
                : "云端 " + RemoteStore.formatCloudId(e.cloudId);
        confirm("删除配对？",
                "删除后将无法再控制「" + name + "」（" + e.channelKind() + " · " + addr
                        + "），需要重新输入配对码才能恢复。",
                "删除", new Runnable() {
                    @Override public void run() {
                        try { store().removeExecutor(e.id); } catch (Throwable ignored) {}
                        if (e.id != null) {
                            online.remove(e.id);
                            if (e.id.equals(expandedId)) {
                                expandedId = null;
                                expandedDevices = null;
                                devicesError = null;
                            }
                        }
                        toast("已删除配对");
                        renderPreservingScroll();
                    }
                });
    }

    // ---------------- 在线探测 / 设备列表 / 定时（子线程） ----------------

    private void probeAll() {
        final List<RemoteStore.Executor> executors = safeExecutors();
        for (final RemoteStore.Executor e : executors) {
            if (e.id == null) continue;
            new Thread(new Runnable() {
                @Override public void run() {
                    boolean ok = false;
                    String channel = "";
                    try {
                        // 双通道探测：局域网 ping 优先，失败切云端 auth+ping
                        JSONObject resp = RemoteClient.probe(e);
                        ok = resp == null || resp.optBoolean("ok", true);
                        if (resp != null) {
                            channel = resp.optString("channel", "");
                            // 局域网响应带 executorId：自动补齐云端通道
                            store().updateExecutorCloud(e.id,
                                    resp.optString("executorName",
                                            resp.optString("name", "")),
                                    resp.optString("executorId", ""));
                        }
                        if (ok && !channel.isEmpty()) {
                            store().updateExecutorChannel(e.id, channel);
                        }
                    } catch (Throwable ignored) {
                        ok = false;
                    }
                    final boolean result = ok;
                    final String resultChannel = channel;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!uiAlive()) return;
                            online.put(e.id, result);
                            if (result && !resultChannel.isEmpty()) {
                                onlineChannel.put(e.id, resultChannel);
                            }
                            TextView badgeView = onlineBadges.get(e.id);
                            if (badgeView != null) {
                                TextView fresh = onlineBadge(e.id);
                                badgeView.setText(fresh.getText());
                                badgeView.setTextColor(fresh.getCurrentTextColor());
                                badgeView.setBackground(fresh.getBackground());
                            }
                        }
                    });
                }
            }, "remote-ping").start();
        }
    }

    private void loadDevices(final RemoteStore.Executor e) {
        devicesLoading = true;
        devicesError = null;
        renderPreservingScroll();
        new Thread(new Runnable() {
            @Override public void run() {
                JSONArray devices = null;
                String error = null;
                String executorName = null;
                try {
                    JSONObject resp = RemoteClient.devices(e);
                    if (resp != null && !resp.optBoolean("ok", true)) {
                        error = resp.optString("message", "获取设备列表失败");
                    } else if (resp != null) {
                        devices = resp.optJSONArray("devices");
                        executorName = resp.optString("executorName", "");
                        store().updateExecutorCloud(e.id, executorName,
                                resp.optString("executorId", ""));
                        String ch = RemoteClient.lastChannel(e);
                        if (!ch.isEmpty()) store().updateExecutorChannel(e.id, ch);
                    }
                    if (devices == null && error == null) devices = new JSONArray();
                } catch (RemoteClient.RemoteException re) {
                    error = remoteErrorText(re, "获取设备列表失败");
                } catch (Throwable t) {
                    error = "连接失败，请检查执行端远程服务已开启、网络正常";
                }
                final JSONArray resultDevices = devices;
                final String resultError = error;
                final String resultName = executorName;
                final String resultChannel = RemoteClient.lastChannel(e);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!uiAlive()) return;
                        if (e.id != null) {
                            online.put(e.id, resultError == null);
                            if (resultError == null && !resultChannel.isEmpty()) {
                                onlineChannel.put(e.id, resultChannel);
                            }
                        }
                        if (e.id == null || !e.id.equals(expandedId)) return;
                        devicesLoading = false;
                        if (resultError != null) {
                            devicesError = resultError;
                            expandedDevices = null;
                            toast("获取设备列表失败");
                        } else {
                            devicesError = null;
                            expandedDevices = resultDevices;
                            if (resultName != null && !resultName.trim().isEmpty()
                                    && !resultName.trim().equals(e.name)) {
                                try {
                                    store().updateExecutor(e.id, resultName.trim(),
                                            e.host, e.port);
                                } catch (Throwable ignored) {}
                            }
                        }
                        renderPreservingScroll();
                    }
                });
            }
        }, "remote-devices").start();
    }

    /** 定时任务只读查看：拉取后弹窗列表展示。 */
    private void showSchedules(final RemoteStore.Executor e) {
        toast("正在获取定时任务…");
        new Thread(new Runnable() {
            @Override public void run() {
                String body = null;
                String error = null;
                try {
                    JSONObject resp = RemoteClient.schedules(e);
                    if (resp != null && !resp.optBoolean("ok", true)) {
                        error = resp.optString("message", "获取定时任务失败");
                    } else {
                        JSONArray list = resp == null ? null : resp.optJSONArray("schedules");
                        body = formatSchedules(list);
                    }
                } catch (RemoteClient.RemoteException re) {
                    error = remoteErrorText(re, "获取定时任务失败");
                } catch (Throwable t) {
                    error = "连接失败，请检查执行端远程服务已开启、网络正常";
                }
                final String resultBody = body;
                final String resultError = error;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!uiAlive()) return;
                        if (resultError != null) {
                            toast(resultError);
                            return;
                        }
                        String name = e.name == null || e.name.trim().isEmpty()
                                ? "远程设备" : e.name;
                        AlertDialog dialog = Miuix.dialogBuilder(RemoteHubActivity.this)
                                .setTitle(name + " · 定时任务")
                                .setMessage(resultBody)
                                .setPositiveButton("知道了", null)
                                .create();
                        dialog.show();
                        Miuix.styleDialog(dialog, RemoteHubActivity.this);
                    }
                });
            }
        }, "remote-schedules").start();
    }

    private String formatSchedules(JSONArray list) {
        if (list == null || list.length() == 0) return "暂无定时任务";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.length(); i++) {
            JSONObject r = list.optJSONObject(i);
            if (r == null) continue;
            if (sb.length() > 0) sb.append("\n\n");
            String device = r.optString("deviceName", "");
            sb.append(device.trim().isEmpty() ? "设备" : device.trim());
            sb.append(r.optBoolean("enabled", true) ? " · 已启用" : " · 已停用");
            sb.append("\n");
            if (r.optInt("kind", 0) == 1) {
                sb.append(fmtMin(r.optInt("startMin", 0)))
                        .append(" – ").append(fmtMin(r.optInt("endMin", 0)));
            } else {
                sb.append(fmtMin(r.optInt("atMin", 0)));
            }
            sb.append(" · ").append(daysText(r.optInt("days", 127)));
            if (r.optInt("repeatType", 0) == 1) {
                String once = r.optString("onceDate", "");
                sb.append(once.trim().isEmpty() ? " · 仅一次" : " · " + once.trim());
            }
        }
        return sb.length() == 0 ? "暂无定时任务" : sb.toString();
    }

    private String remoteErrorText(RemoteClient.RemoteException re, String fallback) {
        String msg = re.getMessage();
        if (re.status == 401 || re.status == 403) {
            return "配对已失效，请删除后重新配对";
        }
        if (msg != null && !msg.trim().isEmpty()) return msg.trim();
        return fallback + "，请检查执行端远程服务已开启、网络正常";
    }

    // ---------------- 添加远程设备：NSD 发现 + 手动 IP ----------------

    private void toggleAddSection() {
        addExpanded = !addExpanded;
        if (addExpanded) {
            found.clear();
            discoveryStatus = "正在搜索局域网内的执行端…";
            renderPreservingScroll();
            startDiscovery();
        } else {
            stopDiscovery();
            renderPreservingScroll();
        }
    }

    private LinearLayout addSection() {
        LinearLayout area = Miuix.vbox(this);
        area.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 6),
                Miuix.dp(this, 16), Miuix.dp(this, 14));

        discoveryStatusView = Miuix.text(this, discoveryStatus, 12, Miuix.SUB, false);
        discoveryStatusView.setLineSpacing(0, 1.35f);
        area.addView(discoveryStatusView, Miuix.lpMatch());

        discoveredBox = Miuix.vbox(this);
        area.addView(discoveredBox, Miuix.withTop(this, Miuix.lpMatch(), 4));
        refreshDiscoveredUi();

        area.addView(dividerIn(0), Miuix.withTop(this, Miuix.lpMatch(), 10));
        TextView manualLabel = Miuix.text(this, "手动输入 IP", 13, Miuix.TEXT, false);
        area.addView(manualLabel, Miuix.withTop(this, Miuix.lpMatch(), 10));

        LinearLayout manualRow = Miuix.row(this);
        final EditText ipInput = styledInput("如 192.168.1.10", manualIp);
        ipInput.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        ipInput.addTextChangedListener(new SimpleWatcher() {
            @Override public void afterTextChanged(Editable s) {
                manualIp = s == null ? "" : s.toString();
            }
        });
        manualRow.addView(ipInput, Miuix.lpWeight());

        final EditText portInput = styledInput(String.valueOf(RemoteServer.PORT), manualPort);
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        portInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        portInput.setGravity(Gravity.CENTER);
        portInput.addTextChangedListener(new SimpleWatcher() {
            @Override public void afterTextChanged(Editable s) {
                manualPort = s == null ? "" : s.toString();
            }
        });
        LinearLayout.LayoutParams portLp = new LinearLayout.LayoutParams(
                Miuix.dp(this, 78), ViewGroup.LayoutParams.WRAP_CONTENT);
        portLp.leftMargin = Miuix.dp(this, 8);
        manualRow.addView(portInput, portLp);

        Button pairBtn = Miuix.chip(this, "配对", false);
        LinearLayout.LayoutParams pairLp = Miuix.lpWrap();
        pairLp.leftMargin = Miuix.dp(this, 8);
        pairBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String host = manualIp.trim();
                if (host.isEmpty()) {
                    toast("请先输入执行端 IP 地址");
                    return;
                }
                int port = RemoteServer.PORT;
                String portText = manualPort.trim();
                if (!portText.isEmpty()) {
                    try {
                        port = Integer.parseInt(portText);
                    } catch (NumberFormatException ex) {
                        toast("端口不正确");
                        return;
                    }
                    if (port < 1 || port > 65535) {
                        toast("端口不正确");
                        return;
                    }
                }
                showPairDialog(host, port, host, "");
            }
        });
        manualRow.addView(pairBtn, pairLp);
        area.addView(manualRow, Miuix.withTop(this, Miuix.lpMatch(), 8));

        TextView hint = Miuix.text(this,
                "IP 与配对码在执行端的「远程遥控」页查看；端口默认 " + RemoteServer.PORT + "。",
                12, Miuix.SUB, false);
        hint.setLineSpacing(0, 1.35f);
        area.addView(hint, Miuix.withTop(this, Miuix.lpMatch(), 8));

        // 云端添加：不在同一 WiFi 时用云端 ID + 同一 6 位配对码
        area.addView(dividerIn(0), Miuix.withTop(this, Miuix.lpMatch(), 12));
        TextView cloudLabel = Miuix.text(this, "云端添加（不在同一 WiFi）", 13,
                Miuix.TEXT, false);
        area.addView(cloudLabel, Miuix.withTop(this, Miuix.lpMatch(), 10));

        LinearLayout cloudRow = Miuix.row(this);
        final EditText cloudIdEdit = styledInput("云端 ID，如 ABCD-EFGH-JK", cloudIdInput);
        cloudIdEdit.addTextChangedListener(new SimpleWatcher() {
            @Override public void afterTextChanged(Editable s) {
                cloudIdInput = s == null ? "" : s.toString();
            }
        });
        cloudRow.addView(cloudIdEdit, Miuix.lpWeight());

        final EditText cloudCodeEdit = styledInput("配对码", cloudCodeInput);
        cloudCodeEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        cloudCodeEdit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        cloudCodeEdit.setGravity(Gravity.CENTER);
        cloudCodeEdit.addTextChangedListener(new SimpleWatcher() {
            @Override public void afterTextChanged(Editable s) {
                cloudCodeInput = s == null ? "" : s.toString();
            }
        });
        LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(
                Miuix.dp(this, 92), ViewGroup.LayoutParams.WRAP_CONTENT);
        codeLp.leftMargin = Miuix.dp(this, 8);
        cloudRow.addView(cloudCodeEdit, codeLp);

        Button cloudPairBtn = Miuix.chip(this, "云端配对", false);
        LinearLayout.LayoutParams cloudPairLp = Miuix.lpWrap();
        cloudPairLp.leftMargin = Miuix.dp(this, 8);
        cloudPairBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String cid = RemoteStore.normalizeCloudId(cloudIdInput);
                String code = cloudCodeInput.trim();
                if (cid.length() != 10) {
                    toast("请输入执行端的 10 位云端 ID");
                    return;
                }
                if (code.length() != 6) {
                    toast("请输入 6 位配对码");
                    return;
                }
                doCloudPair(cid, code);
            }
        });
        cloudRow.addView(cloudPairBtn, cloudPairLp);
        area.addView(cloudRow, Miuix.withTop(this, Miuix.lpMatch(), 8));

        TextView cloudHint = Miuix.text(this,
                "云端 ID 与配对码在执行端的「远程遥控」页查看；执行端需开启远程服务且能联网。",
                12, Miuix.SUB, false);
        cloudHint.setLineSpacing(0, 1.35f);
        area.addView(cloudHint, Miuix.withTop(this, Miuix.lpMatch(), 8));
        return area;
    }

    /** 原地刷新发现列表（不整页重渲染，避免打断手动 IP 输入）。 */
    private void refreshDiscoveredUi() {
        if (discoveryStatusView != null) discoveryStatusView.setText(discoveryStatus);
        if (discoveredBox == null) return;
        discoveredBox.removeAllViews();
        for (final Found f : found) {
            LinearLayout row = Miuix.row(this);
            row.setPadding(0, Miuix.dp(this, 10), 0, Miuix.dp(this, 10));
            row.addView(iconSquare("◎", 0xFF0891B2));
            LinearLayout left = Miuix.vbox(this);
            left.setPadding(Miuix.dp(this, 12), 0, Miuix.dp(this, 8), 0);
            left.addView(Miuix.text(this, f.name, 15, Miuix.TEXT, false));
            TextView sub = Miuix.text(this, f.host + ":" + f.port, 12, Miuix.SUB, false);
            sub.setPadding(0, Miuix.dp(this, 3), 0, 0);
            left.addView(sub);
            row.addView(left, Miuix.lpWeight());
            if (isAlreadyPaired(f.host, f.port)) {
                row.addView(badge("已配对", Miuix.GREEN));
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        toast("已配对，可在上方列表中点开控制");
                    }
                });
            } else {
                Button pairBtn = Miuix.chip(this, "配对", false);
                pairBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showPairDialog(f.host, f.port, f.name, "");
                    }
                });
                row.addView(pairBtn);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showPairDialog(f.host, f.port, f.name, "");
                    }
                });
            }
            discoveredBox.addView(row, Miuix.lpMatch());
        }
        if (!discovering && addExpanded) {
            Button again = Miuix.chip(this, "重新搜索", false);
            again.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    found.clear();
                    discoveryStatus = "正在搜索局域网内的执行端…";
                    refreshDiscoveredUi();
                    startDiscovery();
                }
            });
            LinearLayout.LayoutParams lp = Miuix.lpWrap();
            lp.topMargin = Miuix.dp(this, 6);
            discoveredBox.addView(again, lp);
        }
    }

    private boolean isAlreadyPaired(String host, int port) {
        for (RemoteStore.Executor e : safeExecutors()) {
            if (host != null && host.equals(e.host) && port == e.port) return true;
        }
        return false;
    }

    private void startDiscovery() {
        stopDiscovery();
        try {
            WifiManager wifi = (WifiManager) getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                multicastLock = wifi.createMulticastLock("timeir-remote-discovery");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Throwable ignored) {
            multicastLock = null;
        }
        try {
            nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null) throw new IllegalStateException("no nsd");
            discoveryListener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String serviceType) {}

                @Override public void onDiscoveryStopped(String serviceType) {}

                @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!uiAlive()) return;
                            discovering = false;
                            discoveryStatus = "自动搜索启动失败，可手动输入 IP 配对";
                            refreshDiscoveredUi();
                        }
                    });
                }

                @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}

                @Override public void onServiceFound(final NsdServiceInfo info) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!uiAlive() || !addExpanded) return;
                            String type = info.getServiceType();
                            if (type == null || !type.contains(SERVICE_TYPE)) return;
                            pendingResolve.add(info);
                            resolveNext();
                        }
                    });
                }

                @Override public void onServiceLost(final NsdServiceInfo info) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!uiAlive()) return;
                            String name = info.getServiceName();
                            for (int i = found.size() - 1; i >= 0; i--) {
                                if (name != null && name.equals(found.get(i).serviceName)) {
                                    found.remove(i);
                                }
                            }
                            refreshDiscoveredUi();
                        }
                    });
                }
            };
            discovering = true;
            nsdManager.discoverServices(SERVICE_TYPE,
                    NsdManager.PROTOCOL_DNS_SD, discoveryListener);
            discoveryTimeout = new Runnable() {
                @Override public void run() {
                    if (!uiAlive() || !addExpanded) return;
                    stopDiscovery();
                    discoveryStatus = found.isEmpty()
                            ? "未发现设备：确认执行端已开启远程服务且连同一 WiFi，或手动输入 IP"
                            : "搜索完成，未找到的设备可手动输入 IP";
                    refreshDiscoveredUi();
                }
            };
            mainHandler.postDelayed(discoveryTimeout, DISCOVERY_TIMEOUT_MS);
        } catch (Throwable t) {
            discovering = false;
            discoveryStatus = "自动搜索不可用，可手动输入 IP 配对";
            refreshDiscoveredUi();
        }
    }

    private void stopDiscovery() {
        if (discoveryTimeout != null) {
            mainHandler.removeCallbacks(discoveryTimeout);
            discoveryTimeout = null;
        }
        discovering = false;
        pendingResolve.clear();
        resolving = false;
        if (nsdManager != null && discoveryListener != null) {
            try { nsdManager.stopServiceDiscovery(discoveryListener); }
            catch (Throwable ignored) {}
        }
        discoveryListener = null;
        if (multicastLock != null) {
            try {
                if (multicastLock.isHeld()) multicastLock.release();
            } catch (Throwable ignored) {}
            multicastLock = null;
        }
    }

    /** NSD resolve 需串行，逐个解析拿 IP:端口。 */
    private void resolveNext() {
        if (resolving || nsdManager == null || pendingResolve.isEmpty()) return;
        resolving = true;
        final NsdServiceInfo info = pendingResolve.remove(0);
        try {
            nsdManager.resolveService(info, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            resolving = false;
                            resolveNext();
                        }
                    });
                }

                @Override public void onServiceResolved(final NsdServiceInfo resolved) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            resolving = false;
                            if (uiAlive() && addExpanded) {
                                addFound(resolved);
                                refreshDiscoveredUi();
                            }
                            resolveNext();
                        }
                    });
                }
            });
        } catch (Throwable t) {
            resolving = false;
            resolveNext();
        }
    }

    private void addFound(NsdServiceInfo info) {
        if (info.getHost() == null) return;
        String host = info.getHost().getHostAddress();
        if (host == null || host.trim().isEmpty()) return;
        host = host.trim();
        int port = info.getPort() > 0 ? info.getPort() : RemoteServer.PORT;
        // 跳过本机自己广播的服务
        try {
            String local = RemoteServer.localIp();
            if (local != null && local.trim().equals(host)) return;
        } catch (Throwable ignored) {}
        for (Found f : found) {
            if (host.equals(f.host) && port == f.port) return;
        }
        Found f = new Found();
        f.serviceName = info.getServiceName();
        String display = f.serviceName == null ? "" : f.serviceName.trim();
        if (display.startsWith("TimeIR-")) display = display.substring("TimeIR-".length());
        f.name = display.isEmpty() ? host : display;
        f.host = host;
        f.port = port;
        found.add(f);
        discoveryStatus = "已发现 " + found.size() + " 台设备，点「配对」输入配对码";
    }

    // ---------------- 配对 ----------------

    private void showPairDialog(final String host, final int port,
                                final String displayName, String prefill) {
        final EditText input = dialogInput("6 位配对码", true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        input.setGravity(Gravity.CENTER);
        input.setTextSize(22);
        if (Build.VERSION.SDK_INT >= 21) input.setLetterSpacing(0.3f);
        if (prefill != null) input.setText(prefill);
        AlertDialog dialog = Miuix.dialogBuilder(this)
                .setTitle("与「" + displayName + "」配对")
                .setMessage("输入执行端「远程遥控」页显示的 6 位配对码（" + host + ":" + port + "）")
                .setView(dialogWrap(input))
                .setPositiveButton("配对", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        String code = input.getText().toString().trim();
                        if (code.length() != 6) {
                            toast("请输入 6 位配对码");
                            showPairDialog(host, port, displayName, code);
                            return;
                        }
                        doPair(host, port, displayName, code);
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        Miuix.styleDialog(dialog, this);
    }

    private void doPair(final String host, final int port,
                        final String displayName, final String code) {
        final AlertDialog progress = Miuix.dialogBuilder(this)
                .setMessage("正在配对…")
                .setCancelable(false)
                .create();
        progress.show();
        Miuix.styleDialog(progress, this);
        new Thread(new Runnable() {
            @Override public void run() {
                String token = null;
                String executorName = null;
                String executorId = null;
                String error = null;
                boolean wrongCode = false;
                try {
                    JSONObject resp = RemoteClient.pair(host, port, code, Build.MODEL);
                    if (resp == null || !resp.optBoolean("ok", false)) {
                        error = resp == null ? "配对失败，请重试"
                                : resp.optString("message", "配对失败，请重试");
                    } else {
                        token = resp.optString("token", "");
                        executorName = resp.optString("executorName", "");
                        executorId = resp.optString("executorId", "");
                        if (token.trim().isEmpty()) error = "配对失败：执行端未返回凭证";
                    }
                } catch (RemoteClient.RemoteException re) {
                    if (re.status == 403) {
                        wrongCode = true;
                        error = "配对码错误，请核对执行端显示的配对码";
                    } else {
                        String msg = re.getMessage();
                        error = msg != null && !msg.trim().isEmpty()
                                ? "配对失败：" + msg.trim()
                                : "配对失败，请检查同一 WiFi、执行端远程服务已开启";
                    }
                } catch (Throwable t) {
                    error = "连接失败，请检查同一 WiFi、执行端远程服务已开启";
                }
                final String resultToken = token;
                final String resultName = executorName;
                final String resultExecutorId = executorId;
                final String resultError = error;
                final boolean resultWrongCode = wrongCode;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try { progress.dismiss(); } catch (Throwable ignored) {}
                        if (!uiAlive()) return;
                        if (resultError != null) {
                            toast(resultError);
                            if (resultWrongCode) {
                                showPairDialog(host, port, displayName, "");
                            }
                            return;
                        }
                        String name = resultName != null && !resultName.trim().isEmpty()
                                ? resultName.trim() : displayName;
                        RemoteStore.Executor saved = null;
                        try {
                            // 局域网配对响应带 executorId：直接形成双通道
                            saved = store().saveExecutor(name, host, port, resultToken,
                                    resultExecutorId, store().relayUrl());
                        } catch (Throwable ignored) {}
                        if (saved != null && saved.id != null) {
                            online.put(saved.id, true);
                            onlineChannel.put(saved.id, RemoteClient.CHANNEL_LAN);
                        }
                        addExpanded = false;
                        stopDiscovery();
                        toast("配对成功：" + name);
                        renderPreservingScroll();
                        probeAll();
                    }
                });
            }
        }, "remote-pair").start();
    }

    /** 云端配对：pair 帧换 token 并重连 auth 验证（RemoteClient 内完成），成功落盘。 */
    private void doCloudPair(final String cloudId, final String code) {
        final AlertDialog progress = Miuix.dialogBuilder(this)
                .setMessage("正在云端配对…")
                .setCancelable(false)
                .create();
        progress.show();
        Miuix.styleDialog(progress, this);
        new Thread(new Runnable() {
            @Override public void run() {
                String token = null;
                String executorName = null;
                String relayUrl = null;
                String error = null;
                try {
                    JSONObject resp = RemoteClient.pairCloud(cloudId, code, Build.MODEL);
                    token = resp.optString("token", "");
                    executorName = resp.optString("executorName", "");
                    relayUrl = resp.optString("relayUrl", "");
                    if (token.trim().isEmpty()) error = "配对失败：执行端未返回凭证";
                } catch (RemoteClient.RemoteException re) {
                    if (re.status == 403) {
                        error = "配对码错误，请核对执行端显示的配对码";
                    } else if (re.status == 404) {
                        error = "执行端不在线：确认执行端已开启远程服务且能联网";
                    } else {
                        String msg = re.getMessage();
                        error = msg != null && !msg.trim().isEmpty()
                                ? "云端配对失败：" + msg.trim()
                                : "云端配对失败，请检查网络";
                    }
                } catch (Throwable t) {
                    error = "云端连接失败，请检查网络与中继地址";
                }
                final String resultToken = token;
                final String resultName = executorName;
                final String resultRelay = relayUrl;
                final String resultError = error;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try { progress.dismiss(); } catch (Throwable ignored) {}
                        if (!uiAlive()) return;
                        if (resultError != null) {
                            toast(resultError);
                            return;
                        }
                        String name = resultName != null && !resultName.trim().isEmpty()
                                ? resultName.trim()
                                : RemoteStore.formatCloudId(cloudId);
                        RemoteStore.Executor saved = null;
                        try {
                            saved = store().saveCloudExecutor(name, cloudId,
                                    resultToken, resultRelay);
                        } catch (Throwable ignored) {}
                        if (saved != null && saved.id != null) {
                            online.put(saved.id, true);
                            onlineChannel.put(saved.id, RemoteClient.CHANNEL_CLOUD);
                        }
                        cloudCodeInput = "";
                        addExpanded = false;
                        stopDiscovery();
                        toast("云端配对成功：" + name);
                        renderPreservingScroll();
                        probeAll();
                    }
                });
            }
        }, "remote-cloud-pair").start();
    }

    // ---------------- 通用行 / 徽标 / 弹窗 ----------------

    private LinearLayout groupCard() {
        LinearLayout card = Miuix.card(this);
        card.setPadding(0, 0, 0, 0);
        card.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 20, Miuix.LINE, 1));
        boolean glass = Miuix.THEME_GLASS.equals(Miuix.resolvedTheme(this));
        card.setElevation(glass ? 0 : Miuix.dp(this, 2));
        return card;
    }

    private View divider() {
        return dividerIn(64);
    }

    private View dividerIn(int indentDp) {
        View line = new View(this);
        line.setBackgroundColor(Miuix.LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Miuix.dp(this, 1)));
        lp.leftMargin = Miuix.dp(this, indentDp);
        line.setLayoutParams(lp);
        return line;
    }

    private TextView chevron() {
        return Miuix.text(this, "›", 22, Miuix.SUB, false);
    }

    private int orange() {
        return Miuix.GRADIENT_BG ? 0xFFFFB37A : 0xFFF06414;
    }

    private TextView badge(String text, int fg) {
        TextView b = Miuix.text(this, text, 12, fg, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Miuix.rounded(alphaOf(fg, 0x26), this, 999));
        b.setPadding(Miuix.dp(this, 11), Miuix.dp(this, 5),
                Miuix.dp(this, 11), Miuix.dp(this, 5));
        return b;
    }

    private TextView iconSquare(String glyph, int accent) {
        TextView icon = Miuix.text(this, glyph, 17, accent, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(Miuix.rounded(alphaOf(accent, 0x26), this, 10));
        int size = Miuix.dp(this, 36);
        icon.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return icon;
    }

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
            sub.setLineSpacing(0, 1.3f);
            left.addView(sub);
        }
        row.addView(left, Miuix.lpWeight());
        if (trailing != null) row.addView(trailing);
        if (listener != null) row.setOnClickListener(listener);
        return row;
    }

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

    private TextView subHeader(String text) {
        TextView t = Miuix.text(this, text, 13, Miuix.SUB, true);
        t.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 12),
                Miuix.dp(this, 16), Miuix.dp(this, 2));
        return t;
    }

    private TextView emptyRow(String text) {
        TextView t = Miuix.text(this, text, 13, Miuix.SUB, false);
        t.setLineSpacing(0, 1.35f);
        t.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 10),
                Miuix.dp(this, 16), Miuix.dp(this, 14));
        return t;
    }

    private EditText styledInput(String hint, String value) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(value == null ? "" : value);
        input.setTextColor(Miuix.TEXT);
        input.setHintTextColor(Miuix.SUB);
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 12, Miuix.LINE, 1));
        input.setPadding(Miuix.dp(this, 12), Miuix.dp(this, 10),
                Miuix.dp(this, 12), Miuix.dp(this, 10));
        return input;
    }

    private EditText dialogInput(String hint, boolean numeric) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setSingleLine(true);
        if (numeric) input.setInputType(InputType.TYPE_CLASS_NUMBER);
        return input;
    }

    private LinearLayout dialogWrap(EditText input) {
        LinearLayout wrap = Miuix.vbox(this);
        wrap.setPadding(Miuix.dp(this, 24), Miuix.dp(this, 8),
                Miuix.dp(this, 24), Miuix.dp(this, 4));
        wrap.addView(input, Miuix.lpMatch());
        return wrap;
    }

    private void confirm(String title, String message, String positive,
                         final Runnable action) {
        AlertDialog dialog = Miuix.dialogBuilder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(positive,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                action.run();
                            }
                        })
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        Miuix.styleDialog(dialog, this);
    }

    private abstract static class SimpleWatcher implements TextWatcher {
        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
    }

    // ---------------- 格式化 ----------------

    private String fmtLastSeen(long epochMs) {
        if (epochMs <= 0) return "从未连接";
        long diff = System.currentTimeMillis() - epochMs;
        if (diff < 60_000) return "刚刚";
        if (diff < 3_600_000) return (diff / 60_000) + " 分钟前";
        if (diff < 86_400_000) return (diff / 3_600_000) + " 小时前";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(epochMs));
    }

    private String fmtMin(int minuteOfDay) {
        int m = ((minuteOfDay % 1440) + 1440) % 1440;
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    /** days 位掩码 bit0=周一 … bit6=周日（与定时页一致）。 */
    private String daysText(int mask) {
        if (mask == 127 || mask == 0) return "每天";
        if (mask == 31) return "工作日";
        if (mask == 96) return "周末";
        String[] names = {"一", "二", "三", "四", "五", "六", "日"};
        StringBuilder sb = new StringBuilder("每周");
        for (int i = 0; i < 7; i++) {
            if ((mask & (1 << i)) != 0) sb.append(names[i]);
        }
        return sb.toString();
    }

    private static int alphaOf(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
