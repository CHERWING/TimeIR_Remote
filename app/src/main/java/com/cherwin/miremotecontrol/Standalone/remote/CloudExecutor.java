package com.cherwin.miremotecontrol.Standalone.remote;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * 执行端云端通道：RemoteService 开启期间维持到中继的 WS 长连接。
 * 主备双连（v1.9.1）：主中继与备中继（高级设置填写自建/Worker，
 * 无默认中继，未填写不启动云端连接）各一条连接同时在线，控制端连任一中继
 * 都可达；备未配置或与主相同则只连主。两条连接共用 RemoteCore 处理
 * 与同一串行 worker（配对码/配对表与局域网共用、发码不并发乱序），
 * 回复帧走请求来路的中继。连接 URL 带 ?executorId=（Worker 路由需要，
 * 自建 relay.py 忽略）。断线指数退避重连（上限 60s），WS ping + 应用层
 * ping/pong 双心跳保活，长时间无帧判定死连接主动重连。
 * 状态（未连接/重连中/已连接）静态可读：聚合状态供旧 UI，主/备分开
 * 状态供远程页展示。响应路径无 sleep/轮询（配对错码限流延迟除外）。
 */
public final class CloudExecutor {
    private static final String TAG = "Standalone";

    public static final int STATE_OFF = 0;
    public static final int STATE_CONNECTING = 1;
    public static final int STATE_CONNECTED = 2;

    private static volatile int primaryState = STATE_OFF;
    private static volatile int backupState = STATE_OFF;
    private static volatile boolean backupConfigured;
    private static volatile boolean primaryConfigured;
    private static volatile boolean relayConfigured;
    private static volatile String lastError = "";

