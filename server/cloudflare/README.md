# 时控红外遥控 · 云端中继（timeir-relay）Cloudflare 版

> 文中 `relay.example.com` / `relay2.example.com` / `example.com` 均为示例占位域名，部署时换成你自己的域名。

与自建中继 `../relay.py`（`wss://relay.example.com/ws`）协议完全相同的
备用中继，跑在 Cloudflare Workers + Durable Objects 上：每个
`executorId` 一个 Durable Object 房间转发消息，WebSocket 用
Hibernation API，空闲时房间休眠、不占时长。自建服务器挂了或维护时，
两端改填备用地址即可继续用（见「主备使用方式」）。

- **中继只转发、不存指令**；`token` 与配对码由**执行端校验**，
  中继不校验、不记录（日志只记连接/断开/配对与认证的成败，id 只打前 8 位）
- 在途 request 的 `reqId` 映射存在房间的 Durable Object 存储里
  （执行端断线时要逐个回失败），不含指令内容

## 文件

| 文件 | 说明 |
| --- | --- |
| `worker.js` | Worker 入口 + `RelayRoom` Durable Object（单文件，无依赖） |
| `wrangler.toml` | wrangler 部署配置（DO 绑定、SQLite migration、自定义域名示例） |
| `README.md` | 本文件 |

## 连接地址（与自建版的唯一区别）

WS 连接建立时中继还不知道 `executorId`（它在首帧 `auth`/`pair` 里），
而 Durable Object 房间必须在连接建立时选定、之后无法迁移，所以
**连接 URL 必须带查询参数 `?executorId=` 来选房间**：

```text
wss://relay2.example.com/ws?executorId=<执行端ID>
wss://timeir-relay.<你的账号子域>.workers.dev/ws?executorId=<执行端ID>
```

- 首帧里的 `executorId` 必须与查询参数一致，不一致回
  `error bad_request` 并关闭连接；不带参数直接回 HTTP 400
  `{"ok":false,"error":"executorId_required"}`。
- `executorId` 里若有 URL 特殊字符要做 URL 编码（UUID 之类不用）。
- 健康检查不需要参数：`GET /`、`GET /health` 返回
  `{"ok":true,"service":"timeir-relay","version":"1.0.0"}`。
- **兼容说明**：主中继 `relay.py` 解析路径时会忽略查询参数，所以
  `wss://relay.example.com/ws?executorId=<执行端ID>` 在主中继上同样能连。
  App 两边统一用带 `?executorId=` 的地址格式，主备切换只换域名。
- 注意 `executorId` 出现在 URL 里，可能被 Cloudflare 的日志/分析
  记录到：它必须用高熵随机值（如 UUID），不要公开分享完整连接地址，
  怀疑泄露就换一个新的 `executorId`（两端一起换、重新配对）。

## 部署（二选一）

### 方式 A：Cloudflare 后台粘贴代码

1. 登录 Cloudflare 后台 →「Workers & Pages」→「Create」→
   「Start with Hello World!」→ 名称填 `timeir-relay` →「Deploy」
   先把占位 Worker 建出来。
2. 进入该 Worker →「Edit code」，删掉占位代码，把 `worker.js`
   全文粘贴进去 →「Deploy」。先部署一次，Durable Object 类
   `RelayRoom` 才会被后台识别。
3. 回到 Worker →「Settings」→「Bindings」→「Add」→
   「Durable Object」：变量名填 `RELAY`，类名选/填 `RelayRoom`。
   若后台询问存储后端，选 SQLite（免费计划只支持 SQLite 后端，
   对应 `wrangler.toml` 里的 `new_sqlite_classes`）。
4. 绑定加好后**再部署一次**（「Edit code」→「Deploy」，或
   Deployments 里重新部署最新版），绑定才生效。
5. 绑定域名（见下「绑域名」），然后按「验证」一节自检。

> 只粘贴代码没加绑定时，`/health` 正常但连 `/ws` 会回 HTTP 500
> `{"ok":false,"error":"relay_binding_missing"}`，补上第 3、4 步即可。

