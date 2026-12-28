package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.hardware.ConsumerIrManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.cherwin.miremotecontrol.Standalone.core.AcConfiguration;
import com.cherwin.miremotecontrol.Standalone.core.AcState;
import com.cherwin.miremotecontrol.Standalone.core.BrandDefinition;
import com.cherwin.miremotecontrol.Standalone.core.DeviceDefinition;
import com.cherwin.miremotecontrol.Standalone.core.FixedIrDecoder;
import com.cherwin.miremotecontrol.Standalone.core.KkAcLuaEncoder;
import com.cherwin.miremotecontrol.Standalone.core.RemoteCatalog;
import com.cherwin.miremotecontrol.Standalone.core.RemoteCommand;
import com.cherwin.miremotecontrol.Standalone.core.RemoteDefinition;
import com.cherwin.miremotecontrol.Standalone.core.RemoteKeyLabels;
import com.cherwin.miremotecontrol.Standalone.data.DeviceStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 逐个匹配添加：按品牌匹配树（或 others 型号列表）逐组发送电源测试帧，
 * 设备有反应即命中；候选多个时再测一个区分键逐组缩小到 1 个后命名保存。
 */
public class MatchActivity extends Activity {
    // ---- extras 约定（AddDeviceActivity 进匹配页 / 匹配页回手动选型号共用）----
    public static final String EXTRA_DEVICE_ID = "match.deviceId";
    public static final String EXTRA_DEVICE_NAME = "match.deviceName";
    public static final String EXTRA_DEVICE_INDEX = "match.deviceIndexAsset";
    public static final String EXTRA_DEVICE_DIR = "match.deviceAssetDir";
    public static final String EXTRA_DEVICE_LONG_PRESS = "match.deviceLongPress";
    public static final String EXTRA_BRAND_ID = "match.brandId";
    public static final String EXTRA_BRAND_NAME = "match.brandName";
    public static final String EXTRA_BRAND_PRIORITY = "match.brandPriority";
    public static final String EXTRA_BRAND_PATH = "match.brandAssetPath";
    /** true 表示 AddDeviceActivity 直接打开该品牌的型号列表（手动选型号）。 */
    public static final String EXTRA_MANUAL_MODELS = "match.manualModels";

    /** 第二阶段区分键优先序。 */
    private static final String[] NARROW_KEYS =
            {"menu", "vol+", "mute", "home", "ok", "ch+", "input", "back"};
    private static final int DEFAULT_FREQUENCY = 38000;

    private static final int MODE_LOADING = 0;
    private static final int MODE_TEST = 1;
    private static final int MODE_NARROW = 2;
    private static final int MODE_PICK = 3;
    private static final int MODE_NO_MATCH = 4;
    private static final int MODE_ERROR = 5;

    /** 第二阶段一组相同编码的候选型号。 */
    private static final class Group {
        final List<String> modelIds = new ArrayList<>();
        final RemoteCommand command;
        final int frequency;

        Group(RemoteCommand command, int frequency) {
            this.command = command;
            this.frequency = frequency;
        }
    }

    private RemoteCatalog catalog;
    private DeviceDefinition devDef;
    private BrandDefinition brandDef;
    private ConsumerIrManager ir;
    private Vibrator vibrator;
    private LinearLayout box;
    private TextView statusView;
    private final Handler main = new Handler(Looper.getMainLooper());

    private int mode = MODE_LOADING;
    private boolean loadingNarrow = false;
    private List<RemoteCatalog.MatchTest> tests = new ArrayList<>();
    private int index = 0;
    private boolean useReverse = false;
    private boolean pendingSend = false;
    /** 已确认不可测（无电源键/读取失败）的测试下标，上下翻页时跳过。 */
    private final Set<Integer> badTests = new HashSet<>();
    /** 已加载的型号定义缓存（others 测试与第二阶段共用）。 */
    private final Map<String, RemoteDefinition> remoteCache =
            Collections.synchronizedMap(new HashMap<>());
    private final Set<String> loadingModels = new HashSet<>();
    private int token = 0;

    // 第二阶段状态
    private List<String> candidates;
    private String narrowKey;
    private List<Group> groups;
    private int groupIndex = 0;
    private boolean narrowUseReverse = false;

    /** 把重建 DeviceDefinition/BrandDefinition 所需字段写入 Intent。 */
    public static void putExtras(Intent intent, DeviceDefinition device, BrandDefinition brand) {
        intent.putExtra(EXTRA_DEVICE_ID, device.getDeviceId());
        intent.putExtra(EXTRA_DEVICE_NAME, device.getName());
        intent.putExtra(EXTRA_DEVICE_INDEX, device.getIndexAssetName());
        intent.putExtra(EXTRA_DEVICE_DIR, device.getAssetDirectory());
        intent.putExtra(EXTRA_DEVICE_LONG_PRESS, device.isLongPressEnabled());
        intent.putExtra(EXTRA_BRAND_ID, brand.getBrandId());
        intent.putExtra(EXTRA_BRAND_NAME, brand.getName());
        intent.putExtra(EXTRA_BRAND_PRIORITY, brand.getPriority());
        intent.putExtra(EXTRA_BRAND_PATH, brand.getAssetPath());
    }

    /** @return 从 extras 重建的设备类型；字段不全时为 null。 */
    public static DeviceDefinition deviceFromIntent(Intent intent) {
        if (intent == null || !intent.hasExtra(EXTRA_DEVICE_ID)
                || intent.getStringExtra(EXTRA_DEVICE_DIR) == null) return null;
        return new DeviceDefinition(intent.getIntExtra(EXTRA_DEVICE_ID, -1),
                fallback(intent.getStringExtra(EXTRA_DEVICE_NAME), "设备"),
                fallback(intent.getStringExtra(EXTRA_DEVICE_INDEX), ""),
                intent.getStringExtra(EXTRA_DEVICE_DIR),
                intent.getBooleanExtra(EXTRA_DEVICE_LONG_PRESS, false), null);
    }

