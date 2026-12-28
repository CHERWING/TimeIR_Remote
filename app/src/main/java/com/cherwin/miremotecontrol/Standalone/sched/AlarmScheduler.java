package com.cherwin.miremotecontrol.Standalone.sched;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import com.cherwin.miremotecontrol.Standalone.data.Rule;
import com.cherwin.miremotecontrol.Standalone.data.ScheduleStore;
import com.cherwin.miremotecontrol.Standalone.ui.MainActivity;

/** 单主闹钟链。 */
public final class AlarmScheduler {
    public static final String ACTION_MASTER = "com.cherwin.miremotecontrol.Standalone.ACTION_MASTER_ALARM";
    private static final int REQ_MASTER = 3001, REQ_SHOW = 3002;

    private AlarmScheduler() {}

    /** 是否有权使用精确闹钟（锁屏/Doze 准点执行的关键）。 */
    public static boolean canExact(Context c) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                AlarmManager am = (AlarmManager) c.getApplicationContext()
                        .getSystemService(Context.ALARM_SERVICE);
                return am != null && am.canScheduleExactAlarms();
            }
        } catch (Throwable ignored) {}
        return true;
    }

    public static synchronized void scheduleNext(Context context) {
        scheduleNextFrom(context, System.currentTimeMillis());
    }

    public static synchronized void scheduleNextFrom(Context context, long from) {
        Context ctx = context.getApplicationContext();
        ScheduleStore store = ScheduleStore.get(ctx);
        long best = -1L;
        for (Rule r : store.rules) {
            if (!r.enabled) continue;
            long t = Occurrences.next(r, from);
            if (t > 0 && (best < 0 || t < best)) best = t;
        }
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent alarm = new Intent(ctx, AlarmReceiver.class).setAction(ACTION_MASTER);
        PendingIntent op = PendingIntent.getBroadcast(ctx, REQ_MASTER, alarm,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (best < 0) { am.cancel(op); return; }
        Intent show = new Intent(ctx, MainActivity.class);
        PendingIntent showPi = PendingIntent.getActivity(ctx, REQ_SHOW, show,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(best, showPi), op);
            android.util.Log.i("Standalone", "alarm scheduled at " + best + " exact=" + canExact(ctx));
        } catch (Throwable t) {
            android.util.Log.w("Standalone", "setAlarmClock failed: " + t);
            try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, best, op); } catch (Throwable ignored) {}
        }
    }
}
