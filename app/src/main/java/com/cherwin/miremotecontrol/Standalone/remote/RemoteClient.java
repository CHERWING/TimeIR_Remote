package com.cherwin.miremotecontrol.Standalone.remote;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 远程遥控控制端传输层：局域网 HTTP 与云端 WS 双通道统一入口（v1.9.1 延迟优化）。
 *
 * 通道选择（不再每次先试局域网等超时）：
 * - 记住每台执行端上次成功通道（内存 + 落盘），下次直走该通道；
 * - 本机 IP 与执行端 IP 不同 /24 网段时跳过局域网直走云端；
 * - 局域网连接超时 800ms（读超时 4s 不变），同网段但执行端不在时快速切云端；
 * - 局域网重新探测只在进列表页 probe()（同网段时强制先 ping 局域网）与
 *   进遥控页 probeLanAsync() 异步进行，不阻塞指令；探测成功把记忆切回局域网。
 *
 * 云端长连接复用：按 executorId+中继地址+token 单例连接池，auth 后常驻，
 * reqId 多路复用并发请求，25s 心跳保活、75s 无帧判死、空闲 10 分钟关闭，
 * 断线下次请求自动重连。连接 URL 带 ?executorId=（Worker 路由需要，
 * 自建 relay.py 忽略）。遥控页连续按键不再重复 TLS+WS+auth。
 *
 * 主备中继：当前选中（主/备）优先；自动故障转移开启时，当前中继在
 * 连接/auth 阶段失败（或执行端不在该中继）自动切另一中继重试，成功后
 * 当前选中随之切换并落盘。执行端双连主备，控制端连任一即可。
 *
 * 防重复发码（不变）：command 已发出后读超时/断线/无回执一律不换通道、
 * 不换中继重发（指令可能已执行，如电源键翻转两次）；只有确定未发出
 * （连接阶段失败、auth 阶段失败、执行端不在该中继）才允许切换重试。
 * 幂等读（probe/devices/schedules）失败可换通道/中继重试。
 *
 * 非 2xx / 云端鉴权失败抛 RemoteException（status 语义与一期一致：401 未授权、
 * 403 配对码错误、404 执行端离线、0 连接失败）。网络调用阻塞，必须后台线程。
 */
public final class RemoteClient {
    /** 局域网连接超时：同网段执行端不在时快速判定、切云端。 */
    private static final int LAN_CONNECT_TIMEOUT_MS = 800;
    /** 局域网读超时：command 已发出后等回执，超时不重发。 */
    private static final int LAN_READ_TIMEOUT_MS = 4000;
    private static final int CLOUD_AUTH_TIMEOUT_MS = 8000;
    private static final int CLOUD_REQUEST_TIMEOUT_MS = 8000;
    private static final int CLOUD_PAIR_TIMEOUT_MS = 12000;
    /** 连接失败后短时间内同中继直接报同一错误，避免并发请求串行重试拖慢故障转移。 */
    private static final long CONNECT_FAILURE_CACHE_MS = 3000;
    private static final long LAN_PROBE_MIN_INTERVAL_MS = 30000;
    private static final long LOCAL_IP_CACHE_MS = 15000;

    public static final String CHANNEL_LAN = "局域网";
    public static final String CHANNEL_CLOUD = "云端";

    /** 本机 controllerId 与主备中继配置，由 UI 层从 RemoteStore 注入（configure）。 */
    private static volatile String controllerId = "";
    private static volatile String primaryRelay = RemoteStore.DEFAULT_RELAY_URL;
    private static volatile String backupRelay = "";
    private static volatile String activeRelay = RemoteStore.RELAY_PRIMARY;
    private static volatile boolean autoFailover = true;
    private static volatile RemoteStore storeRef;
    /** executor 记录 id -> 最近一次成功通道。 */
    private static final Map<String, String> LAST_CHANNEL = new ConcurrentHashMap<>();
    /** executor 记录 id -> 最近一次异步局域网探测时间（节流）。 */
    private static final Map<String, Long> LAST_LAN_PROBE = new ConcurrentHashMap<>();
    /** 云端长连接池：cloudId|中继|token -> 已 auth 连接。 */
    private static final Map<String, PooledConn> POOL = new ConcurrentHashMap<>();

    private static volatile List<String> localIpCache;
    private static volatile long localIpCacheAt;

    private RemoteClient() {}

    public static class RemoteException extends Exception {
        public final int status;
        /** 请求帧已发出但结果未知（读超时/断线）：command 不得换通道/中继重发。 */
        public final boolean requestSent;

        public RemoteException(int status, String message) {
            this(status, message, false);
        }

        public RemoteException(int status, String message, boolean requestSent) {
            super(message);
            this.status = status;
            this.requestSent = requestSent;
        }
    }

