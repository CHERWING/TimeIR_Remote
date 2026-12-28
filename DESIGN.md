# 万能遥控·独立版（免 Root）设计文档

> **实现状态说明（2026-12）**：本文档为早期设计稿。M1–M5 已实现（码库目录、固定码与空调 Lua 编码、选型添加、MIUI 风格面板、完整排程、锁屏/Doze/重启适配、导入模块 JSON、定时执行日志）。尚未实现：独立版导出 JSON、分享码/二维码匹配、固定码长按连发、排程冲突提示。实际功能与构建方式以 `README.md` 为准。


> 版本 v1.0 草案 · 作者 CHERWIN
> 应用名：**万能遥控·独立版**（暂定）
> 包名：`com.cherwin.miremotecontrol.Standalone`
> 定位：**不依赖 Root / LSPosed / 小米万能遥控 App** 的完整自定义红外遥控器

---

## 1. 目标与边界

| 目标 | 说明 |
|---|---|
| 完全免 Root | 普通 APK，直接安装；不读别的应用数据、不调用 LSPosed |
| 内置完整码库 | 打包 `mi_remote_database` 全量数据（13 类设备 / 1675 品牌 / 7354 型号，约 56MB / 9043 个 JSON） |
| 用系统红外发射 | 直接 `ConsumerIrManager.transmit(freq, int[] pattern)`（`TRANSMIT_IR` 为 normal 权限） |
| 选类型→品牌→型号加设备 | 也有搜索、型号详情预览、重复型号提示 |
| 兼容模块 JSON | 导入「小米万能遥控增强」导出的 `seagull.ir.export` JSON；也能导出同格式给模块导入 |
| 操作像小米万能遥控 | 首页设备卡片网格、空调大屏面板、TV/机顶盒方向键面板、通用按键面板、长按连发、状态记忆 |
| 完整定时/时段 | 与增强模块同等排程：仅一次/每天/工作日/周末/自定义星期、生效日期、时间段跨午夜、跳过下一次、锁屏/Doze/重启后仍执行 |
| 分享码/二维码匹配（可选） | 解析 `miremote://controller/share?...&si=[vendorId,deviceType,brandId,brandName,matchId]` 定位型号 |

非目标（v1 不做）：登录小米账号、云同步、模拟万能遥控 UI、从服务器下载码库。

---

## 2. 内置码库

### 2.1 数据来源

直接采用 `halifox/android_xiaomi_ir_lab` 仓库 `app/src/main/assets`（数据来自 `ysard/mi_remote_database`）：

- 实测：**56 MB，9043 个文件**
- 13 种设备类型、1675 个品牌文件、7354 个型号文件
- 索引层级（只能按上级显式 ID 逐级读，禁止全目录扫描）：

```text
devices.json
  → <deviceId>_<name>.json            （设备类型 / 品牌索引）
    → <deviceId>_<name>/<brand>_<brandId>.json （品牌 → 型号列表）
      → <deviceId>_<name>/models/<modelId>.json （型号详情）
```

### 2.2 设备类型编码

`1 电视 / 2 机顶盒 / 3 空调 / 4 DVD / 6 风扇 / 8 功放 / 10 投影仪 / 11 卫星电视 / 12 盒子 / 13 单反 / 14 灯泡 / 15 空气净化器 / 16 热水器`

### 2.3 型号文件两类

1. **固定码型号**（TV、盒子、风扇、灯、投影……以及少数空调 `type=1`）：
   - `data.frequency`：载波频率（Hz，**必须按型号读，不能写死 38000**）
   - `data.key: { "power": "Base64...", "power_r": "Base64...", ... }`
   - 解密链：
     ```text
     Base64 → AES-256-ECB/NoPadding（ASCII 密钥 fd7e915003168929c1a9b0ec32a60788）
            → 去掉尾部 0x20 空格 → GZIP → JSON int[] → ConsumerIrManager.transmit
     ```
   - `<key>_r` 是反向码：同一按键正/反码轮换发送（没有 `_r` 就一直发正码）；`_r` 不单独显示为按键。

