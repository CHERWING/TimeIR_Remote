package com.cherwin.miremotecontrol.Standalone.data;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 排程规则本地存储（device-protected AtomicFile）。 */
public final class ScheduleStore {
    private static final String TAG = "Standalone";
    private static ScheduleStore INSTANCE;
    public final List<Rule> rules = new ArrayList<>();
    private final AtomicFile file;

    public static synchronized ScheduleStore get(Context c) {
        if (INSTANCE == null) INSTANCE = new ScheduleStore(c.getApplicationContext());
        return INSTANCE;
    }

    private ScheduleStore(Context app) {
        Context dp = app;
        try { dp = app.createDeviceProtectedStorageContext(); } catch (Throwable ignored) {}
        file = new AtomicFile(new File(dp.getFilesDir(), "rules.json"));
        load();
    }

    public synchronized void load() {
        rules.clear();
        try {
            File f = file.getBaseFile();
            if (!f.exists()) return;
            JSONObject root = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
            JSONArray arr = root.optJSONArray("rules");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) rules.add(Rule.fromJson(o));
            }
        } catch (Throwable t) {
            Log.w(TAG, "ScheduleStore load " + t);
        }
    }

    public synchronized void save() {
        try {
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            for (Rule r : rules) arr.put(r.toJson());
            root.put("rules", arr);
            byte[] data = root.toString().getBytes(StandardCharsets.UTF_8);
            FileOutputStream fos = file.startWrite();
            try {
                fos.write(data);
                file.finishWrite(fos);
            } catch (Throwable t) {
                file.failWrite(fos);
                throw t;
            }
        } catch (Throwable t) {
            Log.w(TAG, "ScheduleStore save " + t);
        }
    }

    public synchronized Rule find(String id) {
        if (id == null) return null;
        for (Rule r : rules) if (id.equals(r.id)) return r;
        return null;
    }

    public synchronized List<Rule> of(String deviceId) {
        List<Rule> out = new ArrayList<>();
        for (Rule r : rules) if (deviceId != null && deviceId.equals(r.deviceId)) out.add(r);
        return out;
    }

    public synchronized Rule add(Rule r) {
        if (r.id == null || r.id.isEmpty()) {
            r.id = "rule_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        }
        r.updatedAt = System.currentTimeMillis();
        rules.add(r);
        save();
        return r;
    }

    public synchronized void delete(String id) {
        rules.removeIf(r -> r.id.equals(id));
        save();
    }
}
