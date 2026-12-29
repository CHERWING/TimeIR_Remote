# 时控红外遥控 · 云端中继服务（timeir-relay）

> 文中 `relay.example.com` / `relay2.example.com` / `example.com` 均为示例占位域名，部署时换成你自己的域名。

二期云端中继：执行端（家里常开的那台手机）与控制端都主动连到服务器的
WebSocket，中继按 `executorId` 分房间转发消息，解决不在同一局域网时
控制端找不到执行端的问题。

- 对外地址：`wss://relay.example.com/ws`，健康检查 `https://relay.example.com/health`
- 中继进程只监听本机 `127.0.0.1:8766`，由 Nginx 反向代理对外，8766 不要放行公网
- **中继只转发、不存指令、不落盘**；`token` 与配对码由**执行端校验**，
  中继不校验、不记录（日志只记连接/断开/配对与认证的成败，id 只打前 8 位）
- 单文件 Python 3 标准库实现，无第三方依赖

## 文件

| 文件 | 说明 |
| --- | --- |
| `relay.py` | 中继服务本体（HTTP 健康检查 + 手写 WebSocket 服务端） |
| `deploy.sh` | 宝塔终端一键部署（幂等，可重复执行升级） |
| `test_relay.py` | 自测：模拟执行端+控制端跑通全流程，打印 `PASS` |

## 宝塔部署步骤

### 0. 前置

- 域名 `relay.example.com` 已解析 A 记录到服务器公网 IP
- 服务器安全组/防火墙放行 80、443（**不要**放行 8766）
- 服务器有 Python 3.8+（`python3 --version` 确认，宝塔环境一般自带）

### 1. 上传并一键部署

把 `server/` 目录打包上传到服务器任意目录（建议 `/root/timeir-relay-server/`，
**不要**放进站点根目录 `/www/wwwroot/...`，避免源码被当静态文件下载），解压后
在宝塔「终端」里执行：

```bash
cd /root/timeir-relay-server
bash deploy.sh
```

脚本会：把 `relay.py` 装到 `/www/timeir-relay/`；优先写 systemd 服务
`timeir-relay.service`（`Restart=always`、开机自启，有 `www` 用户时以其运行），
无 systemd 时用 nohup 启动并写入 `/etc/rc.local` 开机自启；最后自动
`curl http://127.0.0.1:8766/health` 验证并打印结果。重复执行即覆盖升级并重启。

### 2. 宝塔建站点

宝塔面板 →「网站」→「添加站点」：域名填 `relay.example.com`，
PHP 版本选「纯静态」，不创建数据库、不创建 FTP。

### 3. 配置反向代理（WebSocket）

站点 →「设置」→「配置文件」，在 `server { ... }` 块内加入下面片段。
注意宝塔默认配置里已有一个 `location / { try_files ... }`，
**用下面的 `location /` 替换它**，不要出现两个 `location /`（Nginx 会报错）；
`location /ws` 与 `location ^~ /.well-known/` 是新增的。

```nginx
    # Let's Encrypt 文件验证走站点根目录，避免被下面的反代吞掉（续期需要）
    location ^~ /.well-known/ {
        root /www/wwwroot/relay.example.com;
    }

    # WebSocket 通道
    location /ws {
        proxy_pass http://127.0.0.1:8766;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_read_timeout 3600s;
        proxy_send_timeout 3600s;
    }

    # 健康检查等其余路径
    location / {
        proxy_pass http://127.0.0.1:8766;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_read_timeout 3600s;
        proxy_send_timeout 3600s;
    }
```

保存后宝塔会自动校验并重载 Nginx；若报错，多半是默认 `location /` 没删干净。

> 也可以用宝塔「反向代理」面板添加（目标 URL `http://127.0.0.1:8766`，
> 勾选 WebSocket 支持），但面板生成的超时默认 60 秒，且只生成一个 `location /`；
> 用面板时不要再粘贴上面的 `location /`，只补 `location /ws` 一段，
> 并把超时改成 3600s。推荐直接用上面的手写片段，一次到位。