2. **状态型空调**（`type=2`，均为 KK 来源）：
   - `key` 为数字 fid 映射：`1002` 基础状态字节、`1017` 扩展状态、`1518/1522` Lua 5.3 风格脚本、`300~303/305~307/1508~1510` 波形时序、`888888` 扩展功能表……
   - 编码引擎直接移植 IR lab 的 `KkAcLuaEncoder`（LuaJ 3.0.1 JME + 少量 JSON）：
     ```
     AcConfiguration.parse(modelId, key)
       → AcState(power, mode, temperature, fanSpeed, windDirection, extras)
       → fieldsForFunction(fid) → template(1002) → applyFunctionRules(1017)
       → runLua(1518/1522) → buildWave(300..307/1508..1510)
       → int[] pattern → transmit(frequency, pattern)
     ```
   - 能力来自配置，不写死：模式列表/温度上下限与步进/风速档位/扩展功能（ECO、sleep、Dry、Aux Heat、Light、Cleanse、display、lr_wind_mode…）
   - 某些 Lua 用了 bit32/位运算，LuaJ 不支持时按 IR lab 策略处理（`KkAcLuaEncoder` 已有 Bit32 兼容/跳过逻辑，不可编码时降级提示）。

### 2.4 打包方式（推荐 v1）

- 直接把 `assets` 原样放进 `app/src/main/assets`（aapt `-A assets` 打包进 APK，压缩后约 20~30MB）
- 运行时不一次性解析 9000 个文件：
  - 逐级按需读取：设备类型列表（几 KB）、选中类型的品牌 JSON、选中品牌的型号列表、选中型号的单个 JSON；
  - 内存 LRU：品牌列表 / 型号列表 / 最近 8 个型号配置；
  - 型号 JSON 解析一次后缓存 `RemoteDefinition`（键表 / AC 配置）;
  - 列表页读取可用后台线程 + 进度态。
- 备选（如果目录读取慢再做）：构建期 Python 预处理成 1 个 `catalog.db`（SQLite）打包，运行时只读 DB。v1 先保留原始 assets，便于核对。

---

## 3. 数据模型

### 3.1 设备（本地保存）

```java
class RemoteDevice {
    String id;            // "dev_" + 8位
    String name;          // 客厅空调 / 卧室电视
    int deviceType;       // 1/2/3/4/6/8/10/11/12/13/14/15/16
    int brandId;
    String brandName;
    String modelId;       // 目录中的型号 _id（如 72_2807）
    String matchId;       // 可选：如 kk_3_110_4754（分享码匹配用）
    String sourcePath;    // 相对 assets 的型号文件路径（避免重复按类型/品牌找）
    boolean statefulAc;   // true = 空调 type=2 Lua 状态型
    long createdAt;
    int order;
}
```

### 3.2 空调状态（每台独立保存，实时更新）

```java
class AcRuntimeState {
    int power;            // KK 语义：0=开，1=关
    int mode;             // 0 制冷 / 1 制热 / 2 自动 / 3 送风 / 4 除湿
    int temperature;
    int fanSpeed;         // -1 跟随模式自动；0 自动 / 1 低 / 2 中 / 3 高 / 4 超强
    int udWindDirect;     // 上下风向 direct
    int udWindDirectKey;  // 固定/摆风
    int lrWindDirect;
    Map<Integer,Integer> extras; // fid → state（ECO/sleep/Cleanse…）
    boolean initialized;
}
```

- 每次用户按键：更新状态 → `KkAcLuaEncoder.encode(config, state, functionId)` → 发码 → 落盘。
- UI 显示值映射（实机校准）：
  - 模式：0 制冷、1 制热、2 自动、3 送风、4 除湿
  - 风速：-1/0 自动、1 低、2 中、3 高、4 超强

### 3.3 固定码设备“按键表”

- 直接用型号 JSON 的 `key` 表生成；面板从按键表挑常用键；其余归到“全部按键”。
- 每个按键的正/反码状态（`_r` 轮换）保存在内存（可选持久化）。

### 3.4 排程模型

