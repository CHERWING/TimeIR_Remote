package com.cherwin.miremotecontrol.Standalone.remote;

import android.content.Context;
import android.util.Log;

import com.cherwin.miremotecontrol.Standalone.core.AcConfiguration;
import com.cherwin.miremotecontrol.Standalone.core.AcState;
import com.cherwin.miremotecontrol.Standalone.core.RemoteDefinition;
import com.cherwin.miremotecontrol.Standalone.data.CatalogLoader;
import com.cherwin.miremotecontrol.Standalone.data.DeviceStore;
import com.cherwin.miremotecontrol.Standalone.data.Rule;
import com.cherwin.miremotecontrol.Standalone.data.ScheduleStore;
import com.cherwin.miremotecontrol.Standalone.data.StateStore;
import com.cherwin.miremotecontrol.Standalone.sched.IrTxService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 执行端共用处理层：局域网 HTTP（RemoteServer）与云端 WS（CloudExecutor）
 * 共用同一套配对（含错码限流）/鉴权/设备列表/发码/定时只读逻辑，不复制两份。
 * 单例保证配对限流计数与空调配置缓存两通道共享。所有响应带 executorId，
 * 局域网配对过的控制端据此自动获得云端 ID 形成双通道。
 * 发码复用 IrTxService.runAction，source 区分「远程」（局域网）/「远程·云端」。
 */
public final class RemoteCore {
    private static final String TAG = "Standalone";
    private static RemoteCore INSTANCE;

    private final Context ctx;
    private final RemoteStore store;
    private final AtomicInteger pairFailures = new AtomicInteger(0);
    /** deviceId -> 是否空调状态型（加载结果缓存，含失败）。 */
    private final Map<String, Boolean> acCache = new ConcurrentHashMap<>();
    /** deviceId -> 已加载的空调配置（供 acState 读取）。 */
    private final Map<String, AcConfiguration> acConfigCache = new ConcurrentHashMap<>();
    private final Object acLoadLock = new Object();

    private RemoteCore(Context context) {
        ctx = context.getApplicationContext();
        store = RemoteStore.get(ctx);
    }

    public static synchronized RemoteCore get(Context c) {
        if (INSTANCE == null) INSTANCE = new RemoteCore(c);
        return INSTANCE;
    }

    public RemoteStore store() { return store; }

