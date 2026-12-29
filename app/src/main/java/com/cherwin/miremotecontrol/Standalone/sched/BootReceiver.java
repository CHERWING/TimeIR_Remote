package com.cherwin.miremotecontrol.Standalone.sched;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import com.cherwin.miremotecontrol.Standalone.data.RunLog;
import com.cherwin.miremotecontrol.Standalone.remote.RemoteService;
import com.cherwin.miremotecontrol.Standalone.remote.RemoteStore;

/** 开机/改时间/时区/更新后重排（directBootAware）；远程执行端开着时一并恢复。 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(final Context context, final Intent intent) {
        final Context ctx = context.getApplicationContext();
        String action = intent != null ? intent.getAction() : null;
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            try {
                if (RemoteStore.get(ctx).isExecutorEnabled()) {
                    RemoteService.start(ctx);
                }
            } catch (Throwable t) {
                // FGS 后台启动限制等异常吞掉记日志，用户打开应用/页面开关可手动恢复。
                Log.w("Standalone", "BootReceiver remote start " + t);
                RunLog.add(ctx, "远程服务开机恢复失败：" + t.getMessage(), true);
            }
        }
        new Thread(new Runnable() {
            @Override public void run() {
                AlarmScheduler.scheduleNext(ctx);
                RunLog.add(ctx, "系统事件触发重排定时：" + (intent != null && intent.getAction() != null ? intent.getAction() : "") , false);
            }
        }, "StandaloneBoot").start();
    }
}