```java
class ScheduleRule {
    String id, deviceId;
    boolean enabled;
    int kind;             // 0=时间点 POINT，1=时间段 WINDOW
    int atMin;            // POINT
    ActionSpec action;    // POINT 动作
    int startMin, endMin; // WINDOW（end<=start 跨午夜）
    ActionSpec startAction, endAction;
    int days;             // 位图 bit0=周一..bit6=周日
    int repeatType;       // 0=每周，1=仅一次
    String onceDate;      // yyyy-MM-dd（仅一次）
    String startDate, endDate; // 生效日期范围（可空）
    boolean skipNext;
    long updatedAt;
}

class ActionSpec {
    int kind;             // 0=空调状态，1=固定码按键，2=宏序列（固定码多键）
    AcAction ac;          // 空调：power/mode/temp/fan/ud/extras；或"保持当前设置开机"
    String keyName;       // 固定码按键名，如 power / vol+ / key:12
    String macroId;       // 可选：多键序列
}
```

- 空调排程不再复用「预生成宏」：执行时用当前/指定的 `AcRuntimeState` 直接 Lua 编码，**任意温度/风速/模式/扩展组合都能排程**。
- “开机（保持上次设置）”→ 执行时读取该设备最新 `AcRuntimeState`（仅 power 改为开）编码发送。

---

## 4. 工程结构与分层

```
MiRemoteStandalone/
├── DESIGN.md / README.md
├── build-apk.sh                         # 本机手动编译链（JDK + android.jar + aapt + d8 + apksigner）
├── libs/                                # zxing/luaj/gson 等 jar（按需）
└── app/src/main/
    ├── AndroidManifest.xml
    ├── assets/                          # 全量码库（56MB）+ xposed 无关资源
    └── java/com/cherwin/miremotecontrol/Standalone/
        ├── catalog/                     # 码库读取层
        │   ├── AssetCatalog.java            # devices.json / 品牌 / 型号列表（逐级懒加载 + LRU）
        │   ├── DeviceDefinition.java
        │   ├── BrandDefinition.java
        │   ├── RemoteSummary.java
        │   └── ModelLoader.java             # 解析型号 JSON → FixedRemote / AcConfiguration
        ├── codec/
        │   ├── FixedIrDecoder.java          # AES-256-ECB + GZIP + JSON int[]
        │   ├── FixedRemote.java             # frequency + key→code 映射 + 正反码轮换
        │   ├── ac/                          # 移植 IR lab KK 空调编码器
        │   │   ├── AcConfiguration.java
        │   │   ├── AcState.java
        │   │   ├── AcExtraFunction.java
        │   │   ├── AcModeDefinition.java
        │   │   └── KkAcLuaEncoder.java      # 依赖 LuaJ
        │   └── IrTransmitter.java           # ConsumerIrManager 封装 + 校验 + 日志
        ├── data/
        │   ├── RemoteDevice.java
        │   ├── DeviceStore.java             # device-protected JSON 原子写
        │   ├── AcStateStore.java
        │   ├── ScheduleStore.java
        │   ├── ActionSpec.java / ScheduleRule.java
        │   └── BackupIO.java                # seagull.ir.export 导入/导出
        ├── sched/
        │   ├── Occurrences.java             # 同增强模块（星期/跨午夜/仅一次/生效日期）
        │   ├── AlarmScheduler.java          # 单主闹钟 setAlarmClock
        │   ├── AlarmReceiver.java           # 收集到期 → 先重排 → 起 FGS
        │   ├── BootReceiver.java            # LOCKED_BOOT_COMPLETED / TIME_SET / TIMEZONE_CHANGED
        │   └── IrTxService.java             # FGS specialUse：解码+发射，串行队列
        ├── ui/
        │   ├── Miuix.java                   # 复用增强模块原生 MIUIX 控件
        │   ├── MainActivity.java            # 设备卡片网格（2列）+ 添加/导入/设置
        │   ├── AddDeviceActivity.java       # 类型 → 品牌 → 型号（搜索/配对/预览）
        │   ├── RemoteActivity.java          # 按设备类型分发：AC 面板 / TV 面板 / 通用面板
        │   ├── AcPanelView.java             # 空调大屏（温度/模式/风速/扩展键动态构建）
        │   ├── FixedPanelView.java          # 固定码面板（方向键/数字/更多按键）
        │   ├── ScheduleActivity.java        # 排程列表/编辑（复用增强模块逻辑）
        │   ├── ExportActivity.java / ImportActivity.java
        │   └── ShareMatchActivity.java / QrScanActivity.java（M6 可选）
        └── util/HashUtil.java / ...
```

