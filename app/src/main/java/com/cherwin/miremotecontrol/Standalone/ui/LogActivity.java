package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.cherwin.miremotecontrol.Standalone.data.RunLog;

import java.util.List;

/** 定时任务运行日志。 */
public class LogActivity extends Activity {
    private LinearLayout box;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        box = Miuix.vbox(this);
        setContentView(Miuix.page(this, box));
        render();
    }

    @Override protected void onResume() { super.onResume(); render(); }

    private void render() {
        box.removeAllViews();
        LinearLayout top = Miuix.row(this);
        TextView back = Miuix.text(this, "‹", 30, Miuix.TEXT, false);
        back.setPadding(0, 0, Miuix.dp(this, 10), Miuix.dp(this, 6));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        top.addView(back);
        LinearLayout tb = Miuix.vbox(this);
        tb.addView(Miuix.text(this, "定时执行日志", 24, Miuix.TEXT, true));
        tb.addView(Miuix.text(this, "绿点 = 成功，红点 = 失败（最近 200 条）", 12, Miuix.SUB, false));
        top.addView(tb, Miuix.lpWeight());
        TextView clear = Miuix.chip(this, "清空", true);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                AlertDialog dialog = Miuix.dialogBuilder(LogActivity.this)
                        .setTitle("清空日志？")
                        .setPositiveButton("清空", (d, w) -> {
                            RunLog.clear(LogActivity.this);
                            render();
                        })
                        .setNegativeButton("取消", null)
                        .create();
                dialog.show();
                Miuix.styleDialog(dialog, LogActivity.this);
            }
        });
        top.addView(clear);
        box.addView(top, Miuix.lpMatch());

        List<RunLog.Entry> list = RunLog.load(this);
        if (list.isEmpty()) {
            LinearLayout card = Miuix.card(this);
            card.addView(Miuix.text(this, "还没有日志", 16, Miuix.TEXT, true));
            TextView sub = Miuix.text(this, "定时到点执行后，会在这里留下记录。", 13, Miuix.SUB, false);
            sub.setPadding(0, Miuix.dp(this, 6), 0, 0);
            card.addView(sub);
            box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 10));
            Miuix.appendPowerBy(box, this);
            return;
        }
        box.addView(Miuix.section(this, "共 " + list.size() + " 条"));
        for (RunLog.Entry e : list) {
            LinearLayout card = Miuix.card(this);
            LinearLayout row = Miuix.row(this);
            TextView dot = Miuix.text(this, "●", 11, e.error ? Miuix.RED : Miuix.GREEN, false);
            dot.setPadding(0, Miuix.dp(this, 3), Miuix.dp(this, 10), 0);
            row.addView(dot);
            TextView t = Miuix.text(this, humanize(e.text), 14,
                    e.error ? Miuix.RED : Miuix.TEXT, e.error);
            row.addView(t, Miuix.lpWeight());
            card.addView(row, Miuix.lpMatch());
            TextView ts = Miuix.text(this, RunLog.fullTime(e.ts), 12, Miuix.SUB, false);
            ts.setPadding(Miuix.dp(this, 21), Miuix.dp(this, 5), 0, 0);
            card.addView(ts);
            box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 8));
        }
        Miuix.appendPowerBy(box, this);
    }

    /** 把系统事件的原始 action 名翻成人话，其余文本原样保留。 */
    static String humanize(String text) {
        if (text == null) return "";
        String s = text;
        s = s.replace("android.intent.action.LOCKED_BOOT_COMPLETED", "开机完成");
        s = s.replace("android.intent.action.BOOT_COMPLETED", "开机完成");
        s = s.replace("android.intent.action.TIME_SET", "系统时间被修改");
        s = s.replace("android.intent.action.TIMEZONE_CHANGED", "时区已变化");
        s = s.replace("android.intent.action.MY_PACKAGE_REPLACED", "应用已更新");
        s = s.replace("android.intent.action.PACKAGE_REPLACED", "应用已更新");
        s = s.replace("android.intent.action.DATE_CHANGED", "日期已变化");
        s = s.replace("android.intent.action.", "");
        s = s.replace("系统事件触发重排定时：", "已重新安排定时（");
        if (s.startsWith("已重新安排定时（") && !s.endsWith("）")) s = s + "）";
        return s;
    }
}
