package com.cherwin.miremotecontrol.Standalone.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.cherwin.miremotecontrol.Standalone.data.ImportHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** 导入「小米万能遥控增强」导出的 seagull.ir.export JSON，按型号配对目录并导入设备/空调排程。 */
public class ImportActivity extends Activity {
    private static final int REQ_PICK = 7101;
    private LinearLayout box;
    private TextView preview;
    private Button confirm;
    private JSONObject parsed;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Miuix.applyTheme(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        box = Miuix.vbox(this);
        setContentView(Miuix.page(this, box));
        render();
    }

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
        tb.addView(Miuix.text(this, "导入已有遥控器", 24, Miuix.TEXT, true));
        tb.addView(Miuix.text(this, "把增强模块里配好的遥控器搬到独立版", 12, Miuix.SUB, false));
        top.addView(tb, Miuix.lpWeight());
        box.addView(top, Miuix.lpMatch());

        LinearLayout steps = Miuix.card(this);
        steps.addView(Miuix.text(this, "三步完成", 15, Miuix.TEXT, true));
        String[] stepTexts = {
                "1 · 在增强模块里导出备份，选文件或粘贴内容",
                "2 · 核对下面预览到的设备数量",
                "3 · 点「确认导入」，设备和空调定时一起搬过来"};
        for (String step : stepTexts) {
            TextView st = Miuix.text(this, step, 13, Miuix.SUB, false);
            st.setPadding(0, Miuix.dp(this, 8), 0, 0);
            steps.addView(st);
        }
        box.addView(steps, Miuix.withTop(this, Miuix.lpMatch(), 10));

        LinearLayout card = Miuix.card(this);
        card.addView(Miuix.text(this, "第一步：选择备份", 15, Miuix.TEXT, true));
        Button file = Miuix.primary(this, "选择备份文件");
        file.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pick(); }
        });
        card.addView(file, Miuix.withTop(this, Miuix.lpMatch(), 10));
        Button clip = Miuix.secondary(this, "粘贴剪贴板内容");
        clip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { paste(); }
        });
        card.addView(clip, Miuix.withTop(this, Miuix.lpMatch(), 8));
        box.addView(card, Miuix.withTop(this, Miuix.lpMatch(), 10));

        LinearLayout info = Miuix.card(this);
        info.addView(Miuix.text(this, "第二步：核对预览", 15, Miuix.TEXT, true));
        preview = Miuix.text(this, "还没有选择备份。\n选好后这里会显示能导入多少台设备、多少条定时。",
                13, Miuix.SUB, false);
        preview.setPadding(0, Miuix.dp(this, 8), 0, 0);
        preview.setLineSpacing(Miuix.dp(this, 2), 1f);
        info.addView(preview);
        box.addView(info, Miuix.withTop(this, Miuix.lpMatch(), 10));

        confirm = Miuix.primary(this, "第三步：确认导入");
        confirm.setEnabled(false);
        confirm.setAlpha(0.45f);
        confirm.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doImport(); }
        });
        box.addView(confirm, Miuix.withTop(this, Miuix.lpMatch(), 14));

        box.addView(Miuix.text(this, "说明：空调的定时会一起导入；电视等固定按键设备的定时暂时不会导入，需要在这里重新设置。",
                12, Miuix.SUB, false), Miuix.withTop(this, Miuix.lpMatch(), 12));
        box.addView(Miuix.text(this, "支持的备份格式：seagull.ir.export v1", 11, Miuix.SUB, false),
                Miuix.withTop(this, Miuix.lpMatch(), 6));
        Miuix.appendPowerBy(box, this);
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain", "application/octet-stream"});
        try { startActivityForResult(i, REQ_PICK); } catch (Throwable t) { toast("打不开选择器：" + t); }
    }

    private void paste() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) { toast("剪贴板为空"); return; }
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) { toast("剪贴板为空"); return; }
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            if (cs != null) parse(cs.toString());
        } catch (Throwable t) { toast("读取剪贴板失败：" + t); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) { toast("已取消选择"); return; }
        Uri uri = data.getData();
        try {
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) throw new IllegalStateException("openInputStream null");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 8 * 1024 * 1024) throw new IllegalStateException("文件超过 8MB");
            }
            in.close();
            parse(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            preview.setText("没能读到这个文件：" + t.getMessage());
            preview.setTextColor(Miuix.RED);
        }
    }

    private void parse(String text) {
        try {
            JSONObject root = new JSONObject(text);
            if (!"seagull.ir.export".equals(root.optString("format"))) {
                throw new IllegalArgumentException("这不是增强模块导出的备份文件");
            }
            int devs = 0, keys = 0, macros = 0, rules = 0;
            JSONArray da = root.optJSONArray("devices");
            if (da != null) for (int i = 0; i < da.length(); i++) {
                JSONObject d = da.optJSONObject(i);
                if (d == null) continue;
                devs++;
                if (d.optJSONArray("keys") != null) keys += d.optJSONArray("keys").length();
                if (d.optJSONArray("macros") != null) macros += d.optJSONArray("macros").length();
                if (d.optJSONArray("rules") != null) rules += d.optJSONArray("rules").length();
            }
            preview.setText("找到 " + devs + " 台设备 · " + keys + " 个按键 · "
                    + macros + " 个组合动作 · " + rules + " 条定时"
                    + "\n没问题就点下面的「确认导入」。");
            preview.setTextColor(Miuix.TEXT);
            parsed = root;
            confirm.setEnabled(true);
            confirm.setAlpha(1f);
        } catch (Throwable t) {
            parsed = null;
            preview.setText("没能读懂这份备份：" + t.getMessage());
            preview.setTextColor(Miuix.RED);
            confirm.setEnabled(false);
            confirm.setAlpha(0.45f);
        }
    }

    private void doImport() {
        if (parsed == null) return;
        final JSONObject root = parsed;
        confirm.setEnabled(false);
        confirm.setText("正在导入…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final String msg = ImportHelper.importModuleJson(getApplicationContext(), root);
                    runOnUiThread(new Runnable() {
                        @Override public void run() { toast(msg); finish(); }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            confirm.setText("第三步：确认导入");
                            confirm.setEnabled(true);
                            toast("导入失败：" + t);
                        }
                    });
                }
            }
        }, "StandaloneImport").start();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