---

## 5. 免 Root 与权限清单

```xml
<uses-permission android:name="android.permission.TRANSMIT_IR"/>              <!-- normal，自动授予 -->
<uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM"/>     <!-- 需引导用户允许 -->
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE"/>
<uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"/>
<!-- 可选：<uses-permission android:name="android.permission.CAMERA"/>（扫码） -->
```

- **不申请 INTERNET**、不申请存储权限（文件读写走 SAF）；
- 不依赖任何其他 App 或 shell；
- 锁屏/Doze/重启：
  - `AlarmManager.setAlarmClock()` 主闹钟链
  - `IrTxService` FGS（`specialUse`）
  - `directBootAware` 的 `BootReceiver` 收 `LOCKED_BOOT_COMPLETED`
  - 设备与排程数据存 **device-protected** 存储（`createDeviceProtectedStorageContext()`），锁屏未解锁可读
- 权限体检页：精确闹钟、电池优化白名单、通知、HyperOS 自启动/省电策略。

---

## 6. 添加设备 / 型号配对

### 6.1 目录选择流程（主入口）

```
添加设备
 → ① 选择设备类型（devices.json：空调/电视/机顶盒/风扇/…）
 → ② 选择品牌（该类型品牌索引，支持搜索）
 → ③ 选择型号（品牌文件引用的型号列表，支持按型号名/ID 搜索；显示来源 kk/xm/xm 与键数）
 → ④ 型号预览：频率、固定键列表、或空调 type=1/2 & 支持模式/温度范围/扩展功能
 → ⑤ 命名保存 → 首页出现设备卡片
```

- 读取严格按上级引用（`tree.nodes[].keysetids[]`、`others[]._id`），不扫描未引用 models。
- 型号列表可显示 `frequency`、是否空调状态型、来源；坏数据跳过并标记原因。
- 同一 `modelId` 已添加过 → 提示“已有同型号设备，仍要添加另一个吗？”（允许两台，独立状态/排程）。

### 6.2 导入模块 JSON 配对

- 导入 `seagull.ir.export` 后：
  1. 若设备带 `matchId`（`kk_3_110_4754`）→ 在目录中按 `(deviceType=3, brandId=110, 型号 ID=4754)` 定位对应型号；
  2. 若只有 `deviceId`/`remoteId` → 用导出里的 `brandName/brandId/deviceType` 进入该品牌型号列表，匹配 `remoteId` 后缀或让用户确认；
  3. 匹配成功后创建独立版设备并导入按键/宏/排程；匹配不到则保留为“导入设备（无目录型号）”的固定码设备，仍可发已导入按键。
- 模块的空调网格宏名 `开|mode|temp|wind` 解析为 `ActionSpec(AC 状态)`，这样定时直接走独立版编码器。
- 导出给模块：写 `seagull.ir.export` v1；独立版状态型排程导出为模块可接受的动作（如生成对应的 `开|mode|temp|wind` 宏或扩展 v2 字段），并提供兼容开关。

### 6.3 分享码/二维码（M6）

- 解析 `miremote://controller/share?v=1&si=[vendorId,deviceType,brandId,brandName,matchId]`
- 例：`si=[1004,3,110,"美的","kk_3_110_4754"]` → 设备类型 3 空调、品牌 110 美的、matchId 尾段 `4754` → 在 `3_AC/美的_110` 的型号列表里找 `4754`（或 `kk_3_110_4754`），直接进入型号预览添加。
- 可选相机扫码（复用增强模块的 Camera1 + ZXing 方案）。

---

## 7. 遥控操作界面（仿小米万能遥控）

### 7.1 首页

- MIUIX 风格 2 列设备卡片网格（复用增强模块 `Miuix.java` 的颜色/圆角/开关/胶囊按钮）：
  - 卡片：设备名、类型图标/文案、当前状态（空调：`开 · 制冷 26℃ · 风速自动`；固定码：最近按键）
  - 右上角 `＋` 添加设备；底部/工具栏：导入 JSON、导出、权限体检