### 方式 B：wrangler 命令行

本机装有 Node.js 时，在本目录执行：

```bash
cd server/cloudflare
npx wrangler login     # 浏览器里授权 Cloudflare 账号（只需一次）
npx wrangler deploy    # 按 wrangler.toml 部署，含 DO 绑定与 migration
npx wrangler tail      # 看实时日志（只有连接事件，id 前 8 位）
```

升级就是改完 `worker.js` 再跑一次 `npx wrangler deploy`；
已连接的 WebSocket 在新版部署后会被断开，靠 App 重连恢复，
执行端重连后控制端会收到 `presence online:true`。

### 绑域名

- **自定义域名 `relay2.example.com`**：前提是 `example.com` 的 DNS
  托管在同一个 Cloudflare 账号下，且 `relay` 子域名没有被其它
  A/CNAME 记录占用。满足时二选一：取消 `wrangler.toml` 里
  `routes` 三行的注释后 `npx wrangler deploy`；或后台 Worker →
  「Settings」→「Domains & Routes」→「Add」→「Custom domain」
  填 `relay2.example.com`。Cloudflare 会自动建 DNS 记录并签发证书，
  不要自己再手动加 `relay` 的 A/CNAME 记录以免冲突。
  这只新增 `relay` 子域名，不影响主中继的 `relay.example.com`。
- **DNS 不在 Cloudflare**（如还在域名商/宝塔那边）：不要为了绑
  域名仓促把整个 `example.com` 的 NS 迁到 Cloudflare——迁移前要把
  现有全部 DNS 记录（含 `sk`、邮箱 MX/SPF 等）在 Cloudflare 里
  逐条建好再切 NS。更省事的是先用 workers.dev 子域：
  部署后后台 Worker 页会显示
  `https://timeir-relay.<你的账号子域>.workers.dev`，
  App 里填 `wss://timeir-relay.<你的账号子域>.workers.dev/ws?executorId=...`
  即可，功能与自定义域名完全一致。

## 验证

```bash
# 健康检查（换成你的域名）
curl https://relay2.example.com/health
# 期望：{"ok":true,"service":"timeir-relay","version":"1.0.0"}

# /ws 不带 executorId 应回 400 executorId_required（带 Upgrade 头时）
curl -i -H "Connection: Upgrade" -H "Upgrade: websocket" \
  -H "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==" \
  -H "Sec-WebSocket-Version: 13" https://relay2.example.com/ws
```

再用 App 实测一遍完整链路：执行端与控制端都填备用地址 →
配对 → 认证 → 发一条指令看响应 → 断开执行端看控制端收到
`presence online:false` → 执行端重连收到 `online:true` 后指令恢复。

想手动看帧可以用 `websocat`（或任意 WS 客户端）开两个终端：

```bash
# 终端 1 模拟执行端（executorId 换成测试值，两个终端一致）
websocat "wss://relay2.example.com/ws?executorId=test-executor-1"
{"type":"auth","role":"executor","executorId":"test-executor-1","name":"客厅"}
# 期望收到 {"type":"auth_result","ok":true}

# 终端 2 模拟控制端配对
websocat "wss://relay2.example.com/ws?executorId=test-executor-1"
{"type":"pair","executorId":"test-executor-1","code":"123456","controllerId":"test-controller-1","controllerName":"我的手机"}
# 终端 1 会收到这条 pair，在终端 1 回：
{"type":"pair_result","controllerId":"test-controller-1","ok":true,"token":"test-token","executorName":"客厅"}
# 终端 2 收到 pair_result 后同连接认证：
{"type":"auth","role":"controller","controllerId":"test-controller-1","executorId":"test-executor-1","token":"test-token"}
# 终端 1 收到 auth 后回：
{"type":"auth_result","controllerId":"test-controller-1","ok":true}
# 终端 2 应紧接着收到 auth_result ok:true 与 presence online:true
```

## 主备使用方式

