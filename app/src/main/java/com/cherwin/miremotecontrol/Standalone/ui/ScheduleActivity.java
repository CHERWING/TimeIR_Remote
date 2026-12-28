package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.cherwin.miremotecontrol.Standalone.core.AcConfiguration;
import com.cherwin.miremotecontrol.Standalone.core.AcModeDefinition;
import com.cherwin.miremotecontrol.Standalone.core.AcState;
import com.cherwin.miremotecontrol.Standalone.core.RemoteCommand;
import com.cherwin.miremotecontrol.Standalone.core.RemoteDefinition;
import com.cherwin.miremotecontrol.Standalone.data.ActionSpec;
import com.cherwin.miremotecontrol.Standalone.data.CatalogLoader;
import com.cherwin.miremotecontrol.Standalone.data.DeviceStore;
import com.cherwin.miremotecontrol.Standalone.data.Rule;
import com.cherwin.miremotecontrol.Standalone.data.ScheduleStore;
import com.cherwin.miremotecontrol.Standalone.data.StateStore;
import com.cherwin.miremotecontrol.Standalone.sched.AlarmScheduler;
import com.cherwin.miremotecontrol.Standalone.sched.Occurrences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 独立版排程（MIUIX 底部弹层）。
 * 列表页：快捷预设一键创建 + 排程卡片（点卡片进编辑）。
 * 编辑页：一页选完动作/时间/重复，底部汇总句实时更新，不再连环弹窗。
 * 时间可点大号时间自定义任意时分，快捷 chip 只是快速填。
 */
public class ScheduleActivity extends Activity {
    private String deviceId;
    private DeviceStore.Device dev;
    private RemoteDefinition remote;
    private AcConfiguration acConfig;
    private AcState currentAc;
    private LinearLayout box;
    private ScrollView pageScroll;
    private boolean exactPrompted = false;

    // ---------------- 草稿状态 ----------------

    /** 动作草稿：空调三态或固定码按键。 */
    private static class ActionDraft {
        static final int AC_OFF = 0, AC_KEEP = 1, AC_SET = 2, FIXED = 3;
        int type = AC_OFF;
        int mode = 0, temp = 26, fan = 0, wind = 0;
        JSONObject extras = new JSONObject();
        String keyName = "";

        ActionDraft copy() {
            ActionDraft d = new ActionDraft();
            d.type = type; d.mode = mode; d.temp = temp; d.fan = fan; d.wind = wind;
            d.extras = copyJson(extras);
            d.keyName = keyName;
            return d;
        }
    }

    private static class Draft {
        String editingId;              // null = 新建
        boolean enabled = true;
        int kind = Rule.KIND_POINT;
        int atMin, startMin, endMin;
        ActionDraft action = new ActionDraft();
        ActionDraft startAction = new ActionDraft();
        ActionDraft endAction = new ActionDraft();
        String repeat = "每天";         // 仅一次/每天/工作日/周末/自定义
        int daysMask = 127;
        String onceDate;
        String startDate, endDate;
        boolean skipNext;
        boolean advancedOpen;
    }

    private Draft draft;               // null = 列表页

    private interface IdxCb { void run(int index); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setTitle("");
        deviceId = getIntent().getStringExtra("deviceId");
        dev = DeviceStore.get(this).find(deviceId);
        if (dev == null) { finish(); return; }
        try {
            remote = CatalogLoader.load(this, dev);
            acConfig = remote.getAcConfiguration();
            if (acConfig != null) currentAc = StateStore.get(this).load(deviceId, acConfig);
        } catch (Throwable t) {
            toast("加载型号失败：" + t.getMessage());
            finish();
            return;
        }
        box = Miuix.vbox(this);
        pageScroll = Miuix.page(this, box, false);
        setContentView(pageScroll);
        Miuix.bottomSheet(this, 0.88f);
        renderList();
    }