- 长按卡片/卡片菜单：重命名、排序、删除（二次确认，连带清掉按键状态/排程）

### 7.2 空调面板（AcPanelView，核心体验）

参照小米万能遥控空调页：

```
┌────────────────────────────────────────────┐
│ ‹  客厅空调                    ⋮ 定时 / 设置 │
│                                            │
│              26℃   ❄ 制冷                  │
│                                            │
│   〰 风速 自动      ↕ 风向上      ↕ 扫风     │
├────────────────────────────────────────────┤
│         [电源]              [模式]          │
├────────────────────────────────────────────┤
│    [风速]        [风向]        [扫风]       │
├────────────────────────────────────────────┤
│       [ − ]       温度        [ + ]         │
├────────────────────────────────────────────┤
│  动态扩展键（根据 AcConfiguration）：        │
│  睡眠 / ECO / 辅热 / 清洁 / 显示 / 左右扫风… │
└────────────────────────────────────────────┘
```

- 按键行为：
  - 电源：切 power 并发送（functionId=1 或相应编解码）
  - 温度 ±：按当前模式 min/max/step 修改 → 发码
  - 模式：按该型号支持的 model 列表循环 → 发码
  - 风速：按 `getSupportedWindSpeed` 循环（含自动）→ 发码
  - 风向 / 扫风：`UDWindDirectKey`/`LRWindDirect` 对应的状态位
  - 扩展功能：从 `AcConfiguration` 的 `AcExtraFunction` 列表生成；点击按状态范围循环（0/1、0/1/2…）→ 发码
- 每次交互：更新 `AcRuntimeState` → `KkAcLuaEncoder.encode(config, state, fid)` → `IrTransmitter.transmit(frequency, pattern)`；失败提示并回滚状态。
- 长按：温度/风向连续触发（300ms 间隔）；其他长按可做提示。
- 面板顶部状态条实时显示 power/mode/temperature/fanSpeed/extras，和实体面板保持同步。
- 右上角「定时」入口 → 该设备排程页（对话框/底部弹层，MIUIX）。

### 7.3 固定码面板（TV / 机顶盒 / 风扇 / 灯 / 投影 / 热水器 / 净化器 / 单反 / 功放 / 盒子）

- 根据型号 `key` 表动态拼装：
  - 主键区：电源、静音
  - 方向区：上/下/左/右/OK（若存在对应键名或数字键映射）
  - 音量 ± / 频道 ±（支持长按连发，间隔 300ms）
  - 数字键 0–9（若存在）
  - 常见功能键：主页/返回/菜单/信号源/设置等（按实际存在才显示）
  - `全部按键` 网格：把该型号所有 key（去掉 `_r`）按字母/拼音排序，支持搜索
- 每个按键：`FixedIrDecoder.decode(当前正/反码)` → `transmit(frequency, pattern)`；发送后切换 `_r` 状态。
- 解码异常/坏码：按钮置灰或点击 Toast 提示，不崩溃。

### 7.4 通用交互细节

- 短按单发；长按（方向/音量/频道）每 300ms 连发，抬手停。
- 发送前校验 `ConsumerIrManager.hasIrEmitter()`；无红外设备时首页提示“本机没有红外发射器”。
- 触觉反馈可选（轻震），设置项默认开。
- 屏幕常亮开关（遥控页可选）。
- 全部操作记录最近 20 条日志（设备/按键/频率/码长/成功失败），排障用。

---

## 8. 定时 / 时段排程（独立版增强）

与增强模块一致的排程体验，但动作直接面向独立版设备：

### 8.1 规则能力

- 类型：**时间点**、**时间段**（开始动作 → 结束动作，支持跨午夜）
- 重复：仅一次（指定日期）、每天、工作日、周末、自定义星期
- 生效日期范围（开始日期/结束日期/清除）
- 启用/停用开关、跳过下一次、删除、**编辑**（时间/动作/重复/日期）
- 列表按「下次执行时间」排序，显示 `下次 今天/明天/周X HH:mm`
- 时间冲突检测提示

### 8.2 可选动作

