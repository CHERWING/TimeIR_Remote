package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.cherwin.miremotecontrol.Standalone.core.BrandDefinition;
import com.cherwin.miremotecontrol.Standalone.core.DeviceDefinition;
import com.cherwin.miremotecontrol.Standalone.core.RemoteCatalog;
import com.cherwin.miremotecontrol.Standalone.core.RemoteDefinition;
import com.cherwin.miremotecontrol.Standalone.core.RemoteSummary;
import com.cherwin.miremotecontrol.Standalone.data.DeviceStore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 添加设备：设备类型（3 列网格）→ 品牌（拼音首字母 A-Z 分组 + 右侧字母索引，
 * 点行进逐个匹配，行内「手动选型号」直接进型号列表）→ 型号（手动点选直接添加，
 * 不测试）。
 *
 * <p>匹配页「手动选型号」也会带 extras 回到本页并直接打开型号列表。</p>
 */
public class AddDeviceActivity extends Activity {
    /** 橙色只给「添加」动作（暖橙主题下主色本身即橙色，深色下用浅橙保对比）。 */
    static int addOrange() {
        return Miuix.BLUE; // 添加动作跟主题主色
    }

    private static class Row {
        final String title, sub;
        final Object data;
        Row(String t, String s, Object d) { title = t; sub = s; data = d; }
    }

    private RemoteCatalog catalog;
    private ScrollView page;
    private LinearLayout box, listBox, indexBar;
    private TextView titleView, subtitleView, loading, indexBubble;
    private EditText search;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Row> rows = new ArrayList<>();
    private int step = 0; // 0=device types, 1=brands, 2=models
    private DeviceDefinition devDef;
    private BrandDefinition brandDef;
    private int token = 0;

