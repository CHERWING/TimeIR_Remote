package com.cherwin.miremotecontrol.Standalone.data;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 定时任务执行日志（device-protected 存储，环形保留最近 200 条）。 */
public final class RunLog {
    private static final String TAG = "Standalone";
    private static final int MAX = 200;
    private static final Object LOCK = new Object();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);
    private static final SimpleDateFormat FULL = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    public static class Entry {
        public long ts;
        public String text;
        public boolean error;
    }

    private RunLog() {}

    private static File file(Context ctx) {
        Context dp = ctx.getApplicationContext();
        try { dp = dp.createDeviceProtectedStorageContext(); } catch (Throwable ignored) {}
        return new File(dp.getFilesDir(), "runlog.json");
    }

    public static void add(Context ctx, String text, boolean error) {
        synchronized (LOCK) {
            try {
                File f = file(ctx);
                List<Entry> list = read(f);
                Entry e = new Entry();
                e.ts = System.currentTimeMillis();
                e.text = text == null ? "" : text;
                e.error = error;
                list.add(0, e);
                while (list.size() > MAX) list.remove(list.size() - 1);
                write(f, list);
            } catch (Throwable t) {
                Log.w(TAG, "RunLog add " + t);
            }
        }
    }

    public static void add(Context ctx, String text) { add(ctx, text, false); }

    public static List<Entry> load(Context ctx) {
        synchronized (LOCK) {
            List<Entry> out = read(file(ctx));
            // 只返回非空文本
            out.removeIf(e -> e.text == null || e.text.trim().isEmpty());
            return out;
        }
    }

    public static void clear(Context ctx) {
        synchronized (LOCK) {
            try { write(file(ctx), new ArrayList<>()); } catch (Throwable ignored) {}
        }
    }

    private static List<Entry> read(File f) {
        List<Entry> out = new ArrayList<>();
        try {
            if (!f.exists()) return out;
            AtomicFile af = new AtomicFile(f);
            byte[] data = af.readFully();
            JSONArray arr = new JSONArray(new String(data, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Entry e = new Entry();
                e.ts = o.optLong("ts", 0L);
                e.text = o.optString("text", "");
                e.error = o.optBoolean("error", false);
                out.add(e);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void write(File f, List<Entry> list) throws Exception {
        JSONArray arr = new JSONArray();
        for (Entry e : list) {
            JSONObject o = new JSONObject();
            o.put("ts", e.ts);
            o.put("text", e.text);
            o.put("error", e.error);
            arr.put(o);
        }
        byte[] data = arr.toString().getBytes(StandardCharsets.UTF_8);
        AtomicFile af = new AtomicFile(f);
        FileOutputStream fos = af.startWrite();
        try { fos.write(data); af.finishWrite(fos); }
        catch (Throwable t) { af.failWrite(fos); throw t; }
    }

    public static String time(long ts) {
        return FMT.format(new Date(ts));
    }

    public static String fullTime(long ts) {
        return FULL.format(new Date(ts));
    }
}