- 空调：
  - 关机
  - 开机（保持当前设置 → 读取当前 AcRuntimeState，仅将 power 改为开）
  - 开机并设置：模式、温度（按型号支持的 16–30 或范围）、风速（自动/低/中/高/超强）、上下风向、扩展功能开关（多选）
  - 每次执行时实时 Lua 编码，因此任意组合都支持（不像增强模块只能选预生成网格）
- 固定码设备：
  - 单键（从该型号 key 表选）
  - 多键序列（录制/手动编排，保存为宏，动作即按序回放）

### 8.3 执行链（免 Root）

```
AlarmScheduler.scheduleNext() → 单个 AlarmManager.setAlarmClock
  → AlarmReceiver（收集 ±120s 到期动作，处理 skipNext，先排下一次）
  → startForegroundService(IrTxService)
  → IrTxService（specialUse FGS）：逐条解码/编码 → ConsumerIrManager.transmit
  → 失败重试 1 次；完成 stopSelf
```

- 数据全部在 device-protected 存储；`BootReceiver`（directBootAware）收 `LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED` / `TIME_SET` / `TIMEZONE_CHANGED` / `MY_PACKAGE_REPLACED` 重排
- 每次修改规则/执行后均从当前时间重新算下一次触发（不重复排同一时刻）
- 通知：执行时发低优先级前台通知；失败标红可选

---

## 9. 导入 / 导出 JSON 兼容

### 9.1 格式

沿用 `seagull.ir.export` JSON v1：

```json
{
  "format": "seagull.ir.export", "version": 1, "exportedAt": 0,
  "app": {...},
  "devices": [{
    "id": "mr_14", "remoteId": 14, "remoteType": 101, "name": "美的空调",
    "vendorId": 1004, "deviceType": 3, "brandId": 110, "brandName": "美的",
    "matchId": "kk_3_110_4754",
    "keys": [...], "macros": [...], "rules": [...]
  }],
  "unassigned": [...], "history": [...], "sha1": "..."
}
```

独立版在 `devices[]` 追加可选字段：`modelId`、`sourcePath`、`statefulAc`；`rules[]` 追加可选 `action` / `startAction` / `endAction`（v2 扩展字段，老导入器忽略）。`sha1` 校验保持不变。

### 9.2 导入模块 JSON（v1）

- 解析 `format/version/sha1`，预览设备/按键/宏/排程数量；
- 设备：优先按 `matchId` 去目录匹配型号（自动通过类型→品牌→型号定位）；找不到时建立“导入设备”（固定码按键表直接用导入 keys）；`remoteId` 映射为独立 dev id 并保留原 `source` 记录；
- 按键按 `freq+pattern` 哈希去重；宏同名更新 steps（保留 id）；
- 排程：按重复/时间/生效日期映射；空调动作解析宏名 `开|mode|temp|wind` → AC 状态动作（mode 索引按 0制冷/1制热/2自动/3送风/4除湿，风速 -1/0自动 1低 2中 3高）；其他宏 → 固定码宏动作；
- 导入后自动重排闹钟。

### 9.3 导出给模块

- 输出 `seagull.ir.export` v1 兼容字段：每台设备导 `keys`（独立版当前按键码缓存 + 固定码型号解码结果）与 `macros/rules`；
- 空调状态型设备的排程动作导出为模块可解析的宏（如 `开|mode|temp|wind`）和对应 key；模块导入后可直接使用。

---

## 10. 性能与包体预算

| 项 | 预算 |
|---|---|
| APK 体积 | 码库 assets 56MB → 压缩后 APK 约 20–35MB（aapt 默认压缩 JSON；必要时打包 `.zip`） |
| 首次冷启动 | 只读 `devices.json`（<10KB）+ 读取本地设备列表；不预加载码库 |
| 品牌/型号列表 | 后台线程读单个 JSON（几十 KB～几百 KB）；LruCache 复用 |
| 型号 JSON | 选中时解析一次并缓存；AC 配置保留在内存（最近 4–8 个） |
| 单次发码 | 固定码：缓存 decode 后的 `int[]`；空调：LuaJ 编码结果按 state 哈希 LRU 缓存（最近 16 个状态） |
| 依赖 | `org.luaj:luaj-jme:3.0.1`（~250KB jar，自定义精简可选）；`zxing-core`（仅 M6 扫码需要）；JSON 用 Android 自带 `org.json`（避免 Gson 体积） |

