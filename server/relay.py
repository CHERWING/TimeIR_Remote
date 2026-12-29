#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
时控红外遥控 · 云端中继服务（timeir-relay）

单文件、仅 Python 3 标准库。监听 127.0.0.1:8766（HOST/PORT 环境变量可改），
由 Nginx 反向代理对外提供 wss://relay.example.com/ws。

中继只做转发：不存储指令、不校验 token / 配对码（均由执行端校验），
日志不记录 token、配对码与指令内容。

协议（WS /ws，JSON 文本帧）见同目录 README.md。
"""

import base64
import hashlib
import json
import os
import select
import signal
import socket
import socketserver
import sys
import threading
import time
from datetime import datetime

SERVICE = "timeir-relay"
VERSION = "1.0.0"
WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

HOST = os.environ.get("HOST", "127.0.0.1")
PORT = int(os.environ.get("PORT", "8766"))
IDLE_TIMEOUT = float(os.environ.get("IDLE_TIMEOUT", "90"))      # 无任何帧多少秒断开
PING_INTERVAL = float(os.environ.get("PING_INTERVAL", "30"))    # 空闲多久由中继发 WS ping
AUTH_TIMEOUT = float(os.environ.get("AUTH_TIMEOUT", "30"))      # 等执行端回 auth/pair 结果的上限
MAX_FRAME = int(os.environ.get("MAX_FRAME", str(1024 * 1024)))  # 单条消息上限 1MB
MAX_CONNECTIONS = int(os.environ.get("MAX_CONNECTIONS", "512"))
MAX_HEADER = 16 * 1024
MAX_PENDING_REQUESTS = 1000  # 每个 controller 在途 request 上限


def log(event, **kw):
    parts = ["[%s]" % datetime.now().strftime("%Y-%m-%d %H:%M:%S"), event]
    for k, v in kw.items():
        parts.append("%s=%s" % (k, v))
    print(" ".join(parts), flush=True)


def short_id(value):
    """日志里只打 id 前缀，避免完整 executorId 出现在日志中。"""
    if not value:
        return "-"
    s = str(value)
    return s[:8] + "…" if len(s) > 8 else s


def valid_id(value):
    return isinstance(value, str) and 0 < len(value) <= 128


# ---------------------------------------------------------------------------
# 房间登记表（全局状态，全部经 LOCK 保护；发送动作一律在锁外做）
# ---------------------------------------------------------------------------
LOCK = threading.Lock()
EXECUTORS = {}    # executorId -> Conn
CONTROLLERS = {}  # (executorId, controllerId) -> Conn（待认证/配对中/已放行都登记）
PENDING = {}      # (executorId, controllerId, reqKey) -> True（在途 request，执行端断线时回失败）
CONN_COUNT = [0]


class CloseError(Exception):
    def __init__(self, code=1000, reason=""):
        super().__init__(reason)
        self.code = code
        self.reason = reason


def encode_frame(opcode, payload=b""):
    if isinstance(payload, str):
        payload = payload.encode("utf-8")
    header = bytearray()
    header.append(0x80 | opcode)
    n = len(payload)
    if n < 126:
        header.append(n)
    elif n < 65536:
        header.append(126)
        header += n.to_bytes(2, "big")
    else:
        header.append(127)
        header += n.to_bytes(8, "big")
    return bytes(header) + payload


class Conn:
    """一条 TCP 连接：先解析 HTTP 头，/ws 则升级为 WebSocket 后进入消息循环。"""

    def __init__(self, sock, addr):
        self.sock = sock
        self.addr = addr
        self.buf = bytearray()
        self.send_lock = threading.Lock()
        self.closed = False
        self.cleaned = False
        self.role = None            # None | "executor" | "controller"
        self.executor_id = None
        self.controller_id = None
        self.name = None
        self.authorized = False     # controller 已被执行端放行
        self.pending_auth_since = None
        self.pending_pair_since = None
        self.pair_executor_id = None   # 同连接配对后 auth 时校验一致
        self.pair_controller_id = None
        self.last_recv = time.monotonic()
        self.last_ping_sent = 0.0
        self.peer = "%s:%s" % (addr[0], addr[1])

    # -- 底层收发 ----------------------------------------------------------
    def send_raw(self, data):
        with self.send_lock:
            if self.closed:
                raise ConnectionError("closed")
            self.sock.sendall(data)

    def send_frame(self, opcode, payload=b""):
        self.send_raw(encode_frame(opcode, payload))

    def send_json(self, obj):
        self.send_frame(0x1, json.dumps(obj, ensure_ascii=False, separators=(",", ":")))

    def send_error(self, code, message):
        try:
            self.send_json({"type": "error", "code": code, "message": message})
        except OSError:
            pass

    def close(self, code=1000, reason=""):
        """发送 close 帧并关闭 socket；可被其它线程调用（顶号/拒绝时）。"""
        first = False
        with self.send_lock:
            if not self.closed:
                self.closed = True
                first = True
                try:
                    payload = code.to_bytes(2, "big") + reason.encode("utf-8")[:100]
                    self.sock.sendall(encode_frame(0x8, payload))
                except OSError:
                    pass
        if first:
            try:
                self.sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                self.sock.close()
            except OSError:
                pass

    def _fill(self, timeout):
        """select 等待后 recv 一次。返回 False 表示对端已关闭。"""
        r, _, _ = select.select([self.sock], [], [], max(0.05, timeout))
        if not r:
            return True  # 只是超时，上层再查 deadline
        data = self.sock.recv(65536)
        if not data:
            return False
        self.buf += data
        return True

    # -- HTTP 阶段 ----------------------------------------------------------
    def read_http_head(self):
        deadline = time.monotonic() + 10
        while b"\r\n\r\n" not in self.buf:
            if len(self.buf) > MAX_HEADER:
                raise CloseError(1009, "header_too_large")
            remain = deadline - time.monotonic()
            if remain <= 0:
                raise CloseError(1001, "header_timeout")
            if not self._fill(min(remain, 1.0)):
                raise CloseError(1006, "peer_closed")
        head, _, rest = bytes(self.buf).partition(b"\r\n\r\n")
        self.buf = bytearray(rest)
        lines = head.decode("iso-8859-1").split("\r\n")
        parts = lines[0].split(" ")
        if len(parts) < 2:
            raise CloseError(1002, "bad_request_line")
        method, path = parts[0].upper(), parts[1]
        headers = {}
        for line in lines[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()
        return method, path.split("?", 1)[0], headers

    def http_json(self, status, obj):
        body = json.dumps(obj).encode("utf-8")
        resp = (
            "HTTP/1.1 %s\r\nContent-Type: application/json; charset=utf-8\r\n"
            "Content-Length: %d\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            % (status, len(body))
        ).encode("ascii") + body
        try:
            self.send_raw(resp)
        except OSError:
            pass

    # -- WebSocket 帧 -------------------------------------------------------
    def _try_parse_frame(self):
        """从缓冲解析一帧；不完整返回 None。返回 (fin, opcode, payload)。"""
        buf = self.buf
        if len(buf) < 2:
            return None
        b0, b1 = buf[0], buf[1]
        fin = bool(b0 & 0x80)
        rsv = b0 & 0x70
        opcode = b0 & 0x0F
        masked = bool(b1 & 0x80)
        length = b1 & 0x7F
        pos = 2
        if length == 126:
            if len(buf) < pos + 2:
                return None
            length = int.from_bytes(buf[pos:pos + 2], "big")
            pos += 2
        elif length == 127:
            if len(buf) < pos + 8:
                return None
            length = int.from_bytes(buf[pos:pos + 8], "big")
            pos += 8
        if rsv:
            raise CloseError(1002, "rsv_not_supported")
        if not masked:
            raise CloseError(1002, "client_frame_must_be_masked")
        if opcode >= 0x8:  # 控制帧
            if not fin or length > 125:
                raise CloseError(1002, "bad_control_frame")
        elif length > MAX_FRAME:
            raise CloseError(1009, "frame_too_large")
        if len(buf) < pos + 4 + length:
            return None
        mask = bytes(buf[pos:pos + 4])
        pos += 4
        payload = bytes(buf[pos:pos + length])
        del buf[:pos + length]
        if length:
            payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        return fin, opcode, payload

    def read_message(self):
        """读一条完整消息（处理分片/控制帧/心跳/超时）。返回 str。"""
        frag_opcode = None
        frag_data = bytearray()
        while True:
            frame = self._try_parse_frame()
            if frame is None:
                now = time.monotonic()
                # 空闲超时
                if now - self.last_recv > IDLE_TIMEOUT:
                    raise CloseError(1001, "idle_timeout")
                # 等执行端回 auth 结果超时：直接关闭
                if self.pending_auth_since and now - self.pending_auth_since > AUTH_TIMEOUT:
                    self.send_error("auth_timeout", "执行端未在时限内回应认证")
                    raise CloseError(1001, "auth_timeout")
                # 等配对结果超时：报错但保留连接，可重试配对
                if self.pending_pair_since and now - self.pending_pair_since > AUTH_TIMEOUT:
                    self.pending_pair_since = None
                    self.send_error("pair_timeout", "执行端未在时限内回应配对，可重试")
                    log("pair_timeout", executor=short_id(self.pair_executor_id),
                        controller=short_id(self.pair_controller_id))
                # 中继主动 ping 保活（对端应回 pong，pong 计入活跃）
                if (PING_INTERVAL > 0 and now - self.last_recv >= PING_INTERVAL
                        and now - self.last_ping_sent >= PING_INTERVAL):
                    self.last_ping_sent = now
                    try:
                        self.send_frame(0x9, b"timeir")
                    except OSError:
                        raise CloseError(1006, "send_failed")
                if not self._fill(0.5):
                    raise CloseError(1006, "peer_closed")
                continue
            fin, opcode, payload = frame
            self.last_recv = time.monotonic()
            if opcode == 0x9:      # ping -> pong
                self.send_frame(0xA, payload)
                continue
            if opcode == 0xA:      # pong
                continue
            if opcode == 0x8:      # close
                raise CloseError(1000, "peer_close")
            if opcode in (0x1, 0x2):  # text / binary（binary 按 UTF-8 JSON 宽容处理）
                if frag_opcode is not None:
                    raise CloseError(1002, "unexpected_data_frame")
                if fin:
                    return self._decode(payload)
                frag_opcode, frag_data = opcode, bytearray(payload)
            elif opcode == 0x0:    # continuation
                if frag_opcode is None:
                    raise CloseError(1002, "unexpected_continuation")
                frag_data += payload
                if len(frag_data) > MAX_FRAME:
                    raise CloseError(1009, "message_too_large")
                if fin:
                    data = bytes(frag_data)
                    frag_opcode, frag_data = None, bytearray()
                    return self._decode(data)
            else:
                raise CloseError(1002, "unknown_opcode")

    @staticmethod
    def _decode(payload):
        try:
            return payload.decode("utf-8")
        except UnicodeDecodeError:
            raise CloseError(1007, "invalid_utf8")

    # -- 主流程 -------------------------------------------------------------
    def run(self):
        try:
            method, path, headers = self.read_http_head()
            fwd = headers.get("x-forwarded-for", "").split(",")[0].strip()
            if fwd:
                self.peer = fwd
            if method != "GET":
                self.http_json("405 Method Not Allowed", {"ok": False, "error": "method_not_allowed"})
                return
            if path in ("/", "/health"):
                self.http_json("200 OK", {"ok": True, "service": SERVICE, "version": VERSION})
                return
            if path != "/ws":
                self.http_json("404 Not Found", {"ok": False, "error": "not_found"})
                return
            key = headers.get("sec-websocket-key", "")
            if "websocket" not in headers.get("upgrade", "").lower() or not key:
                self.http_json("400 Bad Request", {"ok": False, "error": "websocket_upgrade_required"})
                return
            accept = base64.b64encode(
                hashlib.sha1((key + WS_GUID).encode("ascii")).digest()).decode("ascii")
            resp = ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n"
                    "Connection: Upgrade\r\nSec-WebSocket-Accept: %s\r\n" % accept)
            proto = headers.get("sec-websocket-protocol", "").split(",")[0].strip()
            if proto:
                resp += "Sec-WebSocket-Protocol: %s\r\n" % proto
            resp += "\r\n"
            self.send_raw(resp.encode("ascii"))
            log("ws_connect", peer=self.peer)
            self.last_recv = time.monotonic()
            while True:
                text = self.read_message()
                try:
                    msg = json.loads(text)
                except ValueError:
                    self.send_error("bad_json", "消息不是合法 JSON")
                    raise CloseError(1007, "bad_json")
                if not isinstance(msg, dict) or not isinstance(msg.get("type"), str):
                    self.send_error("bad_request", "消息缺少 type")
                    raise CloseError(1007, "bad_request")
                if not self.dispatch(msg):
                    break  # dispatch 要求关闭连接
        except CloseError as e:
            self.close(e.code if e.code != 1006 else 1000, e.reason)
        except (OSError, ConnectionError):
            self.close(1000, "io_error")
        finally:
            self.cleanup()
            self.close(1000, "")

    def dispatch(self, msg):
        """返回 False 表示处理完关闭连接。"""
        mtype = msg["type"]
        if mtype == "ping":
            self.send_json({"type": "pong"})
            return True
        if self.role == "executor":
            return self.on_executor_msg(msg)
        if self.role == "controller" and self.authorized:
            return self.on_controller_msg(msg)
        # 未认证阶段：只接受 executor/controller 的 auth 与 controller 的 pair
        if mtype == "auth" and msg.get("role") == "executor":
            return self.on_executor_auth(msg)
        if mtype == "auth" and msg.get("role") == "controller":
            return self.on_controller_auth(msg)
        if mtype == "pair":
            return self.on_pair(msg)
        if mtype == "request":
            self.send_error("unauthorized", "尚未通过执行端认证")
            return True
        self.send_error("bad_request", "未认证阶段不支持该消息")
        return False

    # -- 执行端 -------------------------------------------------------------
    def on_executor_auth(self, msg):
        executor_id = msg.get("executorId")
        if not valid_id(executor_id):
            self.send_error("bad_request", "executorId 无效")
            return False
        if self.role is not None:
            self.send_error("bad_request", "连接已绑定角色")
            return False
        self.role = "executor"
        self.executor_id = executor_id
        self.name = msg.get("name") if isinstance(msg.get("name"), str) else None
        with LOCK:
            old = EXECUTORS.get(executor_id)
            EXECUTORS[executor_id] = self  # 先登记新连接，旧连接清理时不会误发 offline
            watchers = [c for (eid, _), c in CONTROLLERS.items()
                        if eid == executor_id and c.authorized]
        self.send_json({"type": "auth_result", "ok": True})
        log("executor_online", executor=short_id(executor_id), peer=self.peer,
            replaced=bool(old and old is not self))
        for c in watchers:
            try:
                c.send_json({"type": "presence", "executorId": executor_id, "online": True})
            except OSError:
                pass
        if old is not None and old is not self:
            old.close(1000, "replaced_by_new_connection")  # 顶号
        return True

    def on_executor_msg(self, msg):
        mtype = msg["type"]
        if mtype in ("auth_result", "pair_result", "response"):
            controller_id = msg.get("controllerId")
            if not valid_id(controller_id):
                return True
            with LOCK:
                target = CONTROLLERS.get((self.executor_id, controller_id))
                if mtype == "response":
                    PENDING.pop((self.executor_id, controller_id,
                                 json.dumps(msg.get("reqId"))), None)
            if target is None:
                log("drop_no_controller", type=mtype, executor=short_id(self.executor_id),
                    controller=short_id(controller_id))
                return True
            if mtype == "auth_result":
                return self._relay_auth_result(target, msg)
            if mtype == "pair_result":
                target.pending_pair_since = None
                try:
                    target.send_json(msg)  # 原样转发（含 token，仅内存转发不落日志）
                except OSError:
                    pass
                log("pair_result", executor=short_id(self.executor_id),
                    controller=short_id(controller_id), ok=bool(msg.get("ok")))
                return True
            # response：转发时去掉 controllerId，controller 只需 reqId 对应请求
            out = {k: v for k, v in msg.items() if k != "controllerId"}
            try:
                target.send_json(out)
            except OSError:
                pass
            return True
        # 执行端发来的其它消息忽略（不回错，避免干扰其状态机）
        log("executor_unknown_type", type=mtype, executor=short_id(self.executor_id))
        return True

    def _relay_auth_result(self, target, msg):
        if target.pending_auth_since is None:
            return True  # 非待认证状态的重复结果，忽略
        target.pending_auth_since = None
        ok = bool(msg.get("ok"))
        log("controller_auth_result", executor=short_id(self.executor_id),
            controller=short_id(target.controller_id), ok=ok)
        if ok:
            target.authorized = True
            try:
                target.send_json({"type": "auth_result", "ok": True,
                                  "executorId": self.executor_id})
                target.send_json({"type": "presence", "executorId": self.executor_id,
                                  "online": True})
            except OSError:
                pass
            return True
        out = {"type": "auth_result", "ok": False}
        if isinstance(msg.get("message"), str):
            out["message"] = msg["message"]
        try:
            target.send_json(out)
        except OSError:
            pass
        target.close(1000, "auth_rejected")
        return True

    # -- 控制端：配对 ---------------------------------------------------------
    def on_pair(self, msg):
        executor_id, controller_id = msg.get("executorId"), msg.get("controllerId")
        if not valid_id(executor_id) or not valid_id(controller_id) or "code" not in msg:
            self.send_error("bad_request", "pair 缺少 executorId/controllerId/code")
            return False
        if self.pending_pair_since or self.pending_auth_since:
            self.send_error("busy", "已有配对/认证在进行中")
            return True
        old = None
        with LOCK:
            executor = EXECUTORS.get(executor_id)
            if executor is not None:
                old = CONTROLLERS.get((executor_id, controller_id))
                CONTROLLERS[(executor_id, controller_id)] = self
        if executor is None:
            # 配对时执行端不在线：回 error 但保留连接，可等其上线后重试 pair
            self.send_error("executor_offline", "执行端不在线")
            log("pair_offline", executor=short_id(executor_id),
                controller=short_id(controller_id))
            return True
        self.role = "controller"
        self.executor_id, self.controller_id = executor_id, controller_id
        self.pair_executor_id, self.pair_controller_id = executor_id, controller_id
        self.pending_pair_since = time.monotonic()
        if old is not None and old is not self:
            old.close(1000, "replaced_by_new_connection")
        try:
            executor.send_json(msg)  # 原样转发，code 由执行端校验
        except OSError:
            self.pending_pair_since = None
            self.send_error("executor_offline", "执行端不在线")
            return True
        log("pair_forward", executor=short_id(executor_id),
            controller=short_id(controller_id), peer=self.peer)
        return True

    # -- 控制端：认证 ---------------------------------------------------------
    def on_controller_auth(self, msg):
        executor_id, controller_id = msg.get("executorId"), msg.get("controllerId")
        if not valid_id(executor_id) or not valid_id(controller_id):
            self.send_error("bad_request", "auth 缺少 executorId/controllerId")
            return False
        # 同连接配对后 auth：必须与配对时的 id 一致
        if self.pair_controller_id and (executor_id != self.pair_executor_id
                                        or controller_id != self.pair_controller_id):
            self.send_error("bad_request", "auth 与配对的 id 不一致")
            return False
        if self.pending_auth_since or self.pending_pair_since:
            self.send_error("busy", "已有配对/认证在进行中")
            return True
        old = None
        with LOCK:
            executor = EXECUTORS.get(executor_id)
            if executor is not None:
                old = CONTROLLERS.get((executor_id, controller_id))
                CONTROLLERS[(executor_id, controller_id)] = self
        if executor is None:
            self.send_error("executor_offline", "执行端不在线")
            log("controller_auth_offline", executor=short_id(executor_id),
                controller=short_id(controller_id))
            return False  # auth 时执行端不在线：回 error 并关闭
        self.role = "controller"
        self.executor_id, self.controller_id = executor_id, controller_id
        self.pending_auth_since = time.monotonic()
        if old is not None and old is not self:
            old.close(1000, "replaced_by_new_connection")
        try:
            executor.send_json(msg)  # 原样转发，token 由执行端校验，中继不校验
        except OSError:
            self.pending_auth_since = None
            self.send_error("executor_offline", "执行端不在线")
            return False
        log("controller_auth_forward", executor=short_id(executor_id),
            controller=short_id(controller_id), peer=self.peer)
        return True

    # -- 控制端：已放行 ---------------------------------------------------------
    def on_controller_msg(self, msg):
        if msg["type"] != "request":
            self.send_error("unknown_type", "不支持的消息类型")
            return True
        req_id, method = msg.get("reqId"), msg.get("method")
        if req_id is None or not isinstance(method, str) or not method:
            self.send_error("bad_request", "request 缺少 reqId/method")
            return True
        with LOCK:
            executor = EXECUTORS.get(self.executor_id)
            key = (self.executor_id, self.controller_id, json.dumps(req_id))
            if executor is not None:
                mine = sum(1 for k in PENDING
                           if k[0] == self.executor_id and k[1] == self.controller_id)
                if mine >= MAX_PENDING_REQUESTS:
                    executor = "busy"
                else:
                    PENDING[key] = True
        if executor is None:
            # 执行端已断线：用 response 回失败，让控制端的请求能及时结束
            self.send_json({"type": "response", "reqId": req_id, "ok": False,
                            "code": "executor_offline", "message": "执行端不在线"})
            return True
        if executor == "busy":
            self.send_json({"type": "response", "reqId": req_id, "ok": False,
                            "code": "too_many_requests", "message": "在途请求过多"})
            return True
        out = dict(msg)
        out["controllerId"] = self.controller_id  # 以连接绑定的 id 为准，防伪造
        out.setdefault("params", {})
        try:
            executor.send_json(out)
        except OSError:
            with LOCK:
                PENDING.pop(key, None)
            self.send_json({"type": "response", "reqId": req_id, "ok": False,
                            "code": "executor_offline", "message": "执行端不在线"})
        return True

    # -- 清理 -----------------------------------------------------------------
    def cleanup(self):
        with LOCK:
            if self.cleaned:
                return
            self.cleaned = True
            CONN_COUNT[0] -= 1
            notify, fail_reqs = [], []
            was_current_executor = False
            if self.role == "executor" and EXECUTORS.get(self.executor_id) is self:
                del EXECUTORS[self.executor_id]
                was_current_executor = True
                notify = [c for (eid, _), c in CONTROLLERS.items()
                          if eid == self.executor_id and c.authorized]
                fail_reqs = [k for k in PENDING if k[0] == self.executor_id]
                for k in fail_reqs:
                    del PENDING[k]
                targets = {k[1]: CONTROLLERS.get((k[0], k[1])) for k in fail_reqs}
            if self.role == "controller":
                key = (self.executor_id, self.controller_id)
                if CONTROLLERS.get(key) is self:
                    del CONTROLLERS[key]
                    # 仅当自己仍是登记连接时清在途请求；被新连接顶替时
                    # 在途请求归新连接，不能误删
                    for k in [k for k in PENDING
                              if k[0] == self.executor_id and k[1] == self.controller_id]:
                        del PENDING[k]
        if self.role:
            log("disconnect", role=self.role, executor=short_id(self.executor_id),
                controller=short_id(self.controller_id), peer=self.peer,
                current=was_current_executor if self.role == "executor" else "-")
        if was_current_executor:
            # 在途请求回失败 + 通知已放行 controller 执行端下线（连接保留，等其重连）
            for k in fail_reqs:
                c = targets.get(k[1])
                if c is not None:
                    try:
                        c.send_json({"type": "response", "reqId": json.loads(k[2]),
                                     "ok": False, "code": "executor_offline",
                                     "message": "执行端已断线"})
                    except OSError:
                        pass
            for c in notify:
                try:
                    c.send_json({"type": "presence", "executorId": self.executor_id,
                                 "online": False})
                except OSError:
                    pass
            log("executor_offline", executor=short_id(self.executor_id),
                notified=len(notify))


class Handler(socketserver.BaseRequestHandler):
    def handle(self):
        with LOCK:
            if CONN_COUNT[0] >= MAX_CONNECTIONS:
                over = True
            else:
                CONN_COUNT[0] += 1
                over = False
        if over:
            try:
                body = b'{"ok":false,"error":"too_many_connections"}'
                self.request.sendall(
                    b"HTTP/1.1 503 Service Unavailable\r\nContent-Type: application/json\r\n"
                    b"Content-Length: " + str(len(body)).encode() +
                    b"\r\nConnection: close\r\n\r\n" + body)
            except OSError:
                pass
            return
        self.request.settimeout(15)  # 仅约束 send；recv 走 select
        try:
            self.request.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            pass
        Conn(self.request, self.client_address).run()


class Server(socketserver.ThreadingMixIn, socketserver.TCPServer):
    daemon_threads = True
    allow_reuse_address = True


def main():
    server = Server((HOST, PORT), Handler)

    def _stop(signum, frame):
        log("stopping", signal=signum)
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, _stop)
    signal.signal(signal.SIGINT, _stop)
    log("listening", service=SERVICE, version=VERSION, host=HOST, port=PORT,
        idle_timeout=IDLE_TIMEOUT, ping_interval=PING_INTERVAL)
    try:
        server.serve_forever(poll_interval=0.5)
    finally:
        server.server_close()
    log("stopped")


if __name__ == "__main__":
    main()
