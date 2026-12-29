// 时控红外遥控 · 云端中继服务（timeir-relay）Cloudflare Workers 版
//
// 与 ../relay.py 完全相同的转发协议，部署在 Cloudflare Workers +
// Durable Objects 上，作为自建中继的备用。每个 executorId 一个
// Durable Object 房间（RelayRoom），WebSocket 使用 Hibernation API
// （ctx.acceptWebSocket），空闲时房间可休眠、不占时长。
//
// 路由注意：WS 连接建立时中继还不知道 executorId（它在首帧 auth/pair
// 里），而 Durable Object 房间必须在连接建立时选定、之后无法迁移，
// 因此连接 URL 必须带查询参数 ?executorId=<执行端ID> 来选房间：
//   wss://relay2.example.com/ws?executorId=<执行端ID>
// 首帧里的 executorId 必须与查询参数一致，否则拒绝并关闭连接。
// 主中继 relay.py 会忽略查询参数，同一格式的 URL 两边都能用。
// GET / 与 GET /health 不需要 executorId，由 Worker 入口直接回答。
//
// 中继只做转发：不存储指令、不校验 token / 配对码（均由执行端校验），
// 日志不记录 token、配对码与指令内容，id 只打前 8 位。

const SERVICE = "timeir-relay";
const VERSION = "1.0.0";

// 与 relay.py 默认值一致（relay.py 可用环境变量改，这里改常量后重新部署）
const IDLE_TIMEOUT_MS = 90_000; // 无任何消息帧多久断开
const AUTH_TIMEOUT_MS = 30_000; // 等执行端回 auth/pair 结果的上限
const MAX_MESSAGE_BYTES = 1024 * 1024; // 单条消息上限 1MB
const MAX_CONNECTIONS_PER_ROOM = 512; // relay.py 是全局 512，这里是每房间
const MAX_PENDING_REQUESTS = 1000; // 每个 controller 在途 request 上限

function log(event, fields) {
  const parts = [event];
  if (fields) {
    for (const [k, v] of Object.entries(fields)) parts.push(`${k}=${v}`);
  }
  console.log(parts.join(" "));
}

// 日志里只打 id 前缀，避免完整 executorId 出现在日志中
function shortId(value) {
  if (!value) return "-";
  const s = String(value);
  return s.length > 8 ? s.slice(0, 8) + "…" : s;
}

function validId(value) {
  return typeof value === "string" && value.length > 0 && value.length <= 128;
}

function jsonResponse(status, obj) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
    },
  });
}

// ---------------------------------------------------------------------------
// Worker 入口：健康检查直接回答；/ws 按 ?executorId= 路由到房间
// ---------------------------------------------------------------------------
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method !== "GET") {
      return jsonResponse(405, { ok: false, error: "method_not_allowed" });
    }
    if (url.pathname === "/" || url.pathname === "/health") {
      return jsonResponse(200, { ok: true, service: SERVICE, version: VERSION });
    }
    if (url.pathname !== "/ws") {
      return jsonResponse(404, { ok: false, error: "not_found" });
    }
    const upgrade = (request.headers.get("Upgrade") || "").toLowerCase();
    if (!upgrade.includes("websocket")) {
      return jsonResponse(400, { ok: false, error: "websocket_upgrade_required" });
    }
    const executorId = url.searchParams.get("executorId");
    if (!validId(executorId)) {
      // 没有 executorId 就选不了房间，拒绝（health 不受影响）
      return jsonResponse(400, { ok: false, error: "executorId_required" });
    }
    if (!env.RELAY) {
      return jsonResponse(500, { ok: false, error: "relay_binding_missing" });
    }
    const stub = env.RELAY.get(env.RELAY.idFromName(executorId));
    return stub.fetch(request);
  },
};