    static JSONObject error(String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("message", message);
        } catch (Throwable ignored) {}
        return o;
    }

    /** {ok,name,version,port,executorId}，无需 token（局域网 /ping 与云端 ping 共用）。 */
    public JSONObject pingJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("name", store.executorName());
        o.put("executorName", store.executorName());
        o.put("version", versionName());
        o.put("port", RemoteServer.PORT);
        o.put("executorId", store.executorId());
        return o;
    }

    /**
     * 配对：校验 6 位配对码（两通道共用同一配对码与配对表），错码限流
     * （连续失败 >=5 次起递增延迟，上限 2s）。成功返回 {ok,token,executorName,executorId}，
     * 失败返回 {ok:false,message}。
     */
    public JSONObject pair(String code, String controllerName, String controllerId)
            throws Exception {
        String given = code == null ? "" : code.trim();
        String expected = store.pairCode();
        boolean ok = MessageDigest.isEqual(
                given.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            int fails = pairFailures.incrementAndGet();
            if (fails >= 5) {
                long delay = Math.min(2000L, (fails - 4) * 500L);
                try { Thread.sleep(delay); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            Log.w(TAG, "RemoteCore pair failed, consecutive=" + fails);
            return error("配对码错误");
        }
        pairFailures.set(0);
        String token = store.addController(controllerName, controllerId);
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("token", token);
        o.put("executorName", store.executorName());
        o.put("executorId", store.executorId());
        return o;
    }

    /** token 鉴权（云端 controller auth 与局域网 X-Token 共用配对表）。 */
    public boolean auth(String token) {
        boolean ok = store.validController(token);
        if (ok) store.touchController(token);
        return ok;
    }

    /** {ok,executorName,executorId,devices:[...]}，含空调当前状态。 */
    public JSONObject devices() throws Exception {
        DeviceStore deviceStore = DeviceStore.get(ctx);
        List<DeviceStore.Device> copy;
        synchronized (deviceStore) {
            copy = new ArrayList<>(deviceStore.devices);
        }
        JSONArray arr = new JSONArray();
        for (DeviceStore.Device dev : copy) {
            JSONObject o = new JSONObject();
            o.put("id", dev.id);
            o.put("name", dev.name == null ? "" : dev.name);
            o.put("deviceType", dev.deviceType);
            o.put("typeName", typeName(dev.deviceType));
            o.put("brandId", dev.brandId);
            o.put("brandName", dev.brandName == null ? "" : dev.brandName);
            o.put("modelId", dev.modelId == null ? "" : dev.modelId);
            boolean isAc = isAc(dev);
            o.put("isAc", isAc);
            JSONObject acState = isAc ? acStateJson(dev) : null;
            o.put("acState", acState == null ? JSONObject.NULL : acState);
            arr.put(o);
        }
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("executorName", store.executorName());
        o.put("executorId", store.executorId());
        o.put("devices", arr);
        return o;
    }

    /**
     * 发码：params 含 deviceId/action/functionId。业务失败返回 {ok:false,message,acState:null}
     * （不抛异常，两通道统一查 ok）；成功回 {ok:true,message:已发送,acState}。
     * source 写入执行日志来源（局域网「远程」/ 云端「远程·云端」）。
     */
    public JSONObject command(JSONObject params, String source) throws Exception {
        if (params == null) return error("请求格式错误");
        String deviceId = params.optString("deviceId", "").trim();
        JSONObject action = params.optJSONObject("action");
        if (deviceId.isEmpty() || action == null) {
            return error("缺少 deviceId 或 action");
        }
        JSONObject json = new JSONObject();
        json.put("deviceId", deviceId);
        json.put("action", action);
        json.put("functionId", params.optInt("functionId", 1));
        json.put("source", source == null ? "远程" : source);
        try {
            IrTxService.runAction(ctx, json.toString());
        } catch (Throwable t) {
            String msg = t.getMessage();
            JSONObject o = error(msg == null || msg.isEmpty() ? "发送失败" : msg);
            o.put("acState", JSONObject.NULL);
            o.put("executorId", store.executorId());
            return o;
        }
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("message", "已发送");
        o.put("executorId", store.executorId());
        DeviceStore.Device dev = DeviceStore.get(ctx).find(deviceId);
        JSONObject acState = dev != null && isAc(dev) ? acStateJson(dev) : null;
        o.put("acState", acState == null ? JSONObject.NULL : acState);
        return o;
    }

    /** {ok,executorName,executorId,schedules:[...]}，只读。 */
    public JSONObject schedules() throws Exception {
        ScheduleStore scheduleStore = ScheduleStore.get(ctx);
        List<Rule> copy;
        synchronized (scheduleStore) {
            copy = new ArrayList<>(scheduleStore.rules);
        }
        JSONArray arr = new JSONArray();
        for (Rule r : copy) {
            JSONObject o = r.toJson();
            DeviceStore.Device dev = DeviceStore.get(ctx).find(r.deviceId);
            o.put("deviceName", dev != null && dev.name != null ? dev.name : "");
            arr.put(o);
        }
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("executorName", store.executorName());
        o.put("executorId", store.executorId());
        o.put("schedules", arr);
        return o;
    }

    /**
     * 云端 request 分发：method=devices|command|schedules|ping，语义与一期 HTTP 一致。
     * 返回 data 本体（含 ok 字段）；未知 method 返回 {ok:false,message}。
     */
    public JSONObject dispatch(String method, JSONObject params, String source)
            throws Exception {
        if ("devices".equals(method)) return devices();
        if ("command".equals(method)) return command(params, source);
        if ("schedules".equals(method)) return schedules();
        if ("ping".equals(method)) return pingJson();
        return error("未知指令：" + method);
    }

    // ---------------- 空调状态 ----------------

    /** deviceType==3 且能加载出 AcConfiguration 才算空调状态型；结果按 deviceId 缓存。 */
    private boolean isAc(DeviceStore.Device dev) {
        if (dev == null || dev.deviceType != 3) return false;
        Boolean cached = acCache.get(dev.id);
        if (cached != null) return cached;
        synchronized (acLoadLock) {
            cached = acCache.get(dev.id);
            if (cached != null) return cached;
            boolean result = false;
            try {
                RemoteDefinition remote = CatalogLoader.load(ctx, dev);
                AcConfiguration cfg = remote.getAcConfiguration();
                if (cfg != null) {
                    acConfigCache.put(dev.id, cfg);
                    result = true;
                }
            } catch (Throwable t) {
                Log.w(TAG, "RemoteCore isAc load " + dev.id + " " + t);
            }
            acCache.put(dev.id, result);
            return result;
        }
    }

    private JSONObject acStateJson(DeviceStore.Device dev) {
        try {
            AcConfiguration cfg = acConfigCache.get(dev.id);
            if (cfg == null) return null;
            AcState st = StateStore.get(ctx).load(dev.id, cfg);
            JSONObject o = new JSONObject();
            o.put("power", st.getPower());
            o.put("mode", st.getMode());
            o.put("temp", st.getTemperature());
            o.put("fan", st.getFanSpeed());
            o.put("wind", st.getWindDirection());
            JSONObject extras = new JSONObject();
            for (Map.Entry<Integer, Integer> en : st.getExtraStates().entrySet()) {
                extras.put(String.valueOf(en.getKey()), en.getValue());
            }
            o.put("extras", extras);
            return o;
        } catch (Throwable t) {
            Log.w(TAG, "RemoteCore acState " + dev.id + " " + t);
            return null;
        }
    }

    private String versionName() {
        try {
            String v = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String typeName(int t) {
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
}
