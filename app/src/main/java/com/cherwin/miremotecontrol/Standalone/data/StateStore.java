package com.cherwin.miremotecontrol.Standalone.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.cherwin.miremotecontrol.Standalone.core.AcConfiguration;
import com.cherwin.miremotecontrol.Standalone.core.AcState;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** 每台空调的当前 AcState 持久化（device-protected SharedPreferences）。 */
public final class StateStore {
    private static StateStore INSTANCE;
    private final SharedPreferences sp;

    private StateStore(Context app) {
        Context c = app;
        try { c = app.createDeviceProtectedStorageContext(); } catch (Throwable ignored) {}
        sp = c.getSharedPreferences("ac_state", Context.MODE_PRIVATE);
    }

    public static synchronized StateStore get(Context c) {
        if (INSTANCE == null) INSTANCE = new StateStore(c.getApplicationContext());
        return INSTANCE;
    }

    public synchronized AcState load(String deviceId, AcConfiguration config) {
        try {
            String s = sp.getString(deviceId, null);
            if (s != null) {
                JSONObject o = new JSONObject(s);
                Map<Integer, Integer> extras = new LinkedHashMap<>();
                JSONObject e = o.optJSONObject("extras");
                if (e != null) {
                    java.util.Iterator<String> it = e.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        try { extras.put(Integer.parseInt(k), e.optInt(k, 0)); } catch (Throwable ignored) {}
                    }
                }
                return new AcState(o.optInt("power", 1), o.optInt("mode", 0),
                        o.optInt("temp", 26), o.optInt("fan", 0), o.optInt("wind", 0), extras);
            }
        } catch (Throwable ignored) {}
        return config.createInitialState();
    }

    public synchronized void save(String deviceId, AcState st) {
        try {
            JSONObject o = new JSONObject();
            o.put("power", st.getPower());
            o.put("mode", st.getMode());
            o.put("temp", st.getTemperature());
            o.put("fan", st.getFanSpeed());
            o.put("wind", st.getWindDirection());
            JSONObject ex = new JSONObject();
            for (Map.Entry<Integer, Integer> en : st.getExtraStates().entrySet()) {
                ex.put(String.valueOf(en.getKey()), en.getValue());
            }
            o.put("extras", ex);
            sp.edit().putString(deviceId, o.toString()).apply();
        } catch (Throwable ignored) {}
    }
}