// ---------------------------------------------------------------------------
// 房间：一个 executorId 一个实例。连接登记表不放内存（休眠后会丢），
// 每次都从 ctx.getWebSockets() + 每条连接的附件（serializeAttachment）
// 现场推导；附件里存角色状态，休眠唤醒后仍在。
// 在途 request 放 DO 存储（pending 键），执行端断线时要逐个回失败，
// 休眠期间也不能丢。
// ---------------------------------------------------------------------------
export class RelayRoom {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
    this.queue = Promise.resolve(); // 串行处理消息/关闭/alarm，避免存储读写交错
    this.pendingCache = null; // 在途 request 的内存缓存，写穿到存储
  }

  // -- 连接接入 -------------------------------------------------------------
  async fetch(request) {
    const url = new URL(request.url);
    const executorId = url.searchParams.get("executorId");
    const upgrade = (request.headers.get("Upgrade") || "").toLowerCase();
    if (!upgrade.includes("websocket")) {
      return jsonResponse(400, { ok: false, error: "websocket_upgrade_required" });
    }
    if (!validId(executorId)) {
      return jsonResponse(400, { ok: false, error: "executorId_required" });
    }
    if (this.ctx.getWebSockets().length >= MAX_CONNECTIONS_PER_ROOM) {
      return jsonResponse(503, { ok: false, error: "too_many_connections" });
    }
    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    // Hibernation API：不要用 server.accept()，那会让房间一直占时长
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({
      role: null, // null | "executor" | "controller"
      executorId,
      controllerId: null,
      authorized: false, // controller 已被执行端放行
      pendingAuthSince: null,
      pendingPairSince: null,
      pairExecutorId: null, // 同连接配对后 auth 时校验一致
      pairControllerId: null,
      lastSeen: Date.now(),
      replaced: false, // 已被同 id 新连接顶掉，清理时不误发 offline
      cleaned: false,
      dead: false,
    });
    log("ws_connect", { executor: shortId(executorId) });
    this.enqueue(() => this.scheduleAlarm());
    return new Response(null, { status: 101, webSocket: client });
  }

  // -- Hibernation 事件入口 ---------------------------------------------------
  async webSocketMessage(ws, message) {
    return this.enqueue(() => this.handleMessage(ws, message));
  }

  async webSocketClose(ws, code, reason) {
    return this.enqueue(async () => {
      await this.cleanup(ws);
      await this.scheduleAlarm();
    });
  }

  async webSocketError(ws, error) {
    return this.enqueue(async () => {
      const state = this.getState(ws);
      log("ws_error", {
        role: state && state.role ? state.role : "-",
        executor: shortId(state && state.executorId),
      });
      await this.cleanup(ws);
      await this.scheduleAlarm();
    });
  }

  // 空闲/认证/配对超时靠 alarm 检查：房间休眠时 alarm 能把它唤醒。
  // 注意 WS 协议层 ping 由运行时自动回 pong、不进 webSocketMessage，
  // 所以 lastSeen 只被消息帧刷新——客户端必须发应用层
  // {"type":"ping"} 保活（建议 25~30 秒一次），只靠 WS ping 会被
  // 当作空闲在 90 秒后断开。alarm 只在最近的截止时间触发，活跃连接
  // 发消息时会把 alarm 往后推，房间平时保持休眠、不占时长。
  async alarm() {
    return this.enqueue(async () => {
      const now = Date.now();
      for (const { ws, state } of this.liveSockets()) {
        if (state.pendingAuthSince && now - state.pendingAuthSince > AUTH_TIMEOUT_MS) {
          state.pendingAuthSince = null;
          this.saveState(ws, state);
          this.sendError(ws, "auth_timeout", "执行端未在时限内回应认证");
          log("auth_timeout", {
            executor: shortId(state.executorId),
            controller: shortId(state.controllerId),
          });
          await this.closeSocket(ws, 1001, "auth_timeout");
        } else if (
          state.pendingPairSince &&
          now - state.pendingPairSince > AUTH_TIMEOUT_MS
        ) {
          // 等配对结果超时：报错但保留连接，可重试配对
          state.pendingPairSince = null;
          this.saveState(ws, state);
          this.sendError(ws, "pair_timeout", "执行端未在时限内回应配对，可重试");
          log("pair_timeout", {
            executor: shortId(state.pairExecutorId),
            controller: shortId(state.pairControllerId),
          });
        } else if (now - state.lastSeen > IDLE_TIMEOUT_MS) {
          await this.closeSocket(ws, 1001, "idle_timeout");
        }
      }
      await this.scheduleAlarm();
    });
  }

  enqueue(fn) {
    const run = async () => {
      try {
        await fn();
      } catch (err) {
        // 只记事件名，不记消息内容
        log("internal_error", { name: err && err.name ? err.name : "Error" });
      }
    };
    this.queue = this.queue.then(run, run);
    return this.queue;
  }

  // -- 连接状态（附件） -------------------------------------------------------
  getState(ws) {
    try {
      return ws.deserializeAttachment() || null;
    } catch (e) {
      return null;
    }
  }

  saveState(ws, state) {
    try {
      ws.serializeAttachment(state);
    } catch (e) {
      // 连接已关闭时附件可能写不进去，忽略
    }
  }

  // 仍有效的连接：排除已顶掉/已清理/已关闭的
  liveSockets() {
    const out = [];
    for (const ws of this.ctx.getWebSockets()) {
      const state = this.getState(ws);
      if (!state || state.replaced || state.cleaned || state.dead) continue;
      out.push({ ws, state });
    }
    return out;
  }

  findExecutor() {
    const list = this.liveSockets().filter((c) => c.state.role === "executor");
    return list.length ? list[list.length - 1] : null;
  }

  findController(controllerId) {
    const list = this.liveSockets().filter(
      (c) => c.state.role === "controller" && c.state.controllerId === controllerId
    );
    return list.length ? list[list.length - 1] : null;
  }

  authorizedControllers() {
    return this.liveSockets().filter(
      (c) => c.state.role === "controller" && c.state.authorized
    );
  }

  // -- 发送 -------------------------------------------------------------------
  sendJson(ws, obj) {
    try {
      ws.send(JSON.stringify(obj));
      return true;
    } catch (e) {
      return false;
    }
  }

  sendError(ws, code, message) {
    this.sendJson(ws, { type: "error", code, message });
  }

  // 主动关闭一条连接并立即做清理（不依赖 webSocketClose 是否随后触发，
  // 清理本身幂等，重复触发无副作用）
  async closeSocket(ws, code, reason) {
    try {
      ws.close(code, reason);
    } catch (e) {
      // 已关闭则忽略
    }
    await this.cleanup(ws);
  }

  // -- 在途 request（DO 存储，休眠不丢） ---------------------------------------
  async loadPending() {
    if (this.pendingCache === null) {
      const stored = await this.ctx.storage.get("pending");
      this.pendingCache = Array.isArray(stored) ? stored : [];
    }
    return this.pendingCache;
  }

  async savePending() {
    await this.ctx.storage.put("pending", this.pendingCache || []);
  }

  pendingKey(controllerId, reqId) {
    return controllerId + "\n" + JSON.stringify(reqId);
  }

  // -- 超时 alarm 调度 ----------------------------------------------------------
  async scheduleAlarm() {
    let earliest = null;
    for (const { state } of this.liveSockets()) {
      const deadlines = [state.lastSeen + IDLE_TIMEOUT_MS];
      if (state.pendingAuthSince) deadlines.push(state.pendingAuthSince + AUTH_TIMEOUT_MS);
      if (state.pendingPairSince) deadlines.push(state.pendingPairSince + AUTH_TIMEOUT_MS);
      for (const d of deadlines) {
        if (earliest === null || d < earliest) earliest = d;
      }
    }
    const current = await this.ctx.storage.getAlarm();
    if (earliest === null) {
      if (current !== null) await this.ctx.storage.deleteAlarm();
      return;
    }
    // 截止时间提前了必须立刻改；往后推则攒够 5 秒再改，
    // 免得每条消息都写一次 alarm（alarm 提前触发时检查后会再排）
    if (
      current === null ||
      earliest < current - 1000 ||
      earliest > current + 5000
    ) {
      await this.ctx.storage.setAlarm(Math.max(earliest, Date.now() + 1000));
    }
  }

  // -- 消息分发 -----------------------------------------------------------------
  async handleMessage(ws, message) {
    const state = this.getState(ws);
    if (!state || state.replaced || state.cleaned || state.dead) return;
    state.lastSeen = Date.now();
    this.saveState(ws, state);

    let text;
    if (typeof message === "string") {
      // 单条消息上限 1MB，超限关闭连接（close code 1009）
      if (
        message.length > MAX_MESSAGE_BYTES ||
        new TextEncoder().encode(message).length > MAX_MESSAGE_BYTES
      ) {
        await this.closeSocket(ws, 1009, "message_too_large");
        await this.scheduleAlarm();
        return;
      }
      text = message;
    } else {
      // binary 帧按 UTF-8 JSON 宽容处理，与 relay.py 一致
      const bytes = new Uint8Array(message);
      if (bytes.length > MAX_MESSAGE_BYTES) {
        await this.closeSocket(ws, 1009, "message_too_large");
        await this.scheduleAlarm();
        return;
      }
      try {
        text = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
      } catch (e) {
        await this.closeSocket(ws, 1007, "invalid_utf8");
        await this.scheduleAlarm();
        return;
      }
    }

    let msg;
    try {
      msg = JSON.parse(text);
    } catch (e) {
      this.sendError(ws, "bad_json", "消息不是合法 JSON");
      await this.closeSocket(ws, 1007, "bad_json");
      await this.scheduleAlarm();
      return;
    }
    if (!msg || typeof msg !== "object" || Array.isArray(msg) || typeof msg.type !== "string") {
      this.sendError(ws, "bad_request", "消息缺少 type");
      await this.closeSocket(ws, 1007, "bad_request");
      await this.scheduleAlarm();
      return;
    }

    const close = await this.dispatch(ws, state, msg);
    if (close) await this.closeSocket(ws, close[0], close[1]);
    await this.scheduleAlarm();
  }

  // 返回 [code, reason] 表示处理完关闭本连接，返回 null 保留连接
  async dispatch(ws, state, msg) {
    // 应用层心跳：任何阶段都可发（WS 协议层 ping 由运行时回 pong）
    if (msg.type === "ping") {
      this.sendJson(ws, { type: "pong" });
      return null;
    }
    if (state.role === "executor") return this.onExecutorMsg(ws, state, msg);
    if (state.role === "controller" && state.authorized) {
      return this.onControllerMsg(ws, state, msg);
    }
    // 未认证阶段：只接受 executor/controller 的 auth 与 controller 的 pair
    if (msg.type === "auth" && msg.role === "executor") {
      return this.onExecutorAuth(ws, state, msg);
    }
    if (msg.type === "auth" && msg.role === "controller") {
      return this.onControllerAuth(ws, state, msg);
    }
    if (msg.type === "pair") return this.onPair(ws, state, msg);
    if (msg.type === "request") {
      this.sendError(ws, "unauthorized", "尚未通过执行端认证");
      return null;
    }
    this.sendError(ws, "bad_request", "未认证阶段不支持该消息");
    return [1000, "bad_request"];
  }

  // -- 执行端 -------------------------------------------------------------------
  async onExecutorAuth(ws, state, msg) {
    if (!validId(msg.executorId)) {
      this.sendError(ws, "bad_request", "executorId 无效");
      return [1000, "bad_request"];
    }
    if (msg.executorId !== state.executorId) {
      // 首帧 id 必须与连接 URL 的 ?executorId= 一致（房间已按它选定）
      this.sendError(ws, "bad_request", "executorId 与连接参数不一致");
      return [1000, "bad_request"];
    }
    if (state.role !== null) {
      this.sendError(ws, "bad_request", "连接已绑定角色");
      return [1000, "bad_request"];
    }
    const old = this.findExecutor();
    const watchers = this.authorizedControllers();
    state.role = "executor";
    this.saveState(ws, state);
    if (!this.sendJson(ws, { type: "auth_result", ok: true })) {
      return [1000, "send_failed"];
    }
    log("executor_online", {
      executor: shortId(state.executorId),
      replaced: Boolean(old && old.ws !== ws),
    });
    for (const c of watchers) {
      this.sendJson(c.ws, {
        type: "presence",
        executorId: state.executorId,
        online: true,
      });
    }
    if (old && old.ws !== ws) {
      // 顶号：先标记旧连接已被顶替，其清理不会误发 offline
      old.state.replaced = true;
      this.saveState(old.ws, old.state);
      await this.closeSocket(old.ws, 1000, "replaced_by_new_connection");
    }
    return null;
  }

  async onExecutorMsg(ws, state, msg) {
    const mtype = msg.type;
    if (mtype === "auth_result" || mtype === "pair_result" || mtype === "response") {
      const controllerId = msg.controllerId;
      if (!validId(controllerId)) return null;
      if (mtype === "response") {
        const pending = await this.loadPending();
        const key = this.pendingKey(controllerId, msg.reqId);
        const before = pending.length;
        this.pendingCache = pending.filter(
          (p) => this.pendingKey(p.controllerId, p.reqId) !== key
        );
        if (this.pendingCache.length !== before) await this.savePending();
      }
      const target = this.findController(controllerId);
      if (!target) {
        log("drop_no_controller", {
          type: mtype,
          executor: shortId(state.executorId),
          controller: shortId(controllerId),
        });
        return null;
      }
      if (mtype === "auth_result") {
        return this.relayAuthResult(ws, state, target, msg);
      }
      if (mtype === "pair_result") {
        target.state.pendingPairSince = null;
        this.saveState(target.ws, target.state);
        this.sendJson(target.ws, msg); // 原样转发（含 token，仅内存转发不落日志）
        log("pair_result", {
          executor: shortId(state.executorId),
          controller: shortId(controllerId),
          ok: Boolean(msg.ok),
        });
        return null;
      }
      // response：转发时去掉 controllerId，controller 只需 reqId 对应请求
      const out = { ...msg };
      delete out.controllerId;
      this.sendJson(target.ws, out);
      return null;
    }
    // 执行端发来的其它消息忽略（不回错，避免干扰其状态机）
    log("executor_unknown_type", {
      type: mtype,
      executor: shortId(state.executorId),
    });
    return null;
  }

  async relayAuthResult(ws, state, target, msg) {
    if (!target.state.pendingAuthSince) return null; // 非待认证状态的重复结果，忽略
    target.state.pendingAuthSince = null;
    const ok = Boolean(msg.ok);
    log("controller_auth_result", {
      executor: shortId(state.executorId),
      controller: shortId(target.state.controllerId),
      ok,
    });
    if (ok) {
      target.state.authorized = true;
      this.saveState(target.ws, target.state);
      // 放行后紧跟一条 presence online:true
      this.sendJson(target.ws, {
        type: "auth_result",
        ok: true,
        executorId: state.executorId,
      });
      this.sendJson(target.ws, {
        type: "presence",
        executorId: state.executorId,
        online: true,
      });
      return null;
    }
    this.saveState(target.ws, target.state);
    const out = { type: "auth_result", ok: false };
    if (typeof msg.message === "string") out.message = msg.message;
    this.sendJson(target.ws, out);
    await this.closeSocket(target.ws, 1000, "auth_rejected");
    return null;
  }

  // -- 控制端：配对 ---------------------------------------------------------------
  async onPair(ws, state, msg) {
    const { executorId, controllerId } = msg;
    if (!validId(executorId) || !validId(controllerId) || !("code" in msg)) {
      this.sendError(ws, "bad_request", "pair 缺少 executorId/controllerId/code");
      return [1000, "bad_request"];
    }
    if (executorId !== state.executorId) {
      this.sendError(ws, "bad_request", "executorId 与连接参数不一致");
      return [1000, "bad_request"];
    }
    if (state.pendingPairSince || state.pendingAuthSince) {
      this.sendError(ws, "busy", "已有配对/认证在进行中");
      return null;
    }
    const executor = this.findExecutor();
    if (!executor) {
      // 配对时执行端不在线：回 error 但保留连接，可等其上线后重试 pair
      this.sendError(ws, "executor_offline", "执行端不在线");
      log("pair_offline", {
        executor: shortId(executorId),
        controller: shortId(controllerId),
      });
      return null;
    }
    const old = this.findController(controllerId);
    state.role = "controller";
    state.controllerId = controllerId;
    state.pairExecutorId = executorId;
    state.pairControllerId = controllerId;
    state.pendingPairSince = Date.now();
    this.saveState(ws, state);
    if (old && old.ws !== ws) {
      old.state.replaced = true;
      this.saveState(old.ws, old.state);
      await this.closeSocket(old.ws, 1000, "replaced_by_new_connection");
    }
    if (!this.sendJson(executor.ws, msg)) {
      // 原样转发，code 由执行端校验；发送失败按执行端不在线处理，保留连接
      state.pendingPairSince = null;
      this.saveState(ws, state);
      this.sendError(ws, "executor_offline", "执行端不在线");
      return null;
    }
    log("pair_forward", {
      executor: shortId(executorId),
      controller: shortId(controllerId),
    });
    return null;
  }

  // -- 控制端：认证 ---------------------------------------------------------------
  async onControllerAuth(ws, state, msg) {
    const { executorId, controllerId } = msg;
    if (!validId(executorId) || !validId(controllerId)) {
      this.sendError(ws, "bad_request", "auth 缺少 executorId/controllerId");
      return [1000, "bad_request"];
    }
    if (executorId !== state.executorId) {
      this.sendError(ws, "bad_request", "executorId 与连接参数不一致");
      return [1000, "bad_request"];
    }
    // 同连接配对后 auth：必须与配对时的 id 一致
    if (
      state.pairControllerId &&
      (executorId !== state.pairExecutorId || controllerId !== state.pairControllerId)
    ) {
      this.sendError(ws, "bad_request", "auth 与配对的 id 不一致");
      return [1000, "bad_request"];
    }
    if (state.pendingAuthSince || state.pendingPairSince) {
      this.sendError(ws, "busy", "已有配对/认证在进行中");
      return null;
    }
    const executor = this.findExecutor();
    if (!executor) {
      // auth 时执行端不在线：回 error 并关闭连接
      this.sendError(ws, "executor_offline", "执行端不在线");
      log("controller_auth_offline", {
        executor: shortId(executorId),
        controller: shortId(controllerId),
      });
      return [1000, "executor_offline"];
    }
    const old = this.findController(controllerId);
    state.role = "controller";
    state.controllerId = controllerId;
    state.pendingAuthSince = Date.now();
    this.saveState(ws, state);
    if (old && old.ws !== ws) {
      old.state.replaced = true;
      this.saveState(old.ws, old.state);
      await this.closeSocket(old.ws, 1000, "replaced_by_new_connection");
    }
    if (!this.sendJson(executor.ws, msg)) {
      // 原样转发，token 由执行端校验，中继不校验；发送失败按不在线关闭
      state.pendingAuthSince = null;
      this.saveState(ws, state);
      this.sendError(ws, "executor_offline", "执行端不在线");
      return [1000, "executor_offline"];
    }
    log("controller_auth_forward", {
      executor: shortId(executorId),
      controller: shortId(controllerId),
    });
    return null;
  }

  // -- 控制端：已放行 ---------------------------------------------------------------
  async onControllerMsg(ws, state, msg) {
    if (msg.type !== "request") {
      this.sendError(ws, "unknown_type", "不支持的消息类型");
      return null;
    }
    const reqId = msg.reqId;
    const method = msg.method;
    if (reqId === undefined || reqId === null || typeof method !== "string" || !method) {
      this.sendError(ws, "bad_request", "request 缺少 reqId/method");
      return null;
    }
    const executor = this.findExecutor();
    if (!executor) {
      // 执行端已断线：用 response 回失败，让控制端的请求能及时结束
      this.sendJson(ws, {
        type: "response",
        reqId,
        ok: false,
        code: "executor_offline",
        message: "执行端不在线",
      });
      return null;
    }
    const pending = await this.loadPending();
    const mine = pending.filter((p) => p.controllerId === state.controllerId).length;
    const key = this.pendingKey(state.controllerId, reqId);
    const isDuplicate = pending.some(
      (p) => this.pendingKey(p.controllerId, p.reqId) === key
    );
    if (mine >= MAX_PENDING_REQUESTS) {
      this.sendJson(ws, {
        type: "response",
        reqId,
        ok: false,
        code: "too_many_requests",
        message: "在途请求过多",
      });
      return null;
    }
    if (!isDuplicate) {
      pending.push({ controllerId: state.controllerId, reqId });
      await this.savePending();
    }
    const out = { ...msg };
    out.controllerId = state.controllerId; // 以连接绑定的 id 为准，防伪造
    if (!("params" in out)) out.params = {};
    if (!this.sendJson(executor.ws, out)) {
      this.pendingCache = (await this.loadPending()).filter(
        (p) => this.pendingKey(p.controllerId, p.reqId) !== key
      );
      await this.savePending();
      this.sendJson(ws, {
        type: "response",
        reqId,
        ok: false,
        code: "executor_offline",
        message: "执行端不在线",
      });
    }
    return null;
  }

  // -- 清理 -----------------------------------------------------------------------
  async cleanup(ws) {
    const state = this.getState(ws);
    if (!state || state.cleaned) return;
    // 是否仍是当前登记连接：被新连接顶替的旧连接清理时不误发 offline、
    // 不清在途请求（在途请求归新连接）
    const others = this.liveSockets().filter((c) => c.ws !== ws);
    const wasCurrentExecutor =
      state.role === "executor" &&
      !state.replaced &&
      !others.some((c) => c.state.role === "executor");
    const wasCurrentController =
      state.role === "controller" &&
      !state.replaced &&
      !others.some(
        (c) =>
          c.state.role === "controller" &&
          c.state.controllerId === state.controllerId
      );
    state.cleaned = true;
    state.dead = true;
    this.saveState(ws, state);
    if (state.role) {
      log("disconnect", {
        role: state.role,
        executor: shortId(state.executorId),
        controller: shortId(state.controllerId),
        current:
          state.role === "executor" ? wasCurrentExecutor : wasCurrentController,
      });
    }
    if (wasCurrentExecutor) {
      // 在途请求逐个回失败 + 通知已放行 controller 执行端下线
      // （controller 连接保留，等执行端重连后收到 online:true 即可继续）
      const failReqs = await this.loadPending();
      this.pendingCache = [];
      if (failReqs.length) await this.savePending();
      for (const p of failReqs) {
        const target = this.findController(p.controllerId);
        if (target) {
          this.sendJson(target.ws, {
            type: "response",
            reqId: p.reqId,
            ok: false,
            code: "executor_offline",
            message: "执行端已断线",
          });
        }
      }
      const notify = this.authorizedControllers();
      for (const c of notify) {
        this.sendJson(c.ws, {
          type: "presence",
          executorId: state.executorId,
          online: false,
        });
      }
      log("executor_offline", {
        executor: shortId(state.executorId),
        notified: notify.length,
      });
    }
    if (wasCurrentController) {
      const pending = await this.loadPending();
      const kept = pending.filter((p) => p.controllerId !== state.controllerId);
      if (kept.length !== pending.length) {
        this.pendingCache = kept;
        await this.savePending();
      }
    }
  }
}
