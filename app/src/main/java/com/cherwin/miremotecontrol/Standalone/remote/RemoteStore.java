package com.cherwin.miremotecontrol.Standalone.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 远程遥控的持久化：执行端开关/配对码/名称/云端 ID/主备中继配置、本机控制端 ID、
 * 已配对控制端、已保存执行端（局域网/云端/双通道）。
 * device-protected SharedPreferences，开机未解锁也能读（BootReceiver 恢复服务要用）。
 * 列表以 JSON 数组字符串存 prefs；写入用 commit，保证 token/开关落盘不丢。
 * 中继主备（v1.9.1）：无默认中继，主/备地址由用户在高级设置填写自建/Worker
 * 中继；执行端双连主备，控制端用当前选中（主/备）、可开自动故障转移。
 * 旧版单中继地址（relay_url）首次读取时迁移到主地址。
 */
public final class RemoteStore {
    private static RemoteStore INSTANCE;

    /** 无默认中继：未填写时为空，云端通道不启动，用户自填自建/Worker 地址。 */
    public static final String DEFAULT_RELAY_URL = "";

    /** 当前选中中继标识：主 / 备。 */
    public static final String RELAY_PRIMARY = "primary";
    public static final String RELAY_BACKUP = "backup";

    private static final String K_ENABLED = "executor_enabled";
    private static final String K_PAIR_CODE = "pair_code";
    private static final String K_EXECUTOR_NAME = "executor_name";
    private static final String K_EXECUTOR_ID = "executor_cloud_id";
    private static final String K_CONTROLLER_ID = "controller_id";
    /** 旧版单中继地址，迁移到主地址后删除。 */
    private static final String K_RELAY_URL = "relay_url";
    private static final String K_RELAY_PRIMARY = "relay_primary_url";
    private static final String K_RELAY_BACKUP = "relay_backup_url";
    private static final String K_RELAY_ACTIVE = "relay_active";
    private static final String K_RELAY_AUTO_FAILOVER = "relay_auto_failover";
    private static final String K_CONTROLLERS = "controllers";
    private static final String K_EXECUTORS = "executors";

    /** 云端 ID 字母表：去掉易混淆的 0/O、1/I/L。 */
    private static final String ID_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

    private final SharedPreferences sp;
    private final SecureRandom random = new SecureRandom();

    /** 已配对的控制端（本机作执行端时保存）。 */
    public static class Controller {
        public String token;
        public String name;
        /** 控制端自报 ID（云端路由用，局域网配对也带）；旧记录为空。 */
        public String controllerId;
        public long lastSeen;
    }

    /** 已保存的执行端（本机作控制端时保存）。host 非空=局域网通道，
     *  cloudId 非空=云端通道，两者都有=双通道。 */
    public static class Executor {
        public String id;
        public String name;
        public String host;
        public String token;
        public int port;
        /** 执行端云端 ID（10 位无分隔符）；局域网配对时由响应带回自动补齐。 */
        public String cloudId;
        /** 配对时使用的中继地址；为空用全局设置/默认。 */
        public String relayUrl;
        /** 最近一次成功通道：局域网 / 云端 / 空。 */
        public String lastChannel;
        public long lastSeen;

        public boolean hasLan() { return host != null && !host.trim().isEmpty(); }
        public boolean hasCloud() { return cloudId != null && !cloudId.trim().isEmpty(); }
        /** 通道徽标文案：双通道 / 局域网 / 云端。 */
        public String channelKind() {
            if (hasLan() && hasCloud()) return "双通道";
            if (hasCloud()) return "云端";
            return "局域网";
        }
    }

    private RemoteStore(Context app) {
        Context c = app;
        try { c = app.createDeviceProtectedStorageContext(); } catch (Throwable ignored) {}
        sp = c.getSharedPreferences("remote_store", Context.MODE_PRIVATE);
        migrateRelayPrefs();
    }

    /** 旧单中继地址迁移到主地址（主地址未设置时才迁），迁移后删旧键。 */
    private void migrateRelayPrefs() {
        try {
            String old = sp.getString(K_RELAY_URL, null);
            if (old == null) return;
            SharedPreferences.Editor ed = sp.edit();
            if (sp.getString(K_RELAY_PRIMARY, null) == null
                    && !old.trim().isEmpty()) {
                ed.putString(K_RELAY_PRIMARY, old.trim());
            }
            ed.remove(K_RELAY_URL).commit();
        } catch (Throwable ignored) {}
    }