    /** UI 进入远程页/遥控页时调用：注入持久 controllerId 与主备中继配置。 */
    public static void configure(RemoteStore store) {
        if (store == null) return;
        storeRef = store;
        String ctl = store.controllerId();
        String primary = store.primaryRelayUrl();
        String backup = store.backupRelayUrl();
        String active = store.activeRelay();
        boolean auto = store.autoFailover();
        boolean ctlChanged = !ctl.equals(controllerId) && !controllerId.isEmpty();
        controllerId = ctl;
        primaryRelay = primary;
        backupRelay = backup;
        activeRelay = active;
        autoFailover = auto;
        // 配置变更后清掉已不在主备列表里的池连接（当前选中切换靠连接键区分，
        // 旧连接空闲自动关闭，不必强杀）；controllerId 变了则全部重连重新 auth。
        for (PooledConn conn : POOL.values()) {
            if (ctlChanged || (!conn.relay.equals(primary)
                    && !conn.relay.equals(backup))) {
                conn.closeConn("中继配置已变更");
            }
        }
    }

    /** 兼容旧调用：单中继（主），无备、无自动故障转移。 */
    public static void configure(String ctlId, String relay) {
        if (ctlId != null && !ctlId.trim().isEmpty()) controllerId = ctlId.trim();
        if (relay != null && !relay.trim().isEmpty()) primaryRelay = relay.trim();
        backupRelay = "";
        activeRelay = RemoteStore.RELAY_PRIMARY;
        autoFailover = false;
    }

    public static String lastChannel(RemoteStore.Executor e) {
        if (e == null || e.id == null) return "";
        String ch = LAST_CHANNEL.get(e.id);
        if (ch != null) return ch;
        return e.lastChannel == null ? "" : e.lastChannel;
    }

    private static void markChannel(RemoteStore.Executor e, String channel) {
        if (e == null || e.id == null) return;
        if (channel.equals(lastChannel(e))) {
            LAST_CHANNEL.put(e.id, channel);
            return;
        }
        LAST_CHANNEL.put(e.id, channel);
        RemoteStore store = storeRef;
        if (store != null) {
            try { store.updateExecutorChannel(e.id, channel); }
            catch (Throwable ignored) {}
        }
    }

    private static String ctlId() {
        String id = controllerId;
        if (id == null || id.isEmpty()) {
            id = "ctl_" + UUID.randomUUID().toString().replace("-", "");
            controllerId = id;
        }
        return id;
    }

    // ---------------- 主备中继 ----------------

    /** 中继尝试顺序：当前选中在前；自动故障转移开启且另一中继已配置时附后。 */
    private static List<String> orderedRelays() {
        String primary = primaryRelay == null ? "" : primaryRelay;
        String backup = backupRelay == null ? "" : backupRelay;
        List<String> out = new ArrayList<>(2);
        boolean backupActive = RemoteStore.RELAY_BACKUP.equals(activeRelay)
                && !backup.isEmpty();
        String first = backupActive ? backup : primary;
        if (first.isEmpty()) first = backupActive ? primary : backup;
        if (!first.isEmpty()) out.add(first);
        if (autoFailover) {
            String other = first.equals(primary) ? backup : primary;
            if (!other.isEmpty() && !out.contains(other)) out.add(other);
        }
        return out;
    }

    /** 未配置中继时的明确报错（不发起连接、不重连）。 */
    private static RemoteException noRelayException() {
        return new RemoteException(0,
                "未配置中继，请在远程页高级设置填写自建/Worker 中继地址");
    }

    /** 故障转移成功：当前选中切到实际可用的中继并落盘，后续请求直走它。 */
    private static void onFailoverSuccess(String relay) {
        String which = relay.equals(backupRelay)
                ? RemoteStore.RELAY_BACKUP : RemoteStore.RELAY_PRIMARY;
        activeRelay = which;
        RemoteStore store = storeRef;
        if (store != null) {
            try { store.setActiveRelay(which); } catch (Throwable ignored) {}
        }
    }

    // ---------------- 通道选择 ----------------

    /** 云端优先：上次云端成功，或与执行端不同 /24 网段（局域网大概率不通）。 */
    private static boolean preferCloud(RemoteStore.Executor e) {
        if (!e.hasCloud()) return false;
        if (!e.hasLan()) return true;
        if (!sameSubnet(e.host)) return true;
        return CHANNEL_CLOUD.equals(lastChannel(e));
    }

    /**
     * 本机是否有 IPv4 与执行端同 /24 网段。执行端不是 IPv4 字面量
     * （主机名/IPv6）或本机无 IPv4 可判时返回 true（不跳过，靠 800ms
     * 连接超时兜底）；明确不同网段才返回 false 跳过局域网。
     */
    static boolean sameSubnet(String host) {
        int[] target = parseIpv4(host);
        if (target == null) return true;
        List<String> locals = localIpv4s();
        if (locals.isEmpty()) return true;
        for (String local : locals) {
            int[] ip = parseIpv4(local);
            if (ip != null && ip[0] == target[0] && ip[1] == target[1]
                    && ip[2] == target[2]) {
                return true;
            }
        }
        return false;
    }