### 4. 申请 SSL 并强制 HTTPS

站点 →「设置」→「SSL」→「Let's Encrypt」→ 申请证书（域名选 `relay.example.com`），
成功后打开「强制 HTTPS」。wss 必须走 TLS，App 里填 `wss://relay.example.com/ws`。

### 5. 验证

```bash
curl https://relay.example.com/health
# 期望：{"ok": true, "service": "timeir-relay", "version": "1.0.0"}
```

浏览器打开 `https://relay.example.com/health` 看到同样 JSON 即部署完成。

## 运维

```bash
systemctl status timeir-relay          # 服务状态
journalctl -u timeir-relay -f          # 实时日志（systemd 方式）
tail -f /www/timeir-relay/relay.log    # 实时日志（nohup 兜底方式）
ss -lntp | grep 8766                   # 确认只监听 127.0.0.1:8766
```

- 升级：上传新版 `server/` 后重跑 `bash deploy.sh` 即可（幂等覆盖+重启）。
- 卸载：`systemctl disable --now timeir-relay`，删 `/etc/systemd/system/timeir-relay.service`
  与 `/www/timeir-relay/`，宝塔里删站点（nohup 方式则删 rc.local 里的标记行并 kill 进程）。
- 环境变量（systemd 方式在 unit 里改，nohup 方式在启动命令前加）：
  `HOST`（默认 `127.0.0.1`）、`PORT`（默认 `8766`）、`IDLE_TIMEOUT`（默认 90 秒）、
  `PING_INTERVAL`（默认 30 秒）、`AUTH_TIMEOUT`（默认 30 秒）、
  `MAX_FRAME`（默认 1MB）、`MAX_CONNECTIONS`（默认 512）。

## 协议

执行端与控制端都连 `WS /ws`，消息为 JSON 文本帧。`GET /` 与 `GET /health`
返回 `{"ok":true,"service":"timeir-relay","version":"1.0.0"}`。

### 执行端上线

首帧：

```json
{"type":"auth","role":"executor","executorId":"<执行端ID>","name":"客厅"}
```

中继登记房间并回 `{"type":"auth_result","ok":true}`。
同一 `executorId` 新连接**顶掉旧连接**（旧连接被关闭，控制端只收到
`presence online:true`，不会误报下线）。

### 控制端配对

```json
{"type":"pair","executorId":"...","code":"123456","controllerId":"...","controllerName":"我的手机"}
```

- 执行端不在线：回 `{"type":"error","code":"executor_offline","message":"执行端不在线"}`，
  **连接保留**，可等执行端上线后在同一连接重试 `pair`。
- 执行端在线：中继原样转发给执行端；执行端回
  `{"type":"pair_result","controllerId":"...","ok":true,"token":"...","executorName":"客厅"}`
  （失败时 `ok:false` 可带 `message`），中继原样转发回该控制端。
  配对码的校验、时效与尝试次数限制都在执行端实现。
- **配对后可在同一连接直接发下面的 `auth` 帧**转正式通道（推荐），
  断开重连再 auth 也可以；同连接 auth 的 `executorId`/`controllerId`
  必须与配对时一致。

### 控制端认证

```json
{"type":"auth","role":"controller","controllerId":"...","executorId":"...","token":"..."}
```

- 执行端不在线：回 `error executor_offline` 并**关闭连接**。
- 执行端在线：中继把该帧原样转发执行端（**中继不校验 token**）；
  执行端回 `{"type":"auth_result","controllerId":"...","ok":true/false}`：
  - 放行：中继回控制端 `{"type":"auth_result","ok":true,"executorId":"..."}`，
    紧接着回 `{"type":"presence","executorId":"...","online":true}`；
  - 拒绝：中继回 `{"type":"auth_result","ok":false}`（透传执行端的 `message`，如有）
    并关闭连接。