    private final Context ctx;
    private final RemoteStore store;
    private final RemoteCore core;
    /** 指令串行处理：主备两路发码不并发乱序，配对限流延迟不堵读线程。 */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            new ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "CloudExecutorWork");
                    t.setDaemon(true);
                    return t;
                }
            });

    private final List<RelayLink> links = new ArrayList<>();
    private volatile boolean running;

    public CloudExecutor(Context context) {
        ctx = context.getApplicationContext();
        store = RemoteStore.get(ctx);
        core = RemoteCore.get(ctx);
    }

    /** 聚合状态：任一中继已连接即已连接。 */
    public static int state() {
        if (primaryState == STATE_CONNECTED || backupState == STATE_CONNECTED) {
            return STATE_CONNECTED;
        }
        if (primaryState == STATE_CONNECTING || backupState == STATE_CONNECTING) {
            return STATE_CONNECTING;
        }
        return STATE_OFF;
    }

    public static String stateText() {
        return textOf(state());
    }

    public static String primaryStateText() {
        return primaryConfigured ? textOf(primaryState) : "未配置";
    }

    /** 是否已配置任一中继（远程页显示「未配置中继」用）。 */
    public static boolean relayConfigured() { return relayConfigured; }

    /** 备中继状态；未配置备地址返回「未配置」。 */
    public static String backupStateText() {
        return backupConfigured ? textOf(backupState) : "未配置";
    }

    private static String textOf(int s) {
        switch (s) {
            case STATE_CONNECTED: return "已连接";
            case STATE_CONNECTING: return "重连中";
            default: return "未连接";
        }
    }

    public static String lastError() { return lastError; }

    /** 按当前主备配置启动双连（已在运行则忽略；配置变更走 restart）。 */
    public synchronized void start() {
        if (running) return;
        running = true;
        String primary = store.primaryRelayUrl();
        String backup = store.backupRelayUrl();
        primaryConfigured = !primary.isEmpty();
        backupConfigured = !backup.isEmpty();
        relayConfigured = primaryConfigured || backupConfigured;
        if (!relayConfigured) {
            // 未配置中继：不启动云端连接、不重连，局域网通道不受影响。
            primaryState = STATE_OFF;
            backupState = STATE_OFF;
            return;
        }
        if (primaryConfigured) links.add(new RelayLink(primary, false));
        if (backupConfigured && !backup.equals(primary)) {
            links.add(new RelayLink(backup, true));
        } else if (backupConfigured) {
            // 主备填了同一地址：只连一条，备状态跟随主。
            backupState = primaryState;
        }
        for (RelayLink link : links) link.start();
    }

    /** 停止并断开全部中继连接（服务关闭时调用）。幂等。 */
    public synchronized void stop() {
        running = false;
        for (RelayLink link : links) link.stop();
        links.clear();
        primaryState = STATE_OFF;
        backupState = STATE_OFF;
        primaryConfigured = false;
        backupConfigured = false;
        relayConfigured = false;
    }

    /** 中继配置变更后重启连接（服务运行中改高级设置时调用）。 */
    public synchronized void restart() {
        stop();
        start();
    }

    private void setLinkState(boolean backup, int s) {
        if (backup) {
            backupState = s;
        } else {
            primaryState = s;
            // 主备同址只连一条时备状态跟随主。
            if (backupConfigured
                    && store.backupRelayUrl().equals(store.primaryRelayUrl())) {
                backupState = s;
            }
        }
    }

    /** 一条中继连接：独立重连循环/心跳，业务处理共用外层 worker 与 core。 */
    private class RelayLink {
        private final String relayUrl;
        private final boolean backup;
        private volatile boolean linkRunning;
        private volatile WsClient ws;
        private Thread loopThread;
        /** 连接代次：stop 时旧 loop 线程靠代次不符退出，不与新连接并存。 */
        private volatile int generation;

        RelayLink(String relayUrl, boolean backup) {
            this.relayUrl = relayUrl;
            this.backup = backup;
        }

        String label() { return backup ? "备中继" : "主中继"; }

        synchronized void start() {
            if (linkRunning) return;
            linkRunning = true;
            setLinkState(backup, STATE_CONNECTING);
            final int gen = ++generation;
            loopThread = new Thread(new Runnable() {
                @Override public void run() { loop(gen); }
            }, backup ? "CloudExecutorBackup" : "CloudExecutorPrimary");
            loopThread.setDaemon(true);
            loopThread.start();
        }

        synchronized void stop() {
            linkRunning = false;
            generation++;
            setLinkState(backup, STATE_OFF);
            WsClient c = ws;
            ws = null;
            if (c != null) c.close();
            Thread t = loopThread;
            loopThread = null;
            if (t != null) t.interrupt();
        }

        private void loop(int gen) {
            long backoffMs = 1000L;
            while (linkRunning && gen == generation) {
                final CountDownLatch closed = new CountDownLatch(1);
                final WsClient client = new WsClient(new WsClient.Listener() {
                    @Override public void onOpen() {}
                    @Override public void onMessage(String text) {
                        onFrame(RelayLink.this, text);
                    }
                    @Override public void onClosed(String reason) {
                        closed.countDown();
                    }
                    @Override public void onError(Throwable t) {
                        lastError = label() + "："
                                + (t == null ? "" : String.valueOf(t.getMessage()));
                        closed.countDown();
                    }
                });
                ws = client;
                try {
                    setLinkState(backup, STATE_CONNECTING);
                    client.connect(RemoteStore.relayUrlWithExecutorId(
                            relayUrl, store.executorId()));
                    JSONObject auth = new JSONObject();
                    auth.put("type", "auth");
                    auth.put("role", "executor");
                    auth.put("executorId", store.executorId());
                    auth.put("name", store.executorName());
                    if (!client.sendText(auth.toString())) {
                        throw new IllegalStateException("云端 auth 发送失败");
                    }
                    // auth_result 到达前保持「重连中」；心跳循环同时等关闭信号。
                    heartbeat(client, closed, gen);
                    if ((backup ? backupState : primaryState) == STATE_CONNECTED) {
                        backoffMs = 1000L;
                    }
                } catch (Throwable t) {
                    lastError = label() + "：" + String.valueOf(t.getMessage());
                    Log.w(TAG, "CloudExecutor " + label() + " connect " + t);
                } finally {
                    client.close();
                    if (ws == client) ws = null;
                    if (linkRunning && gen == generation) {
                        setLinkState(backup, STATE_CONNECTING);
                    }
                }
                if (!linkRunning || gen != generation) break;
                try {
                    Thread.sleep(backoffMs);
                } catch (InterruptedException e) {
                    if (!linkRunning || gen != generation) break;
                }
                backoffMs = Math.min(60000L, backoffMs * 2);
            }
            if (gen == generation) setLinkState(backup, STATE_OFF);
        }

        /** 每 25s 发 WS ping + 应用层 ping；75s 无任何帧判定死连接断开重连。 */
        private void heartbeat(WsClient client, CountDownLatch closed, int gen) {
            while (linkRunning && gen == generation && client.isOpen()) {
                try {
                    if (closed.await(25, TimeUnit.SECONDS)) return;
                } catch (InterruptedException e) {
                    return;
                }
                if (!linkRunning || !client.isOpen()) return;
                long idle = System.currentTimeMillis() - client.lastReceivedAt();
                if (idle > 75000L) {
                    lastError = label() + "连接长时间无响应，正在重连";
                    Log.w(TAG, "CloudExecutor " + label()
                            + " heartbeat timeout idle=" + idle);
                    return;
                }
                client.sendPing();
                JSONObject ping = new JSONObject();
                try {
                    ping.put("type", "ping");
                    client.sendText(ping.toString());
                } catch (Throwable ignored) {}
            }
        }

        void send(JSONObject frame, String typeOverride) {
            WsClient c = ws;
            if (c == null) return;
            try {
                if (typeOverride != null) frame.put("type", typeOverride);
                c.sendText(frame.toString());
            } catch (Throwable ignored) {}
        }
    }

    /** 中继下行帧分发（读线程调用；业务处理丢到串行 worker，回复走来路中继）。 */
    private void onFrame(final RelayLink link, String text) {
        final JSONObject frame;
        try {
            frame = new JSONObject(text);
        } catch (Throwable t) {
            Log.w(TAG, "CloudExecutor bad frame " + t);
            return;
        }
        String type = frame.optString("type", "");
        if ("auth_result".equals(type)) {
            // 执行端自己的 auth 结果（带 controllerId 的是给控制端的回执，不会到这里）
            if (frame.optBoolean("ok", false)) {
                setLinkState(link.backup, STATE_CONNECTED);
                if (state() == STATE_CONNECTED) lastError = "";
                Log.i(TAG, "CloudExecutor " + link.label()
                        + " connected as " + store.executorId());
            } else {
                lastError = link.label() + "："
                        + frame.optString("message", "云端认证失败");
                WsClient c = link.ws;
                if (c != null) c.close();
            }
            return;
        }
        if ("ping".equals(type)) {
            link.send(new JSONObject(), "pong");
            return;
        }
        if ("pong".equals(type) || "presence".equals(type)) {
            return; // 心跳/在线通知，lastReceivedAt 已刷新
        }
        if ("error".equals(type)) {
            lastError = link.label() + "："
                    + frame.optString("message", frame.optString("code", ""));
            Log.w(TAG, "CloudExecutor " + link.label() + " relay error " + frame);
            return;
        }
        if ("auth".equals(type) || "pair".equals(type) || "request".equals(type)) {
            worker.execute(new Runnable() {
                @Override public void run() { handleForwarded(link, frame); }
            });
        }
    }

    /** 处理中继转发的控制端 auth/pair/request，回复帧带 controllerId 供中继路由。 */
    private void handleForwarded(RelayLink link, JSONObject frame) {
        String type = frame.optString("type", "");
        String controllerId = frame.optString("controllerId", "");
        try {
            if ("auth".equals(type)) {
                boolean ok = core.auth(frame.optString("token", ""));
                JSONObject reply = new JSONObject();
                reply.put("type", "auth_result");
                reply.put("controllerId", controllerId);
                reply.put("ok", ok);
                if (!ok) reply.put("message", "配对已失效，请重新配对");
                link.send(reply, null);
            } else if ("pair".equals(type)) {
                JSONObject result = core.pair(frame.optString("code", ""),
                        frame.optString("controllerName", ""), controllerId);
                JSONObject reply = new JSONObject();
                reply.put("type", "pair_result");
                reply.put("controllerId", controllerId);
                reply.put("ok", result.optBoolean("ok", false));
                if (result.optBoolean("ok", false)) {
                    reply.put("token", result.optString("token", ""));
                    reply.put("executorName", result.optString("executorName", ""));
                    reply.put("executorId", result.optString("executorId", ""));
                } else {
                    reply.put("message", result.optString("message", "配对失败"));
                }
                link.send(reply, null);
            } else if ("request".equals(type)) {
                String reqId = frame.optString("reqId", "");
                JSONObject params = frame.optJSONObject("params");
                JSONObject data = core.dispatch(frame.optString("method", ""),
                        params == null ? new JSONObject() : params, "远程·云端");
                JSONObject reply = new JSONObject();
                reply.put("type", "response");
                reply.put("reqId", reqId);
                reply.put("controllerId", controllerId);
                boolean ok = data.optBoolean("ok", false);
                reply.put("ok", ok);
                reply.put("data", data);
                if (!ok) reply.put("message", data.optString("message", "执行失败"));
                link.send(reply, null);
            }
        } catch (Throwable t) {
            Log.w(TAG, "CloudExecutor handle " + type + " " + t);
            try {
                JSONObject reply = new JSONObject();
                if ("request".equals(type)) {
                    reply.put("type", "response");
                    reply.put("reqId", frame.optString("reqId", ""));
                } else if ("pair".equals(type)) {
                    reply.put("type", "pair_result");
                } else {
                    reply.put("type", "auth_result");
                }
                reply.put("controllerId", controllerId);
                reply.put("ok", false);
                reply.put("message", "执行端内部错误");
                link.send(reply, null);
            } catch (Throwable ignored) {}
        }
    }
}