| | 地址（`executorId` 两边相同） |
| --- | --- |
| 主（自建） | `wss://relay.example.com/ws?executorId=<执行端ID>` |
| 备（Cloudflare） | `wss://relay2.example.com/ws?executorId=<执行端ID>` |

- 两个中继是**彼此独立的房间**：执行端和控制端必须连在同一个
  中继上才能互通，一边主一边备是通不了的。
- 切换时两端一起改地址。配对状态与 token 存在执行端、由执行端
  校验，中继不存，所以只要 `executorId` 不变，切到备用中继
  **不用重新配对**，控制端用原 token 认证即可。
- App 是否自动故障转移取决于 App 实现；中继侧不做主备同步，
  手动切换也完全可用。

## 协议（与 `../README.md` 相同，此处只列要点）

执行端与控制端都连 `WS /ws?executorId=...`，消息为 JSON 文本帧。

- **执行端上线**：首帧
  `{"type":"auth","role":"executor","executorId":"...","name":"客厅"}`，
  中继回 `{"type":"auth_result","ok":true}` 并通知已放行控制端
  `presence online:true`。同 `executorId` 新连接顶掉旧连接，
  控制端不会误收 `online:false`。
- **控制端配对**：`{"type":"pair","executorId":"...","code":"123456","controllerId":"...","controllerName":"我的手机"}`。
  执行端不在线回 `error executor_offline` 且**连接保留**可重试；
  在线则原样转发，执行端的 `pair_result` 原样转回。
  配对后可在同一连接直接发 `auth`（id 必须与配对一致）。
- **控制端认证**：`{"type":"auth","role":"controller","controllerId":"...","executorId":"...","token":"..."}`，
  中继原样转发执行端验 token。执行端不在线回
  `error executor_offline` 并**关闭连接**；放行回
  `{"type":"auth_result","ok":true,"executorId":"..."}` 紧跟
  `{"type":"presence","executorId":"...","online":true}`；
  拒绝回 `auth_result ok:false`（透传 `message`）并关闭连接；
  执行端 30 秒不回结果回 `error auth_timeout` 并关闭连接
  （配对 30 秒不回结果回 `error pair_timeout`，连接保留可重试）。
- **指令**：已放行控制端发
  `{"type":"request","reqId":"r1","method":"devices","params":{}}`，
  中继附加连接绑定的 `controllerId`（覆盖自填值，防伪造）后转发
  执行端；执行端回 `response`（带 `controllerId`），中继剥掉
  `controllerId` 按连接转回对应控制端，靠 `reqId` 对应请求。
  未放行发 `request` 回 `error unauthorized`（连接保留）。
  同一 `(executorId, controllerId)` 新连接配对/认证顶掉旧连接，
  在途请求归新连接、不误删。
- **执行端断线**：在途 request 逐个回
  `{"type":"response","reqId":"...","ok":false,"code":"executor_offline",...}`，
  已放行控制端收到 `presence online:false` 且连接保留，
  执行端重连后收到 `online:true` 即可继续发指令、无需重新认证。
- **心跳与限制**：应用层 `{"type":"ping"}` 回 `{"type":"pong"}`
  （未认证阶段也可发）；WS 协议层 ping 由 Cloudflare 运行时自动
  回 pong。单条消息上限 1MB，超限关闭连接（close code 1009）；
  每房间连接上限 512（自建版是全局 512）；每控制端在途
  request 上限 1000，超限回 `response code too_many_requests`；
  坏 JSON / 缺 `type` 回 error 后关闭连接。

### 与自建版的差异（实现层面）

- 连接 URL 必须带 `?executorId=`（原因见上），且首帧 id 必须一致。
- **空闲超时只看消息帧**：WS 协议层 ping/pong 由运行时处理、
  不进房间代码，刷新不了活跃时间。所以客户端必须发应用层
  `{"type":"ping"}` 保活，建议 25~30 秒一次；90 秒无任何消息帧
  连接会被断开（执行端断开会照常通知 `presence online:false`）。
  自建版靠 WS pong 计活跃，这一点两边不同，App 以应用层 ping
  为准即可两边通用。
