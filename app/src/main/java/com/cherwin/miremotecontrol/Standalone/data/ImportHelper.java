package com.cherwin.miremotecontrol.Standalone.data;

import android.content.Context;

import com.cherwin.miremotecontrol.Standalone.core.AcConfiguration;
import com.cherwin.miremotecontrol.Standalone.core.AcModeDefinition;
import com.cherwin.miremotecontrol.Standalone.core.AcState;
import com.cherwin.miremotecontrol.Standalone.core.BrandDefinition;
import com.cherwin.miremotecontrol.Standalone.core.DeviceDefinition;
import com.cherwin.miremotecontrol.Standalone.core.RemoteCatalog;
import com.cherwin.miremotecontrol.Standalone.core.RemoteDefinition;
import com.cherwin.miremotecontrol.Standalone.core.RemoteSummary;
import com.cherwin.miremotecontrol.Standalone.sched.AlarmScheduler;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/** 导入「小米万能遥控增强」seagull.ir.export v1：按型号匹配目录并导入设备 + 空调排程。 */
public final class ImportHelper {
    private ImportHelper() {}

    public static String importModuleJson(Context ctx, JSONObject root) throws Exception {
        if (!"seagull.ir.export".equals(root.optString("format"))) {
            throw new IllegalArgumentException("format 不是 seagull.ir.export");
        }
        RemoteCatalog catalog = new RemoteCatalog(ctx.getApplicationContext());
        DeviceStore ds = DeviceStore.get(ctx);
        ScheduleStore ss = ScheduleStore.get(ctx);
        int devOk = 0, ruleOk = 0, skipped = 0;

        JSONArray devs = root.optJSONArray("devices");
        if (devs != null) for (int di = 0; di < devs.length(); di++) {
            JSONObject d = devs.optJSONObject(di);
            if (d == null) { skipped++; continue; }
            String name = d.optString("name", "导入设备");
            String matchId = d.optString("matchId", "");
            int dType = d.optInt("deviceType", -1);
            if (dType < 0 && matchId.startsWith("kk_")) {
                try { dType = Integer.parseInt(matchId.split("_")[1]); } catch (Throwable ignored) {}
            }
            int brandId = d.optInt("brandId", -1);
            String brandName = d.optString("brandName", "");
            String modelId = d.optString("modelId", "");
            String suffix = matchId.contains("_") ? matchId.substring(matchId.lastIndexOf('_') + 1) : "";
            if (dType < 0 || brandId < 0 || (modelId.isEmpty() && matchId.isEmpty())) { skipped++; continue; }

            DeviceDefinition dd = null;
            for (DeviceDefinition x : catalog.loadDevices()) if (x.getDeviceId() == dType) { dd = x; break; }
            if (dd == null) { skipped++; continue; }
            BrandDefinition bd = null;
            for (BrandDefinition b : catalog.loadBrands(dd)) {
                if (b.getBrandId() == brandId) { bd = b; break; }
            }
            if (bd == null && !brandName.isEmpty()) {
                for (BrandDefinition b : catalog.loadBrands(dd)) {
                    if (brandName.equals(b.getName())) { bd = b; break; }
                }
            }
            if (bd == null) { skipped++; continue; }
            RemoteSummary sum = null;
            String[] cands = {modelId, matchId, suffix};
            for (RemoteSummary s : catalog.loadRemotes(dd, bd)) {
                for (String c : cands) {
                    if (c != null && !c.isEmpty() && c.equals(s.getModelId())) { sum = s; modelId = c; break; }
                }
                if (sum != null) break;
            }
            if (sum == null) { skipped++; continue; }
            RemoteDefinition remote;
            try { remote = catalog.loadRemote(dd, sum); } catch (Throwable t) { skipped++; continue; }
            AcConfiguration acConfig = remote.getAcConfiguration();

            DeviceStore.Device nd = ds.add(name, dType, bd.getBrandId(), bd.getName(), modelId);
            devOk++;

            if (acConfig == null) { skipped += d.optJSONArray("rules") == null ? 0 : d.optJSONArray("rules").length(); continue; }
            AcState base = acConfig.createInitialState();

            Map<String, String> macroNames = new HashMap<>();
            JSONArray macros = d.optJSONArray("macros");
            if (macros != null) for (int i = 0; i < macros.length(); i++) {
                JSONObject m = macros.optJSONObject(i);
                if (m != null) macroNames.put(m.optString("id", ""), m.optString("name", ""));
            }

            JSONArray rules = d.optJSONArray("rules");
            if (rules != null) for (int i = 0; i < rules.length(); i++) {
                JSONObject ro = rules.optJSONObject(i);
                if (ro == null) { skipped++; continue; }
                Rule r = new Rule();
                r.deviceId = nd.id;
                r.enabled = ro.optBoolean("enabled", true);
                r.kind = "WINDOW".equalsIgnoreCase(ro.optString("kind", "POINT")) ? Rule.KIND_WINDOW : Rule.KIND_POINT;
                r.atMin = ro.optInt("atMin", 0);
                r.startMin = ro.optInt("startMin", 0);
                r.endMin = ro.optInt("endMin", 0);
                r.days = ro.optInt("days", 127);
                r.repeatType = ro.optInt("repeatType", 0);
                r.onceDate = ro.has("onceDate") && !ro.isNull("onceDate") ? ro.optString("onceDate", null) : null;
                r.startDate = ro.has("startDate") && !ro.isNull("startDate") ? ro.optString("startDate", null) : null;
                r.endDate = ro.has("endDate") && !ro.isNull("endDate") ? ro.optString("endDate", null) : null;
                r.skipNext = ro.optBoolean("skipNext", false);

                if (r.kind == Rule.KIND_WINDOW) {
                    r.startAction = actionFromMacro(macroNames.get(ro.optString("startMacroId", "")), acConfig, base);
                    r.endAction = actionFromMacro(macroNames.get(ro.optString("endMacroId", "")), acConfig, base);
                    if (r.startAction == null || r.endAction == null) { skipped++; continue; }
                } else {
                    r.action = actionFromMacro(macroNames.get(ro.optString("macroId", "")), acConfig, base);
                    if (r.action == null) { skipped++; continue; }
                }
                ss.add(r);
                ruleOk++;
            }
        }
        AlarmScheduler.scheduleNext(ctx);
        return "导入完成：设备 +" + devOk + " · 空调排程 +" + ruleOk + " · 跳过 " + skipped;
    }

