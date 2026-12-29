#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
timeir-relay 自测：标准库手写最小 WebSocket 客户端。

启动 relay 子进程（端口 18766），模拟 executor + controller 跑通：
health → 配对（执行端离线报错→上线后同连接重试）→ 同连接 auth →
request/response → 应用层 ping 与 WS ping/pong → 认证拒绝 →
执行端顶号 → 执行端断线 presence offline；另起实例验证空闲超时断开。

用法：python3 test_relay.py    全部通过打印 PASS，失败退出码非 0。
"""

import base64
import http.client
import json
import os
import queue
import socket
import struct
import subprocess
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
RELAY = os.path.join(HERE, "relay.py")
HOST = "127.0.0.1"
PORT = 18766
IDLE_PORT = 18767

EXECUTOR_ID = "exec-test-0001"
CONTROLLER_ID = "ctrl-test-0001"
PAIR_CODE = "123456"
TOKEN = "test-token-abcdef"


def check(cond, label):
    if not cond:
        raise AssertionError("FAIL: " + label)
    print("  ok -", label)


class WSClient:
    """最小 WS 客户端：握手、掩码帧发送、后台线程收帧（自动回 pong）。"""

    def __init__(self, port, path="/ws"):
        self.sock = socket.create_connection((HOST, port), timeout=5)
        self.sock.settimeout(5)
        key = base64.b64encode(os.urandom(16)).decode()
        req = ("GET %s HTTP/1.1\r\nHost: %s:%d\r\nUpgrade: websocket\r\n"
               "Connection: Upgrade\r\nSec-WebSocket-Key: %s\r\n"
               "Sec-WebSocket-Version: 13\r\n\r\n" % (path, HOST, port, key))
        self.sock.sendall(req.encode())
        buf = b""
        while b"\r\n\r\n" not in buf:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise ConnectionError("握手时连接被关闭")
            buf += chunk
        head, _, rest = buf.partition(b"\r\n\r\n")
        status = head.split(b"\r\n")[0].decode()
        assert "101" in status, "握手失败: " + status
        self.buf = bytearray(rest)
        self.messages = queue.Queue()
        self.closed = threading.Event()
        self.ping_received = 0
        self.pong_received = threading.Event()
        self.sock.settimeout(None)
        self.thread = threading.Thread(target=self._reader, daemon=True)
        self.thread.start()

    # -- 发送（客户端帧必须掩码） ------------------------------------------
    def _send_frame(self, opcode, payload=b""):
        if isinstance(payload, str):
            payload = payload.encode()
        mask = os.urandom(4)
        header = bytearray([0x80 | opcode])
        n = len(payload)
        if n < 126:
            header.append(0x80 | n)
        elif n < 65536:
            header.append(0x80 | 126)
            header += struct.pack(">H", n)
        else:
            header.append(0x80 | 127)
            header += struct.pack(">Q", n)
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        self.sock.sendall(bytes(header) + mask + masked)

    def send_json(self, obj):
        self._send_frame(0x1, json.dumps(obj))

    def send_ping(self):
        self._send_frame(0x9, b"hi")

    def close(self):
        try:
            self._send_frame(0x8, struct.pack(">H", 1000))
        except OSError:
            pass
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        self.sock.close()

    # -- 接收 ---------------------------------------------------------------
    def _reader(self):
        try:
            while True:
                frame = self._read_frame()
                if frame is None:
                    break
                opcode, payload = frame
                if opcode == 0x9:
                    self.ping_received += 1
                    self._send_frame(0xA, payload)
                elif opcode == 0xA:
                    self.pong_received.set()
                elif opcode == 0x8:
                    break
                elif opcode in (0x1, 0x2):
                    self.messages.put(json.loads(payload.decode()))
        except (OSError, ValueError):
            pass
        finally:
            self.closed.set()

    def _read_exact_from_buf(self, n):
        while len(self.buf) < n:
            chunk = self.sock.recv(65536)
            if not chunk:
                return None
            self.buf += chunk
        out = bytes(self.buf[:n])
        del self.buf[:n]
        return out

    def _read_frame(self):
        head = self._read_exact_from_buf(2)
        if head is None:
            return None
        opcode = head[0] & 0x0F
        length = head[1] & 0x7F
        if length == 126:
            ext = self._read_exact_from_buf(2)
            if ext is None:
                return None
            length = struct.unpack(">H", ext)[0]
        elif length == 127:
            ext = self._read_exact_from_buf(8)
            if ext is None:
                return None
            length = struct.unpack(">Q", ext)[0]
        payload = self._read_exact_from_buf(length) if length else b""
        if payload is None:
            return None
        return opcode, payload

    def recv_json(self, timeout=5):
        try:
            return self.messages.get(timeout=timeout)
        except queue.Empty:
            raise AssertionError("等待消息超时（%ss）" % timeout)

    def expect_closed(self, timeout=5):
        return self.closed.wait(timeout)


def start_relay(port, **env_extra):
    env = dict(os.environ, HOST=HOST, PORT=str(port),
               PING_INTERVAL="1", IDLE_TIMEOUT="15", AUTH_TIMEOUT="10")
    env.update({k: str(v) for k, v in env_extra.items()})
    proc = subprocess.Popen([sys.executable, RELAY], env=env,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True)
    lines = []
    threading.Thread(target=lambda: [lines.append(l.rstrip()) for l in proc.stdout],
                     daemon=True).start()
    deadline = time.time() + 10
    while time.time() < deadline:
        if proc.poll() is not None:
            raise RuntimeError("relay 启动失败:\n" + "\n".join(lines))
        try:
            conn = http.client.HTTPConnection(HOST, port, timeout=2)
            conn.request("GET", "/health")
            resp = conn.getresponse()
            body = resp.read()
            conn.close()
            if resp.status == 200:
                return proc, lines, json.loads(body)
        except OSError:
            time.sleep(0.1)
    proc.kill()
    raise RuntimeError("relay 健康检查超时:\n" + "\n".join(lines))


def main():
    print("[1] 启动 relay 并检查 /health 与 /")
    proc, lines, health = start_relay(PORT)
    try:
        check(health == {"ok": True, "service": "timeir-relay", "version": "1.0.0"},
              "/health 返回 %s" % health)
        conn = http.client.HTTPConnection(HOST, PORT, timeout=2)
        conn.request("GET", "/")
        resp = conn.getresponse()
        check(resp.status == 200 and json.loads(resp.read())["ok"], "GET / 返回 ok")
        conn.close()

        print("[2] 执行端离线：controller auth 回 executor_offline 并关闭")
        c0 = WSClient(PORT)
        c0.send_json({"type": "auth", "role": "controller",
                      "controllerId": "ctrl-offline", "executorId": EXECUTOR_ID,
                      "token": TOKEN})
        msg = c0.recv_json()
        check(msg.get("type") == "error" and msg.get("code") == "executor_offline",
              "收到 error executor_offline: %s" % msg)
        check(c0.expect_closed(), "auth 离线后连接被关闭")

        print("[3] 执行端离线时 pair 回 error 且保留连接，随后执行端上线")
        ctrl = WSClient(PORT)
        ctrl.send_json({"type": "pair", "executorId": EXECUTOR_ID, "code": PAIR_CODE,
                        "controllerId": CONTROLLER_ID, "controllerName": "测试手机"})
        msg = ctrl.recv_json()
        check(msg.get("code") == "executor_offline", "pair 离线回 error: %s" % msg)
        check(not ctrl.closed.is_set(), "pair 离线后连接保留，可重试")

        executor = WSClient(PORT)
        executor.send_json({"type": "auth", "role": "executor",
                            "executorId": EXECUTOR_ID, "name": "客厅执行端"})
        msg = executor.recv_json()
        check(msg == {"type": "auth_result", "ok": True}, "executor auth_result ok")

        print("[4] 同连接重试 pair → pair_result（含 token）")
        ctrl.send_json({"type": "pair", "executorId": EXECUTOR_ID, "code": PAIR_CODE,
                        "controllerId": CONTROLLER_ID, "controllerName": "测试手机"})
        msg = executor.recv_json()
        check(msg.get("type") == "pair" and msg.get("code") == PAIR_CODE
              and msg.get("controllerId") == CONTROLLER_ID,
              "executor 收到 pair 转发")
        executor.send_json({"type": "pair_result", "controllerId": CONTROLLER_ID,
                            "ok": True, "token": TOKEN, "executorName": "客厅执行端"})
        msg = ctrl.recv_json()
        check(msg.get("type") == "pair_result" and msg.get("ok") is True
              and msg.get("token") == TOKEN, "controller 收到 pair_result + token")

        print("[5] 配对后同连接 auth → auth_result + presence online:true")
        ctrl.send_json({"type": "auth", "role": "controller",
                        "controllerId": CONTROLLER_ID, "executorId": EXECUTOR_ID,
                        "token": TOKEN})
        msg = executor.recv_json()
        check(msg.get("type") == "auth" and msg.get("token") == TOKEN,
              "executor 收到 controller auth 转发（token 由执行端校验）")
        executor.send_json({"type": "auth_result", "controllerId": CONTROLLER_ID,
                            "ok": True})
        msg = ctrl.recv_json()
        check(msg.get("type") == "auth_result" and msg.get("ok") is True,
              "controller auth_result ok:true")
        msg = ctrl.recv_json()
        check(msg.get("type") == "presence" and msg.get("online") is True,
              "controller 收到 presence online:true")

        print("[6] request devices → response（中继附加/剥离 controllerId）")
        ctrl.send_json({"type": "request", "reqId": "r1", "method": "devices",
                        "params": {}})
        msg = executor.recv_json()
        check(msg.get("type") == "request" and msg.get("method") == "devices"
              and msg.get("controllerId") == CONTROLLER_ID,
              "executor 收到 request 且带 controllerId")
        executor.send_json({"type": "response", "reqId": "r1",
                            "controllerId": CONTROLLER_ID, "ok": True,
                            "data": {"devices": [{"id": "tv", "name": "电视"}]}})
        msg = ctrl.recv_json()
        check(msg.get("type") == "response" and msg.get("reqId") == "r1"
              and msg["data"]["devices"][0]["name"] == "电视"
              and "controllerId" not in msg,
              "controller 收到 response，controllerId 已剥离")

        print("[7] 心跳：应用层 ping→pong、WS ping→pong、中继主动 ping")
        ctrl.send_json({"type": "ping"})
        check(ctrl.recv_json() == {"type": "pong"}, "应用层 ping 回 pong")
        ctrl.send_ping()
        check(ctrl.pong_received.wait(5), "WS ping 帧回 pong 帧")
        deadline = time.time() + 5
        while executor.ping_received < 1 and time.time() < deadline:
            time.sleep(0.1)
        check(executor.ping_received >= 1,
              "中继按 PING_INTERVAL 主动发 WS ping（测试设为 1s）")

        print("[8] 认证拒绝：auth_result ok:false 并关闭")
        bad = WSClient(PORT)
        bad.send_json({"type": "auth", "role": "controller",
                       "controllerId": "ctrl-bad", "executorId": EXECUTOR_ID,
                       "token": "wrong"})
        msg = executor.recv_json()
        check(msg.get("type") == "auth" and msg.get("controllerId") == "ctrl-bad",
              "executor 收到待校验 auth")
        executor.send_json({"type": "auth_result", "controllerId": "ctrl-bad",
                            "ok": False, "message": "token 无效"})
        msg = bad.recv_json()
        check(msg.get("type") == "auth_result" and msg.get("ok") is False,
              "controller 收到 auth_result ok:false")
        check(bad.expect_closed(), "认证拒绝后连接被关闭")

        print("[9] 执行端顶号：同 executorId 新连接顶掉旧连接")
        executor2 = WSClient(PORT)
        executor2.send_json({"type": "auth", "role": "executor",
                             "executorId": EXECUTOR_ID, "name": "客厅执行端"})
        check(executor2.recv_json().get("ok") is True, "新 executor auth ok")
        check(executor.expect_closed(), "旧 executor 连接被关闭")
        msg = ctrl.recv_json()
        check(msg.get("type") == "presence" and msg.get("online") is True,
              "controller 收到 presence online:true（未误发 offline）")
        ctrl.send_json({"type": "request", "reqId": "r2", "method": "ping",
                        "params": {}})
        msg = executor2.recv_json()
        check(msg.get("reqId") == "r2", "request 路由到新 executor")
        executor2.send_json({"type": "response", "reqId": "r2",
                             "controllerId": CONTROLLER_ID, "ok": True, "data": {}})
        check(ctrl.recv_json().get("reqId") == "r2", "controller 收到 r2 response")

        print("[10] 执行端断线 → presence online:false；离线 request 回失败")
        executor2.close()
        msg = ctrl.recv_json()
        check(msg.get("type") == "presence" and msg.get("online") is False
              and msg.get("executorId") == EXECUTOR_ID,
              "controller 收到 presence online:false")
        ctrl.send_json({"type": "request", "reqId": "r3", "method": "devices",
                        "params": {}})
        msg = ctrl.recv_json()
        check(msg.get("type") == "response" and msg.get("ok") is False
              and msg.get("code") == "executor_offline",
              "离线 request 回 response ok:false executor_offline")
        ctrl.close()
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()
        print("--- relay 日志 ---")
        print("\n".join(lines))

    print("[11] 空闲超时：无帧超过 IDLE_TIMEOUT 被断开")
    proc2, lines2, _ = start_relay(IDLE_PORT, IDLE_TIMEOUT="2", PING_INTERVAL="100")
    try:
        idle = WSClient(IDLE_PORT)
        idle.send_json({"type": "auth", "role": "executor",
                        "executorId": "exec-idle", "name": "idle"})
        check(idle.recv_json().get("ok") is True, "idle executor auth ok")
        check(idle.expect_closed(timeout=6), "空闲 2s（测试值）后连接被断开")
    finally:
        proc2.terminate()
        try:
            proc2.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc2.kill()

    print("PASS")


if __name__ == "__main__":
    main()
