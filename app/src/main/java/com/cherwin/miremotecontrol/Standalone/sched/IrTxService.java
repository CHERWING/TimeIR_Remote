package com.cherwin.miremotecontrol.Standalone.sched;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.ConsumerIrManager;
import android.os.IBinder;
import android.util.Log;

import com.cherwin.miremotecontrol.Standalone.core.AcConfiguration;
import com.cherwin.miremotecontrol.Standalone.core.AcState;
import com.cherwin.miremotecontrol.Standalone.core.FixedIrDecoder;
import com.cherwin.miremotecontrol.Standalone.core.KkAcLuaEncoder;
import com.cherwin.miremotecontrol.Standalone.core.RemoteCommand;
import com.cherwin.miremotecontrol.Standalone.core.RemoteDefinition;
import com.cherwin.miremotecontrol.Standalone.data.ActionSpec;
import com.cherwin.miremotecontrol.Standalone.data.CatalogLoader;
import com.cherwin.miremotecontrol.Standalone.data.RunLog;
import com.cherwin.miremotecontrol.Standalone.data.DeviceStore;
import com.cherwin.miremotecontrol.Standalone.data.StateStore;

import org.json.JSONObject;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** FGS specialUse：执行到期动作（AC Lua/固定码）。 */
public class IrTxService extends Service {
    private static final String TAG = "Standalone";
    private static final String CH = "ir_sched";
    private static final int NOTIF_ID = 3001;
    /** 固定码正/反码轮换状态：key=deviceId+keyName，true 表示下次发反码（定时与远程共用）。 */
    private static final Map<String, Boolean> REVERSE_NEXT = new ConcurrentHashMap<>();
    private final ExecutorService exec = Executors.newSingleThreadExecutor();

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(CH, "红外定时执行", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Notification.Builder b = new Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("时控红外遥控")
                .setContentText("正在执行定时红外任务…")
                .setOngoing(true);
        startForeground(NOTIF_ID, b.build());
        final String[] actions = intent != null ? intent.getStringArrayExtra("actions") : null;
        if (actions == null || actions.length == 0) { stopSelf(); return START_NOT_STICKY; }
        final String[] copy = actions.clone();
        exec.execute(new Runnable() {
            @Override public void run() {
                try {
                    for (String a : copy) {
                        try { runAction(IrTxService.this, a); } catch (Throwable t) { Log.w(TAG, "runAction " + t); }
                    }
                } finally {
                    stopSelf();
                }
            }
        });
        return START_NOT_STICKY;
    }

    public static void runAction(Context ctx, String actionJson) throws Exception {
        JSONObject o = new JSONObject(actionJson);
        String deviceId = o.optString("deviceId", "");
        int functionId = o.optInt("functionId", 1);
        String source = o.optString("source", "定时").trim();
        if (source.isEmpty()) source = "定时";
        ActionSpec a = ActionSpec.fromJson(o.optJSONObject("action"));
        DeviceStore.Device dev = DeviceStore.get(ctx).find(deviceId);
        if (dev == null) throw new IllegalStateException("设备不存在 " + deviceId);
        String devName = dev.name;
        RemoteDefinition remote = CatalogLoader.load(ctx, dev);
        ConsumerIrManager ir = (ConsumerIrManager) ctx.getSystemService(Context.CONSUMER_IR_SERVICE);
        if (ir == null || !ir.hasIrEmitter()) throw new IllegalStateException("没有红外发射器");
        AcConfiguration cfg = remote.getAcConfiguration();
        if (cfg != null) {
            AcState st;
            if (a.kind == ActionSpec.AC_KEEP_ON) {
                st = StateStore.get(ctx).load(deviceId, cfg).withPower(0);
            } else if (a.kind == ActionSpec.AC_STATE) {
                Map<Integer, Integer> extras = new LinkedHashMap<>();
                if (a.extras != null) {
                    Iterator<String> it = a.extras.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        try { extras.put(Integer.parseInt(k), a.extras.optInt(k, 0)); } catch (Throwable ignored) {}
                    }
                }
                st = new AcState(a.power, a.mode, a.temp, a.fan, a.wind, extras);
            } else {
                throw new IllegalStateException("动作与设备类型不匹配");
            }
            AcState norm = cfg.normalizeState(st, functionId);
            int[] pattern = KkAcLuaEncoder.encode(cfg, norm, functionId);
            ir.transmit(remote.getFrequency(), pattern);
            StateStore.get(ctx).save(deviceId, norm);
            Log.i(TAG, "AC action sent device=" + dev.name);
            RunLog.add(ctx, source + "执行：" + devName + " → " + acDesc(norm), false);
        } else if (a.kind == ActionSpec.FIXED_KEY) {
            RemoteCommand target = null;
            for (RemoteCommand cmd : remote.getCommands()) {
                if (cmd.getKey() != null && cmd.getKey().equals(a.keyName)) { target = cmd; break; }
            }
            if (target == null) throw new IllegalStateException("找不到按键 " + a.keyName);
            String code = target.getForwardCode();
            if (target.hasReverseCode()) {
                String key = deviceId + "\n" + a.keyName;
                boolean rev = Boolean.TRUE.equals(REVERSE_NEXT.get(key));
                if (rev) code = target.getReverseCode();
                REVERSE_NEXT.put(key, !rev);
            }
            int[] pattern = FixedIrDecoder.decode(code);
            if (pattern == null || pattern.length == 0) throw new IllegalStateException("码解码失败");
            ir.transmit(remote.getFrequency(), pattern);
            Log.i(TAG, "fixed key sent device=" + dev.name + " key=" + a.keyName);
            RunLog.add(ctx, source + "执行：" + devName + " → 按键 " + a.keyName, false);
        } else {
            throw new IllegalStateException("动作与设备类型不匹配");
        }
    }

    private static String acDesc(AcState st) {
        String mode;
        switch (st.getMode()) {
            case 0: mode = "制冷"; break;
            case 1: mode = "制热"; break;
            case 2: mode = "自动"; break;
            case 3: mode = "送风"; break;
            case 4: mode = "除湿"; break;
            default: mode = "模式" + st.getMode();
        }
        if (st.getPower() == 1) return "关机";
        StringBuilder sb = new StringBuilder("开机 ").append(mode);
        if (st.getTemperature() > 0) sb.append(" ").append(st.getTemperature()).append("℃");
        if (st.getFanSpeed() > 0) sb.append(" 风速").append(st.getFanSpeed());
        return sb.toString();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        exec.shutdownNow();
        super.onDestroy();
    }
}
