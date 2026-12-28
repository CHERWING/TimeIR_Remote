package com.cherwin.miremotecontrol.Standalone.sched;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;

import com.cherwin.miremotecontrol.Standalone.data.ActionSpec;
import com.cherwin.miremotecontrol.Standalone.data.Rule;
import com.cherwin.miremotecontrol.Standalone.data.RunLog;
import com.cherwin.miremotecontrol.Standalone.data.ScheduleStore;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 到点：收集到期动作 → 先重排 → 起 FGS 执行。 */
public class AlarmReceiver extends BroadcastReceiver {
    private static final String TAG = "Standalone";
    public static final String ACTION_RUN = "com.cherwin.miremotecontrol.Standalone.ACTION_RUN";

    @Override public void onReceive(final Context context, Intent intent) {
        final Context ctx = context.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override public void run() {
                PowerManager.WakeLock wl = null;
                try {
                    try {
                        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                        if (pm != null) {
                            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Standalone:alarm");
                            wl.acquire(15000L);
                        }
                    } catch (Throwable ignored) {}
                    ScheduleStore store = ScheduleStore.get(ctx);
                    long now = System.currentTimeMillis();
                    long lo = now - 120_000L, hi = now + 3_000L;
                    List<String> actions = new ArrayList<>();
                    synchronized (store) {
                        for (Rule r : store.rules) {
                            if (!r.enabled) continue;
                            List<Occurrences.Occ> list = Occurrences.upcoming(r, lo, hi);
                            if (list.isEmpty()) continue;
                            if (r.skipNext) {
                                r.skipNext = false;
                                list.remove(0);
                            }
                            for (Occurrences.Occ o : list) {
                                ActionSpec a = (r.kind == Rule.KIND_WINDOW)
                                        ? (o.which == 0 ? r.startAction : r.endAction)
                                        : r.action;
                                if (a == null) continue;
                                JSONObject x = new JSONObject();
                                x.put("deviceId", r.deviceId);
                                x.put("action", a.toJson());
                                actions.add(x.toString());
                            }
                        }
                        store.save();
                    }
                    AlarmScheduler.scheduleNextFrom(ctx, hi);
                    if (!actions.isEmpty()) {
                        Log.i(TAG, "alarm fired actions=" + actions.size());
                        RunLog.add(ctx, "闹钟触发：" + actions.size() + " 个动作"
                                + (Build.VERSION.SDK_INT >= 31 && !AlarmScheduler.canExact(ctx) ? "（精确闹钟未授权，可能延迟）" : ""), false);
                        for (String a : actions) {
                            try { IrTxService.runAction(ctx, a); }
                            catch (Throwable t) {
                                Log.w(TAG, "runAction " + t);
                                String dev = a;
                                try {
                                    JSONObject o = new JSONObject(a);
                                    String id = o.optString("deviceId", "");
                                    com.cherwin.miremotecontrol.Standalone.data.DeviceStore.Device d =
                                            com.cherwin.miremotecontrol.Standalone.data.DeviceStore.get(ctx).find(id);
                                    if (d != null) dev = d.name;
                                } catch (Throwable ignored) {}
                                RunLog.add(ctx, "定时执行失败：" + dev + " → " + t.getMessage(), true);
                            }
                        }
                    } else {
                        Log.i(TAG, "alarm fired no due action");
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "AlarmReceiver " + t);
                    RunLog.add(ctx, "定时调度异常：" + t, true);
                } finally {
                    try { if (wl != null && wl.isHeld()) wl.release(); } catch (Throwable ignored) {}
                    try { pr.finish(); } catch (Throwable ignored) {}
                }
            }
        }, "StandaloneAlarm").start();
    }
}