- 执行端 30 秒内不回结果：中继回 `error auth_timeout` 并关闭连接。

### 指令

已放行的控制端发：

```json
{"type":"request","reqId":"r1","method":"devices","params":{}}
```

`method` 为 `devices` / `command` / `schedules` / `ping` 等（中继不限制取值，
新 method 无需改中继）。中继附加连接绑定的 `controllerId` 后转发执行端
（控制端自己填的 `controllerId` 会被覆盖，防伪造）。执行端回：

```json
{"type":"response","reqId":"r1","controllerId":"...","ok":true,"data":{}}
```

中继按 `controllerId` 转发回对应控制端，**转发时去掉 `controllerId` 字段**，
控制端靠 `reqId` 对应请求。失败时执行端回 `ok:false` + `message`。

执行端中途断线时，在途 request 由中继回
`{"type":"response","reqId":"...","ok":false,"code":"executor_offline",...}`，
控制端不必等超时；执行端离线期间新发的 request 同样立即回该失败响应。

### 在线状态 presence

```json
{"type":"presence","executorId":"...","online":true}
```

执行端上线/断线时，中继通知该房间**已放行**的控制端；
控制端 auth 成功后也会收到一条 `online:true`（见上）。
执行端断线后控制端连接保留、无需重新认证，执行端重连后收到 `online:true`
即可继续发指令。

### 心跳与限制

- WS ping 帧 → 中继回 pong 帧；应用层 `{"type":"ping"}` → 回 `{"type":"pong"}`
  （未认证阶段也可发）。
- 中继每 30 秒对空闲连接主动发 WS ping；**90 秒无任何帧**（含 pong）断开清理。
  客户端建议开启 WS ping 保活（如 OkHttp `pingInterval` 20~30 秒）。
- 单条消息上限 1MB，超限关闭连接（close code 1009）；支持分片帧。
- 未认证阶段只接受 `auth` / `pair` / `ping`；未放行发 `request`
  回 `error unauthorized`（连接保留，可继续 auth）。
- 同一 `(executorId, controllerId)` 新连接配对/认证会顶掉旧连接。

## 安全说明

- 传输加密靠 Nginx 的 TLS（wss）；中继进程在本机内存中能看到明文
  token/配对码/指令（只转发、不落盘、不进日志）。服务器本身要保管好。
- 中继不校验执行端身份：**知道 `executorId` 的人可以冒充/顶掉执行端**，
  因此 `executorId` 必须用高熵随机值（如 UUID），不要用可猜的短 ID，
  也不要公开分享。控制端 token 与配对码的安全由执行端把关
  （配对码应短时效、限尝试次数；token 应可吊销）。
- 8766 只监听 `127.0.0.1`，不要在防火墙/安全组放行，避免绕过 TLS 直连中继。

## 自测

```bash
cd server && python3 test_relay.py
```

在 18766/18767 端口起临时实例，模拟执行端+控制端验证：health、离线报错、
配对→同连接认证→指令往返、心跳、认证拒绝、执行端顶号、断线 presence、
空闲超时断开。全部通过打印 `PASS`。

## 常见问题

- **`/health` 502**：中继没起来。`systemctl status timeir-relay` /
  `journalctl -u timeir-relay -n 50` 看原因；确认 8766 没被其它程序占用。
- **wss 连上马上断**：多半是反代片段没生效（缺 Upgrade 头）或 `location /ws`
  写错；对照第 3 步检查，并看 Nginx 错误日志。
- **连一会儿就断**：检查反代 `proxy_read_timeout` 是否 3600s；
  客户端是否回 pong / 发心跳（90 秒无帧会被中继断开）。
- **SSL 申请失败**：确认 DNS 已生效、80 端口可达，且 `/.well-known/`
  例外 location 已加上（否则验证请求被反代给中继返回 404）。
