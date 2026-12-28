package com.cherwin.miremotecontrol.Standalone.data;

import org.json.JSONObject;

/** 独立版排程规则：kind 0=时间点，1=时间段（end<=start 跨午夜）。 */
public class Rule {
    public static final int KIND_POINT = 0;
    public static final int KIND_WINDOW = 1;

    public String id;
    public String deviceId;
    public boolean enabled = true;
    public int kind = KIND_POINT;
    public int atMin;
    public ActionSpec action;
    public int startMin, endMin;
    public ActionSpec startAction, endAction;
    public int days = 127;
    public int repeatType = 0; // 0 每周, 1 仅一次
    public String onceDate;
    public String startDate, endDate;
    public boolean skipNext;
    public long updatedAt;

    public JSONObject toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("deviceId", deviceId);
            o.put("enabled", enabled);
            o.put("kind", kind);
            o.put("atMin", atMin);
            if (action != null) o.put("action", action.toJson());
            o.put("startMin", startMin);
            o.put("endMin", endMin);
            if (startAction != null) o.put("startAction", startAction.toJson());
            if (endAction != null) o.put("endAction", endAction.toJson());
            o.put("days", days);
            o.put("repeatType", repeatType);
            if (onceDate != null) o.put("onceDate", onceDate);
            if (startDate != null) o.put("startDate", startDate);
            if (endDate != null) o.put("endDate", endDate);
            o.put("skipNext", skipNext);
            o.put("updatedAt", updatedAt);
            return o;
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    public static Rule fromJson(JSONObject o) {
        Rule r = new Rule();
        r.id = o.optString("id", "");
        r.deviceId = o.optString("deviceId", "");
        r.enabled = o.optBoolean("enabled", true);
        r.kind = o.optInt("kind", KIND_POINT);
        r.atMin = o.optInt("atMin", 0);
        if (o.has("action")) r.action = ActionSpec.fromJson(o.optJSONObject("action"));
        r.startMin = o.optInt("startMin", 0);
        r.endMin = o.optInt("endMin", 0);
        if (o.has("startAction")) r.startAction = ActionSpec.fromJson(o.optJSONObject("startAction"));
        if (o.has("endAction")) r.endAction = ActionSpec.fromJson(o.optJSONObject("endAction"));
        r.days = o.optInt("days", 127);
        r.repeatType = o.optInt("repeatType", 0);
        r.onceDate = o.has("onceDate") && !o.isNull("onceDate") ? o.optString("onceDate", null) : null;
        r.startDate = o.has("startDate") && !o.isNull("startDate") ? o.optString("startDate", null) : null;
        r.endDate = o.has("endDate") && !o.isNull("endDate") ? o.optString("endDate", null) : null;
        r.skipNext = o.optBoolean("skipNext", false);
        r.updatedAt = o.optLong("updatedAt", 0L);
        return r;
    }
}
