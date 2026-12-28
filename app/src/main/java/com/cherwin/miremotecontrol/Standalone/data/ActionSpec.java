package com.cherwin.miremotecontrol.Standalone.data;

import org.json.JSONObject;

/** 排程动作：0=空调完整状态，1=开机保持当前设置，2=固定码按键。 */
public class ActionSpec {
    public static final int AC_STATE = 0;
    public static final int AC_KEEP_ON = 1;
    public static final int FIXED_KEY = 2;

    public int kind = AC_STATE;
    public int power = 0, mode = 0, temp = 26, fan = 0, wind = 0;
    public JSONObject extras = new JSONObject();
    public String keyName = "";

    public JSONObject toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("kind", kind);
            if (kind == FIXED_KEY) {
                o.put("keyName", keyName == null ? "" : keyName);
            } else if (kind == AC_STATE) {
                o.put("power", power);
                o.put("mode", mode);
                o.put("temp", temp);
                o.put("fan", fan);
                o.put("wind", wind);
                o.put("extras", extras == null ? new JSONObject() : extras);
            }
            return o;
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    public static ActionSpec fromJson(JSONObject o) {
        ActionSpec a = new ActionSpec();
        if (o == null) return a;
        a.kind = o.optInt("kind", AC_STATE);
        a.keyName = o.optString("keyName", "");
        a.power = o.optInt("power", 0);
        a.mode = o.optInt("mode", 0);
        a.temp = o.optInt("temp", 26);
        a.fan = o.optInt("fan", 0);
        a.wind = o.optInt("wind", 0);
        JSONObject ex = o.optJSONObject("extras");
        a.extras = ex == null ? new JSONObject() : ex;
        return a;
    }
}