- 超时检查靠房间的 alarm 定时唤醒，触发时刻可能比截止时间晚
  几秒（alarm 提前触发时会复查再排），不影响协议语义。
- 连接上限是每房间 512 而非全局；健康检查由 Worker 入口直接
  回答、不进房间。

## 免费额度注意事项

以下数字为 Cloudflare 免费计划的 Durable Objects 额度，
以官网当前说明为准：
<https://developers.cloudflare.com/durable-objects/platform/pricing>

- DO 请求 100,000 次/天、时长 13,000 GB-s/天；SQLite 行读
  500 万/天、行写 100,000/天、存储 5 GB。超额后对应操作会
  失败到次日 00:00 UTC 重置，免费计划不会自动产生账单。
- **Hibernation 省时长**：房间空闲休眠时不计时长，只有处理
  消息/alarm 的短暂唤醒计时长，所以执行端 24 小时挂着连接
  本身几乎不消耗时长额度。不要改成 `server.accept()` 的普通
  WebSocket 接法，那会让房间全程占时长。
- 入站 WebSocket 消息按 20:1 折算 DO 请求，出站消息与 WS
  协议层 ping 不计请求；alarm 触发计 1 次请求。健康检查只计
  Worker 请求、不进房间。
- 本实现的额外存储写：每次应用层 ping 等消息会把超时 alarm
  往后推（攒够 5 秒才写一次），每条 request/response 会写一次
  在途映射。粗算个人使用：执行端+控制端各 30 秒一次 ping 约
  5,760 条入站消息/天，折算约 288 次 DO 请求、数千次行写，
  离免费额度都很远。心跳别调太密（如 5 秒一次会变成 6 倍），
  25~30 秒足够满足 90 秒空闲超时。
- 若将来很多执行端共用这一个 Worker，额度是账号级共享的；
  真超了再考虑 Workers Paid，不要靠拉长心跳硬撑（会触发空闲断开）。

## 安全说明

- 传输加密靠 Cloudflare 的 TLS（wss）；中继在 Cloudflare 内存中
  能看到明文 token/配对码/指令（只转发、不进日志）。介意流量
  过第三方时以自建主中继为主、Cloudflare 只作备用。
- 中继不校验执行端身份：**知道 `executorId` 的人可以冒充/顶掉
  执行端**，且本版 `executorId` 还出现在连接 URL 里（见上），
  务必用高熵随机值、不要公开分享完整地址。
- 控制端 token 与配对码的安全由执行端把关（配对码应短时效、
  限尝试次数；token 应可吊销），与自建版相同。
- Worker 本身没有密钥/环境变量要保管；Cloudflare 账号要开
  两步验证，wrangler 的登录凭据不要外泄。

## 常见问题

- **`/health` 正常、连 `/ws` 回 500 `relay_binding_missing`**：
  DO 绑定没加或加完没重新部署，见部署方式 A 第 3、4 步。
- **连 `/ws` 回 400 `executorId_required`**：URL 没带
  `?executorId=`，或值为空/超过 128 字符。
- **连上后回 `error bad_request` 并被关**：首帧 `executorId`
  与 URL 参数不一致，或首帧不是 `auth`/`pair`。
- **配对回 `executor_offline`**：执行端没连在这个中继上
  （检查两端是否都切到了备用地址、`executorId` 是否一致）。
- **连一会儿就断**：客户端没发应用层 `{"type":"ping"}`
  （只靠 WS ping 不算活跃），90 秒无消息帧会被断开。
- **自定义域名绑不上**：`example.com` 的 DNS 不在该 Cloudflare
  账号下，或 `relay` 子域名已被其它记录占用；先用 workers.dev
  子域，功能一致。
- **看日志**：`npx wrangler tail` 或后台 Worker →
  「Observability」/「Logs」。日志不含 token/配对码/指令，
  排查时也不要把它们贴到别处。
