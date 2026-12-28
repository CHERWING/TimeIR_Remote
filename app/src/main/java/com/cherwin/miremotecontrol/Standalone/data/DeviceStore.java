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

/** 独立版本地设备存储（device-protected AtomicFile）。 */
public final class DeviceStore {
    private static final String TAG = "Standalone";
    private static DeviceStore INSTANCE;

    public static class Device {
        public String id;
        public String name;
        public int deviceType = -1;
        public int brandId = -1;
        public String brandName = "";
        public String modelId = "";
        public long createdAt;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("deviceType", deviceType);
            o.put("brandId", brandId);
            o.put("brandName", brandName == null ? "" : brandName);
            o.put("modelId", modelId == null ? "" : modelId);
            o.put("createdAt", createdAt);
            return o;
        }

        static Device fromJson(JSONObject o) {
            Device d = new Device();
            d.id = o.optString("id");
            d.name = o.optString("name", "");
            d.deviceType = o.optInt("deviceType", -1);
            d.brandId = o.optInt("brandId", -1);
            d.brandName = o.optString("brandName", "");
            d.modelId = o.optString("modelId", "");
            d.createdAt = o.optLong("createdAt", 0L);
            return d;
        }
    }

    public final List<Device> devices = new ArrayList<>();
    private final AtomicFile file;

    public static synchronized DeviceStore get(Context c) {
        if (INSTANCE == null) INSTANCE = new DeviceStore(c.getApplicationContext());
        return INSTANCE;
    }

    private DeviceStore(Context app) {
        Context dp = app;
        try { dp = app.createDeviceProtectedStorageContext(); } catch (Throwable ignored) {}
        file = new AtomicFile(new File(dp.getFilesDir(), "devices.json"));
        load();
    }

    public synchronized void load() {
        devices.clear();
        try {
            File f = file.getBaseFile();
            if (!f.exists()) return;
            byte[] data = file.readFully();
            JSONObject root = new JSONObject(new String(data, StandardCharsets.UTF_8));
            JSONArray arr = root.optJSONArray("devices");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) devices.add(Device.fromJson(o));
            }
        } catch (Throwable t) {
            Log.w(TAG, "DeviceStore load " + t);
        }
    }

    public synchronized void save() {
        try {
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            for (Device d : devices) arr.put(d.toJson());
            root.put("devices", arr);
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
            Log.w(TAG, "DeviceStore save " + t);
        }
    }

    public synchronized Device find(String id) {
        if (id == null) return null;
        for (Device d : devices) if (id.equals(d.id)) return d;
        return null;
    }

    public synchronized Device add(String name, int deviceType, int brandId, String brandName, String modelId) {
        Device d = new Device();
        d.id = "dev_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        d.name = name;
        d.deviceType = deviceType;
        d.brandId = brandId;
        d.brandName = brandName == null ? "" : brandName;
        d.modelId = modelId == null ? "" : modelId;
        d.createdAt = System.currentTimeMillis();
        devices.add(d);
        save();
        return d;
    }

    public synchronized void remove(String id) {
        devices.removeIf(d -> d.id.equals(id));
        save();
    }
}