    /** @return 从 extras 重建的品牌；字段不全时为 null。 */
    public static BrandDefinition brandFromIntent(Intent intent) {
        if (intent == null || !intent.hasExtra(EXTRA_BRAND_ID)
                || intent.getStringExtra(EXTRA_BRAND_PATH) == null) return null;
        return new BrandDefinition(intent.getIntExtra(EXTRA_DEVICE_ID, -1),
                intent.getIntExtra(EXTRA_BRAND_ID, -1),
                fallback(intent.getStringExtra(EXTRA_BRAND_NAME), "品牌"),
                intent.getIntExtra(EXTRA_BRAND_PRIORITY, 0),
                intent.getStringExtra(EXTRA_BRAND_PATH), null);
    }

    private static String fallback(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        devDef = deviceFromIntent(getIntent());
        brandDef = brandFromIntent(getIntent());
        catalog = new RemoteCatalog(getApplicationContext());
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
        setContentView(Miuix.page(this, box));
        if (devDef == null || brandDef == null) {
            renderError("缺少设备/品牌信息，请返回重新选择。");
            return;
        }
        renderLoading("正在读取匹配数据…", false);
        loadTests();
    }

    private boolean isAc() {
        return devDef != null && devDef.getDeviceId() == 3;
    }

    private boolean hasIr() {
        return ir != null && ir.hasIrEmitter();
    }

    // ---------------- 第一阶段：逐个测试 ----------------