### 构建方案

- 继续沿用增强模块的本机免 Gradle 编译链（Termux JDK17 + android-34 `android.jar` + aapt(Android16) + d8 + apksigner）：
  - `aapt package -A app/src/main/assets ...` 打包码库与资源
  - javac classpath 增加 `libs/luaj-jme-3.0.1.jar`（及可选 zxing）
  - d8 把 `luaj` jar 与自己的 class 一起 dex（增强模块已用同样方式把 zxing jar 塞进 d8 输入）
- 同时提供 Gradle 骨架（Android Studio 可打开）。

---

## 11. 里程碑

| 阶段 | 内容 | 验收 |
|---|---|---|
| M0 | 新建工程文件夹 + 设计文档（本次） | 文档评审通过 |
| M1 | 拷贝 56MB assets；`AssetCatalog` 逐级加载设备类型/品牌/型号；空壳首页 | 能选到 美的→4754 等型号 |
| M2 | 固定码：`FixedIrDecoder` + `FixedRemote` + TV/通用面板 + `IrTransmitter` | 电视型号按电源能发射 |
| M3 | 空调状态型：移植 `AcConfiguration/AcState/KkAcLuaEncoder` + LuaJ；AC 面板 + 状态持久化 | 美的空调 开/关/温度/风速正确（对照实机） |
| M4 | 设备存储/重命名/删除；导入模块 JSON 配对型号；导出 JSON | 模块导出的美的 JSON 可导入并使用 |
| M5 | 排程引擎（POINT/WINDOW/仅一次/星期/生效日期/跳过/编辑）+ 锁屏/Doze/重启 | 锁屏到点正确开关空调 |
| M6 | 分享码/二维码匹配型号、相机扫码、UI 打磨、性能优化 | 扫 `si=[1004,3,110,"美的","kk_3_110_4754"]` 定位到美的空调 |
| M7 | 包体/缓存/异常处理/验收 | 全量验收通过 |

---

## 12. 风险与兜底

1. **LuaJ 兼容性**：部分型号 Lua 用了 Lua 5.3 的 `& | ~ >> <<` 位运算；IR lab 的 `KkAcLuaEncoder` 已带检测与降级策略。若某型号无法编码：面板提示“该型号暂不支持”，不影响其他型号。
2. **码库坏数据**：部分型号 `frequency=0` 或 base64 解密失败；加载时逐级校验，坏型号在列表中标记原因并禁止发送。
3. **APK 体积大**：assets 56MB 压缩后仍几十 MB；如果过大，M6 改为构建期生成压缩 zip / SQLite 单文件并删除原始 JSON（可控制在 ~15MB）。安装到 /data 无压力。
4. **性能**：品牌/型号列表 JSON 较大（品牌 JSON 可达数百 KB）；后台线程解析 + 缓存 + 分页/搜索。
5. **小米/HyperOS 后台限制**：与前模块同样用精确闹钟 + FGS + 电池优化/自启动引导。
6. **型号匹配歧义**：同一 `matchId` 可能对应多台设备/多个型号；配对页显示型号来源与键数/空调能力，允许用户确认，不自动盲选。
7. **红外协议长按/连发**：部分设备需要反码轮换与间隔；按型号固定码正反码交替，连发间隔 300ms，实测调整。

---

## 13. 与「小米万能遥控增强」的关系

- 增强模块 = 寄生在官方 App 上的 LSPosed 模块（需要 Root/LSPosed，复用官方码库与 SDK）
- 独立版 = 完全独立 App（免 Root，内置码库 + 自研编码引擎），功能对齐：
  - 设备/型号目录 ↔ 官方 mydevice
  - 固定码解码 / KK 空调 Lua 编码 ↔ 官方 SDK
  - 排程/导出/导入 JSON ↔ 同一套数据格式，可双向互通
- 两者可同时安装，包名不同（`...Enhance` vs `...Standalone`），互不干扰。