    /** 把增强模块的宏名映射为独立版动作（空调）。 */
    private static ActionSpec actionFromMacro(String name, AcConfiguration config, AcState base) {
        if (name == null || name.isEmpty()) return null;
        ActionSpec a = new ActionSpec();
        if ("关机".equals(name)) {
            a.kind = ActionSpec.AC_STATE;
            a.power = 1;
            fillFromState(a, base);
            return a;
        }
        if ("开机".equals(name)) {
            a.kind = ActionSpec.AC_KEEP_ON;
            return a;
        }
        if (name.startsWith("开|")) {
            String[] p = name.split("\\|");
            if (p.length >= 4) {
                try {
                    int mode = Integer.parseInt(p[1]);
                    int temp = Integer.parseInt(p[2]);
                    int wind = Integer.parseInt(p[3]);
                    AcModeDefinition md = config.mode(mode);
                    a.kind = ActionSpec.AC_STATE;
                    a.power = 0;
                    a.mode = md.getValue();
                    a.temp = temp;
                    a.fan = md.getFanSpeeds().contains(wind) ? wind : -1;
                    a.wind = base.getWindDirection();
                    fillFromState(a, base);
                    return a;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static void fillFromState(ActionSpec a, AcState st) {
        a.mode = st.getMode();
        a.temp = st.getTemperature();
        a.fan = st.getFanSpeed();
        a.wind = st.getWindDirection();
        try {
            JSONObject ex = new JSONObject();
            for (Map.Entry<Integer, Integer> en : st.getExtraStates().entrySet()) {
                ex.put(String.valueOf(en.getKey()), en.getValue());
            }
            a.extras = ex;
        } catch (Throwable ignored) {}
    }
}