    private static int[] parseIpv4(String text) {
        if (text == null) return null;
        String[] parts = text.trim().split("\\.");
        if (parts.length != 4) return null;
        int[] out = new int[4];
        try {
            for (int i = 0; i < 4; i++) {
                if (parts[i].isEmpty() || parts[i].length() > 3) return null;
                out[i] = Integer.parseInt(parts[i]);
                if (out[i] < 0 || out[i] > 255) return null;
            }
        } catch (NumberFormatException ex) {
            return null;
        }
        return out;
    }

    private static List<String> localIpv4s() {
        long now = System.currentTimeMillis();
        List<String> cached = localIpCache;
        if (cached != null && now - localIpCacheAt < LOCAL_IP_CACHE_MS) {
            return cached;
        }
        List<String> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Throwable ignored) { continue; }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        out.add(addr.getHostAddress());
                    }
                }
            }
        } catch (Throwable ignored) {}
        localIpCache = out;
        localIpCacheAt = now;
        return out;
    }

    /**
     * 进遥控页时异步探测局域网是否已恢复（上次走云端、双通道、同网段时）：
     * ping 成功把通道记忆切回局域网，后续指令直走局域网；不阻塞任何指令，
     * 每台执行端 30 秒内最多探一次。响应 executorId 与记录不符不切换
     * （同 IP 可能是别的设备）。
     */
    public static void probeLanAsync(final RemoteStore.Executor e) {
        if (e == null || e.id == null || !e.hasLan() || !e.hasCloud()) return;
        if (CHANNEL_LAN.equals(lastChannel(e))) return;
        long now = System.currentTimeMillis();
        Long last = LAST_LAN_PROBE.get(e.id);
        if (last != null && now - last < LAN_PROBE_MIN_INTERVAL_MS) return;
        LAST_LAN_PROBE.put(e.id, now);
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (!sameSubnet(e.host)) return;
                    JSONObject resp = ping(e.host, e.port);
                    String eid = RemoteStore.normalizeCloudId(
                            resp.optString("executorId", ""));
                    String mine = RemoteStore.normalizeCloudId(e.cloudId);
                    if (!eid.isEmpty() && !mine.isEmpty() && !eid.equals(mine)) return;
                    markChannel(e, CHANNEL_LAN);
                } catch (Throwable ignored) {}
            }
        }, "RemoteLanProbe");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 进遥控页时异步预热云端长连接（将走云端时）：提前建连+auth，
     * 第一颗按键不用等 TLS+WS+auth。失败静默，正式请求时再走故障转移。
     */
    public static void prewarmCloud(final RemoteStore.Executor e) {
        if (e == null || !e.hasCloud() || !preferCloud(e)) return;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    cloudRequest(e, "ping", new JSONObject(), true);
                } catch (Throwable ignored) {}
            }
        }, "RemoteCloudPrewarm");
        t.setDaemon(true);
        t.start();
    }

    // ---------------- 局域网（一期接口，签名不变） ----------------

    /** GET /ping，无需 token。返回 {ok,name,version,port,executorId}。 */
    public static JSONObject ping(String host, int port) throws Exception {
        return request("GET", host, port, "/ping", null, null);
    }

    /** POST /pair，用配对码换 token。返回 {ok,token,executorName,executorId}；码错抛 403。 */
    public static JSONObject pair(String host, int port, String code, String controllerName)
            throws Exception {
        JSONObject body = new JSONObject();
        body.put("code", code == null ? "" : code.trim());
        body.put("controllerName", controllerName == null ? "" : controllerName);
        body.put("controllerId", ctlId());
        return request("POST", host, port, "/pair", null, body);
    }

    // ---------------- 双通道入口（遥控页/列表页共用） ----------------

    private interface LanCall {
        JSONObject run() throws Exception;
    }

    /**
     * 在线探测：进列表页的重新探测点——同网段时强制先 ping 局域网
     * （异步调用，不阻塞指令），据此刷新通道记忆；不同网段直走云端。
     * 返回响应 JSON 并带 channel 字段；两通道都失败抛异常。
     * 局域网响应带 executorId，调用方可据此补齐双通道。
     */
    public static JSONObject probe(final RemoteStore.Executor e) throws Exception {
        requireExecutor(e);
        JSONObject resp = dispatch(e, "ping", new JSONObject(), new LanCall() {
            @Override public JSONObject run() throws Exception {
                JSONObject r = ping(e.host, e.port);
                String eid = RemoteStore.normalizeCloudId(
                        r.optString("executorId", ""));
                String mine = RemoteStore.normalizeCloudId(e.cloudId);
                if (!eid.isEmpty() && !mine.isEmpty() && !eid.equals(mine)) {
                    throw new RemoteException(0, "局域网地址已是其他设备");
                }
                return r;
            }
        }, true, true);
        resp.put("channel", lastChannel(e));
        return resp;
    }

    /** 设备列表：按通道记忆直走，失败换另一通道。返回 {ok,executorName,executorId,devices}。 */
    public static JSONObject devices(final RemoteStore.Executor e) throws Exception {
        requireExecutor(e);
        return dispatch(e, "devices", new JSONObject(), new LanCall() {
            @Override public JSONObject run() throws Exception {
                return request("GET", e.host, e.port, "/devices", e.token, null);
            }
        }, true, false);
    }

    /**
     * 发码：action 为 ActionSpec JSON，functionId 空调扩展功能编号（普通操作传 1）。
     * 业务失败返回 {ok:false,message}（不抛）；鉴权失败抛 RemoteException。
     * 已发出后读超时/断线不换通道、不换中继重发，确定未发出才切换。
     */
    public static JSONObject command(final RemoteStore.Executor e, String deviceId,
                                     JSONObject action, int functionId) throws Exception {
        requireExecutor(e);
        final JSONObject body = new JSONObject();
        body.put("deviceId", deviceId == null ? "" : deviceId);
        body.put("action", action == null ? new JSONObject() : action);
        body.put("functionId", functionId);
        return dispatch(e, "command", body, new LanCall() {
            @Override public JSONObject run() throws Exception {
                return request("POST", e.host, e.port, "/command", e.token, body);
            }
        }, false, false);
    }

    /** 定时任务只读：按通道记忆直走，失败换另一通道。返回 {ok,schedules}。 */
    public static JSONObject schedules(final RemoteStore.Executor e) throws Exception {
        requireExecutor(e);
        return dispatch(e, "schedules", new JSONObject(), new LanCall() {
            @Override public JSONObject run() throws Exception {
                return request("GET", e.host, e.port, "/schedules", e.token, null);
            }
        }, true, false);
    }

    /**
     * 双通道分发：首选通道失败后是否换另一通道重试——
     * 幂等读可换；command 仅确定未发出（局域网连接阶段失败/401 /
     * 云端 requestSent=false）才换，已发出结果未知一律不重发。
     */
    private static JSONObject dispatch(RemoteStore.Executor e, String cloudMethod,
                                       JSONObject params, LanCall lan,
                                       boolean idempotent,
                                       boolean forceLanFirst) throws Exception {
        boolean cloudFirst;
        if (!e.hasCloud()) {
            cloudFirst = false;
        } else if (!e.hasLan()) {
            cloudFirst = true;
        } else if (forceLanFirst) {
            cloudFirst = !sameSubnet(e.host);
        } else {
            cloudFirst = preferCloud(e);
        }

        if (!cloudFirst) {
            try {
                JSONObject resp = lan.run();
                markChannel(e, CHANNEL_LAN);
                return resp;
            } catch (Exception ex) {
                // 鉴权失败也换云端：局域网 IP 可能已被别的设备占用（401=未执行，
                // 安全）；真是配对失效云端 auth 同样 401，最终错误不变。
                if (!e.hasCloud()
                        || (!idempotent && !isUnsent(ex) && !isAuthError(ex))) {
                    throw ex;
                }
            }
            JSONObject resp = cloudRequest(e, cloudMethod, params, idempotent);
            markChannel(e, CHANNEL_CLOUD);
            return resp;
        }

        try {
            JSONObject resp = cloudRequest(e, cloudMethod, params, idempotent);
            markChannel(e, CHANNEL_CLOUD);
            return resp;
        } catch (Exception ex) {
            if (!e.hasLan()
                    || (!idempotent && isRequestSent(ex))) {
                throw ex;
            }
        }
        // 云端确定未发出（或幂等读）：局域网兜底一次（同网段优先已在
        // 通道选择里处理，这里是云端不可用时的最后机会，连接超时 800ms）。
        JSONObject resp = lan.run();
        markChannel(e, CHANNEL_LAN);
        return resp;
    }

    private static boolean isAuthError(Exception ex) {
        return ex instanceof RemoteException
                && (((RemoteException) ex).status == 401
                || ((RemoteException) ex).status == 403);
    }

    private static boolean isRequestSent(Exception ex) {
        return ex instanceof RemoteException
                && ((RemoteException) ex).requestSent;
    }

    /** 局域网指令确定未发出（连接阶段失败）才允许换通道重发。 */
    private static boolean isUnsent(Exception ex) {
        if (ex instanceof ConnectException) return true;
        if (ex instanceof UnknownHostException) return true;
        if (ex instanceof SocketTimeoutException) {
            String msg = ex.getMessage();
            return msg != null && msg.toLowerCase().contains("connect");
        }
        return false;
    }

    private static void requireExecutor(RemoteStore.Executor e) {
        if (e == null || (!e.hasLan() && !e.hasCloud())) {
            throw new IllegalArgumentException("执行端地址为空");
        }
    }

    // ---------------- 云端配对 ----------------

    /**
     * 云端配对：pair 帧换 token，成功后经连接池 auth 验证（顺带预热长连接）
     * 再返回。当前中继连接失败/执行端不在该中继且自动故障转移开启时切
     * 另一中继重试；pair_result 已收到（成功或配对码错误）不重试，
     * pair 已发出后超时/断线不重试。返回 {ok,token,executorName,executorId,relayUrl}；
     * 码错抛 403，执行端不在线抛 404。
     */
    public static JSONObject pairCloud(String cloudId, String code, String controllerName)
            throws Exception {
        String cid = RemoteStore.normalizeCloudId(cloudId);
        if (cid.length() != 10) throw new RemoteException(400, "云端 ID 不正确");
        List<String> relays = orderedRelays();
        if (relays.isEmpty()) throw noRelayException();
        JSONObject pairResult = null;
        String usedRelay = null;
        Exception lastError = null;
        for (String relay : relays) {
            CloudSession session = new CloudSession(relay, cid);
            boolean pairSent = false;
            try {
                session.connect();
                JSONObject frame = new JSONObject();
                frame.put("type", "pair");
                frame.put("executorId", cid);
                frame.put("code", code == null ? "" : code.trim());
                frame.put("controllerId", ctlId());
                frame.put("controllerName", controllerName == null ? "" : controllerName);
                session.send(frame);
                pairSent = true;
                pairResult = session.awaitType("pair_result", CLOUD_PAIR_TIMEOUT_MS);
                usedRelay = relay;
                break;
            } catch (RemoteException ex) {
                // 连接阶段失败 / 执行端不在该中继：可切另一中继；
                // pair 已发出后超时/断线结果未知，不重试。
                if (pairSent && ex.status != 404) throw ex;
                lastError = ex;
            } finally {
                session.close();
            }
        }
        if (pairResult == null) {
            if (lastError != null) throw lastError;
            throw new RemoteException(0, "云端配对失败");
        }
        if (!pairResult.optBoolean("ok", false)) {
            String msg = pairResult.optString("message", "配对失败");
            throw new RemoteException(
                    msg.contains("配对码") ? 403 : 0, msg);
        }
        String token = pairResult.optString("token", "");
        if (token.isEmpty()) throw new RemoteException(0, "配对失败：执行端未返回凭证");

        // 经连接池 auth 验证 token 可用（稳妥方式），验证通过的连接留在池中预热。
        RemoteStore.Executor tmp = new RemoteStore.Executor();
        tmp.cloudId = cid;
        tmp.token = token;
        tmp.relayUrl = usedRelay;
        String verifiedRelay = verifyViaPool(tmp, usedRelay);

        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("token", token);
        o.put("executorName", pairResult.optString("executorName", ""));
        String eid = pairResult.optString("executorId", "");
        o.put("executorId", eid.isEmpty() ? cid : eid);
        o.put("relayUrl", verifiedRelay);
        return o;
    }

    /** 配对后 auth 验证：先配对成功的中继，连接阶段失败且可故障转移时试另一中继。 */
    private static String verifyViaPool(RemoteStore.Executor tmp, String firstRelay)
            throws Exception {
        List<String> relays = new ArrayList<>();
        relays.add(firstRelay);
        for (String relay : orderedRelays()) {
            if (!relays.contains(relay)) relays.add(relay);
        }
        Exception lastError = null;
        for (String relay : relays) {
            try {
                pooledConn(tmp, relay).ensureConnected();
                List<String> ordered = orderedRelays();
                if (!ordered.isEmpty() && !relay.equals(ordered.get(0))) {
                    onFailoverSuccess(relay);
                }
                return relay;
            } catch (RemoteException ex) {
                if (isAuthError(ex)) throw ex;
                lastError = ex;
            }
        }
        if (lastError != null) throw lastError;
        throw new RemoteException(0, "云端连接失败");
    }

    // ---------------- 云端长连接池 ----------------

    /**
     * 云端请求（含主备故障转移）：返回 data 本体（与局域网响应同构）。
     * 当前中继连接/auth 阶段失败、执行端不在该中继时切另一中继；
     * 请求已发出后超时/断线仅幂等读可切，command 不重发。
     */
    private static JSONObject cloudRequest(RemoteStore.Executor e, String method,
                                           JSONObject params,
                                           boolean idempotent) throws Exception {
        List<String> relays = orderedRelays();
        if (relays.isEmpty()) throw noRelayException();
        Exception lastError = null;
        for (int i = 0; i < relays.size(); i++) {
            String relay = relays.get(i);
            try {
                JSONObject resp = pooledConn(e, relay).request(method, params);
                if (i > 0) onFailoverSuccess(relay);
                return resp;
            } catch (RemoteException ex) {
                if (isAuthError(ex)) throw ex;
                if (ex.requestSent && !idempotent) throw ex;
                lastError = ex;
            }
        }
        if (lastError != null) throw lastError;
        throw new RemoteException(0, "云端连接失败");
    }

    private static PooledConn pooledConn(RemoteStore.Executor e, String relay) {
        String cloudId = RemoteStore.normalizeCloudId(e.cloudId);
        String token = e.token == null ? "" : e.token;
        String key = cloudId + "|" + relay + "|" + token;
        PooledConn conn = POOL.get(key);
        if (conn == null) {
            PooledConn created = new PooledConn(key, relay, cloudId, token);
            PooledConn prev = POOL.putIfAbsent(key, created);
            conn = prev == null ? created : prev;
        }
        return conn;
    }

    private static RemoteException relayError(JSONObject frame, boolean requestSent) {
        String code = frame.optString("code", "");
        if ("executor_offline".equals(code)) {
            return new RemoteException(404, "执行端不在线（云端未连接）", requestSent);
        }
        String msg = frame.optString("message", "");
        return new RemoteException(0,
                msg.isEmpty() ? "云端中继错误：" + code : msg, requestSent);
    }

    /** 一次请求/认证的等待槽：读线程填结果，请求线程等 latch。 */
    private static class Pending {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile JSONObject frame;
        volatile RemoteException error;

        void complete(JSONObject f) {
            if (latch.getCount() == 0) return;
            frame = f;
            latch.countDown();
        }

        void fail(RemoteException ex) {
            if (latch.getCount() == 0) return;
            error = ex;
            latch.countDown();
        }
    }

    /**
     * 一条已 auth 的云端长连接：reqId 多路复用、presence 跟踪执行端在线、
     * 心跳保活。连接/auth 失败保留失败戳短暂缓存（并发请求不串行重试）；
     * 已连接后断线则整条作废移出池，下次请求重建。
     */
    private static class PooledConn {
        final String key;
        final String relay;
        final String cloudId;
        final String token;
        private final Object connectLock = new Object();
        private final Map<String, Pending> pending = new ConcurrentHashMap<>();
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private volatile WsClient ws;
        private volatile boolean authed;
        private volatile boolean executorOnline = true;
        private volatile Pending authPending;
        private volatile long lastUsedAt = System.currentTimeMillis();
        private volatile long connectFailedAt;
        private volatile RemoteException connectFailure;

        PooledConn(String key, String relay, String cloudId, String token) {
            this.key = key;
            this.relay = relay;
            this.cloudId = cloudId;
            this.token = token;
        }

        /** 确保已连接+auth；并发调用串行化，后到者直接复用。 */
        void ensureConnected() throws Exception {
            synchronized (connectLock) {
                if (closed.get()) {
                    throw new RemoteException(0, "云端连接已关闭");
                }
                WsClient current = ws;
                if (authed && current != null && current.isOpen()) {
                    lastUsedAt = System.currentTimeMillis();
                    return;
                }
                long now = System.currentTimeMillis();
                if (connectFailure != null
                        && now - connectFailedAt < CONNECT_FAILURE_CACHE_MS) {
                    throw connectFailure;
                }
                try {
                    connectAndAuth();
                    connectFailure = null;
                    lastUsedAt = System.currentTimeMillis();
                } catch (RemoteException ex) {
                    connectFailure = ex;
                    connectFailedAt = System.currentTimeMillis();
                    throw ex;
                }
            }
        }

        private void connectAndAuth() throws Exception {
            WsClient client = new WsClient(new WsClient.Listener() {
                @Override public void onOpen() {}
                @Override public void onMessage(String text) { onFrame(text); }
                @Override public void onClosed(String reason) {
                    onTransportClosed("云端连接已断开");
                }
                @Override public void onError(Throwable t) {
                    onTransportClosed("云端连接已断开"
                            + (t == null || t.getMessage() == null
                                    ? "" : "：" + t.getMessage()));
                }
            });
            ws = client;
            authed = false;
            executorOnline = true;
            try {
                client.connect(RemoteStore.relayUrlWithExecutorId(relay, cloudId));
            } catch (Exception ex) {
                ws = null;
                throw new RemoteException(0, "云端连接失败：" + ex.getMessage());
            }
            Pending auth = new Pending();
            authPending = auth;
            try {
                JSONObject frame = new JSONObject();
                frame.put("type", "auth");
                frame.put("role", "controller");
                frame.put("controllerId", ctlId());
                frame.put("executorId", cloudId);
                frame.put("token", token);
                if (!client.sendText(frame.toString())) {
                    throw new RemoteException(0, "云端发送失败");
                }
                if (!auth.latch.await(CLOUD_AUTH_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    throw new RemoteException(0, "云端连接超时");
                }
                if (auth.error != null) throw auth.error;
                JSONObject resp = auth.frame;
                if (resp == null || !resp.optBoolean("ok", false)) {
                    String msg = resp == null ? "配对已失效，请重新配对"
                            : resp.optString("message", "配对已失效，请重新配对");
                    // 鉴权失败整条作废：token 已失效，留池只会反复失败。
                    closeConn(msg);
                    throw new RemoteException(401, msg);
                }
            } catch (RemoteException ex) {
                if (ex.status != 401) {
                    // 连接/auth 阶段失败：关掉半成品，下次请求重连。
                    try { client.close(); } catch (Throwable ignored) {}
                    if (ws == client) ws = null;
                    authed = false;
                }
                throw ex;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                try { client.close(); } catch (Throwable ignored) {}
                if (ws == client) ws = null;
                throw new RemoteException(0, "云端连接中断");
            } finally {
                if (authPending == auth) authPending = null;
            }
            authed = true;
            startHeartbeat(client);
        }

        /** 在已 auth 连接上发请求并等 reqId 对应回执。 */
        JSONObject request(String method, JSONObject params) throws Exception {
            ensureConnected();
            if (!executorOnline) {
                // presence 已告知执行端不在该中继：不发出，直接走故障转移/兜底。
                throw new RemoteException(404, "执行端不在线（云端未连接）");
            }
            WsClient client = ws;
            if (client == null || !client.isOpen()) {
                throw new RemoteException(0, "云端连接已断开");
            }
            String reqId = UUID.randomUUID().toString();
            Pending slot = new Pending();
            pending.put(reqId, slot);
            long sentAt = System.currentTimeMillis();
            lastUsedAt = sentAt;
            try {
                JSONObject frame = new JSONObject();
                frame.put("type", "request");
                frame.put("reqId", reqId);
                frame.put("method", method);
                frame.put("params", params == null ? new JSONObject() : params);
                if (!client.sendText(frame.toString())) {
                    throw new RemoteException(0, "云端发送失败");
                }
            } catch (RemoteException ex) {
                pending.remove(reqId);
                throw ex;
            }
            boolean done;
            try {
                done = slot.latch.await(CLOUD_REQUEST_TIMEOUT_MS,
                        TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                pending.remove(reqId);
                throw new RemoteException(0, "云端请求中断", true);
            }
            if (!done) {
                pending.remove(reqId);
                // 超时且期间无任何帧：连接多半已静默死亡，作废以便下次重连；
                // 有帧往来则只是执行端慢，保留连接给其它请求。
                if (client.lastReceivedAt() < sentAt) {
                    closeConn("云端连接长时间无响应");
                }
                throw new RemoteException(0, "云端请求超时", true);
            }
            if (slot.error != null) throw slot.error;
            JSONObject resp = slot.frame;
            if (resp == null) throw new RemoteException(0, "云端请求失败", true);
            JSONObject data = resp.optJSONObject("data");
            if (data != null) return data;
            String code = resp.optString("code", "");
            if ("executor_offline".equals(code)) {
                // 可能未转发、也可能已执行但执行端断线丢了回执：按已发出处理
                // 不重发；同时记下执行端不在该中继，后续请求直接故障转移。
                executorOnline = false;
                throw new RemoteException(404, "执行端不在线（云端未连接）", true);
            }
            if ("too_many_requests".equals(code)) {
                throw new RemoteException(0, "云端在途请求过多，请稍后重试");
            }
            if (resp.optBoolean("ok", false)) {
                return new JSONObject().put("ok", true);
            }
            throw new RemoteException(0,
                    resp.optString("message", "云端请求失败"), true);
        }

        /** 中继下行帧分发（WsClient 读线程）。 */
        private void onFrame(String text) {
            final JSONObject frame;
            try {
                frame = new JSONObject(text);
            } catch (Throwable ignored) {
                return;
            }
            String type = frame.optString("type", "");
            if ("ping".equals(type)) {
                WsClient client = ws;
                if (client != null) {
                    try {
                        JSONObject pong = new JSONObject();
                        pong.put("type", "pong");
                        client.sendText(pong.toString());
                    } catch (Throwable ignored) {}
                }
                return;
            }
            if ("pong".equals(type)) return;
            if ("presence".equals(type)) {
                executorOnline = frame.optBoolean("online", true);
                return;
            }
            if ("auth_result".equals(type)) {
                Pending auth = authPending;
                if (auth != null) auth.complete(frame);
                return;
            }
            if ("response".equals(type)) {
                Pending slot = pending.remove(frame.optString("reqId", ""));
                if (slot != null) slot.complete(frame);
                return;
            }
            if ("error".equals(type)) {
                Pending auth = authPending;
                if (auth != null) {
                    // auth 阶段中继错误（执行端不在该中继等）：未发出，可故障转移。
                    auth.fail(relayError(frame, false));
                }
                // 已 auth 后中继不发无 reqId 的 error；忽略以免误杀在途请求。
            }
        }

        private void onTransportClosed(String reason) {
            // 尚未 auth 成功就断：交给 connectAndAuth 的等待方报错，
            // 连接对象保留在池中（失败戳缓存），不整条作废。
            if (!authed) {
                Pending auth = authPending;
                if (auth != null) {
                    auth.fail(new RemoteException(0, reason));
                }
                return;
            }
            closeConn(reason);
        }

        /** 整条作废：移出池、在途请求按「已发出结果未知」报错。幂等。 */
        void closeConn(String reason) {
            if (!closed.compareAndSet(false, true)) return;
            POOL.remove(key, this);
            authed = false;
            Pending auth = authPending;
            if (auth != null) auth.fail(new RemoteException(0, reason));
            for (Pending slot : pending.values()) {
                slot.fail(new RemoteException(0, reason, true));
            }
            pending.clear();
            WsClient client = ws;
            ws = null;
            if (client != null) {
                try { client.close(); } catch (Throwable ignored) {}
            }
        }

        /** 25s 心跳保活；75s 无帧判死；空闲 10 分钟主动关闭省电。 */
        private void startHeartbeat(final WsClient client) {
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    while (!closed.get() && ws == client && client.isOpen()) {
                        try {
                            Thread.sleep(25000L);
                        } catch (InterruptedException ex) {
                            return;
                        }
                        if (closed.get() || ws != client || !client.isOpen()) return;
                        long now = System.currentTimeMillis();
                        if (now - client.lastReceivedAt() > 75000L) {
                            closeConn("云端连接长时间无响应，正在重连");
                            return;
                        }
                        synchronized (connectLock) {
                            if (pending.isEmpty()
                                    && now - lastUsedAt > 10 * 60 * 1000L) {
                                closeConn("云端连接空闲关闭");
                                return;
                            }
                        }
                        client.sendPing();
                        try {
                            JSONObject ping = new JSONObject();
                            ping.put("type", "ping");
                            client.sendText(ping.toString());
                        } catch (Throwable ignored) {}
                    }
                }
            }, "RemoteCloudHeartbeat");
            t.setDaemon(true);
            t.start();
        }
    }

    /** 配对用一次性云端会话：收帧进队列，等待方按类型/超时取帧；应用层 ping 自动回 pong。 */
    private static class CloudSession {
        private final String relay;
        private final String executorId;
        private final LinkedBlockingQueue<JSONObject> inbox = new LinkedBlockingQueue<>();
        private volatile String failure;
        private WsClient ws;

        CloudSession(String relay, String executorId) {
            this.relay = relay;
            this.executorId = executorId;
        }

        void connect() throws Exception {
            ws = new WsClient(new WsClient.Listener() {
                @Override public void onOpen() {}
                @Override public void onMessage(String text) {
                    try {
                        JSONObject frame = new JSONObject(text);
                        if ("ping".equals(frame.optString("type", ""))) {
                            JSONObject pong = new JSONObject();
                            pong.put("type", "pong");
                            ws.sendText(pong.toString());
                            return;
                        }
                        inbox.offer(frame);
                    } catch (Throwable ignored) {}
                }
                @Override public void onClosed(String reason) {
                    if (failure == null) failure = reason;
                    inbox.offer(new JSONObject());
                }
                @Override public void onError(Throwable t) {
                    if (failure == null) {
                        failure = t == null ? "连接失败" : String.valueOf(t.getMessage());
                    }
                    inbox.offer(new JSONObject());
                }
            });
            try {
                ws.connect(RemoteStore.relayUrlWithExecutorId(relay, executorId));
            } catch (Exception ex) {
                throw new RemoteException(0, "云端连接失败：" + ex.getMessage());
            }
        }

        void send(JSONObject frame) throws Exception {
            if (ws == null || !ws.sendText(frame.toString())) {
                throw new RemoteException(0, "云端发送失败");
            }
        }

        JSONObject awaitAny(long timeoutMs) throws Exception {
            JSONObject frame = inbox.poll(timeoutMs, TimeUnit.MILLISECONDS);
            if (frame == null) throw new RemoteException(0, "云端请求超时", true);
            if (frame.length() == 0) {
                throw new RemoteException(0,
                        "云端连接已断开" + (failure == null ? "" : "：" + failure), true);
            }
            return frame;
        }

        JSONObject awaitType(String type, long timeoutMs) throws Exception {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) throw new RemoteException(0, "云端请求超时", true);
                JSONObject frame = awaitAny(remain);
                if (type.equals(frame.optString("type", ""))) return frame;
                if ("error".equals(frame.optString("type", ""))) {
                    // 执行端不在该中继等中继错误：pair 未被执行端处理，可故障转移。
                    throw relayError(frame, false);
                }
            }
        }

        void close() {
            if (ws != null) ws.close();
        }
    }

    // ---------------- 局域网 HTTP ----------------

    private static JSONObject request(String method, String host, int port, String path,
                                      String token, JSONObject body) throws Exception {
        String h = host == null ? "" : host.trim();
        if (h.contains(":") && !h.startsWith("[")) h = "[" + h + "]"; // IPv6 字面量
        URL url = new URL("http://" + h + ":" + port + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        try {
            conn.setConnectTimeout(LAN_CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(LAN_READ_TIMEOUT_MS);
            conn.setRequestMethod(method);
            conn.setRequestProperty("Accept", "application/json");
            if (token != null && !token.isEmpty()) conn.setRequestProperty("X-Token", token);
            if (body != null) {
                byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(data.length);
                OutputStream os = conn.getOutputStream();
                try {
                    os.write(data);
                    os.flush();
                } finally {
                    os.close();
                }
            }
            int status = conn.getResponseCode();
            InputStream in = status >= 200 && status < 300
                    ? conn.getInputStream() : conn.getErrorStream();
            String text = readAll(in);
            JSONObject json = null;
            if (text != null && !text.trim().isEmpty()) {
                try { json = new JSONObject(text); } catch (Throwable ignored) {}
            }
            if (status < 200 || status >= 300) {
                String msg = json != null ? json.optString("message", "") : "";
                if (msg.isEmpty()) msg = "请求失败（HTTP " + status + "）";
                throw new RemoteException(status, msg);
            }
            if (json == null) throw new RemoteException(status, "执行端响应格式错误");
            return json;
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }
}