    private void loadTests() {
        final int my = ++token;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<RemoteCatalog.MatchTest> list =
                            catalog.loadMatchTests(devDef, brandDef);
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (my != token || isFinishing()) return;
                            tests = list;
                            index = 0;
                            if (tests.isEmpty()) {
                                renderNoMatch(true);
                            } else {
                                renderTest();
                            }
                        }
                    });
                } catch (final Throwable t) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (my != token || isFinishing()) return;
                            renderError("读取匹配数据失败：" + t.getMessage());
                        }
                    });
                }
            }
        }, "StandaloneMatchTests").start();
    }

    private void renderTest() {
        mode = MODE_TEST;
        final RemoteCatalog.MatchTest test = tests.get(index);
        String keyLabel = RemoteKeyLabels.labelFor(test.getKeyId());
        boolean powerKey = "power".equalsIgnoreCase(test.getKeyId());
        String sendSub;
        String caption;
        if (isAc()) {
            sendSub = "开机 · 制冷 26°";
            caption = "点按发送开机测试（制冷 26°），可重复点按";
        } else if (powerKey) {
            sendSub = "发送电源";
            caption = "点按发送电源测试，可重复点按";
        } else {
            sendSub = "发送「" + keyLabel + "」";
            caption = "点按发送「" + keyLabel + "」测试，可重复点按";
        }
        String status;
        if (!test.hasCode() && !test.getCandidateModelIds().isEmpty()
                && !remoteCache.containsKey(test.getCandidateModelIds().get(0))) {
            status = "正在准备测试信号…";
        } else {
            status = "点按中间按钮发送，然后观察" + devDef.getName() + "是否有反应";
        }
        TextView info = null;
        int candidateCount = test.getCandidateModelIds().size();
        if (candidateCount == 1) {
            info = centeredText("型号 " + test.getCandidateModelIds().get(0), 12, Miuix.SUB);
        } else if (candidateCount > 1) {
            info = centeredText("这一组命中后还剩 " + candidateCount
                    + " 个候选型号，将再测一个键确认", 12, Miuix.SUB);
        }
        buildTestScreen(
                "逐个匹配",
                brandDef.getName() + devDef.getName() + " · 第 "
                        + (index + 1) + " / " + tests.size() + " 组",
                1,
                (float) (index + 1) / tests.size(),
                (index + 1) + " / " + tests.size(),
                sendSub, caption, status,
                prevGood(index - 1) >= 0,
                new Runnable() { @Override public void run() { sendCurrent(); } },
                new Runnable() { @Override public void run() { goPrev(); } },
                new Runnable() { @Override public void run() { onHit(); } },
                new Runnable() { @Override public void run() { goNext(); } },
                info);
        prepareCurrent();
    }

    /** others 测试：后台加载当前型号，确认可测；不可测则提示并自动跳过。 */
    private void prepareCurrent() {
        final int at = index;
        final RemoteCatalog.MatchTest test = tests.get(at);
        if (test.hasCode() || test.getCandidateModelIds().isEmpty()) return;
        final String modelId = test.getCandidateModelIds().get(0);
        RemoteDefinition cached = remoteCache.get(modelId);
        if (cached != null) {
            if (!isTestable(cached)) {
                main.post(new Runnable() {
                    @Override public void run() {
                        markBadAndAdvance(at, "型号 " + modelId + " 没有电源键，已自动跳过");
                    }
                });
            }
            return;
        }
        if (!loadingModels.add(modelId)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                RemoteDefinition loaded = null;
                Throwable failure = null;
                try {
                    loaded = catalog.loadRemoteByModelId(devDef, modelId);
                } catch (Throwable t) {
                    failure = t;
                }
                final RemoteDefinition result = loaded;
                final Throwable error = failure;
                main.post(new Runnable() {
                    @Override public void run() {
                        loadingModels.remove(modelId);
                        if (isFinishing()) return;
                        if (result != null) remoteCache.put(modelId, result);
                        if (mode != MODE_TEST || index != at) {
                            if (result == null || !isTestable(result)) badTests.add(at);
                            return;
                        }
                        if (result == null) {
                            markBadAndAdvance(at, "型号 " + modelId + " 读取失败，已自动跳过"
                                    + (error == null ? "" : "：" + error.getMessage()));
                        } else if (!isTestable(result)) {
                            markBadAndAdvance(at, "型号 " + modelId + " 没有电源键，已自动跳过");
                        } else if (pendingSend) {
                            pendingSend = false;
                            sendCurrent();
                        } else {
                            setStatus("已准备好，点按中间按钮发送，然后观察"
                                    + devDef.getName() + "是否有反应", false);
                        }
                    }
                });
            }
        }, "StandaloneMatchModel").start();
    }

    private boolean isTestable(RemoteDefinition remote) {
        return remote != null
                && (remote.getAcConfiguration() != null || powerCommand(remote) != null);
    }

    private void markBadAndAdvance(int at, String message) {
        badTests.add(at);
        if (mode != MODE_TEST || index != at || isFinishing()) return;
        toast(message);
        pendingSend = false;
        int next = nextGood(at + 1);
        if (next < 0) {
            renderNoMatch(false);
        } else {
            index = next;
            useReverse = false;
            renderTest();
        }
    }

    private int nextGood(int from) {
        int i = from;
        while (i < tests.size() && badTests.contains(i)) i++;
        return i < tests.size() ? i : -1;
    }

    private int prevGood(int from) {
        int i = from;
        while (i >= 0 && badTests.contains(i)) i--;
        return i;
    }

    private void goNext() {
        pendingSend = false;
        int next = nextGood(index + 1);
        if (next < 0) {
            renderNoMatch(false);
        } else {
            index = next;
            useReverse = false;
            renderTest();
        }
    }

    private void goPrev() {
        int prev = prevGood(index - 1);
        if (prev < 0) return;
        pendingSend = false;
        index = prev;
        useReverse = false;
        renderTest();
    }

    private void onHit() {
        List<String> hit = tests.get(index).getCandidateModelIds();
        if (hit.isEmpty()) {
            toast("这一组没有候选型号，继续测下一个");
            goNext();
        } else if (hit.size() == 1) {
            showNameDialog(hit.get(0));
        } else {
            startNarrow(new ArrayList<>(hit));
        }
    }

    private void sendCurrent() {
        if (!checkIr()) return;
        RemoteCatalog.MatchTest test = tests.get(index);
        try {
            if (test.hasCode()) {
                boolean reverse = useReverse && test.getReverseCode() != null
                        && !test.getReverseCode().isBlank();
                String code = reverse ? test.getReverseCode() : test.getCode();
                if (test.getReverseCode() != null && !test.getReverseCode().isBlank()) {
                    useReverse = !useReverse;
                }
                transmit(test.getFrequency(), decodeOrThrow(code),
                        "已发送" + (reverse ? "（反码）" : "") + "，观察" + devDef.getName()
                                + "是否有反应；没反应可再点一次，或点「没反应，下一个」");
                return;
            }
            if (test.getCandidateModelIds().isEmpty()) {
                toast("这一组没有可发送的测试信号");
                return;
            }
            String modelId = test.getCandidateModelIds().get(0);
            RemoteDefinition remote = remoteCache.get(modelId);
            if (remote == null) {
                pendingSend = true;
                setStatus("正在准备测试信号…", false);
                prepareCurrent();
                return;
            }
            if (remote.getAcConfiguration() != null) {
                AcConfiguration config = remote.getAcConfiguration();
                AcState state = config.normalizeState(
                        config.createInitialState().withPower(0), 1);
                int[] pattern = KkAcLuaEncoder.encode(config, state, 1);
                transmit(remote.getFrequency(), pattern,
                        "已发送开机测试（制冷 26°），观察空调是否有反应；"
                                + "没反应可再点一次，或点「没反应，下一个」");
                return;
            }
            RemoteCommand power = powerCommand(remote);
            if (power == null) {
                markBadAndAdvance(index, "型号 " + modelId + " 没有电源键，已自动跳过");
                return;
            }
            boolean reverse = useReverse && power.hasReverseCode();
            String code = reverse ? power.getReverseCode() : power.getForwardCode();
            if (power.hasReverseCode()) useReverse = !useReverse;
            int frequency = remote.getFrequency() > 0
                    ? remote.getFrequency() : test.getFrequency();
            transmit(frequency, decodeOrThrow(code),
                    "已发送电源测试" + (reverse ? "（反码）" : "") + "，观察" + devDef.getName()
                            + "是否有反应；没反应可再点一次，或点「没反应，下一个」");
        } catch (Throwable t) {
            toast("发送失败：" + t.getMessage());
            setStatus("发送失败：" + t.getMessage(), true);
        }
    }

    // ---------------- 第二阶段：多候选缩小 ----------------

    private void startNarrow(final List<String> hitCandidates) {
        candidates = hitCandidates;
        groups = null;
        narrowKey = null;
        renderLoading("有反应！还剩 " + candidates.size()
                + " 个候选型号，正在准备再测一个键确认…", true);
        final int my = ++token;
        new Thread(new Runnable() {
            @Override public void run() {
                for (String modelId : hitCandidates) {
                    if (remoteCache.containsKey(modelId)) continue;
                    try {
                        remoteCache.put(modelId, catalog.loadRemoteByModelId(devDef, modelId));
                    } catch (Throwable ignored) {
                        // 读取失败的候选保留在直选列表里，但不参与分组区分。
                    }
                }
                main.post(new Runnable() {
                    @Override public void run() {
                        if (my != token || isFinishing()) return;
                        planNarrowOrPick();
                    }
                });
            }
        }, "StandaloneMatchNarrow").start();
    }

    private void planNarrowOrPick() {
        if (candidates == null || candidates.isEmpty()) {
            renderTest();
            return;
        }
        if (candidates.size() == 1) {
            renderPick("已确认到 1 个候选型号，点选即可保存。");
            showNameDialog(candidates.get(0));
            return;
        }
        for (String key : NARROW_KEYS) {
            List<Group> planned = groupByKey(key);
            if (planned != null && planned.size() >= 2) {
                narrowKey = key;
                groups = planned;
                groupIndex = 0;
                narrowUseReverse = false;
                renderNarrow();
                return;
            }
        }
        renderPick("这几个候选型号的常用按键编码相同，无法再用一个键区分，请直接选一个保存。");
    }

    /** @return 按该键编码分组的结果；任一候选缺该键或读取失败时为 null（不用该键区分）。 */
    private List<Group> groupByKey(String canonicalKey) {
        Map<String, Group> bySignature = new LinkedHashMap<>();
        for (String modelId : candidates) {
            RemoteDefinition remote = remoteCache.get(modelId);
            if (remote == null) return null;
            RemoteCommand command = findCommand(remote, canonicalKey);
            if (command == null || !command.isEnabled()) return null;
            String signature = command.getForwardCode() + "|"
                    + command.getReverseCode() + "|" + remote.getFrequency();
            Group group = bySignature.get(signature);
            if (group == null) {
                group = new Group(command, remote.getFrequency());
                bySignature.put(signature, group);
            }
            group.modelIds.add(modelId);
        }
        return new ArrayList<>(bySignature.values());
    }

    private void renderNarrow() {
        mode = MODE_NARROW;
        String keyLabel = RemoteKeyLabels.labelFor(narrowKey);
        LinearLayout extra = Miuix.vbox(this);
        extra.addView(centeredText("候选型号：" + joinIds(candidates), 12, Miuix.SUB),
                Miuix.lpMatch());
        Button direct = Miuix.secondary(this, "直接选一个");
        direct.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                renderPick("直接选一个型号保存（不做区分测试）。");
            }
        });
        extra.addView(direct, Miuix.withTop(this, Miuix.lpMatch(), 12));
        buildTestScreen(
                "再测一个键确认",
                brandDef.getName() + devDef.getName() + " · 还剩 "
                        + candidates.size() + " 个候选",
                2,
                (float) (groupIndex + 1) / groups.size(),
                (groupIndex + 1) + " / " + groups.size(),
                "发送「" + keyLabel + "」",
                "点按发送「" + keyLabel + "」测试，可重复点按",
                "点按中间按钮发送，然后观察" + devDef.getName() + "是否有反应",
                groupIndex > 0,
                new Runnable() { @Override public void run() { sendNarrow(); } },
                new Runnable() {
                    @Override public void run() {
                        if (groupIndex > 0) {
                            groupIndex--;
                            narrowUseReverse = false;
                            renderNarrow();
                        }
                    }
                },
                new Runnable() { @Override public void run() { onNarrowHit(); } },
                new Runnable() { @Override public void run() { onNarrowNext(); } },
                extra);
    }

    private void sendNarrow() {
        if (!checkIr()) return;
        Group group = groups.get(groupIndex);
        try {
            boolean reverse = narrowUseReverse && group.command.hasReverseCode();
            String code = reverse
                    ? group.command.getReverseCode() : group.command.getForwardCode();
            if (group.command.hasReverseCode()) narrowUseReverse = !narrowUseReverse;
            transmit(group.frequency, decodeOrThrow(code),
                    "已发送「" + RemoteKeyLabels.labelFor(narrowKey) + "」"
                            + (reverse ? "（反码）" : "") + "，观察" + devDef.getName()
                            + "是否有反应；没反应可再点一次，或点「没反应，下一个」");
        } catch (Throwable t) {
            toast("发送失败：" + t.getMessage());
            setStatus("发送失败：" + t.getMessage(), true);
        }
    }

    private void onNarrowHit() {
        candidates = new ArrayList<>(groups.get(groupIndex).modelIds);
        if (candidates.size() == 1) {
            renderPick("已确认到 1 个候选型号，点选即可保存。");
            showNameDialog(candidates.get(0));
        } else {
            planNarrowOrPick();
        }
    }

    private void onNarrowNext() {
        if (groupIndex + 1 >= groups.size()) {
            renderPick("刚才几组「" + RemoteKeyLabels.labelFor(narrowKey)
                    + "」都没反应，请直接选一个型号保存，或返回重新匹配。");
        } else {
            groupIndex++;
            narrowUseReverse = false;
            renderNarrow();
        }
    }

    private void renderPick(String message) {
        mode = MODE_PICK;
        box.removeAllViews();
        addHeader("选一个型号", brandDef.getName() + devDef.getName() + " · 点选后命名保存");
        box.addView(stepBar(3), Miuix.withTop(this, Miuix.lpMatch(), 14));
        LinearLayout msgCard = card();
        msgCard.addView(Miuix.text(this, message, 14, Miuix.SUB, false), Miuix.lpMatch());
        box.addView(msgCard, Miuix.withTop(this, Miuix.lpMatch(), 12));
        if (candidates != null) {
            for (final String modelId : candidates) {
                LinearLayout card = card();
                LinearLayout row = Miuix.row(this);
                LinearLayout left = Miuix.vbox(this);
                left.addView(Miuix.text(this, modelId, 16, Miuix.TEXT, true));
                RemoteDefinition remote = remoteCache.get(modelId);
                String sub;
                if (remote == null) {
                    sub = "点选保存这个型号";
                } else if (remote.getAcConfiguration() != null) {
                    sub = "空调状态型 · 频率 " + remote.getFrequency() + " Hz";
                } else {
                    sub = "固定码按键 " + remote.getCommands().size()
                            + " 个 · 频率 " + remote.getFrequency() + " Hz";
                }
                TextView subView = Miuix.text(this, sub, 12, Miuix.SUB, false);
                subView.setPadding(0, Miuix.dp(this, 4), 0, 0);
                left.addView(subView);
                row.addView(left, Miuix.lpWeight());
                row.addView(Miuix.text(this, "添加 ›", 14, AddDeviceActivity.addOrange(), true));
                card.addView(row, Miuix.lpMatch());
                card.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { showNameDialog(modelId); }
                });
                box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 8));
            }
        }
        Button restart = Miuix.secondary(this, "返回重新匹配");
        restart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { restartMatching(); }
        });
        box.addView(restart, Miuix.withTop(this, Miuix.lpMatch(), 16));
        Miuix.appendPowerBy(box, this);
    }

    // ---------------- 命中保存 / 没找到 ----------------

    private void showNameDialog(final String modelId) {
        final String defaultName = brandDef.getName() + devDef.getName();
        final EditText edit = new EditText(this);
        edit.setText(defaultName);
        edit.setSelectAllOnFocus(true);
        edit.setSingleLine(true);
        edit.setTextSize(16);
        edit.setTextColor(Miuix.TEXT);
        edit.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 14, Miuix.LINE, 1));
        edit.setPadding(Miuix.dp(this, 14), Miuix.dp(this, 10),
                Miuix.dp(this, 14), Miuix.dp(this, 10));
        FrameLayout wrap = new FrameLayout(this);
        int pad = Miuix.dp(this, 20);
        wrap.setPadding(pad, Miuix.dp(this, 8), pad, 0);
        wrap.addView(edit, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = Miuix.dialogBuilder(this)
                .setTitle("添加遥控器")
                .setMessage(brandDef.getName() + devDef.getName()
                        + " · 型号 " + modelId + "\n给它起个名字：")
                .setView(wrap)
                .setPositiveButton("添加", (d, w) -> {
                    String name = edit.getText().toString().trim();
                    if (name.isEmpty()) name = defaultName;
                    DeviceStore.Device added = DeviceStore.get(this).add(name, devDef.getDeviceId(), brandDef.getBrandId(),
                            brandDef.getName(), modelId);
                    Miuix.setLastDeviceId(this, added.id);
                    toast("已添加：" + name);
                    Intent intent = new Intent(this, MainActivity.class);
                    intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    intent.putExtra("stay_home", true);
                    startActivity(intent);
                    finish();
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        Miuix.styleDialog(dialog, this);
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive != null) positive.setTextColor(AddDeviceActivity.addOrange());
    }

    private void renderNoMatch(boolean emptyBrand) {
        mode = MODE_NO_MATCH;
        box.removeAllViews();
        addHeader("逐个匹配", brandDef.getName() + devDef.getName());
        box.addView(stepBar(1), Miuix.withTop(this, Miuix.lpMatch(), 14));
        LinearLayout card = card();
        card.addView(Miuix.text(this, "没找到能用的", 24, Miuix.TEXT, true), Miuix.lpMatch());
        String detail = emptyBrand
                ? "这个品牌在码库里没有可匹配的型号，可以手动选型号直接添加。"
                : "已逐个测试 " + tests.size() + " 组信号，" + devDef.getName()
                        + "都没有反应。确认手机对准设备、距离不要太远，"
                        + "也可以手动选型号直接添加。";
        TextView msg = Miuix.text(this, detail, 14, Miuix.SUB, false);
        msg.setPadding(0, Miuix.dp(this, 10), 0, 0);
        msg.setLineSpacing(0, 1.25f);
        card.addView(msg, Miuix.lpMatch());
        box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 16));
        if (!emptyBrand) {
            Button restart = Miuix.primary(this, "重新匹配");
            restart.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { restartMatching(); }
            });
            box.addView(restart, Miuix.withTop(this, Miuix.lpMatch(), 22));
        }
        Button manual = Miuix.secondary(this, "手动选型号");
        manual.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openManualModels(); }
        });
        box.addView(manual, Miuix.withTop(this, Miuix.lpMatch(), 12));
        Miuix.appendPowerBy(box, this);
    }

    private void restartMatching() {
        token++;
        candidates = null;
        groups = null;
        narrowKey = null;
        badTests.clear();
        index = 0;
        useReverse = false;
        pendingSend = false;
        if (tests.isEmpty()) {
            renderLoading("正在读取匹配数据…", false);
            loadTests();
        } else {
            renderTest();
        }
    }

    private void openManualModels() {
        Intent intent = new Intent(this, AddDeviceActivity.class);
        putExtras(intent, devDef, brandDef);
        intent.putExtra(EXTRA_MANUAL_MODELS, true);
        startActivity(intent);
        finish();
    }

    private void renderLoading(String message, boolean forNarrow) {
        mode = MODE_LOADING;
        loadingNarrow = forNarrow;
        box.removeAllViews();
        addHeader(forNarrow ? "再测一个键确认" : "逐个匹配",
                devDef == null || brandDef == null
                        ? "" : brandDef.getName() + devDef.getName());
        box.addView(stepBar(forNarrow ? 2 : 1), Miuix.withTop(this, Miuix.lpMatch(), 14));
        LinearLayout card = card();
        TextView msg = centeredText(message, 14, Miuix.SUB);
        msg.setPadding(0, Miuix.dp(this, 24), 0, Miuix.dp(this, 24));
        msg.setLineSpacing(0, 1.3f);
        card.addView(msg, Miuix.lpMatch());
        box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 16));
    }

    private void renderError(String message) {
        mode = MODE_ERROR;
        box.removeAllViews();
        addHeader("逐个匹配",
                devDef == null || brandDef == null
                        ? "" : brandDef.getName() + devDef.getName());
        LinearLayout card = card();
        TextView msg = Miuix.text(this, message, 14, Miuix.RED, false);
        msg.setLineSpacing(0, 1.3f);
        card.addView(msg, Miuix.lpMatch());
        box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 16));
        if (devDef != null && brandDef != null) {
            Button manual = Miuix.secondary(this, "手动选型号");
            manual.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openManualModels(); }
            });
            box.addView(manual, Miuix.withTop(this, Miuix.lpMatch(), 18));
        }
        Button back = Miuix.secondary(this, "返回");
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        box.addView(back, Miuix.withTop(this, Miuix.lpMatch(), 12));
    }

    // ---------------- 通用界面 ----------------

    /** 白卡：细描边 + 浅阴影（颜色走主题字段）。 */
    private LinearLayout card() {
        LinearLayout card = Miuix.vbox(this);
        card.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 18, Miuix.LINE, 1));
        card.setElevation(Miuix.dp(this, 2));
        int pad = Miuix.dp(this, 16);
        card.setPadding(pad, Miuix.dp(this, 14), pad, Miuix.dp(this, 14));
        return card;
    }

    /** 统一顶栏：左 ‹ 返回圆钮、中间标题+副标题居中、右侧等宽占位。 */
    private void addHeader(String title, String subtitle) {
        LinearLayout top = Miuix.row(this);
        int btnSize = Miuix.dp(this, 40);
        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(26);
        back.setTextColor(Miuix.TEXT);
        back.setGravity(Gravity.CENTER);
        back.setIncludeFontPadding(false);
        back.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 20, Miuix.LINE, 1));
        back.setElevation(Miuix.dp(this, 2));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { handleBack(); }
        });
        top.addView(back, new LinearLayout.LayoutParams(btnSize, btnSize));
        LinearLayout tb = Miuix.vbox(this);
        tb.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView titleView = Miuix.text(this, title, 19, Miuix.TEXT, true);
        titleView.setGravity(Gravity.CENTER);
        tb.addView(titleView, Miuix.lpMatch());
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subtitleView = Miuix.text(this, subtitle, 12, Miuix.SUB, false);
            subtitleView.setGravity(Gravity.CENTER);
            subtitleView.setPadding(0, Miuix.dp(this, 3), 0, 0);
            tb.addView(subtitleView, Miuix.lpMatch());
        }
        top.addView(tb, Miuix.lpWeight());
        top.addView(new View(this), new LinearLayout.LayoutParams(btnSize, btnSize));
        box.addView(top, Miuix.lpMatch());
    }

    /** 步骤条 3 段：逐个测试 → 再测确认 → 选型号保存，当前段蓝色。 */
    private LinearLayout stepBar(int active) {
        String[] labels = {"逐个测试", "再测确认", "选型号保存"};
        LinearLayout row = Miuix.row(this);
        row.setGravity(Gravity.TOP);
        for (int i = 0; i < labels.length; i++) {
            LinearLayout seg = Miuix.vbox(this);
            seg.setGravity(Gravity.CENTER_HORIZONTAL);
            View bar = new View(this);
            boolean current = i + 1 == active;
            boolean done = i + 1 < active;
            bar.setBackground(Miuix.rounded(
                    current ? Miuix.BLUE : done ? tintStrong(Miuix.BLUE) : Miuix.TRACK_OFF,
                    this, 3));
            seg.addView(bar, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Miuix.dp(this, 6)));
            TextView label = Miuix.text(this, labels[i], 11,
                    current ? Miuix.BLUE : Miuix.SUB, current);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, Miuix.dp(this, 6), 0, 0);
            seg.addView(label, Miuix.lpMatch());
            LinearLayout.LayoutParams lp = Miuix.lpWeight();
            if (i > 0) lp.leftMargin = Miuix.dp(this, 8);
            row.addView(seg, lp);
        }
        return row;
    }

    private void buildTestScreen(String title, String subtitle, int step,
                                 float progress, String progressLabel,
                                 String sendSub, String caption, String status,
                                 boolean prevEnabled, final Runnable onSend,
                                 final Runnable onPrev, final Runnable onHit,
                                 final Runnable onNext, View extra) {
        box.removeAllViews();
        addHeader(title, subtitle);
        box.addView(stepBar(step), Miuix.withTop(this, Miuix.lpMatch(), 14));

        // 品牌卡片：品牌名大字 + 操作提示
        LinearLayout brandCard = card();
        LinearLayout brandRow = Miuix.row(this);
        brandRow.addView(Miuix.text(this, brandDef.getName(), 24, Miuix.TEXT, true),
                Miuix.lpWeight());
        TextView typeChip = Miuix.text(this, devDef.getName(), 12, Miuix.BLUE, true);
        typeChip.setBackground(Miuix.rounded(tint(Miuix.BLUE), this, 12));
        typeChip.setPadding(Miuix.dp(this, 10), Miuix.dp(this, 5),
                Miuix.dp(this, 10), Miuix.dp(this, 5));
        brandRow.addView(typeChip);
        brandCard.addView(brandRow, Miuix.lpMatch());
        TextView hint = Miuix.text(this,
                "手机对准设备，点下面按钮发送测试信号，观察有没有反应",
                13, Miuix.SUB, false);
        hint.setPadding(0, Miuix.dp(this, 8), 0, 0);
        hint.setLineSpacing(0, 1.3f);
        brandCard.addView(hint, Miuix.lpMatch());
        box.addView(brandCard, Miuix.withTop(this, Miuix.lpMatch(), 14));

        // 大圆测试按钮：主题色渐变 + 浅阴影
        LinearLayout circleRow = Miuix.row(this);
        circleRow.setGravity(Gravity.CENTER);
        LinearLayout circle = Miuix.vbox(this);
        circle.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable gradient =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                        new int[]{lighten(Miuix.BLUE), Miuix.BLUE});
        gradient.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        gradient.setStroke(Miuix.dp(this, 1), lighten(Miuix.BLUE));
        circle.setBackground(gradient);
        circle.setElevation(Miuix.dp(this, 6));
        TextView sendTitle = Miuix.text(this, "发送测试", 22, Miuix.ON_BLUE, true);
        sendTitle.setGravity(Gravity.CENTER);
        circle.addView(sendTitle, Miuix.lpMatch());
        TextView sendSubView = Miuix.text(this, sendSub, 13, Miuix.ON_BLUE, false);
        sendSubView.setGravity(Gravity.CENTER);
        sendSubView.setAlpha(0.85f);
        sendSubView.setPadding(0, Miuix.dp(this, 6), 0, 0);
        circle.addView(sendSubView, Miuix.lpMatch());
        circle.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    v.setAlpha(0.85f);
                } else if (event.getAction() == MotionEvent.ACTION_UP
                        || event.getAction() == MotionEvent.ACTION_CANCEL) {
                    v.setAlpha(1f);
                }
                return false;
            }
        });
        circle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onSend.run(); }
        });
        int circleSize = Miuix.dp(this, 176);
        circleRow.addView(circle, new LinearLayout.LayoutParams(circleSize, circleSize));
        box.addView(circleRow, Miuix.withTop(this, Miuix.lpMatch(), 26));

        TextView captionView = centeredText(caption, 13, Miuix.SUB);
        box.addView(captionView, Miuix.withTop(this, Miuix.lpMatch(), 16));

        statusView = centeredText(status, 13, Miuix.TEXT);
        statusView.setLineSpacing(0, 1.3f);
        box.addView(statusView, Miuix.withTop(this, Miuix.lpMatch(), 8));
        if (!hasIr()) {
            setStatus("本机没有红外发射器，无法发送测试信号；"
                    + "可以改用「手动选型号」添加，或换一台带红外发射器的手机匹配。", true);
        }

        if (extra != null) {
            LinearLayout extraCard = card();
            extraCard.addView(extra, Miuix.lpMatch());
            box.addView(extraCard, Miuix.withTop(this, Miuix.lpMatch(), 14));
        }

        // 进度条 x/N
        LinearLayout progressRow = Miuix.row(this);
        LinearLayout track = Miuix.row(this);
        float clamped = Math.max(0.02f, Math.min(1f, progress));
        View fill = new View(this);
        fill.setBackground(Miuix.rounded(Miuix.BLUE, this, 3));
        track.addView(fill, new LinearLayout.LayoutParams(0, Miuix.dp(this, 6), clamped));
        View rest = new View(this);
        rest.setBackground(Miuix.rounded(Miuix.TRACK_OFF, this, 3));
        track.addView(rest, new LinearLayout.LayoutParams(0, Miuix.dp(this, 6), 1f - clamped));
        progressRow.addView(track, Miuix.lpWeight());
        TextView progressText = Miuix.text(this, progressLabel, 12, Miuix.SUB, false);
        progressText.setPadding(Miuix.dp(this, 10), 0, 0, 0);
        progressRow.addView(progressText);
        box.addView(progressRow, Miuix.withTop(this, Miuix.lpMatch(), 20));

        // 底部：上一个 / ✓有反应确定可用（绿色大按钮）/ 没反应›（红字）
        LinearLayout bottom = Miuix.row(this);
        Button prev = Miuix.secondary(this, "上一个");
        prev.setTextSize(14);
        prev.setPadding(Miuix.dp(this, 12), Miuix.dp(this, 10),
                Miuix.dp(this, 12), Miuix.dp(this, 10));
        prev.setEnabled(prevEnabled);
        if (!prevEnabled) prev.setAlpha(0.35f);
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onPrev.run(); }
        });
        bottom.addView(prev, Miuix.lpWrap());

        Button hit = new Button(this);
        hit.setText("✓ 有反应，确定可用");
        hit.setAllCaps(false);
        hit.setTextSize(15);
        hit.setTextColor(Miuix.ON_BLUE);
        hit.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        hit.setBackground(Miuix.rounded(Miuix.GREEN, this, 16));
        hit.setElevation(Miuix.dp(this, 3));
        int hitHeight = Miuix.dp(this, Miuix.isLargeText() ? 58 : 52);
        hit.setMinHeight(hitHeight);
        hit.setMinimumHeight(hitHeight);
        hit.setPadding(Miuix.dp(this, 10), Miuix.dp(this, 10),
                Miuix.dp(this, 10), Miuix.dp(this, 10));
        if (android.os.Build.VERSION.SDK_INT >= 21) hit.setStateListAnimator(null);
        LinearLayout.LayoutParams hitLp = Miuix.lpWeight();
        hitLp.leftMargin = Miuix.dp(this, 10);
        hitLp.rightMargin = Miuix.dp(this, 6);
        hit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onHit.run(); }
        });
        bottom.addView(hit, hitLp);

        Button next = new Button(this);
        next.setText("没反应 ›");
        next.setAllCaps(false);
        next.setTextSize(14);
        next.setTextColor(Miuix.RED);
        next.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        next.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        next.setMinHeight(0);
        next.setMinimumHeight(Miuix.dp(this, 48));
        next.setPadding(Miuix.dp(this, 8), Miuix.dp(this, 10),
                Miuix.dp(this, 4), Miuix.dp(this, 10));
        if (android.os.Build.VERSION.SDK_INT >= 21) next.setStateListAnimator(null);
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onNext.run(); }
        });
        bottom.addView(next, Miuix.lpWrap());
        box.addView(bottom, Miuix.withTop(this, Miuix.lpMatch(), 16));

        // 底部手动选型号链接
        TextView manual = centeredText("匹配不到？手动选型号", 14, Miuix.BLUE);
        manual.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        manual.setPadding(0, Miuix.dp(this, 14), 0, Miuix.dp(this, 6));
        manual.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openManualModels(); }
        });
        box.addView(manual, Miuix.lpMatch());
        Miuix.appendPowerBy(box, this);
    }

    private TextView centeredText(String text, float sp, int color) {
        TextView view = Miuix.text(this, text, sp, color, false);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private void setStatus(String text, boolean error) {
        if (statusView == null) return;
        statusView.setText(text);
        statusView.setTextColor(error ? Miuix.RED : Miuix.TEXT);
    }

    private static int tint(int color) {
        return (color & 0x00FFFFFF) | 0x1A000000;
    }

    private static int tintStrong(int color) {
        return (color & 0x00FFFFFF) | 0x66000000;
    }

    /** 与白色混合 35% 的浅色（渐变起点）。 */
    private static int lighten(int color) {
        int r = android.graphics.Color.red(color);
        int g = android.graphics.Color.green(color);
        int b = android.graphics.Color.blue(color);
        r += (255 - r) * 35 / 100;
        g += (255 - g) * 35 / 100;
        b += (255 - b) * 35 / 100;
        return android.graphics.Color.rgb(r, g, b);
    }

    private String joinIds(List<String> ids) {
        StringBuilder builder = new StringBuilder();
        for (String id : ids) {
            if (builder.length() > 0) builder.append("、");
            builder.append(id);
        }
        return builder.toString();
    }

    // ---------------- 发送与按键查找 ----------------

    private boolean checkIr() {
        if (hasIr()) return true;
        toast("本机没有红外发射器，无法发送测试信号");
        setStatus("本机没有红外发射器，无法发送测试信号；"
                + "可以改用「手动选型号」添加，或换一台带红外发射器的手机匹配。", true);
        return false;
    }

    private void transmit(int frequency, int[] pattern, String okStatus) {
        buzz();
        ir.transmit(frequency > 0 ? frequency : DEFAULT_FREQUENCY, pattern);
        setStatus(okStatus, false);
    }

    private static int[] decodeOrThrow(String code) {
        int[] pattern = FixedIrDecoder.decode(code);
        if (pattern == null || pattern.length == 0) {
            throw new IllegalStateException("红外码解码失败");
        }
        return pattern;
    }

    /** @return 固定码型号的电源键（key=power 或标题「电源」）；没有时为 null。 */
    private static RemoteCommand powerCommand(RemoteDefinition remote) {
        for (RemoteCommand command : remote.getCommands()) {
            if (command.isEnabled() && "power".equalsIgnoreCase(command.getKey())) {
                return command;
            }
        }
        for (RemoteCommand command : remote.getCommands()) {
            if (command.isEnabled() && "电源".equals(command.getTitle())) return command;
        }
        return null;
    }

    /** @return 与规范键名匹配的按键（先精确 key，再中文标题）；没有时为 null。 */
    private static RemoteCommand findCommand(RemoteDefinition remote, String canonicalKey) {
        for (RemoteCommand command : remote.getCommands()) {
            if (canonicalKey.equalsIgnoreCase(command.getKey())) return command;
        }
        String label = RemoteKeyLabels.labelFor(canonicalKey);
        for (RemoteCommand command : remote.getCommands()) {
            String title = command.getTitle() == null ? "" : command.getTitle().trim();
            if (title.equals(label)) return command;
            if ("mute".equals(canonicalKey) && title.contains("静音")) return command;
            if ("vol+".equals(canonicalKey)
                    && (title.contains("音量+") || title.contains("音量增加"))) return command;
            if ("ch+".equals(canonicalKey)
                    && (title.contains("频道+") || title.contains("频道增加"))) return command;
            if ("ok".equals(canonicalKey) && title.equals("确定")) return command;
            if ("input".equals(canonicalKey) && title.contains("信号源")) return command;
        }
        return null;
    }

    private void handleBack() {
        if (mode == MODE_LOADING && loadingNarrow && !tests.isEmpty()) {
            token++;
            candidates = null;
            groups = null;
            narrowKey = null;
            renderTest();
        } else if (mode == MODE_PICK && groups != null && candidates != null
                && candidates.size() > 1) {
            renderNarrow();
        } else if (mode == MODE_NARROW || mode == MODE_PICK) {
            token++;
            candidates = null;
            groups = null;
            narrowKey = null;
            renderTest();
        } else {
            token++;
            finish();
        }
    }

    @Override public void onBackPressed() {
        handleBack();
    }

    private void buzz() {
        try {
            if (vibrator == null || !vibrator.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createOneShot(
                        28, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(28);
            }
        } catch (Throwable ignored) {}
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
