package com.cherwin.miremotecontrol.Standalone.sched;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.cherwin.miremotecontrol.Standalone.data.RunLog;

/** 开机/改时间/时区/更新后重排（directBootAware）。 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(final Context context, final Intent intent) {
        final Context ctx = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                AlarmScheduler.scheduleNext(ctx);
                RunLog.add(ctx, "系统事件触发重排定时：" + (intent != null && intent.getAction() != null ? intent.getAction() : "") , false);
            }
        }, "StandaloneBoot").start();
    }
}