    public static synchronized RemoteStore get(Context c) {
        if (INSTANCE == null) INSTANCE = new RemoteStore(c.getApplicationContext());
        return INSTANCE;
    }

    // ---------------- 执行端开关 / 名称 / 配对码 ----------------

    public synchronized boolean isExecutorEnabled() {
        return sp.getBoolean(K_ENABLED, false);
    }

    public synchronized void setExecutorEnabled(boolean enabled) {
        sp.edit().putBoolean(K_ENABLED, enabled).commit();
    }

    /** 执行端显示名：用户设置优先，其次机型名，都没有用应用名。 */
    public synchronized String executorName() {
        String name = sp.getString(K_EXECUTOR_NAME, null);
        if (name != null && !name.trim().isEmpty()) return name.trim();
        if (Build.MODEL != null && !Build.MODEL.trim().isEmpty()) return Build.MODEL.trim();
        return "时控红外遥控";
    }

    /** 传空则清除自定义名，回到默认（机型名）。 */
    public synchronized void setExecutorName(String name) {
        if (name == null || name.trim().isEmpty()) {
            sp.edit().remove(K_EXECUTOR_NAME).commit();
        } else {
            sp.edit().putString(K_EXECUTOR_NAME, name.trim()).commit();
        }
    }

    /** 当前配对码（6 位数字），没有则生成并保存。 */
    public synchronized String pairCode() {
        String code = sp.getString(K_PAIR_CODE, null);
        if (code == null || code.length() != 6) code = refreshPairCode();
        return code;
    }

    /** 重新生成配对码（旧码立即失效，已配对控制端的 token 不受影响）。 */
    public synchronized String refreshPairCode() {
        String code = String.format(Locale.US, "%06d", random.nextInt(1000000));
        sp.edit().putString(K_PAIR_CODE, code).commit();
        return code;
    }

    // ---------------- 云端身份 / 中继地址 ----------------

    /** 本机云端 ID（10 位易读字符，无分隔符存储），首次调用生成并持久化。 */
    public synchronized String executorId() {
        String id = normalizeCloudId(sp.getString(K_EXECUTOR_ID, null));
        if (id.length() != 10) {
            StringBuilder sb = new StringBuilder(10);
            for (int i = 0; i < 10; i++) {
                sb.append(ID_ALPHABET.charAt(random.nextInt(ID_ALPHABET.length())));
            }
            id = sb.toString();
            sp.edit().putString(K_EXECUTOR_ID, id).commit();
        }
        return id;
    }

    /** 本机作为控制端时的持久 ID（云端 auth/pair 路由用）。 */
    public synchronized String controllerId() {
        String id = sp.getString(K_CONTROLLER_ID, null);
        if (id == null || id.trim().isEmpty()) {
            id = "ctl_" + UUID.randomUUID().toString().replace("-", "");
            sp.edit().putString(K_CONTROLLER_ID, id).commit();
        }
        return id;
    }

    /** 主中继地址：用户已保存的地址优先；未设置返回空串（无默认中继）。
     *  旧版本已保存的地址原样保留，不清除。 */
    public synchronized String primaryRelayUrl() {
        String url = sp.getString(K_RELAY_PRIMARY, null);
        return url == null ? "" : url.trim();
    }

    /** 是否已配置任一中继（主或备）。 */
    public synchronized boolean hasRelay() {
        return !primaryRelayUrl().isEmpty() || !backupRelayUrl().isEmpty();
    }

