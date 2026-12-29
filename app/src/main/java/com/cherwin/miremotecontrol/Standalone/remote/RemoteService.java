package com.cherwin.miremotecontrol.Standalone.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import com.cherwin.miremotecontrol.Standalone.data.RunLog;

/**
 * 远程执行端前台服务（connectedDevice 类型）：持有局域网 RemoteServer 并通过
 * NSD（_timeir._tcp）广播供控制端自动发现，同时维持 CloudExecutor 云端 WS
 * 长连接（主备双连）。START_STICKY，被杀后系统重启恢复；
 * 开机恢复由 BootReceiver 按 RemoteStore.isExecutorEnabled 触发。
 */
public class RemoteService extends Service {
    private static final String TAG = "Standalone";
    private static final String CH = "remote_service";
    private static final int NOTIF_ID = 3002;
    public static final String ACTION_STOP =
            "com.cherwin.miremotecontrol.Standalone.remote.ACTION_STOP";
    private static final String NSD_TYPE = "_timeir._tcp";

    private static volatile boolean running;
    private static volatile CloudExecutor cloud;

    private RemoteServer server;
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener nsdListener;

    /** 开启执行端：先落盘开关（开机恢复依据），再启动前台服务。后台启动被系统拒绝时抛异常给调用方。 */
    public static void start(Context context) {
        Context ctx = context.getApplicationContext();
        RemoteStore.get(ctx).setExecutorEnabled(true);
        Intent intent = new Intent(ctx, RemoteService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent);
        else ctx.startService(intent);
    }

    /** 关闭执行端：落盘开关并停服务。服务未运行时也安全（幂等）。 */
    public static void stop(Context context) {
        Context ctx = context.getApplicationContext();
        RemoteStore.get(ctx).setExecutorEnabled(false);
        try { ctx.stopService(new Intent(ctx, RemoteService.class)); }
        catch (Throwable t) { Log.w(TAG, "RemoteService stop " + t); }
    }

    public static boolean isRunning() { return running; }

    /** 云端通道聚合状态文案（任一中继已连接即已连接），供远程页展示。 */
    public static String cloudStateText() {
        return running ? CloudExecutor.stateText() : "未连接";
    }

    /** 主中继连接状态文案，供远程页主备状态展示。 */
    public static String cloudPrimaryStateText() {
        return running ? CloudExecutor.primaryStateText() : "未连接";
    }

    /** 备中继连接状态文案（未配置备地址为「未配置」），供远程页展示。 */
    public static String cloudBackupStateText() {
        return running ? CloudExecutor.backupStateText() : "未连接";
    }

    /** 高级设置改了中继地址后调用：服务运行中则云端连接按新地址重连。 */
    public static void refreshCloud() {
        CloudExecutor c = cloud;
        if (running && c != null) c.restart();
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CH, "远程服务", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            handleStop();
            return START_NOT_STICKY;
        }
        // 系统粘性重启（intent 为空）但开关已被关掉：不要自己复活。
        if (intent == null && !RemoteStore.get(this).isExecutorEnabled()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIF_ID, notification);
        }

        if (server == null) server = new RemoteServer(this);
        try {
            server.start();
        } catch (Throwable t) {
            // 端口被占等：关掉开关保持状态一致，避免开机反复重试。
            Log.w(TAG, "RemoteService server start " + t);
            RunLog.add(this, "远程服务启动失败：" + t.getMessage(), true);
            RemoteStore.get(this).setExecutorEnabled(false);
            running = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;
        registerNsd();
        if (cloud == null) cloud = new CloudExecutor(this);
        cloud.start();
        return START_STICKY;
    }

    private Notification buildNotification() {
        String ip = RemoteServer.localIp();
        String text = ip.isEmpty()
                ? "远程服务运行中 · 未获取到局域网 IP"
                : "远程服务运行中 · " + ip + ":" + RemoteServer.PORT;

        // 用 setClassName 字符串引用，避免与并行开发的页面产生编译依赖。
        Intent open = new Intent();
        open.setClassName(getPackageName(), getPackageName() + ".ui.RemoteHubActivity");
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stop = new Intent(this, RemoteService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopIntent = PendingIntent.getService(
                this, 2, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("时控红外遥控")
                .setContentText(text)
                .setContentIntent(contentIntent)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "停止", stopIntent).build())
                .setOngoing(true)
                .build();
    }

    private void registerNsd() {
        if (nsdListener != null) return;
        try {
            nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null) return;
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("TimeIR-" + RemoteStore.get(this).executorName());
            info.setServiceType(NSD_TYPE);
            info.setPort(RemoteServer.PORT);
            nsdListener = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo serviceInfo) {
                    Log.i(TAG, "RemoteService NSD registered " + serviceInfo.getServiceName());
                }
                @Override public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                    Log.w(TAG, "RemoteService NSD register failed " + errorCode);
                }
                @Override public void onServiceUnregistered(NsdServiceInfo serviceInfo) {
                    Log.i(TAG, "RemoteService NSD unregistered");
                }
                @Override public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                    Log.w(TAG, "RemoteService NSD unregister failed " + errorCode);
                }
            };
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Throwable t) {
            // NSD 失败不影响手动输 IP 连接，服务照常运行。
            Log.w(TAG, "RemoteService NSD " + t);
            nsdListener = null;
        }
    }

    private void unregisterNsd() {
        if (nsdManager != null && nsdListener != null) {
            try { nsdManager.unregisterService(nsdListener); }
            catch (Throwable t) { Log.w(TAG, "RemoteService NSD unregister " + t); }
        }
        nsdListener = null;
    }

    /** 通知「停止」动作：与页面开关关闭一致，落盘开关 + 全停。 */
    private void handleStop() {
        RemoteStore.get(this).setExecutorEnabled(false);
        cleanup();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void cleanup() {
        unregisterNsd();
        if (cloud != null) cloud.stop();
        if (server != null) server.stop();
        running = false;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        // 不动 executorEnabled：系统回收/粘性重启时靠它恢复；主动停止路径已自行落盘。
        cleanup();
        super.onDestroy();
    }
}
