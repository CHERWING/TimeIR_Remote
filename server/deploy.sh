#!/usr/bin/env bash
# 时控红外遥控 · 云端中继一键部署（宝塔面板终端，root 执行）
# 用法：bash deploy.sh        （可重复执行，幂等：覆盖文件并重启服务）
# 可选环境变量：PORT（默认 8766）、HOST（默认 127.0.0.1，只监听本机由 Nginx 反代）
set -euo pipefail

APP_DIR="/www/timeir-relay"
SERVICE_NAME="timeir-relay"
PORT="${PORT:-8766}"
HOST="${HOST:-127.0.0.1}"
SRC_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ "$(id -u)" -ne 0 ]; then
  echo "请用 root 执行（宝塔终端默认即 root）：sudo bash deploy.sh" >&2
  exit 1
fi
if [ ! -f "$SRC_DIR/relay.py" ]; then
  echo "同目录找不到 relay.py，请把 relay.py 与 deploy.sh 放在一起再执行" >&2
  exit 1
fi
PYTHON="$(command -v python3 || true)"
if [ -z "$PYTHON" ]; then
  echo "找不到 python3，请先安装 Python 3.8+" >&2
  exit 1
fi
"$PYTHON" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)' || {
  echo "Python 版本过低，需要 3.8+，当前：$("$PYTHON" --version 2>&1)" >&2
  exit 1
}

echo "==> 安装到 $APP_DIR（python: $PYTHON，监听 $HOST:$PORT）"
mkdir -p "$APP_DIR"
cp -f "$SRC_DIR/relay.py" "$APP_DIR/relay.py"
chmod 644 "$APP_DIR/relay.py"

health_check() {
  # 输出健康检查响应体；成功返回 0
  if command -v curl >/dev/null 2>&1; then
    curl -s --max-time 2 "http://127.0.0.1:${PORT}/health"
  else
    "$PYTHON" -c "import urllib.request,sys; sys.stdout.write(urllib.request.urlopen('http://127.0.0.1:${PORT}/health', timeout=2).read().decode())"
  fi
}

wait_health() {
  local i out=""
  for i in $(seq 1 25); do
    out="$(health_check 2>/dev/null || true)"
    case "$out" in
      *'"ok": true'*|*'"ok":true'*) echo "$out"; return 0 ;;
    esac
    sleep 0.2
  done
  echo "$out"
  return 1
}

USE_SYSTEMD=0
if [ -d /run/systemd/system ] && command -v systemctl >/dev/null 2>&1; then
  USE_SYSTEMD=1
fi

if [ "$USE_SYSTEMD" -eq 1 ]; then
  RUN_USER="root"
  RUN_GROUP="root"
  if id www >/dev/null 2>&1; then
    RUN_USER="www"
    RUN_GROUP="www"
  fi
  echo "==> 写入 systemd 服务 ${SERVICE_NAME}.service（运行用户 $RUN_USER，开机自启）"
  cat > "/etc/systemd/system/${SERVICE_NAME}.service" <<EOF
[Unit]
Description=TimeIR Remote cloud relay (timeir-relay)
After=network.target

[Service]
Type=simple
User=${RUN_USER}
Group=${RUN_GROUP}
WorkingDirectory=${APP_DIR}
Environment=HOST=${HOST}
Environment=PORT=${PORT}
ExecStart=${PYTHON} ${APP_DIR}/relay.py
Restart=always
RestartSec=3
NoNewPrivileges=true
PrivateTmp=true
ProtectHome=true
ProtectSystem=full

[Install]
WantedBy=multi-user.target
EOF
  systemctl daemon-reload
  systemctl enable "$SERVICE_NAME" >/dev/null
  systemctl restart "$SERVICE_NAME"
else
  echo "==> 未检测到 systemd，使用 nohup + /etc/rc.local 兜底"
  PID_FILE="$APP_DIR/relay.pid"
  if [ -f "$PID_FILE" ]; then
    OLD_PID="$(cat "$PID_FILE" 2>/dev/null || true)"
    if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
      echo "    停掉旧进程 pid=$OLD_PID"
      kill "$OLD_PID" 2>/dev/null || true
      sleep 1
      kill -9 "$OLD_PID" 2>/dev/null || true
    fi
  fi
  START_CMD="HOST=${HOST} PORT=${PORT} nohup ${PYTHON} ${APP_DIR}/relay.py >> ${APP_DIR}/relay.log 2>&1 &"
  eval "$START_CMD"
  echo $! > "$PID_FILE"
  # 写入 rc.local 开机自启（幂等：已有标记行则不重复添加）
  RC_LOCAL="/etc/rc.local"
  MARKER="# timeir-relay autostart"
  # sed 替换串转义（START_CMD 里有 &，不转义会被 sed 当成整段匹配）
  SED_CMD="$(printf '%s' "$START_CMD" | sed 's/[&|\\]/\\&/g')"
  if [ ! -f "$RC_LOCAL" ]; then
    printf '#!/bin/sh\n%s\n%s\nexit 0\n' "$MARKER" "$START_CMD" > "$RC_LOCAL"
  elif ! grep -qF "$MARKER" "$RC_LOCAL"; then
    if grep -q '^exit 0' "$RC_LOCAL"; then
      sed -i "s|^exit 0|${MARKER}\n${SED_CMD}\nexit 0|" "$RC_LOCAL"
    else
      printf '\n%s\n%s\n' "$MARKER" "$START_CMD" >> "$RC_LOCAL"
    fi
  else
    # 已有旧的自启行：更新为当前命令，避免端口/路径变更后残留旧配置
    sed -i "\|${MARKER}|{n;s|.*|${SED_CMD}|}" "$RC_LOCAL"
  fi
  chmod +x "$RC_LOCAL"
  echo "    已写入 $RC_LOCAL 开机自启（日志：$APP_DIR/relay.log）"
fi

echo "==> 健康检查 http://127.0.0.1:${PORT}/health"
if RESULT="$(wait_health)"; then
  echo "    $RESULT"
else
  echo "    健康检查失败，响应：${RESULT:-（无响应）}" >&2
  if [ "$USE_SYSTEMD" -eq 1 ]; then
    echo "    查看日志：journalctl -u ${SERVICE_NAME} -n 50 --no-pager" >&2
    systemctl status "$SERVICE_NAME" --no-pager || true
  else
    echo "    查看日志：tail -n 50 ${APP_DIR}/relay.log" >&2
  fi
  exit 1
fi

cat <<EOF

部署完成。接下来在宝塔面板里做（详见同目录 README.md）：
  1. 网站 -> 添加站点 relay.example.com（纯静态，不建数据库）
  2. 站点设置 -> 配置文件：粘贴 README 的 Nginx 反代片段
     （/ws 与 / 都反代到 127.0.0.1:${PORT}，开 WebSocket，超时 3600s）
  3. 站点设置 -> SSL -> Let's Encrypt 申请证书 -> 开启强制 HTTPS
  4. 浏览器验证 https://relay.example.com/health 应返回 {"ok": true, ...}
  App 云端地址填：wss://relay.example.com/ws
  注意：${PORT} 端口不要在防火墙/安全组放行公网，只让 Nginx 本机反代。
EOF