    // 品牌分组 / 索引 / 型号数
    private final Map<Character, View> groupHeaders = new HashMap<>();
    private final List<Character> indexLetters = new ArrayList<>();
    /** brand stableId -> 型号数（-1 表示读取失败）。 */
    private final Map<String, Integer> brandCounts = new HashMap<>();
    /** 当前渲染中 brand stableId -> 型号数 TextView（后台数完后原地更新）。 */
    private final Map<String, TextView> countViews = new HashMap<>();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        catalog = new RemoteCatalog(getApplicationContext());
        box = Miuix.vbox(this);
        page = Miuix.page(this, box);
        page.setFillViewport(false); // 内容不满一屏时不拉伸，避免网格最后一行被顶开
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Miuix.BG);
        root.addView(page, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        indexBar = buildIndexBar();
        FrameLayout.LayoutParams indexLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        indexLp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        indexLp.rightMargin = Miuix.dp(this, 2);
        root.addView(indexBar, indexLp);
        indexBubble = new TextView(this);
        indexBubble.setTextSize(22);
        indexBubble.setTextColor(Miuix.ON_BLUE);
        indexBubble.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        indexBubble.setGravity(Gravity.CENTER);
        indexBubble.setIncludeFontPadding(false);
        indexBubble.setBackground(Miuix.rounded(Miuix.BLUE, this, 28));
        indexBubble.setVisibility(View.GONE);
        int bubbleSize = Miuix.dp(this, 56);
        FrameLayout.LayoutParams bubbleLp = new FrameLayout.LayoutParams(bubbleSize, bubbleSize);
        bubbleLp.gravity = Gravity.CENTER;
        root.addView(indexBubble, bubbleLp);
        setContentView(root);
        buildShell();
        // 匹配页「手动选型号」入口：直接打开该品牌型号列表。
        if (getIntent() != null
                && getIntent().getBooleanExtra(MatchActivity.EXTRA_MANUAL_MODELS, false)) {
            DeviceDefinition device = MatchActivity.deviceFromIntent(getIntent());
            BrandDefinition brand = MatchActivity.brandFromIntent(getIntent());
            if (device != null && brand != null) {
                devDef = device;
                brandDef = brand;
                loadRemotes();
                return;
            }
        }
        loadDevices();
    }

    // ---------------- 统一顶栏 / 卡片 ----------------

    /** 白卡：细描边 + 浅阴影（颜色走主题字段）。 */
    private LinearLayout card() {
        LinearLayout card = Miuix.vbox(this);
        card.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 18, Miuix.LINE, 1));
        card.setElevation(Miuix.dp(this, 2));
        int p = Miuix.dp(this, 16);
        card.setPadding(p, Miuix.dp(this, 14), p, Miuix.dp(this, 14));
        return card;
    }

    /** 左侧圆形返回钮。 */
    private TextView backButton() {
        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(26);
        back.setTextColor(Miuix.TEXT);
        back.setGravity(Gravity.CENTER);
        back.setIncludeFontPadding(false);
        back.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 20, Miuix.LINE, 1));
        back.setElevation(Miuix.dp(this, 2));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { goBack(); }
        });
        return back;
    }

    private void buildShell() {
        LinearLayout top = Miuix.row(this);
        int btnSize = Miuix.dp(this, 40);
        top.addView(backButton(), new LinearLayout.LayoutParams(btnSize, btnSize));
        LinearLayout tb = Miuix.vbox(this);
        tb.setGravity(Gravity.CENTER_HORIZONTAL);
        titleView = Miuix.text(this, "添加设备", 19, Miuix.TEXT, true);
        titleView.setGravity(Gravity.CENTER);
        tb.addView(titleView, Miuix.lpMatch());
        subtitleView = Miuix.text(this, "", 12, Miuix.SUB, false);
        subtitleView.setGravity(Gravity.CENTER);
        subtitleView.setPadding(0, Miuix.dp(this, 3), 0, 0);
        tb.addView(subtitleView, Miuix.lpMatch());
        top.addView(tb, Miuix.lpWeight());
        top.addView(new View(this), new LinearLayout.LayoutParams(btnSize, btnSize));
        box.addView(top, Miuix.lpMatch());

        search = new EditText(this);
        search.setHint("搜索品牌…");
        search.setSingleLine(true);
        search.setTextSize(14);
        search.setTextColor(Miuix.TEXT);
        search.setHintTextColor(Miuix.SUB);
        search.setBackground(Miuix.roundedStroke(Miuix.CARD, this, 14, Miuix.LINE, 1));
        search.setElevation(Miuix.dp(this, 1));
        search.setPadding(Miuix.dp(this, 14), Miuix.dp(this, 10), Miuix.dp(this, 14), Miuix.dp(this, 10));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { renderRows(); }
        });
        box.addView(search, Miuix.withTop(this, Miuix.lpMatch(), 12));

        loading = Miuix.text(this, "", 12, Miuix.SUB, false);
        loading.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 10), Miuix.dp(this, 6), 0);
        box.addView(loading, Miuix.lpMatch());

        listBox = Miuix.vbox(this);
        box.addView(listBox, Miuix.lpMatch());
        Miuix.appendPowerBy(box, this); // page() 时 box 尚空，署名移到末尾
    }

    /** 按当前步骤刷新标题、副标题、搜索框与索引条。 */
    private void applyStepUi() {
        if (step == 0) {
            titleView.setText("选择设备类型");
            subtitleView.setText("先选设备类型");
            search.setVisibility(View.GONE);
        } else if (step == 1) {
            titleView.setText("选择品牌");
            subtitleView.setText(devDef.getName() + " · 选品牌后逐个发送测试信号匹配");
            search.setHint("搜索品牌…");
            search.setVisibility(View.VISIBLE);
        } else {
            titleView.setText("选择型号");
            subtitleView.setText(brandDef.getName() + " · 点选型号直接添加（不测试）");
            search.setHint("搜索型号 ID…");
            search.setVisibility(View.VISIBLE);
        }
        indexBar.setVisibility(step == 1 && !indexLetters.isEmpty() ? View.VISIBLE : View.GONE);
        // 品牌步给右侧索引条留位，避免盖住「手动选型号」。
        listBox.setPadding(0, 0, step == 1 ? Miuix.dp(this, 20) : 0, 0);
    }

    private void goBack() {
        search.setText("");
        if (step == 2) {
            step = 1;
            brandDef = null;
            loadBrands();
        } else if (step == 1) {
            step = 0;
            devDef = null;
            loadDevices();
        } else {
            finish();
        }
    }

    @Override public void onBackPressed() {
        goBack();
    }

    private void setLoading(String s) {
        loading.setText(s);
    }

    // ---------------- 数据加载（逻辑不变） ----------------

    private void loadDevices() {
        step = 0;
        applyStepUi();
        setLoading("正在读取设备类型…");
        final int my = ++token;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<DeviceDefinition> list = catalog.loadDevices();
                    final List<Row> out = new ArrayList<>();
                    for (DeviceDefinition d : list) {
                        // 网格只显示图标+名称，不显示 1_TV 等内部 ID；资源错误仍提示。
                        out.add(new Row(d.getName(),
                                d.getChildLoadError() == null ? "" : d.getChildLoadError(), d));
                    }
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (my != token) return;
                            rows.clear(); rows.addAll(out);
                            setLoading("共 " + out.size() + " 种设备类型");
                            renderRows();
                        }
                    });
                } catch (final Throwable t) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (my != token) return;
                            setLoading("读取设备类型失败：" + t);
                        }
                    });
                }
            }
        }, "StandaloneDevices").start();
    }

    private void loadBrands() {
        step = 1;
        indexLetters.clear();
        indexBar.removeAllViews();
        applyStepUi();
        setLoading("正在读取品牌…");
        final int my = ++token;
        final DeviceDefinition device = devDef;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<BrandDefinition> list = catalog.loadBrands(device);
                    final List<Row> out = new ArrayList<>();
                    for (BrandDefinition b : list) {
                        out.add(new Row(b.getName(), "点选逐个匹配", b));
                    }
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (my != token) return;
                            rows.clear(); rows.addAll(out);
                            setLoading("共 " + out.size() + " 个品牌 · 按拼音首字母分组");
                            renderRows();
                            startBrandCounts(my, device, list);
                        }
                    });
                } catch (final Throwable t) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (my != token) return;
                            setLoading("读取品牌失败：" + t);
                        }
                    });
                }
            }
        }, "StandaloneBrands").start();
    }

    /**
     * 后台逐品牌数型号（只读品牌 JSON，catalog 内有缓存），分批原地更新行内
     * 型号数，不重渲染列表、不丢滚动位置；离开品牌步（token 变化）即停。
     */
    private void startBrandCounts(final int my, final DeviceDefinition device,
                                  final List<BrandDefinition> brands) {
        new Thread(new Runnable() {
            @Override public void run() {
                int done = 0;
                for (BrandDefinition brand : brands) {
                    if (my != token) return;
                    String id = brand.getStableId();
                    if (!brandCounts.containsKey(id)) {
                        int count;
                        try {
                            count = catalog.loadRemotes(device, brand).size();
                        } catch (Throwable t) {
                            count = -1;
                        }
                        synchronized (brandCounts) {
                            brandCounts.put(id, count);
                        }
                    }
                    if (++done % 40 == 0) postCountRefresh(my);
                }
                postCountRefresh(my);
            }
        }, "StandaloneBrandCounts").start();
    }

    private void postCountRefresh(final int my) {
        main.post(new Runnable() {
            @Override public void run() {
                if (my != token || step != 1) return;
                for (Map.Entry<String, TextView> e : countViews.entrySet()) {
                    Integer count;
                    synchronized (brandCounts) {
                        count = brandCounts.get(e.getKey());
                    }
                    if (count != null) e.getValue().setText(countText(count));
                }
            }
        });
    }

    private static String countText(int count) {
        return count < 0 ? "点选逐个匹配" : count + " 个型号 · 点选逐个匹配";
    }

    private void loadRemotes() {
        step = 2;
        applyStepUi();
        setLoading("正在读取型号列表…");
        final int my = ++token;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<RemoteSummary> list = catalog.loadRemotes(devDef, brandDef);
                    final List<Row> out = new ArrayList<>();
                    for (RemoteSummary s : list) {
                        out.add(new Row(s.getModelId(), "点选直接添加（不测试）", s));
                    }
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (my != token) return;
                            rows.clear(); rows.addAll(out);
                            setLoading("共 " + out.size() + " 个型号");
                            renderRows();
                        }
                    });
                } catch (final Throwable t) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (my != token) return;
                            setLoading("读取型号失败：" + t);
                        }
                    });
                }
            }
        }, "StandaloneModels").start();
    }

    // ---------------- 渲染 ----------------

    private void renderRows() {
        listBox.removeAllViews();
        groupHeaders.clear();
        countViews.clear();
        String q = search.getText() == null ? "" : search.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<Row> visible = new ArrayList<>();
        for (Row r : rows) {
            if (!q.isEmpty() && !(r.title.toLowerCase(Locale.ROOT).contains(q)
                    || (r.sub != null && r.sub.toLowerCase(Locale.ROOT).contains(q)))) continue;
            visible.add(r);
            // 品牌步不截断（A-Z 索引要能跳到全部字母）；型号步仍截 200 条。
            if (step != 1 && visible.size() >= 200) break;
        }
        if (step == 0) {
            renderDeviceGrid(visible);
        } else if (step == 1) {
            renderBrandGroups(visible);
        } else {
            for (Row r : visible) {
                listBox.addView(modelCard(r), Miuix.withTop(this, Miuix.lpMatch(), 8));
            }
        }
        if (rows.isEmpty()) return;
        if (visible.isEmpty()) {
            LinearLayout empty = card();
            TextView hint = Miuix.text(this, "没有匹配（清空搜索或换个关键词）", 13, Miuix.SUB, false);
            hint.setGravity(Gravity.CENTER);
            empty.addView(hint, Miuix.lpMatch());
            listBox.addView(empty, Miuix.withTop(this, Miuix.lpMatch(), 12));
        } else if (step != 1 && visible.size() >= 200) {
            TextView more = Miuix.text(this, "只显示前 200 条，可用搜索缩小范围", 12, Miuix.SUB, false);
            more.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 10), Miuix.dp(this, 6), 0);
            listBox.addView(more, Miuix.lpMatch());
        }
    }

    /** 设备类型 3 列卡片网格：图标字形 + 名称，间隔统一 10dp。 */
    private void renderDeviceGrid(List<Row> visible) {
        for (int i = 0; i < visible.size(); i += 3) {
            LinearLayout row = Miuix.row(this);
            row.setGravity(Gravity.TOP);
            for (int j = 0; j < 3; j++) {
                LinearLayout.LayoutParams lp = Miuix.lpWeight();
                if (j > 0) lp.leftMargin = Miuix.dp(this, 10);
                if (i + j < visible.size()) {
                    row.addView(deviceCell(visible.get(i + j)), lp);
                } else {
                    row.addView(new View(this), lp);
                }
            }
            listBox.addView(row, Miuix.withTop(this, Miuix.lpMatch(), 10));
        }
    }

    private LinearLayout deviceCell(final Row r) {
        LinearLayout cell = card();
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setMinimumHeight(Miuix.dp(this, 104));
        int deviceId = r.data instanceof DeviceDefinition
                ? ((DeviceDefinition) r.data).getDeviceId() : -1;
        TextView glyph = new TextView(this);
        glyph.setText(deviceGlyph(deviceId));
        glyph.setTextSize(26);
        glyph.setGravity(Gravity.CENTER);
        glyph.setIncludeFontPadding(false);
        int accent = Miuix.accentFor(deviceId);
        glyph.setBackground(Miuix.rounded((accent & 0x00FFFFFF) | 0x1A000000, this, 26));
        int glyphSize = Miuix.dp(this, 52);
        cell.addView(glyph, new LinearLayout.LayoutParams(glyphSize, glyphSize));
        TextView name = Miuix.text(this, r.title, 14, Miuix.TEXT, true);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, Miuix.dp(this, 8), 0, 0);
        cell.addView(name, Miuix.lpMatch());
        if (r.sub != null && !r.sub.isEmpty()) {
            TextView error = Miuix.text(this, r.sub, 11, Miuix.RED, false);
            error.setGravity(Gravity.CENTER);
            error.setPadding(0, Miuix.dp(this, 4), 0, 0);
            cell.addView(error, Miuix.lpMatch());
        }
        cell.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onRowClick(r); }
        });
        return cell;
    }

    private static String deviceGlyph(int deviceId) {
        switch (deviceId) {
            case 1: return "📺";   // 电视
            case 2: return "📡";   // 机顶盒
            case 3: return "❄️";   // 空调
            case 4: return "💿";   // DVD
            case 6: return "🌀";   // 风扇
            case 8: return "🔊";   // 功放
            case 10: return "📽️";  // 投影仪
            case 11: return "🛰️";  // 卫星电视
            case 12: return "📦";   // 盒子
            case 13: return "📷";   // 单反
            case 14: return "💡";   // 灯泡
            case 15: return "🍃";   // 空气净化器
            case 16: return "🚿";   // 热水器
            default: return "🎛️";
        }
    }

    /** 品牌按拼音首字母 A-Z 分组（# 最后）；组内保持码库原顺序（热门在前）。 */
    private void renderBrandGroups(List<Row> visible) {
        Map<Character, List<Row>> groups = new TreeMap<>(
                (a, b) -> PinyinInitial.orderOf(a) - PinyinInitial.orderOf(b));
        for (Row r : visible) {
            char initial = PinyinInitial.initialOf(r.title);
            List<Row> group = groups.get(initial);
            if (group == null) {
                group = new ArrayList<>();
                groups.put(initial, group);
            }
            group.add(r);
        }
        for (Map.Entry<Character, List<Row>> e : groups.entrySet()) {
            TextView header = Miuix.text(this, String.valueOf(e.getKey()), 15, Miuix.BLUE, true);
            header.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 16), 0, Miuix.dp(this, 6));
            listBox.addView(header, Miuix.lpMatch());
            groupHeaders.put(e.getKey(), header);

            LinearLayout groupCard = card();
            groupCard.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 4),
                    Miuix.dp(this, 12), Miuix.dp(this, 4));
            List<Row> group = e.getValue();
            for (int i = 0; i < group.size(); i++) {
                if (i > 0) {
                    View divider = new View(this);
                    divider.setBackgroundColor(Miuix.LINE);
                    groupCard.addView(divider, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Miuix.dp(this, 0.5f))));
                }
                groupCard.addView(brandRow(group.get(i)), Miuix.lpMatch());
            }
            listBox.addView(groupCard, Miuix.lpMatch());
        }
        rebuildIndexBar(new ArrayList<>(groups.keySet()));
    }

    /** 品牌行（无 logo）：品牌名 + 型号数；点行进逐个匹配，右侧「手动选型号」进型号列表。 */
    private LinearLayout brandRow(final Row r) {
        LinearLayout row = Miuix.row(this);
        row.setPadding(0, Miuix.dp(this, 10), 0, Miuix.dp(this, 10));

        LinearLayout left = Miuix.vbox(this);
        left.addView(Miuix.text(this, r.title, 16, Miuix.TEXT, true));
        String stableId = r.data instanceof BrandDefinition
                ? ((BrandDefinition) r.data).getStableId() : null;
        Integer count;
        synchronized (brandCounts) {
            count = stableId == null ? null : brandCounts.get(stableId);
        }
        TextView sub = Miuix.text(this,
                count == null ? "型号数读取中… · 点选逐个匹配" : countText(count),
                12, Miuix.SUB, false);
        sub.setPadding(0, Miuix.dp(this, 4), 0, 0);
        left.addView(sub);
        if (stableId != null) countViews.put(stableId, sub);
        row.addView(left, Miuix.lpWeight());

        Button manual = Miuix.chip(this, "手动选型号", false);
        manual.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                brandDef = (BrandDefinition) r.data;
                search.setText("");
                loadRemotes();
            }
        });
        LinearLayout.LayoutParams manualLp = Miuix.lpWrap();
        manualLp.leftMargin = Miuix.dp(this, 8);
        row.addView(manual, manualLp);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onRowClick(r); }
        });
        return row;
    }

    // ---------------- 右侧字母索引条 ----------------

    private LinearLayout buildIndexBar() {
        LinearLayout bar = Miuix.vbox(this);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);
        bar.setBackground(Miuix.roundedStroke(
                (Miuix.CARD & 0x00FFFFFF) | 0xCC000000, this, 12, Miuix.LINE, 1));
        bar.setPadding(0, Miuix.dp(this, 6), 0, Miuix.dp(this, 6));
        bar.setVisibility(View.GONE);
        bar.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent event) {
                int innerHeight = v.getHeight() - v.getPaddingTop() - v.getPaddingBottom();
                if (indexLetters.isEmpty() || innerHeight <= 0) return false;
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                    int idx = (int) ((event.getY() - v.getPaddingTop())
                            / innerHeight * indexLetters.size());
                    idx = Math.max(0, Math.min(indexLetters.size() - 1, idx));
                    char letter = indexLetters.get(idx);
                    indexBubble.setText(String.valueOf(letter));
                    indexBubble.setVisibility(View.VISIBLE);
                    jumpToLetter(letter);
                    return true;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    main.postDelayed(new Runnable() {
                        @Override public void run() { indexBubble.setVisibility(View.GONE); }
                    }, 500);
                    return true;
                }
                return false;
            }
        });
        return bar;
    }

    /** 只显示当前有品牌的字母（搜索过滤后同步更新）。 */
    private void rebuildIndexBar(List<Character> letters) {
        indexLetters.clear();
        indexLetters.addAll(letters);
        indexBar.removeAllViews();
        // 字母多/屏幕矮时压缩每项高度，保证整条索引都在屏内可触。
        float heightDp = getResources().getDisplayMetrics().heightPixels
                / getResources().getDisplayMetrics().density;
        int itemHeight = Miuix.dp(this, letters.isEmpty() ? 18
                : Math.max(12f, Math.min(18f, (heightDp - 180f) / letters.size())));
        for (char letter : letters) {
            TextView item = Miuix.text(this, String.valueOf(letter), 11, Miuix.BLUE, true);
            item.setGravity(Gravity.CENTER);
            item.setIncludeFontPadding(false);
            indexBar.addView(item, new LinearLayout.LayoutParams(
                    Miuix.dp(this, 24), itemHeight));
        }
        indexBar.setVisibility(step == 1 && !letters.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void jumpToLetter(char letter) {
        final View header = groupHeaders.get(letter);
        if (header == null) return;
        // 组头在 ScrollView 内容中的 y：listBox 偏移 + 组头在 listBox 内的偏移。
        page.post(new Runnable() {
            @Override public void run() {
                int y = listBox.getTop() + header.getTop() - Miuix.dp(AddDeviceActivity.this, 4);
                page.scrollTo(0, Math.max(0, y));
            }
        });
    }

    /** 型号行卡片：型号 ID + 说明 + 橙色「添加」提示；点选逻辑不变。 */
    private LinearLayout modelCard(final Row r) {
        LinearLayout card = card();
        LinearLayout row = Miuix.row(this);
        LinearLayout left = Miuix.vbox(this);
        left.addView(Miuix.text(this, r.title, 16, Miuix.TEXT, true));
        TextView sub = Miuix.text(this, r.sub, 12, Miuix.SUB, false);
        sub.setPadding(0, Miuix.dp(this, 4), 0, 0);
        left.addView(sub);
        row.addView(left, Miuix.lpWeight());
        TextView add = Miuix.text(this, "添加 ›", 14, addOrange(), true);
        row.addView(add);
        card.addView(row, Miuix.lpMatch());
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onRowClick(r); }
        });
        return card;
    }

    private void onRowClick(Row r) {
        if (r.data instanceof DeviceDefinition) {
            devDef = (DeviceDefinition) r.data;
            search.setText("");
            loadBrands();
        } else if (r.data instanceof BrandDefinition) {
            brandDef = (BrandDefinition) r.data;
            search.setText("");
            Intent intent = new Intent(this, MatchActivity.class);
            MatchActivity.putExtras(intent, devDef, brandDef);
            startActivity(intent);
        } else if (r.data instanceof RemoteSummary) {
            previewAndAdd((RemoteSummary) r.data);
        }
    }

    private void previewAndAdd(final RemoteSummary summary) {
        setLoading("正在读取型号配置…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final RemoteDefinition remote = catalog.loadRemote(devDef, summary);
                    main.post(new Runnable() {
                        @Override public void run() { showAddDialog(remote, summary); }
                    });
                } catch (final Throwable t) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            setLoading("读取型号失败：" + t);
                            toast("读取型号失败：" + t.getMessage());
                        }
                    });
                }
            }
        }, "StandaloneLoadRemote").start();
    }

    private void showAddDialog(final RemoteDefinition remote, final RemoteSummary summary) {
        StringBuilder info = new StringBuilder();
        info.append("设备类型：").append(devDef.getName()).append("\n");
        info.append("品牌：").append(brandDef.getName()).append("\n");
        info.append("型号：").append(summary.getModelId()).append("\n");
        info.append("频率：").append(remote.getFrequency()).append(" Hz\n");
        if (remote.getAcConfiguration() != null) {
            info.append("空调状态型（Lua/KK）：模式 ").append(remote.getAcConfiguration().getModes().size())
                    .append(" 个 · 扩展功能 ").append(remote.getAcConfiguration().getExtraFunctions().size()).append(" 个");
        } else {
            info.append("固定码按键：").append(remote.getCommands().size()).append(" 个");
        }
        if (!remote.isSendable()) info.append("\n⚠ 不可发送：").append(remote.getUnavailableReason());

        final String defaultName = brandDef.getName() + devDef.getName();
        final EditText et = new EditText(this);
        et.setText(defaultName);
        et.setSelectAllOnFocus(true);
        et.setTextColor(Miuix.TEXT);
        AlertDialog dialog = Miuix.dialogBuilder(this)
                .setTitle("添加遥控器")
                .setMessage(info.toString())
                .setView(et)
                .setPositiveButton("添加", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) name = defaultName;
                    DeviceStore.Device added = DeviceStore.get(this).add(name, devDef.getDeviceId(), brandDef.getBrandId(),
                            brandDef.getName(), summary.getModelId());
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
        if (positive != null) positive.setTextColor(addOrange());
        setLoading("共 " + rows.size() + " 个型号");
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