    @Override protected void onResume() {
        super.onResume();
        if (draft == null && box != null) renderList();
        if (!exactPrompted && !AlarmScheduler.canExact(this)) {
            exactPrompted = true;
            AlertDialog d = Miuix.dialogBuilder(this)
                    .setTitle("允许精确闹钟？")
                    .setMessage("锁屏或后台时要准点执行定时，需要允许「闹钟和提醒」权限。")
                    .setPositiveButton("去允许", (dd, w) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Throwable ignored) {}
                    })
                    .setNegativeButton("稍后", null)
                    .create();
            d.show();
            Miuix.styleDialog(d, this);
        }
    }

    @Override public void onBackPressed() {
        if (draft != null) {
            draft = null;
            renderList();
        } else {
            finish();
        }
    }

    /** 重渲染时保留滚动位置，编辑页点 chip 不跳回顶部。 */
    private void swapContent(Runnable build) {
        final int y = pageScroll == null ? 0 : pageScroll.getScrollY();
        box.removeAllViews();
        build.run();
        Miuix.appendPowerBy(box, this);
        if (pageScroll != null && y > 0) {
            pageScroll.post(new Runnable() {
                @Override public void run() { pageScroll.scrollTo(0, y); }
            });
        }
    }

    // ================================================================
    // 列表页
    // ================================================================

    private void renderList() {
        swapContent(new Runnable() {
            @Override public void run() { buildList(); }
        });
    }

    private void buildList() {
        ScheduleStore store = ScheduleStore.get(this);
        final long now = System.currentTimeMillis();

        LinearLayout top = Miuix.row(this);
        TextView back = Miuix.text(this, "‹", 30, Miuix.TEXT, false);
        back.setPadding(0, 0, Miuix.dp(this, 10), Miuix.dp(this, 4));
        back.setOnClickListener(v -> finish());
        top.addView(back);
        LinearLayout tb = Miuix.vbox(this);
        tb.addView(Miuix.text(this, "定时 · " + dev.name, 22, Miuix.TEXT, true));
        tb.addView(Miuix.text(this, "到点自动发射红外，锁屏也能执行", 12, Miuix.SUB, false));
        top.addView(tb, Miuix.lpWeight());
        box.addView(top, Miuix.lpMatch());

        // 无人值守提醒插画卡（可关闭，关闭后不再显示）
        if (!Miuix.isUnattendedTipDismissed(this)) {
            box.addView(unattendedTipCard(), Miuix.withTop(this, Miuix.lpMatch(), 14));
        }

        // 快捷预设
        List<String> presets = presetLabels();
        if (!presets.isEmpty()) {
            box.addView(Miuix.section(this, "快捷预设 · 点一下直接创建"),
                    Miuix.withTop(this, Miuix.lpMatch(), 10));
            box.addView(presetGrid(presets), Miuix.lpMatch());
        }

        final List<Rule> rules = new ArrayList<>(store.of(deviceId));
        Collections.sort(rules, new Comparator<Rule>() {
            @Override public int compare(Rule a, Rule b) {
                long ta = a.enabled ? Occurrences.next(a, now) : Long.MAX_VALUE;
                long tb2 = b.enabled ? Occurrences.next(b, now) : Long.MAX_VALUE;
                if (ta < 0) ta = Long.MAX_VALUE - 1;
                if (tb2 < 0) tb2 = Long.MAX_VALUE - 1;
                return Long.compare(ta, tb2);
            }
        });

        box.addView(Miuix.section(this, "我的排程 · " + rules.size()),
                Miuix.withTop(this, Miuix.lpMatch(), 8));
        if (rules.isEmpty()) {
            LinearLayout hint = Miuix.card(this);
            hint.addView(Miuix.text(this, "还没有定时", 16, Miuix.TEXT, true));
            TextView s = Miuix.text(this, "试试上面的快捷预设，或点下面「添加定时」自己设时间。", 13, Miuix.SUB, false);
            s.setPadding(0, Miuix.dp(this, 6), 0, 0);
            hint.addView(s);
            box.addView(hint, Miuix.withTop(this, Miuix.lpMatch(), 6));
        } else {
            for (final Rule r : rules) {
                final LinearLayout card = Miuix.card(this);
                LinearLayout row = Miuix.row(this);
                LinearLayout left = Miuix.vbox(this);
                left.addView(Miuix.text(this, ruleTitle(r), 16, r.enabled ? Miuix.TEXT : Miuix.SUB, true));
                TextView l2 = Miuix.text(this, repeatText(r), 12, Miuix.SUB, false);
                l2.setPadding(0, Miuix.dp(this, 4), 0, 0);
                left.addView(l2);
                long nt = Occurrences.next(r, now);
                String next = !r.enabled ? "已停用" : (nt < 0 ? "无后续执行" : "下次 " + fmtNext(nt));
                if (r.skipNext) next += " · 跳过下次";
                TextView l3 = Miuix.text(this, next, 12, r.enabled ? Miuix.BLUE : Miuix.SUB, false);
                l3.setPadding(0, Miuix.dp(this, 3), 0, 0);
                left.addView(l3);
                row.addView(left, Miuix.lpWeight());
                Miuix.SwitchView sw = new Miuix.SwitchView(this);
                sw.setChecked(r.enabled);
                sw.setOnSwitchChanged(checked -> {
                    Rule rr = ScheduleStore.get(ScheduleActivity.this).find(r.id);
                    if (rr != null) { rr.enabled = checked; ScheduleStore.get(ScheduleActivity.this).save(); }
                    AlarmScheduler.scheduleNext(ScheduleActivity.this);
                    renderList();
                });
                row.addView(sw);
                TextView more = Miuix.text(this, "⋯", 22, Miuix.SUB, true);
                more.setPadding(Miuix.dp(this, 12), Miuix.dp(this, 4), Miuix.dp(this, 2), Miuix.dp(this, 8));
                more.setOnClickListener(v -> showCardMenu(r));
                row.addView(more);
                card.addView(row, Miuix.lpMatch());
                card.setOnClickListener(v -> openEditor(r));
                box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 10));
            }
        }

        Button add = Miuix.primary(this, "＋ 添加定时");
        // 添加定时按钮跟主题主色
        add.setOnClickListener(v -> openEditor(null));
        box.addView(add, Miuix.withTop(this, Miuix.lpMatch(), 14));
    }

    // ---------------- 无人值守提醒 ----------------

    private static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | (a << 24);
    }

    /**
     * 无人值守插画卡：渐变底 + 设备/红外波纹/手机背面示意 + 文案，配色随主题
     * （与遥控页定时卡同方案：极简蓝渐变、玻璃半透明白、深色仪表深底青边、暖橙橙渐变）。
     */
    private LinearLayout unattendedTipCard() {
        String style = Miuix.getAcStyle(this);
        boolean glass = "B".equals(style);
        boolean gauge = "C".equals(style);
        int[] grad;
        int stroke = 0;
        int fg = Color.WHITE;                       // 标题/图形主色
        int body = alpha(Color.WHITE, 0xF0);        // 正文
        int phoneFill = alpha(Color.WHITE, 0xEB);   // 手机背面
        int cam = 0xFF1F6FD0;                       // 摄像头圆点
        if (glass) {
            grad = new int[]{alpha(Color.WHITE, 0x33), alpha(Color.WHITE, 0x26)};
            stroke = alpha(Color.WHITE, 0xB3);
            cam = Miuix.ON_BLUE;
        } else if (gauge) {
            grad = new int[]{0xFF12262B, 0xFF12262B};
            stroke = 0xFF22C3D6;
            fg = 0xFF22C3D6;
            body = 0xFFBDF3FA;
            phoneFill = 0xFF1A1F28;
            cam = 0xFF22C3D6;
        } else if ("D".equals(style)) {
            grad = new int[]{0xFFF08A3C, 0xFFE86A2A};
            cam = 0xFFE86A2A;
        } else {
            grad = new int[]{0xFF2F8FE8, 0xFF1F6FD0};
        }

        LinearLayout card = Miuix.vbox(this);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, grad);
        bg.setCornerRadius(Miuix.dp(this, 22));
        if (stroke != 0) bg.setStroke(Miuix.dp(this, 1), stroke);
        card.setBackground(bg);
        card.setElevation(Miuix.dp(this, glass ? 0 : (gauge ? 1 : 3)));
        card.setPadding(Miuix.dp(this, 18), Miuix.dp(this, 8),
                Miuix.dp(this, 18), Miuix.dp(this, 16));

        // 右上角关闭
        LinearLayout closeRow = Miuix.row(this);
        closeRow.setGravity(Gravity.END);
        TextView close = Miuix.text(this, "✕", 12, fg, false);
        close.setGravity(Gravity.CENTER);
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(alpha(fg, gauge ? 0x26 : 0x38));
        close.setBackground(disc);
        int discSize = Miuix.dp(this, 24);
        close.setOnClickListener(v -> {
            Miuix.setUnattendedTipDismissed(ScheduleActivity.this, true);
            renderList();
        });
        closeRow.addView(close, new LinearLayout.LayoutParams(discSize, discSize));
        card.addView(closeRow, Miuix.lpMatch());

        // 示意图形：设备 — 红外波纹 — 手机背面
        TipSceneView scene = new TipSceneView(this, fg, phoneFill, cam);
        LinearLayout.LayoutParams sceneLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Miuix.dp(this, 72));
        card.addView(scene, sceneLp);

        TextView title = Miuix.text(this, "无人值守小提醒", 15, fg, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, Miuix.dp(this, 4), 0, 0);
        card.addView(title, Miuix.lpMatch());

        TextView text = Miuix.text(this,
                "把手机放在被控设备附近、中间无遮挡；红外在背面，背面朝上放置信号更稳。",
                12.5f, body, false);
        text.setGravity(Gravity.CENTER);
        text.setLineSpacing(0, 1.35f);
        text.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 5), Miuix.dp(this, 6), 0);
        card.addView(text, Miuix.lpMatch());
        return card;
    }

    /**
     * 无人值守示意图形：左侧被控设备（圆角矩形+雪花）、中间红外波纹弧线、
     * 右侧手机背面（横放圆角矩形+摄像头圆点，表示背面朝上）。
     */
    private static class TipSceneView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int fg;
        private final int phoneFill;
        private final int cam;

        TipSceneView(Context c, int fg, int phoneFill, int cam) {
            super(c);
            this.fg = fg;
            this.phoneFill = phoneFill;
            this.cam = cam;
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float cy = h / 2f;
            // 整体居中：设备 76 + 间隔/波纹 56 + 手机 68
            float total = dp(76 + 56 + 68);
            float x0 = (w - total) / 2f;

            // 左侧被控设备
            float devW = dp(76), devH = dp(46);
            RectF dev = new RectF(x0, cy - devH / 2, x0 + devW, cy + devH / 2);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(alpha(fg, 0x2E));
            canvas.drawRoundRect(dev, dp(10), dp(10), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.5f));
            paint.setColor(alpha(fg, 0x8C));
            canvas.drawRoundRect(dev, dp(10), dp(10), paint);
            drawSnowflake(canvas, dev.centerX(), cy, dp(11));

            // 中间红外波纹：以手机左缘为圆心、朝设备方向的弧线
            float phoneX = x0 + dp(76 + 56);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(2.2f));
            for (int i = 0; i < 3; i++) {
                float r = dp(16 + i * 13);
                paint.setColor(alpha(fg, 0xE6 - i * 0x40));
                RectF arc = new RectF(phoneX - r, cy - r, phoneX + r, cy + r);
                canvas.drawArc(arc, 145, 70, false, paint);
            }

            // 右侧手机背面（横放，摄像头圆点在左端）
            float phW = dp(68), phH = dp(40);
            RectF phone = new RectF(phoneX, cy - phH / 2, phoneX + phW, cy + phH / 2);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(phoneFill);
            canvas.drawRoundRect(phone, dp(9), dp(9), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.5f));
            paint.setColor(alpha(fg, 0x8C));
            canvas.drawRoundRect(phone, dp(9), dp(9), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(cam);
            canvas.drawCircle(phoneX + dp(16), cy, dp(7), paint);
            paint.setColor(alpha(Color.WHITE, 0x99));
            canvas.drawCircle(phoneX + dp(16), cy, dp(2.8f), paint);
        }

        /** 六角雪花：主轴 + 每轴两根小枝。 */
        private void drawSnowflake(Canvas canvas, float cx, float cy, float r) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(2));
            paint.setColor(fg);
            for (int i = 0; i < 6; i++) {
                double a = Math.toRadians(i * 60 - 90);
                float ex = cx + (float) (r * Math.cos(a));
                float ey = cy + (float) (r * Math.sin(a));
                canvas.drawLine(cx, cy, ex, ey, paint);
                float bx = cx + (float) (r * 0.62 * Math.cos(a));
                float by = cy + (float) (r * 0.62 * Math.sin(a));
                for (int s = -1; s <= 1; s += 2) {
                    double ba = a + s * Math.toRadians(135);
                    canvas.drawLine(bx, by,
                            bx + (float) (r * 0.34 * Math.cos(ba)),
                            by + (float) (r * 0.34 * Math.sin(ba)), paint);
                }
            }
        }
    }

    private void showCardMenu(final Rule r) {
        final String[] items = {r.skipNext ? "取消「跳过下次」" : "跳过下一次", "复制一份", "删除"};
        Miuix.list(this, ruleTitle(r), items, idx -> {
            if (idx == 0) {
                r.skipNext = !r.skipNext;
                ScheduleStore.get(this).save();
                AlarmScheduler.scheduleNext(this);
                renderList();
            } else if (idx == 1) {
                duplicateRule(r);
            } else {
                confirmDelete(r);
            }
        });
    }

    private void confirmDelete(final Rule r) {
        AlertDialog d = Miuix.dialogBuilder(this)
                .setTitle("删除这个定时？")
                .setMessage(ruleTitle(r) + "\n" + repeatText(r))
                .setPositiveButton("删除", (dd, w) -> {
                    ScheduleStore.get(this).delete(r.id);
                    AlarmScheduler.scheduleNext(this);
                    draft = null;
                    toast("已删除");
                    renderList();
                })
                .setNegativeButton("取消", null)
                .create();
        d.show();
        Miuix.styleDialog(d, this);
    }

    private void duplicateRule(Rule src) {
        Rule copy = copyRule(src);
        copy.id = null;
        copy.skipNext = false;
        ScheduleStore.get(this).add(copy);
        AlarmScheduler.scheduleNext(this);
        toast("已复制一份");
        draft = null;
        renderList();
    }

    // ---------------- 快捷预设 ----------------

    private RemoteCommand powerCommand() {
        if (remote == null) return null;
        for (RemoteCommand c : remote.getCommands()) {
            if (c.isEnabled() && ("power".equalsIgnoreCase(c.getKey())
                    || "电源".equals(c.getTitle()))) return c;
        }
        return null;
    }

    private List<String> presetLabels() {
        List<String> out = new ArrayList<>();
        if (acConfig != null) {
            out.add("30分钟后关机");
            out.add("1小时后关机");
            out.add("明早7:00开机");
        } else if (powerCommand() != null) {
            out.add("30分钟后按电源");
            out.add("1小时后按电源");
        }
        return out;
    }

    private LinearLayout presetGrid(final List<String> labels) {
        LinearLayout grid = Miuix.vbox(this);
        int cols = labels.size() >= 3 ? 3 : 2;
        for (int i = 0; i < labels.size(); i += cols) {
            LinearLayout row = Miuix.row(this);
            for (int j = 0; j < cols; j++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, Miuix.dp(this, 42), 1f);
                if (j > 0) lp.leftMargin = Miuix.dp(this, 8);
                if (i + j < labels.size()) {
                    final String label = labels.get(i + j);
                    Button b = new Button(this);
                    b.setText(label);
                    b.setAllCaps(false);
                    b.setTextSize(13);
                    b.setTextColor(Miuix.BLUE);
                    b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    b.setBackground(Miuix.rounded((Miuix.BLUE & 0x00FFFFFF) | 0x1F000000, this, 999));
                    b.setPadding(Miuix.dp(this, 4), 0, Miuix.dp(this, 4), 0);
                    b.setMinHeight(0);
                    b.setMinimumHeight(0);
                    if (android.os.Build.VERSION.SDK_INT >= 21) b.setStateListAnimator(null);
                    b.setOnClickListener(v -> createPreset(label));
                    row.addView(b, lp);
                } else {
                    row.addView(new View(this), lp);
                }
            }
            grid.addView(row, i == 0 ? Miuix.lpMatch() : Miuix.withTop(this, Miuix.lpMatch(), 8));
        }
        return grid;
    }

    private void createPreset(String label) {
        Calendar target = Calendar.getInstance();
        ActionSpec action;
        if (label.startsWith("30分钟")) {
            target.add(Calendar.MINUTE, 30);
        } else if (label.startsWith("1小时")) {
            target.add(Calendar.MINUTE, 60);
        } else { // 明早7:00 = 下一个 7:00
            target.set(Calendar.HOUR_OF_DAY, 7);
            target.set(Calendar.MINUTE, 0);
            target.set(Calendar.SECOND, 0);
            target.set(Calendar.MILLISECOND, 0);
            if (target.getTimeInMillis() <= System.currentTimeMillis()) {
                target.add(Calendar.DAY_OF_YEAR, 1);
            }
        }
        if (acConfig != null) {
            action = label.contains("开机")
                    ? keepOnAction()
                    : acStateAction(1, currentAc.getMode(), currentAc.getTemperature(),
                            currentAc.getFanSpeed(), currentAc.getWindDirection(), extrasOf(currentAc));
        } else {
            RemoteCommand power = powerCommand();
            if (power == null) { toast("这个型号没有电源键"); return; }
            action = new ActionSpec();
            action.kind = ActionSpec.FIXED_KEY;
            action.keyName = power.getKey();
        }
        Rule r = new Rule();
        r.deviceId = deviceId;
        r.kind = Rule.KIND_POINT;
        r.enabled = true;
        r.atMin = target.get(Calendar.HOUR_OF_DAY) * 60 + target.get(Calendar.MINUTE);
        r.action = action;
        r.repeatType = 1;
        r.days = 127;
        r.onceDate = Occurrences.ymd(target);
        ScheduleStore.get(this).add(r);
        AlarmScheduler.scheduleNext(this);
        toast("已创建：" + label + "（" + fmtNext(target.getTimeInMillis()) + "）");
        renderList();
    }

    // ================================================================
    // 编辑页（一页全搞定）
    // ================================================================

    private void openEditor(Rule existing) {
        draft = existing == null ? newDraft() : draftFrom(existing);
        renderEditor();
        if (pageScroll != null) pageScroll.post(() -> pageScroll.scrollTo(0, 0));
    }

    private Draft newDraft() {
        Draft d = new Draft();
        Calendar c = Calendar.getInstance();
        int nextHour = (c.get(Calendar.HOUR_OF_DAY) + 1) % 24;
        d.atMin = nextHour * 60;
        d.startMin = d.atMin;
        d.endMin = (d.atMin + 60) % 1440;
        d.action = defaultAction(false);
        d.startAction = defaultAction(true);
        d.endAction = defaultAction(false);
        d.repeat = "每天";
        d.daysMask = 127;
        d.onceDate = defaultOnceDate(d.atMin);
        return d;
    }

    private Draft draftFrom(Rule r) {
        Draft d = new Draft();
        d.editingId = r.id;
        d.enabled = r.enabled;
        d.kind = r.kind;
        d.atMin = r.atMin;
        d.startMin = r.startMin;
        d.endMin = r.endMin;
        d.action = draftFromAction(r.action, false);
        d.startAction = draftFromAction(r.startAction, true);
        d.endAction = draftFromAction(r.endAction, false);
        if (r.kind == Rule.KIND_POINT) {
            d.startMin = r.atMin;
            d.endMin = (r.atMin + 60) % 1440;
            d.startAction = d.action.copy();
            d.endAction = defaultAction(false);
        } else {
            d.atMin = r.startMin;
            d.action = d.startAction.copy();
        }
        if (r.repeatType == 1) {
            d.repeat = "仅一次";
            d.onceDate = r.onceDate != null ? r.onceDate : defaultOnceDate(d.atMin);
            d.daysMask = r.days == 0 ? 127 : r.days;
        } else if (r.days == 127) {
            d.repeat = "每天"; d.daysMask = 127;
        } else if (r.days == 31) {
            d.repeat = "工作日"; d.daysMask = 31;
        } else if (r.days == 96) {
            d.repeat = "周末"; d.daysMask = 96;
        } else {
            d.repeat = "自定义"; d.daysMask = r.days == 0 ? 31 : r.days;
        }
        d.startDate = r.startDate;
        d.endDate = r.endDate;
        d.skipNext = r.skipNext;
        return d;
    }

    private ActionDraft defaultAction(boolean forStart) {
        ActionDraft a = new ActionDraft();
        if (acConfig != null) {
            a.type = forStart ? ActionDraft.AC_SET : ActionDraft.AC_OFF;
            a.mode = currentAc.getMode();
            a.temp = currentAc.getTemperature();
            a.fan = currentAc.getFanSpeed();
            a.wind = currentAc.getWindDirection();
            a.extras = extrasOf(currentAc);
            normalizeAcDraft(a);
        } else {
            a.type = ActionDraft.FIXED;
            RemoteCommand power = powerCommand();
            if (power != null) a.keyName = power.getKey();
            else if (!remote.getCommands().isEmpty()) a.keyName = remote.getCommands().get(0).getKey();
        }
        return a;
    }

    private ActionDraft draftFromAction(ActionSpec spec, boolean forStart) {
        if (spec == null) return defaultAction(forStart);
        ActionDraft a = defaultAction(forStart);
        if (acConfig != null) {
            if (spec.kind == ActionSpec.AC_KEEP_ON) {
                a.type = ActionDraft.AC_KEEP;
            } else {
                a.type = spec.power == 1 ? ActionDraft.AC_OFF : ActionDraft.AC_SET;
                a.mode = spec.mode;
                a.temp = spec.temp;
                a.fan = spec.fan;
                a.wind = spec.wind;
                a.extras = copyJson(spec.extras);
                normalizeAcDraft(a);
            }
        } else {
            a.type = ActionDraft.FIXED;
            a.keyName = spec.keyName == null ? a.keyName : spec.keyName;
        }
        return a;
    }

    /** 模式/温度/风速对齐到该模式实际支持的取值。 */
    private void normalizeAcDraft(ActionDraft a) {
        if (acConfig == null) return;
        AcModeDefinition mode = acConfig.mode(a.mode);
        if (mode == null) {
            if (acConfig.getModes().isEmpty()) return;
            mode = acConfig.getModes().get(0);
            a.mode = mode.getValue();
        }
        List<Integer> temps = mode.getTemperatures();
        if (temps != null && !temps.isEmpty() && !temps.contains(a.temp)) {
            int best = temps.get(0);
            for (int t : temps) if (Math.abs(t - a.temp) < Math.abs(best - a.temp)) best = t;
            a.temp = best;
        }
        List<Integer> fans = mode.getFanSpeeds();
        if (fans == null || fans.isEmpty()) {
            a.fan = -1;
        } else if (!fans.contains(a.fan)) {
            a.fan = fans.get(0);
        }
    }

    private void renderEditor() {
        swapContent(new Runnable() {
            @Override public void run() { buildEditor(); }
        });
    }

    private void buildEditor() {
        final Draft d = draft;

        LinearLayout top = Miuix.row(this);
        TextView back = Miuix.text(this, "‹", 30, Miuix.TEXT, false);
        back.setPadding(0, 0, Miuix.dp(this, 10), Miuix.dp(this, 4));
        back.setOnClickListener(v -> { draft = null; renderList(); });
        top.addView(back);
        LinearLayout tb = Miuix.vbox(this);
        tb.addView(Miuix.text(this, d.editingId == null ? "添加定时" : "编辑定时", 22, Miuix.TEXT, true));
        tb.addView(Miuix.text(this, dev.name, 12, Miuix.SUB, false));
        top.addView(tb, Miuix.lpWeight());
        box.addView(top, Miuix.lpMatch());

        // 类型
        box.addView(sectionLabel("类型"), Miuix.withTop(this, Miuix.lpMatch(), 12));
        List<String> kinds = new ArrayList<>();
        kinds.add("单次定时");
        kinds.add("时段");
        box.addView(chipGrid(kinds, d.kind == Rule.KIND_WINDOW ? 1 : 0, 2, idx -> {
            int newKind = idx == 1 ? Rule.KIND_WINDOW : Rule.KIND_POINT;
            if (newKind != d.kind) {
                if (newKind == Rule.KIND_WINDOW) {
                    d.startMin = d.atMin;
                    d.endMin = (d.atMin + 60) % 1440;
                    d.startAction = (acConfig != null && d.action.type == ActionDraft.AC_OFF)
                            ? defaultAction(true) : d.action.copy();
                    d.endAction = defaultAction(false);
                } else {
                    d.atMin = d.startMin;
                    d.action = d.startAction.copy();
                }
                d.kind = newKind;
            }
            renderEditor();
        }), Miuix.lpMatch());

        if (d.kind == Rule.KIND_POINT) {
            box.addView(sectionLabel("到点做什么"), Miuix.withTop(this, Miuix.lpMatch(), 14));
            box.addView(actionEditor(d.action), Miuix.lpMatch());
            box.addView(sectionLabel("时间"), Miuix.withTop(this, Miuix.lpMatch(), 14));
            box.addView(timePanel(), Miuix.lpMatch());
        } else {
            box.addView(sectionLabel("开始"), Miuix.withTop(this, Miuix.lpMatch(), 14));
            box.addView(windowTimeRow(), Miuix.lpMatch());
            box.addView(sectionLabel("开始动作"), Miuix.withTop(this, Miuix.lpMatch(), 12));
            box.addView(actionEditor(d.startAction), Miuix.lpMatch());
            box.addView(sectionLabel("结束动作"), Miuix.withTop(this, Miuix.lpMatch(), 12));
            box.addView(actionEditor(d.endAction), Miuix.lpMatch());
        }

        // 重复
        box.addView(sectionLabel("重复"), Miuix.withTop(this, Miuix.lpMatch(), 14));
        final List<String> repeats = new ArrayList<>();
        repeats.add("仅一次"); repeats.add("每天"); repeats.add("工作日");
        repeats.add("周末"); repeats.add("自定义");
        box.addView(chipGrid(repeats, repeats.indexOf(d.repeat), 3, idx -> {
            d.repeat = repeats.get(idx);
            if ("仅一次".equals(d.repeat) && d.onceDate == null) {
                d.onceDate = defaultOnceDate(d.kind == Rule.KIND_WINDOW ? d.startMin : d.atMin);
            }
            if ("自定义".equals(d.repeat) && d.daysMask == 0) d.daysMask = 31;
            renderEditor();
        }), Miuix.lpMatch());
        if ("仅一次".equals(d.repeat)) {
            LinearLayout dateCard = Miuix.card(this);
            LinearLayout row = Miuix.row(this);
            row.addView(Miuix.text(this, "执行日期", 14, Miuix.TEXT, false), Miuix.lpWeight());
            row.addView(Miuix.text(this, d.onceDate == null ? "未设置" : d.onceDate, 14, Miuix.BLUE, true));
            dateCard.addView(row, Miuix.lpMatch());
            dateCard.setOnClickListener(v -> Miuix.pickDate(this, "选择执行日期",
                    d.onceDate != null ? d.onceDate : todayYmd(), ymd -> {
                        d.onceDate = ymd;
                        renderEditor();
                    }));
            box.addView(dateCard, Miuix.withTop(this, Miuix.lpMatch(), 10));
        } else if ("自定义".equals(d.repeat)) {
            box.addView(weekdayRow(), Miuix.withTop(this, Miuix.lpMatch(), 10));
        }

        // 高级
        TextView adv = Miuix.text(this, "高级（生效日期 / 跳过下次 / 启用）" + (d.advancedOpen ? "  ⌄" : "  ›"),
                13, Miuix.SUB, false);
        adv.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 16), Miuix.dp(this, 6), Miuix.dp(this, 6));
        adv.setOnClickListener(v -> { d.advancedOpen = !d.advancedOpen; renderEditor(); });
        box.addView(adv, Miuix.lpMatch());
        if (d.advancedOpen) box.addView(advancedPanel(), Miuix.lpMatch());

        // 汇总 + 保存
        String err = validate(d);
        TextView sum = Miuix.text(this, err != null ? err : summaryText(d), 13,
                err != null ? Miuix.RED : Miuix.BLUE, true);
        sum.setGravity(Gravity.CENTER);
        int tint = ((err != null ? Miuix.RED : Miuix.BLUE) & 0x00FFFFFF) | 0x1F000000;
        sum.setBackground(Miuix.rounded(tint, this, 14));
        sum.setPadding(Miuix.dp(this, 14), Miuix.dp(this, 12), Miuix.dp(this, 14), Miuix.dp(this, 12));
        box.addView(sum, Miuix.withTop(this, Miuix.lpMatch(), 14));

        Button save = Miuix.primary(this, "保存");
        save.setOnClickListener(v -> saveDraft());
        box.addView(save, Miuix.withTop(this, Miuix.lpMatch(), 12));

        if (d.editingId != null) {
            LinearLayout row = Miuix.row(this);
            Button dup = Miuix.secondary(this, "复制一份");
            dup.setOnClickListener(v -> {
                String dupErr = validate(d);
                if (dupErr != null) { toast(dupErr); return; }
                Rule copy = buildRule(d);
                copy.id = null;
                copy.skipNext = false;
                ScheduleStore.get(this).add(copy);
                AlarmScheduler.scheduleNext(this);
                toast("已复制一份");
                draft = null;
                renderList();
            });
            row.addView(dup, Miuix.lpWeight());
            Button del = Miuix.secondary(this, "删除");
            del.setTextColor(Miuix.RED);
            del.setOnClickListener(v -> {
                Rule r = ScheduleStore.get(this).find(d.editingId);
                if (r != null) confirmDelete(r);
            });
            LinearLayout.LayoutParams dlp = Miuix.lpWeight();
            dlp.leftMargin = Miuix.dp(this, 10);
            row.addView(del, dlp);
            box.addView(row, Miuix.withTop(this, Miuix.lpMatch(), 10));
        }

        // 无人值守简版提醒
        TextView tip = Miuix.text(this, "提醒：无人值守时手机放设备附近，背面朝上",
                12, Miuix.SUB, false);
        tip.setGravity(Gravity.CENTER);
        box.addView(tip, Miuix.withTop(this, Miuix.lpMatch(), 14));
    }

    private TextView sectionLabel(String s) {
        TextView t = Miuix.text(this, s, 12, Miuix.SUB, true);
        t.setPadding(Miuix.dp(this, 6), Miuix.dp(this, 4), Miuix.dp(this, 6), Miuix.dp(this, 8));
        return t;
    }

    /** chip 网格：选中 BLUE 底 + ON_BLUE 字，未选 CARD 底 + LINE 描边。 */
    private LinearLayout chipGrid(final List<String> labels, int selected, int cols, final IdxCb cb) {
        LinearLayout grid = Miuix.vbox(this);
        for (int i = 0; i < labels.size(); i += cols) {
            LinearLayout row = Miuix.row(this);
            for (int j = 0; j < cols; j++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, Miuix.dp(this, Miuix.isLargeText() ? 46 : 40), 1f);
                if (j > 0) lp.leftMargin = Miuix.dp(this, 8);
                if (i + j < labels.size()) {
                    final int idx = i + j;
                    boolean on = idx == selected;
                    Button b = new Button(this);
                    b.setText(labels.get(idx));
                    b.setAllCaps(false);
                    b.setTextSize(13);
                    b.setTextColor(on ? Miuix.ON_BLUE : Miuix.TEXT);
                    if (on) b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    b.setBackground(on ? Miuix.rounded(Miuix.BLUE, this, 999)
                            : Miuix.roundedStroke(Miuix.CARD, this, 999, Miuix.LINE, 1));
                    b.setPadding(Miuix.dp(this, 4), 0, Miuix.dp(this, 4), 0);
                    b.setMinHeight(0);
                    b.setMinimumHeight(0);
                    if (android.os.Build.VERSION.SDK_INT >= 21) b.setStateListAnimator(null);
                    b.setOnClickListener(v -> cb.run(idx));
                    row.addView(b, lp);
                } else {
                    row.addView(new View(this), lp);
                }
            }
            grid.addView(row, i == 0 ? Miuix.lpMatch() : Miuix.withTop(this, Miuix.lpMatch(), 8));
        }
        return grid;
    }

    // ---------------- 动作区 ----------------

    private View actionEditor(final ActionDraft a) {
        if (acConfig != null) return acActionEditor(a);
        return fixedActionEditor(a);
    }

    private View acActionEditor(final ActionDraft a) {
        LinearLayout wrap = Miuix.vbox(this);
        List<String> types = new ArrayList<>();
        types.add("关机"); types.add("开机保持"); types.add("开机并设置");
        int sel = a.type == ActionDraft.AC_OFF ? 0 : a.type == ActionDraft.AC_KEEP ? 1 : 2;
        wrap.addView(chipGrid(types, sel, 3, idx -> {
            a.type = idx == 0 ? ActionDraft.AC_OFF : idx == 1 ? ActionDraft.AC_KEEP : ActionDraft.AC_SET;
            renderEditor();
        }), Miuix.lpMatch());

        if (a.type == ActionDraft.AC_SET) {
            LinearLayout panel = Miuix.card(this);
            panel.addView(sectionLabel("模式"), Miuix.lpMatch());
            final List<AcModeDefinition> modes = acConfig.getModes();
            List<String> names = new ArrayList<>();
            int modeSel = -1;
            for (int i = 0; i < modes.size(); i++) {
                names.add(modes.get(i).getName());
                if (modes.get(i).getValue() == a.mode) modeSel = i;
            }
            panel.addView(chipGrid(names, modeSel, 3, idx -> {
                a.mode = modes.get(idx).getValue();
                normalizeAcDraft(a);
                renderEditor();
            }), Miuix.lpMatch());

            AcModeDefinition mode = acConfig.mode(a.mode);
            final List<Integer> temps = mode == null ? null : mode.getTemperatures();
            if (temps != null && !temps.isEmpty()) {
                LinearLayout tempRow = Miuix.row(this);
                tempRow.setGravity(Gravity.CENTER);
                Button minus = stepButton("−");
                minus.setOnClickListener(v -> { stepTemp(a, temps, -1); renderEditor(); });
                tempRow.addView(minus);
                TextView tv = Miuix.text(this, a.temp + "℃", 26, Miuix.TEXT, true);
                tv.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                        Miuix.dp(this, 96), LinearLayout.LayoutParams.WRAP_CONTENT);
                tempRow.addView(tv, tlp);
                Button plus = stepButton("＋");
                plus.setOnClickListener(v -> { stepTemp(a, temps, 1); renderEditor(); });
                tempRow.addView(plus);
                panel.addView(tempRow, Miuix.withTop(this, Miuix.lpMatch(), 12));
            }

            final List<Integer> fans = mode == null ? null : mode.getFanSpeeds();
            panel.addView(sectionLabel("风速"), Miuix.withTop(this, Miuix.lpMatch(), 8));
            if (fans == null || fans.isEmpty()) {
                panel.addView(Miuix.text(this, "当前模式不可调风速", 13, Miuix.SUB, false), Miuix.lpMatch());
            } else {
                List<String> fanNames = new ArrayList<>();
                int fanSel = -1;
                for (int i = 0; i < fans.size(); i++) {
                    fanNames.add(fanLabel(fans.get(i)));
                    if (fans.get(i) == a.fan) fanSel = i;
                }
                panel.addView(chipGrid(fanNames, fanSel, 3, idx -> {
                    a.fan = fans.get(idx);
                    renderEditor();
                }), Miuix.lpMatch());
            }
            wrap.addView(panel, Miuix.withTop(this, Miuix.lpMatch(), 10));
        }
        return wrap;
    }

    private Button stepButton(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setTextColor(Miuix.TEXT);
        b.setBackground(Miuix.roundedStroke(Miuix.BG, this, 999, Miuix.LINE, 1));
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Miuix.dp(this, 44), Miuix.dp(this, 44));
        b.setLayoutParams(lp);
        if (android.os.Build.VERSION.SDK_INT >= 21) b.setStateListAnimator(null);
        return b;
    }

    private void stepTemp(ActionDraft a, List<Integer> temps, int dir) {
        int idx = temps.indexOf(a.temp);
        if (idx < 0) { normalizeAcDraft(a); return; }
        int next = Math.max(0, Math.min(temps.size() - 1, idx + dir));
        a.temp = temps.get(next);
    }

    private View fixedActionEditor(final ActionDraft a) {
        LinearLayout wrap = Miuix.vbox(this);
        final List<RemoteCommand> common = commonCommands();
        List<String> labels = new ArrayList<>();
        int sel = -1;
        for (int i = 0; i < common.size(); i++) {
            labels.add(commandLabel(common.get(i)));
            if (common.get(i).getKey().equals(a.keyName)) sel = i;
        }
        if (sel < 0 && a.keyName != null && !a.keyName.isEmpty()) {
            labels.add(commandLabelByKey(a.keyName));
            sel = labels.size() - 1;
        }
        final int commonCount = common.size();
        wrap.addView(chipGrid(labels, sel, 4, idx -> {
            if (idx < commonCount) {
                a.keyName = common.get(idx).getKey();
                renderEditor();
            }
        }), Miuix.lpMatch());
        Button all = Miuix.secondary(this, "全部按键…");
        all.setOnClickListener(v -> {
            final List<RemoteCommand> cmds = new java.util.ArrayList<>(remote.getCommands());
            java.util.Collections.sort(cmds, (x, y) -> {
                int ra = com.cherwin.miremotecontrol.Standalone.core.RemoteKeyLabels.sortRank(x.getKey());
                int rb = com.cherwin.miremotecontrol.Standalone.core.RemoteKeyLabels.sortRank(y.getKey());
                if (ra != rb) return Integer.compare(ra, rb);
                return commandLabel(x).compareToIgnoreCase(commandLabel(y));
            });
            String[] items = new String[cmds.size()];
            for (int i = 0; i < cmds.size(); i++) items[i] = commandLabel(cmds.get(i));
            Miuix.list(this, "选择按键", items, idx -> {
                a.keyName = cmds.get(idx).getKey();
                renderEditor();
            });
        });
        wrap.addView(all, Miuix.withTop(this, Miuix.lpMatch(), 10));
        return wrap;
    }

    /** 常用键排前：按 key 名/中文名匹配存在的按键。 */
    private List<RemoteCommand> commonCommands() {
        String[][] wanted = {
                {"power", "电源"}, {"mute", "静音"}, {"home", "主页"}, {"menu", "菜单"},
                {"back", "返回"}, {"return", "返回"}, {"exit", "退出"}, {"input", "信号源"},
                {"source", "信号源"}, {"ok", "确定"}, {"enter", "确定"},
                {"vol+", "音量+"}, {"volume+", "音量+"}, {"vol-", "音量-"}, {"volume-", "音量-"},
                {"ch+", "频道+"}, {"channel+", "频道+"}, {"ch-", "频道-"}, {"channel-", "频道-"},
                {"play", "播放"}, {"pause", "暂停"},
        };
        List<RemoteCommand> out = new ArrayList<>();
        for (String[] w : wanted) {
            for (RemoteCommand c : remote.getCommands()) {
                if (!c.isEnabled() || out.contains(c)) continue;
                if (w[0].equalsIgnoreCase(c.getKey()) || w[1].equals(c.getTitle())) {
                    out.add(c);
                    break;
                }
            }
            if (out.size() >= 8) break;
        }
        if (out.isEmpty()) {
            for (RemoteCommand c : remote.getCommands()) {
                if (c.isEnabled()) out.add(c);
                if (out.size() >= 8) break;
            }
        }
        return out;
    }

    private String commandLabel(RemoteCommand c) {
        return c.getTitle() != null && !c.getTitle().isEmpty() ? c.getTitle() : c.getKey();
    }

    private String commandLabelByKey(String key) {
        if (key == null || key.isEmpty()) return "未设置";
        if (remote != null) {
            for (RemoteCommand c : remote.getCommands()) {
                if (c.getKey().equals(key)) return commandLabel(c);
            }
        }
        return key;
    }

    // ---------------- 时间区 ----------------

    /** 单次定时时间面板：大号时间点按自定义 + 快捷 chip 快速填。 */
    private View timePanel() {
        final Draft d = draft;
        LinearLayout panel = Miuix.card(this);
        TextView time = Miuix.text(this, hhmm(d.atMin), 40, Miuix.BLUE, true);
        time.setGravity(Gravity.CENTER);
        time.setOnClickListener(v -> Miuix.pickTime(this, "自定义时间", d.atMin, minute -> {
            d.atMin = minute;
            renderEditor();
        }));
        panel.addView(time, Miuix.lpMatch());
        TextView hint = Miuix.text(this, "点时间自定义任意时分", 12, Miuix.SUB, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, Miuix.dp(this, 4), 0, Miuix.dp(this, 10));
        panel.addView(hint, Miuix.lpMatch());
        List<String> quick = new ArrayList<>();
        quick.add("30分钟后"); quick.add("1小时后"); quick.add("今晚23:00"); quick.add("明早7:00");
        panel.addView(chipGrid(quick, -1, 4, idx -> {
            applyQuickTime(idx);
            renderEditor();
        }), Miuix.lpMatch());
        return panel;
    }

    private void applyQuickTime(int idx) {
        Draft d = draft;
        Calendar target = Calendar.getInstance();
        if (idx == 0) {
            target.add(Calendar.MINUTE, 30);
        } else if (idx == 1) {
            target.add(Calendar.MINUTE, 60);
        } else if (idx == 2) {
            target.set(Calendar.HOUR_OF_DAY, 23);
            target.set(Calendar.MINUTE, 0);
            target.set(Calendar.SECOND, 0);
            target.set(Calendar.MILLISECOND, 0);
            if (target.getTimeInMillis() <= System.currentTimeMillis()) {
                target.add(Calendar.DAY_OF_YEAR, 1);
            }
        } else {
            target.set(Calendar.HOUR_OF_DAY, 7);
            target.set(Calendar.MINUTE, 0);
            target.set(Calendar.SECOND, 0);
            target.set(Calendar.MILLISECOND, 0);
            if (target.getTimeInMillis() <= System.currentTimeMillis()) {
                target.add(Calendar.DAY_OF_YEAR, 1);
            }
        }
        d.atMin = target.get(Calendar.HOUR_OF_DAY) * 60 + target.get(Calendar.MINUTE);
        d.repeat = "仅一次";
        d.onceDate = Occurrences.ymd(target);
    }

    /** 时段开始/结束时间并排，两个都可点按自定义。 */
    private View windowTimeRow() {
        final Draft d = draft;
        LinearLayout row = Miuix.row(this);
        row.addView(windowTimeCard("开始", d.startMin, minute -> {
            d.startMin = minute;
            renderEditor();
        }), Miuix.lpWeight());
        LinearLayout.LayoutParams lp = Miuix.lpWeight();
        lp.leftMargin = Miuix.dp(this, 10);
        String endLabel = d.endMin <= d.startMin ? "结束（次日）" : "结束";
        row.addView(windowTimeCard(endLabel, d.endMin, minute -> {
            d.endMin = minute;
            renderEditor();
        }), lp);
        return row;
    }

    private View windowTimeCard(final String label, final int minute, final Miuix.TimeCb cb) {
        LinearLayout card = Miuix.card(this);
        TextView l = Miuix.text(this, label, 12, Miuix.SUB, true);
        l.setGravity(Gravity.CENTER);
        card.addView(l, Miuix.lpMatch());
        TextView time = Miuix.text(this, hhmm(minute), 30, Miuix.BLUE, true);
        time.setGravity(Gravity.CENTER);
        time.setPadding(0, Miuix.dp(this, 6), 0, 0);
        card.addView(time, Miuix.lpMatch());
        TextView hint = Miuix.text(this, "点按自定义", 11, Miuix.SUB, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, Miuix.dp(this, 4), 0, 0);
        card.addView(hint, Miuix.lpMatch());
        card.setOnClickListener(v -> Miuix.pickTime(this, label + "时间", minute, cb));
        return card;
    }

    private View weekdayRow() {
        final Draft d = draft;
        final String[] names = {"一", "二", "三", "四", "五", "六", "日"};
        LinearLayout row = Miuix.row(this);
        for (int i = 0; i < 7; i++) {
            final int idx = i;
            boolean on = (d.daysMask & (1 << i)) != 0;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            b.setTextSize(13);
            b.setTextColor(on ? Miuix.ON_BLUE : Miuix.TEXT);
            if (on) b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            b.setBackground(on ? Miuix.rounded(Miuix.BLUE, this, 999)
                    : Miuix.roundedStroke(Miuix.CARD, this, 999, Miuix.LINE, 1));
            b.setPadding(0, 0, 0, 0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            if (android.os.Build.VERSION.SDK_INT >= 21) b.setStateListAnimator(null);
            b.setOnClickListener(v -> {
                int mask = d.daysMask ^ (1 << idx);
                if (mask == 0) { toast("至少选一天"); return; }
                d.daysMask = mask;
                renderEditor();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, Miuix.dp(this, Miuix.isLargeText() ? 46 : 40), 1f);
            if (i > 0) lp.leftMargin = Miuix.dp(this, 6);
            row.addView(b, lp);
        }
        return row;
    }

    private View advancedPanel() {
        final Draft d = draft;
        LinearLayout panel = Miuix.card(this);
        panel.addView(dateRangeRow("生效开始", d.startDate, true), Miuix.lpMatch());
        panel.addView(dateRangeRow("生效结束", d.endDate, false),
                Miuix.withTop(this, Miuix.lpMatch(), 6));
        panel.addView(switchRow("启用这个定时", d.enabled, checked -> {
            d.enabled = checked;
            renderEditor();
        }), Miuix.withTop(this, Miuix.lpMatch(), 6));
        panel.addView(switchRow("跳过下一次", d.skipNext, checked -> {
            d.skipNext = checked;
            renderEditor();
        }), Miuix.withTop(this, Miuix.lpMatch(), 6));
        return panel;
    }

    private View dateRangeRow(final String label, final String value, final boolean isStart) {
        final Draft d = draft;
        LinearLayout row = Miuix.row(this);
        row.setPadding(0, Miuix.dp(this, 8), 0, Miuix.dp(this, 8));
        row.addView(Miuix.text(this, label, 14, Miuix.TEXT, false), Miuix.lpWeight());
        TextView v = Miuix.text(this, value == null ? "不限制" : value, 14, Miuix.BLUE, true);
        v.setOnClickListener(view -> Miuix.pickDate(this, label,
                value != null ? value : todayYmd(), ymd -> {
                    if (isStart && d.endDate != null && ymd.compareTo(d.endDate) > 0) {
                        toast("开始不能晚于结束");
                        return;
                    }
                    if (!isStart && d.startDate != null && ymd.compareTo(d.startDate) < 0) {
                        toast("结束不能早于开始");
                        return;
                    }
                    if (isStart) d.startDate = ymd; else d.endDate = ymd;
                    renderEditor();
                }));
        row.addView(v);
        if (value != null) {
            TextView clear = Miuix.text(this, "清除", 13, Miuix.SUB, false);
            clear.setPadding(Miuix.dp(this, 12), 0, 0, 0);
            clear.setOnClickListener(view -> {
                if (isStart) d.startDate = null; else d.endDate = null;
                renderEditor();
            });
            row.addView(clear);
        }
        return row;
    }

    private View switchRow(String label, boolean checked, final Miuix.SwitchCb cb) {
        LinearLayout row = Miuix.row(this);
        row.setPadding(0, Miuix.dp(this, 8), 0, Miuix.dp(this, 8));
        row.addView(Miuix.text(this, label, 14, Miuix.TEXT, false), Miuix.lpWeight());
        Miuix.SwitchView sw = new Miuix.SwitchView(this);
        sw.setChecked(checked);
        sw.setOnSwitchChanged(cb);
        row.addView(sw);
        return row;
    }

    // ---------------- 草稿 → Rule / 校验 / 保存 ----------------

    private Rule buildRule(Draft d) {
        Rule r = new Rule();
        r.id = d.editingId;
        r.deviceId = deviceId;
        r.enabled = d.enabled;
        r.kind = d.kind;
        r.atMin = d.atMin;
        r.startMin = d.startMin;
        r.endMin = d.endMin;
        r.action = buildAction(d.action);
        r.startAction = buildAction(d.startAction);
        r.endAction = buildAction(d.endAction);
        if ("仅一次".equals(d.repeat)) {
            r.repeatType = 1;
            r.days = 127;
            r.onceDate = d.onceDate;
        } else {
            r.repeatType = 0;
            r.onceDate = null;
            if ("每天".equals(d.repeat)) r.days = 127;
            else if ("工作日".equals(d.repeat)) r.days = 31;
            else if ("周末".equals(d.repeat)) r.days = 96;
            else r.days = d.daysMask;
        }
        r.startDate = d.startDate;
        r.endDate = d.endDate;
        r.skipNext = d.skipNext;
        return r;
    }

    private ActionSpec buildAction(ActionDraft a) {
        if (acConfig == null || a.type == ActionDraft.FIXED) {
            ActionSpec spec = new ActionSpec();
            spec.kind = ActionSpec.FIXED_KEY;
            spec.keyName = a.keyName == null ? "" : a.keyName;
            return spec;
        }
        if (a.type == ActionDraft.AC_KEEP) return keepOnAction();
        return acStateAction(a.type == ActionDraft.AC_OFF ? 1 : 0,
                a.mode, a.temp, a.fan, a.wind, copyJson(a.extras));
    }

    private ActionSpec keepOnAction() {
        ActionSpec a = new ActionSpec();
        a.kind = ActionSpec.AC_KEEP_ON;
        return a;
    }

    private ActionSpec acStateAction(int power, int mode, int temp, int fan, int wind, JSONObject extras) {
        ActionSpec a = new ActionSpec();
        a.kind = ActionSpec.AC_STATE;
        a.power = power;
        a.mode = mode;
        a.temp = temp;
        a.fan = fan;
        a.wind = wind;
        a.extras = extras == null ? new JSONObject() : extras;
        return a;
    }

    private JSONObject extrasOf(AcState state) {
        JSONObject ex = new JSONObject();
        if (state == null) return ex;
        try {
            for (Map.Entry<Integer, Integer> en : state.getExtraStates().entrySet()) {
                ex.put(String.valueOf(en.getKey()), en.getValue());
            }
        } catch (Throwable ignored) {}
        return ex;
    }

    private static JSONObject copyJson(JSONObject src) {
        if (src == null) return new JSONObject();
        try {
            return new JSONObject(src.toString());
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    /** 返回错误文案，null = 可保存。 */
    private String validate(Draft d) {
        if (d.kind == Rule.KIND_WINDOW && d.startMin == d.endMin) {
            return "开始和结束时间不能相同";
        }
        if ("自定义".equals(d.repeat) && d.daysMask == 0) {
            return "至少选一天";
        }
        if (d.startDate != null && d.endDate != null && d.startDate.compareTo(d.endDate) > 0) {
            return "生效开始不能晚于结束";
        }
        if ("仅一次".equals(d.repeat)) {
            if (d.onceDate == null) return "请选择执行日期";
            long now = System.currentTimeMillis();
            Rule probe = buildRule(d);
            probe.enabled = true;
            probe.skipNext = false;
            if (Occurrences.next(probe, now) <= 0) {
                return "这个时间已经过去了，改个时间或日期";
            }
        }
        return null;
    }

    private String summaryText(Draft d) {
        Rule probe = buildRule(d);
        StringBuilder sb = new StringBuilder();
        sb.append(repeatText(probe)).append("  ").append(ruleTitle(probe));
        if (!d.enabled) {
            sb.append(" · 已停用");
        } else {
            long nt = Occurrences.next(probe, System.currentTimeMillis());
            sb.append(nt > 0 ? " · 下次 " + fmtNext(nt) : " · 无后续执行");
            if (d.skipNext) sb.append("（跳过下次）");
        }
        return sb.toString();
    }

    private void saveDraft() {
        Draft d = draft;
        String err = validate(d);
        if (err != null) { toast(err); return; }
        Rule built = buildRule(d);
        ScheduleStore store = ScheduleStore.get(this);
        if (d.editingId == null) {
            built.id = null;
            store.add(built);
            toast("已添加：" + ruleTitle(built));
        } else {
            Rule existing = store.find(d.editingId);
            if (existing == null) {
                built.id = null;
                store.add(built);
            } else {
                copyInto(built, existing);
                existing.updatedAt = System.currentTimeMillis();
                store.save();
            }
            toast("已保存");
        }
        AlarmScheduler.scheduleNext(this);
        draft = null;
        renderList();
    }

    private void copyInto(Rule from, Rule to) {
        to.deviceId = from.deviceId;
        to.enabled = from.enabled;
        to.kind = from.kind;
        to.atMin = from.atMin;
        to.action = from.action;
        to.startMin = from.startMin;
        to.endMin = from.endMin;
        to.startAction = from.startAction;
        to.endAction = from.endAction;
        to.days = from.days;
        to.repeatType = from.repeatType;
        to.onceDate = from.onceDate;
        to.startDate = from.startDate;
        to.endDate = from.endDate;
        to.skipNext = from.skipNext;
    }

    private Rule copyRule(Rule src) {
        Rule r = new Rule();
        r.id = src.id;
        copyInto(src, r);
        r.action = copyAction(src.action);
        r.startAction = copyAction(src.startAction);
        r.endAction = copyAction(src.endAction);
        r.updatedAt = src.updatedAt;
        return r;
    }

    private ActionSpec copyAction(ActionSpec src) {
        if (src == null) return null;
        ActionSpec a = new ActionSpec();
        a.kind = src.kind;
        a.power = src.power;
        a.mode = src.mode;
        a.temp = src.temp;
        a.fan = src.fan;
        a.wind = src.wind;
        a.extras = copyJson(src.extras);
        a.keyName = src.keyName;
        return a;
    }

    // ---------------- 文案 ----------------

    private String ruleTitle(Rule r) {
        if (r.kind == Rule.KIND_WINDOW) {
            StringBuilder sb = new StringBuilder();
            sb.append(hhmm(r.startMin)).append(" ").append(actionLabel(r.startAction));
            sb.append("  →  ").append(hhmm(r.endMin));
            if (r.endMin <= r.startMin) sb.append("(次日)");
            sb.append(" ").append(actionLabel(r.endAction));
            return sb.toString();
        }
        return hhmm(r.atMin) + "  " + actionLabel(r.action);
    }

    private String actionLabel(ActionSpec a) {
        if (a == null) return "(未设置)";
        if (a.kind == ActionSpec.FIXED_KEY) return "按 " + commandLabelByKey(a.keyName);
        if (a.kind == ActionSpec.AC_KEEP_ON) return "开机（保持当前设置）";
        if (a.power == 1) return "关机";
        StringBuilder sb = new StringBuilder("开机 ");
        sb.append(modeName(a.mode));
        if (a.temp > 0) sb.append(" ").append(a.temp).append("℃");
        if (a.fan >= 0) sb.append(" 风速").append(fanLabel(a.fan));
        return sb.toString();
    }

    private String repeatText(Rule r) {
        StringBuilder sb = new StringBuilder();
        if (r.repeatType == 1 && r.onceDate != null) sb.append("仅一次 · ").append(r.onceDate);
        else sb.append(daysText(r.days));
        if (r.startDate != null || r.endDate != null) {
            sb.append(" · 生效 ").append(r.startDate == null ? "现在" : r.startDate)
                    .append(" ~ ").append(r.endDate == null ? "长期" : r.endDate);
        }
        return sb.toString();
    }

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
            day = String.format(Locale.US, "%02d-%02d", target.get(Calendar.MONTH) + 1,
                    target.get(Calendar.DAY_OF_MONTH));
        }
        return day + " " + String.format(Locale.US, "%02d:%02d",
                target.get(Calendar.HOUR_OF_DAY), target.get(Calendar.MINUTE));
    }

    private static String hhmm(int min) {
        int m = ((min % 1440) + 1440) % 1440;
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    private String modeName(int mode) {
        if (acConfig != null) {
            AcModeDefinition def = acConfig.mode(mode);
            if (def != null && def.getName() != null && !def.getName().isEmpty()) {
                return def.getName();
            }
        }
        switch (mode) {
            case 0: return "制冷";
            case 1: return "制热";
            case 2: return "自动";
            case 3: return "送风";
            case 4: return "除湿";
            default: return "模式" + mode;
        }
    }

    private String fanLabel(int fan) {
        switch (fan) {
            case -1: case 0: return "自动";
            case 1: return "低";
            case 2: return "中";
            case 3: return "高";
            case 4: return "超强";
            default: return "档" + fan;
        }
    }

    private String daysText(int mask) {
        if (mask == 127) return "每天";
        if (mask == 31) return "工作日";
        if (mask == 96) return "周末";
        String[] names = {"一", "二", "三", "四", "五", "六", "日"};
        StringBuilder sb = new StringBuilder("每周");
        for (int i = 0; i < 7; i++) if ((mask & (1 << i)) != 0) sb.append(names[i]);
        return sb.toString();
    }

    private static String todayYmd() {
        return Occurrences.ymd(Calendar.getInstance());
    }

    /** 仅一次默认日期：时间还没到就今天，过了就明天。 */
    private static String defaultOnceDate(int minuteOfDay) {
        Calendar c = Calendar.getInstance();
        int nowMin = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        if (minuteOfDay <= nowMin) c.add(Calendar.DAY_OF_YEAR, 1);
        return Occurrences.ymd(c);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