    /** 保存主中继地址；传空清除（云端通道停用）。合法性由调用方先校验。 */
    public synchronized void setPrimaryRelayUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            sp.edit().remove(K_RELAY_PRIMARY).commit();
        } else {
            sp.edit().putString(K_RELAY_PRIMARY, url.trim()).commit();
        }
    }

    /** 备中继地址（Worker/自建）；未配置返回空串。 */
    public synchronized String backupRelayUrl() {
        String url = sp.getString(K_RELAY_BACKUP, null);
        return url == null ? "" : url.trim();
    }

    /** 保存备中继地址；传空清除（同时当前选中回主）。合法性由调用方先校验。 */
    public synchronized void setBackupRelayUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            sp.edit().remove(K_RELAY_BACKUP)
                    .putString(K_RELAY_ACTIVE, RELAY_PRIMARY).commit();
        } else {
            sp.edit().putString(K_RELAY_BACKUP, url.trim()).commit();
        }
    }

    /** 当前选中中继（控制端使用）：选中未配置时回退到已配置的另一中继。 */
    public synchronized String activeRelay() {
        boolean backupSet = !backupRelayUrl().isEmpty();
        boolean primarySet = !primaryRelayUrl().isEmpty();
        if (RELAY_BACKUP.equals(sp.getString(K_RELAY_ACTIVE, RELAY_PRIMARY))) {
            return backupSet ? RELAY_BACKUP : RELAY_PRIMARY;
        }
        return primarySet || !backupSet ? RELAY_PRIMARY : RELAY_BACKUP;
    }

    /** 手动切换当前中继（备未配置时切备无效，保持主）。 */
    public synchronized void setActiveRelay(String which) {
        String value = RELAY_BACKUP.equals(which) && !backupRelayUrl().isEmpty()
                ? RELAY_BACKUP : RELAY_PRIMARY;
        sp.edit().putString(K_RELAY_ACTIVE, value).commit();
    }

    /** 自动故障转移：当前中继连接/auth 阶段失败时自动切另一中继重试，默认开。 */
    public synchronized boolean autoFailover() {
        return sp.getBoolean(K_RELAY_AUTO_FAILOVER, true);
    }

    public synchronized void setAutoFailover(boolean enabled) {
        sp.edit().putBoolean(K_RELAY_AUTO_FAILOVER, enabled).commit();
    }

    /** 当前选中中继地址（兼容旧调用：保存执行端记录/页面展示用）。 */
    public synchronized String relayUrl() {
        return RELAY_BACKUP.equals(activeRelay())
                ? backupRelayUrl() : primaryRelayUrl();
    }

    /** 保存主中继地址（兼容旧调用）；传空清除。 */
    public synchronized void setRelayUrl(String url) {
        setPrimaryRelayUrl(url);
    }

    /**
     * 中继连接 URL 带 ?executorId= 查询参数：Worker 中继按此路由到对应
     * Durable Object，自建 relay.py 忽略查询参数。已有查询串时用 & 拼接。
     */
    public static String relayUrlWithExecutorId(String relay, String executorId) {
        if (relay == null) return "";
        String base = relay.trim();
        if (executorId == null || executorId.trim().isEmpty()) return base;
        if (base.contains("executorId=")) return base;
        return base + (base.contains("?") ? "&" : "?")
                + "executorId=" + executorId.trim();
    }

    /** 云端 ID 归一化：去分隔符/空格、转大写。输入容错（小写、带横线都能认）。 */
    public static String normalizeCloudId(String raw) {
        if (raw == null) return "";
        return raw.replace("-", "").replace(" ", "")
                .trim().toUpperCase(Locale.US);
    }

    /** 云端 ID 展示格式：XXXX-XXXX-XX。 */
    public static String formatCloudId(String raw) {
        String id = normalizeCloudId(raw);
        if (id.length() != 10) return id;
        return id.substring(0, 4) + "-" + id.substring(4, 8) + "-" + id.substring(8);
    }

    // ---------------- 控制端（执行端保存） ----------------

    public synchronized List<Controller> controllers() {
        List<Controller> out = new ArrayList<>();
        JSONArray arr = readArray(K_CONTROLLERS);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Controller c = new Controller();
            c.token = o.optString("token", "");
            c.name = o.optString("name", "");
            c.controllerId = o.optString("controllerId", "");
            c.lastSeen = o.optLong("lastSeen", 0L);
            if (!c.token.isEmpty()) out.add(c);
        }
        return out;
    }

    /** 配对成功时新增控制端，生成 32 字节 SecureRandom hex token 并返回。 */
    public synchronized String addController(String name) {
        return addController(name, "");
    }

    /**
     * 同上，带控制端 ID：同一 controllerId 重新配对时替换旧记录（旧 token 失效），
     * 避免局域网+云端两次配对在列表里堆两条。局域网与云端共用同一配对表与 token。
     */
    public synchronized String addController(String name, String controllerId) {
        byte[] buf = new byte[32];
        random.nextBytes(buf);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : buf) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        String token = sb.toString();

        Controller c = new Controller();
        c.token = token;
        c.name = name == null || name.trim().isEmpty() ? "未命名控制端" : name.trim();
        c.controllerId = controllerId == null ? "" : controllerId.trim();
        c.lastSeen = System.currentTimeMillis();

        List<Controller> list = controllers();
        if (!c.controllerId.isEmpty()) {
            list.removeIf(old -> c.controllerId.equals(old.controllerId));
        }
        list.add(c);
        writeControllers(list);
        return token;
    }

    public synchronized boolean validController(String token) {
        if (token == null || token.isEmpty()) return false;
        byte[] given = token.getBytes(StandardCharsets.UTF_8);
        for (Controller c : controllers()) {
            if (MessageDigest.isEqual(given, c.token.getBytes(StandardCharsets.UTF_8))) {
                return true;
            }
        }
        return false;
    }

    /** 更新控制端最近访问时间（每次鉴权成功调用，60 秒内不重复写盘）。 */
    public synchronized void touchController(String token) {
        if (token == null || token.isEmpty()) return;
        long now = System.currentTimeMillis();
        List<Controller> list = controllers();
        boolean changed = false;
        for (Controller c : list) {
            if (token.equals(c.token) && now - c.lastSeen >= 60000L) {
                c.lastSeen = now;
                changed = true;
            }
        }
        if (changed) writeControllers(list);
    }

    /** 解除配对：删掉该控制端，其 token 立即失效。 */
    public synchronized void removeController(String token) {
        if (token == null) return;
        List<Controller> list = controllers();
        list.removeIf(c -> token.equals(c.token));
        writeControllers(list);
    }

    private void writeControllers(List<Controller> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Controller c : list) {
                JSONObject o = new JSONObject();
                o.put("token", c.token);
                o.put("name", c.name == null ? "" : c.name);
                o.put("controllerId", c.controllerId == null ? "" : c.controllerId);
                o.put("lastSeen", c.lastSeen);
                arr.put(o);
            }
            sp.edit().putString(K_CONTROLLERS, arr.toString()).commit();
        } catch (Throwable ignored) {}
    }

    // ---------------- 执行端（控制端保存） ----------------

    public synchronized List<Executor> executors() {
        List<Executor> out = new ArrayList<>();
        JSONArray arr = readArray(K_EXECUTORS);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Executor e = new Executor();
            e.id = o.optString("id", "");
            e.name = o.optString("name", "");
            e.host = o.optString("host", "");
            e.port = o.optInt("port", RemoteServer.PORT);
            e.token = o.optString("token", "");
            e.cloudId = normalizeCloudId(o.optString("cloudId", ""));
            e.relayUrl = o.optString("relayUrl", "");
            e.lastChannel = o.optString("lastChannel", "");
            e.lastSeen = o.optLong("lastSeen", 0L);
            if (!e.id.isEmpty() && (e.hasLan() || e.hasCloud())) out.add(e);
        }
        return out;
    }

    /**
     * 保存配对成功的执行端。同 host+port 已存在则更新名称/token（重新配对场景），
     * id 保持不变；否则新建。返回保存后的 Executor。
     */
    public synchronized Executor saveExecutor(String name, String host, int port, String token) {
        return saveExecutor(name, host, port, token, "", "");
    }

    /**
     * 双通道保存：先按 cloudId 找已有记录（云端配对后局域网再配对、或反之，
     * 合并成一条双通道），再按 host+port 找；都没有才新建。
     * host/cloudId 传空表示该通道本次无信息，不清掉已有值。
     */
    public synchronized Executor saveExecutor(String name, String host, int port,
                                              String token, String cloudId,
                                              String relayUrl) {
        String h = host == null ? "" : host.trim();
        String cid = normalizeCloudId(cloudId);
        List<Executor> list = executors();
        Executor target = null;
        if (!cid.isEmpty()) {
            for (Executor e : list) {
                if (cid.equals(e.cloudId)) { target = e; break; }
            }
        }
        if (target == null && !h.isEmpty()) {
            for (Executor e : list) {
                if (h.equals(e.host) && port == e.port) { target = e; break; }
            }
        }
        if (target == null) {
            target = new Executor();
            target.id = "exec_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            target.host = "";
            target.cloudId = "";
            target.relayUrl = "";
            target.lastChannel = "";
            list.add(target);
        }
        String fallback = !h.isEmpty() ? h : formatCloudId(cid);
        target.name = name == null || name.trim().isEmpty() ? fallback : name.trim();
        if (!h.isEmpty()) {
            target.host = h;
            target.port = port > 0 ? port : RemoteServer.PORT;
        }
        if (!cid.isEmpty()) target.cloudId = cid;
        if (relayUrl != null && !relayUrl.trim().isEmpty()) {
            target.relayUrl = relayUrl.trim();
        }
        target.token = token == null ? "" : token;
        target.lastSeen = System.currentTimeMillis();
        writeExecutors(list);
        return target;
    }

    /** 云端配对保存（无局域网地址）。 */
    public synchronized Executor saveCloudExecutor(String name, String cloudId,
                                                   String token, String relayUrl) {
        return saveExecutor(name, "", RemoteServer.PORT, token, cloudId, relayUrl);
    }

    public synchronized void removeExecutor(String id) {
        if (id == null) return;
        List<Executor> list = executors();
        list.removeIf(e -> id.equals(e.id));
        writeExecutors(list);
    }

    public synchronized Executor findExecutor(String id) {
        if (id == null) return null;
        for (Executor e : executors()) if (id.equals(e.id)) return e;
        return null;
    }

    /** 执行端 IP/名称变化时更新地址（token 不变），并刷新 lastSeen。 */
    public synchronized void updateExecutor(String id, String name, String host, int port) {
        if (id == null) return;
        List<Executor> list = executors();
        boolean changed = false;
        for (Executor e : list) {
            if (id.equals(e.id)) {
                if (name != null && !name.trim().isEmpty()) e.name = name.trim();
                if (host != null && !host.trim().isEmpty()) e.host = host.trim();
                if (port > 0) e.port = port;
                e.lastSeen = System.currentTimeMillis();
                changed = true;
            }
        }
        if (changed) writeExecutors(list);
    }

    /**
     * 局域网响应带回 executorId 时补齐云端通道（局域网配对过的自动形成双通道），
     * 并可顺带更新名称。cloudId 为空不做事。
     */
    public synchronized void updateExecutorCloud(String id, String name, String cloudId) {
        String cid = normalizeCloudId(cloudId);
        if (id == null || cid.isEmpty()) return;
        List<Executor> list = executors();
        boolean changed = false;
        for (Executor e : list) {
            if (id.equals(e.id)) {
                if (!cid.equals(e.cloudId)) { e.cloudId = cid; changed = true; }
                if (name != null && !name.trim().isEmpty()
                        && !name.trim().equals(e.name)) {
                    e.name = name.trim();
                    changed = true;
                }
                e.lastSeen = System.currentTimeMillis();
                changed = true;
            }
        }
        if (changed) writeExecutors(list);
    }

    /** 记录最近一次成功通道（局域网/云端），供列表徽标展示。 */
    public synchronized void updateExecutorChannel(String id, String channel) {
        if (id == null || channel == null || channel.isEmpty()) return;
        List<Executor> list = executors();
        boolean changed = false;
        for (Executor e : list) {
            if (id.equals(e.id) && !channel.equals(e.lastChannel)) {
                e.lastChannel = channel;
                e.lastSeen = System.currentTimeMillis();
                changed = true;
            }
        }
        if (changed) writeExecutors(list);
    }

    private void writeExecutors(List<Executor> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Executor e : list) {
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("name", e.name == null ? "" : e.name);
                o.put("host", e.host == null ? "" : e.host);
                o.put("port", e.port);
                o.put("token", e.token == null ? "" : e.token);
                o.put("cloudId", e.cloudId == null ? "" : e.cloudId);
                o.put("relayUrl", e.relayUrl == null ? "" : e.relayUrl);
                o.put("lastChannel", e.lastChannel == null ? "" : e.lastChannel);
                o.put("lastSeen", e.lastSeen);
                arr.put(o);
            }
            sp.edit().putString(K_EXECUTORS, arr.toString()).commit();
        } catch (Throwable ignored) {}
    }

    private JSONArray readArray(String key) {
        try {
            String s = sp.getString(key, null);
            if (s != null && !s.isEmpty()) return new JSONArray(s);
        } catch (Throwable ignored) {}
        return new JSONArray();
    }
}
