# Pixel Watch 远程控制尼康 Z 系列相机：架构与协议设计方案

## 1. 系统整体架构与职责划分

本方案采用 **“Pixel 手机作为有线核心网关（Hub）+ Pixel Watch 作为轻量化远程控制器（Controller）”** 的三端架构，在无需 Root 的前提下实现稳定、低延迟的远程拍摄、参数调节（含表冠旋钮调参）、B 门长曝光、间隔摄影、录像启停与拍后缩略图回看。

```mermaid
flowchart LR
    subgraph Watch["Pixel Watch (Wear OS)"]
        WUI["Wear Compose M3 UI\n(拍摄 / 表冠调参 / B门 / 延时 / 缩略图)"]
        WRepo["WearSyncClient\n(DataLayer + 乐观更新)"]
    end

    subgraph Phone["Pixel 手机 (Android Host Hub)"]
        PBridge["WearBridgeService\n(MessageClient / DataClient)"]
        PService["CameraHostService\n(ForegroundService: connectedDevice)"]
        PSched["任务引擎\n(延时调度 / B门权威计时 / 缩略图压缩)"]
        PState["CameraStateMachine\n(单一事实来源)"]
        PPTP["NikonZDriver + PtpSession\n(单线程串行 PTP 事务队列)"]
        PUSB["Android UsbManager\n(USB Host Bulk Transfer)"]
    end

    subgraph Camera["尼康 Z 系列相机 (Z5 / Zf / Z8)"]
        CPTP["PTP/MTP 固件服务\n(VID 0x04B0, MTP/PTP 模式)"]
    end

    WUI <--> WRepo
    WRepo <-->|"Wearable Data Layer\n(蓝牙 / Wi-Fi)"| PBridge
    PBridge <--> PService
    PService --> PState
    PService --> PSched
    PSched --> PPTP
    PState <--> PPTP
    PPTP <--> PUSB
    PUSB <-->|"USB-C 数据线 (OTG)\nUSB Bulk In / Out"| CPTP
```

### 核心设计原则
1. **手机是单一事实来源（Single Source of Truth）**：所有相机真实状态、合法参数档位表、延时拍摄调度器、B 门主计时器都运行在手机端的前台服务中。即便手表息屏、省电或蓝牙短时断连，正在进行的延时摄影或 B 门曝光也不会中断。
2. **手表零协议耦合**：手表不感知任何 PTP 二进制细节，仅消费 `:shared` 定义的高层 UI 状态模型并发送语义指令。
3. **传输与协议解耦**：底层抽象 `PtpTransport` 接口，日常可运行在真实 `UsbPtpTransport` 上，单元测试与无真机联调可运行在内存 `FakePtpTransport` / `MockNikonCamera` 上。

---

## 2. 开源参考项目与技术路线选型

### 2.1 参考开源项目调研结论

| 项目 | 语言 / 平台 | 核心借鉴点 |
| :--- | :--- | :--- |
| **`michaelzoech/remoteyourcam-usb`** | Java / Android | 经典无 Root Android USB Host PTP 架构：单线程串行命令队列、`NikonCamera` 对 `0x90C7 GetEvent` 与 `0x90C8 DeviceReady` 的轮询模式。 |
| **`haecksenwerk/nico`** | Kotlin + Compose M3 / Android | 现代纯 Kotlin + `UsbManager` 直连尼康 Z 系列机身的开源验证。 |
| **`gphoto/libgphoto2`** (`camlibs/ptp2/`) | C / 跨平台 | 尼康 Z 系列操作码与属性码的权威参考源（`ptp.h`/`ptp.c`），包含 `0x90CA GetVendorPropCodes`、`0x9207` 两参数定义、`0xD100` 哨兵值以及 Z6/Z7/Z8/Z9 录像与 `ChangeCameraMode` 实测坑点。 |
| **`dukus/digiCamControl`** (`NikonBase.cs`) | C# / Windows | 尼康全系机身差异分层（Quirk Profile）与 B 门/属性枚举抽象思路。 |
| **`hubaiz/DslrDashboard`**（早期开源版） | Java / C++ / Android | Android USB OTG 端点管理与断连恢复参考。 |
| **`google/horologist`** | Kotlin / Wear OS | Wear OS DataLayer 分层、圆屏交互及旋转表冠最佳实践参考。 |
| **`WitherredAway/CameraRemote` & `Aghajari/OpWear-Cam`** | Kotlin / Wear OS | `MessageClient` 触发瞬时指令 + `DataClient Asset` 节流推送压缩缩略图（带时间戳与 `.setUrgent()`）。 |

### 2.2 最终定型技术栈

| 模块 | 最终选型 | 定型理由 |
| :--- | :--- | :--- |
| **手机 ↔ 相机协议栈 (`:ptp-nikon`)** | **纯 Kotlin 自研 PTP 协议栈 + Android `UsbManager`** | 相比 NDK 集成 `libgphoto2 + libusb`，无交叉编译与 JNI/Native 崩溃风险，每一帧 16 进制 PTP 报文可直接打日志定位 Z5/Zf/Z8 固件差异，配合 Wi-Fi ADB 迭代效率极高。 |
| **手机 ↔ 手表通信 (`:shared`)** | **Google Play Services Wearable Data Layer (`CapabilityClient` + `MessageClient` + `DataClient`) + `kotlinx.serialization` (JSON)** | 不引入 `Horologist + Protobuf` 的 `protoc` 代码生成链，避免 Gradle 兼容隐患；状态包体积 < 500B，JSON 轻量、零额外编译插件且极易抓包排错。 |
| **手机端 (`:mobile`)** | **Jetpack Compose (Material 3) + `ForegroundService (connectedDevice)`** | 兼顾 USB 独占连接、任务托管调度与阶段 0 PTP 协议探针诊断台。 |
| **手表端 (`:wear`)** | **Wear Compose Material 3 + 原生 `rotaryScrollable` + 触觉反馈** | 原生适配 Pixel Watch 圆屏、旋转表冠步进调参和 Ambient Mode。 |

### 2.3 多模块 Gradle 工程结构

```text
nikon_remote_control/
├── docs/ARCHITECTURE.md    # 本文档
├── shared/                 # 纯 Kotlin/JVM：双端共享数据模型、指令协议与 DataLayer Path 常量
├── ptp-nikon/              # Android Library：USB Bulk 传输、ISO 15740 编解码、Nikon Z 驱动与 Z5/Zf/Z8 Quirk
├── mobile/                 # Pixel 手机端 App (applicationId = com.nikonremote.app)
└── wear/                   # Pixel Watch 端 App (applicationId = com.nikonremote.app)
```

> **重要约束**：`:mobile` 与 `:wear` 必须使用**完全一致的 `applicationId`（`com.nikonremote.app`）和签名密钥**，Google Play Services 才会在手机与手表之间建立 Data Layer 可信通信通道。

---

## 3. Z5 / Zf / Z8 三机专项适配矩阵

| 机型 | 处理器代际与硬件特征 | 专项适配要点与注意事项 |
| :--- | :--- | :--- |
| **Nikon Z5** | EXPEED 6，单 USB-C 口 | 1. 机身 `设定菜单 → USB 供电` 必须设为 **关闭 (OFF)**，避免与 Pixel 手机发生 PD 反向供电冲突导致断连。<br>2. 机身 `网络菜单 → USB` 设为 **MTP/PTP**。<br>3. M 档原生最慢快门为 `30s`，更长曝光须使用 **B 门（`0x9207` + `0x920C`）**。 |
| **Nikon Zf** | EXPEED 7，**机顶实体机械拨盘** | 1. **实体拨盘权限覆盖**：远程改参时，物理 **ISO 拨盘必须拨至 `C`**、**快门拨盘必须拨至 `1/3 STEP`**、**EV 拨盘拨至 `C`**，否则相机将对应属性标为只读（`getSet == 0`）或拒绝写入（`0x200F`）。<br>2. `NikonQuirkProfile` 解析 `GetDevicePropDesc` 的 `getSet` 位，检测到不可写时在双端 UI 给出明确拨盘提示。<br>3. 开启扩展快门速度后，M 档原生慢门可达 `900s`。 |
| **Nikon Z8** | EXPEED 7 旗舰，**双 USB-C 口 + 纯电子快门** | 1. 上方 **USB 数据口**直连 Pixel 手机，下方 **USB-PD 供电口**可独立接移动电源，长时间延时无抢电冲突。<br>2. 开启扩展慢门后支持最高 `900s` 定时快门：≤ 900s 的长曝光优先利用原生定时快门，彻底规避途中拔线无法关门的风险。 |

---

## 4. 尼康 Z 系列 USB PTP 协议规范

### 4.1 传输层与帧结构（ISO 15740）
- **USB 设备与端点**：Nikon Vendor ID `0x04B0`（`1200`）；优先匹配 `USB_CLASS_STILL_IMAGE (0x06)` 接口下的 `Bulk Out` 与 `Bulk In` 端点。
- **小端序（Little-Endian）12 字节容器头**：
  - `Length` (`uint32`, 4B)：整帧长度
  - `Type` (`uint16`, 2B)：`0x0001` Command / `0x0002` Data / `0x0003` Response / `0x0004` Event
  - `Code` (`uint16`, 2B)：OpCode / ResponseCode / EventCode
  - `TransactionID` (`uint32`, 4B)：单调递增事务号（`OpenSession` 为 `0`）
- **严格串行事务**：通过单线程调度器 + `Mutex` 串行化所有 `Command -> [Data Out/In] -> Response` 周期，避免并发读写 USB 管道错乱。

### 4.2 核心操作码（OpCodes）

| 类别 | OpCode | 名称 | 参数与用途说明 |
| :--- | :--- | :--- | :--- |
| **基础会话** | `0x1001` | `GetDeviceInfo` | 获取机身型号、序列号、标准支持的 OpCodes / PropCodes / EventCodes |
| **基础会话** | `0x1002` / `0x1003` | `OpenSession` / `CloseSession` | 打开 / 关闭会话（`sessionId = 1`；若返回 `0x201E SessionAlreadyOpen` 视为已就绪） |
| **厂商发现** | `0x90CA` | `Nikon_GetVendorPropCodes` | **关键修正**：0 参数 Data In，获取 Z 系列未在 `GetDeviceInfo` 中暴露的厂商扩展属性列表 |
| **属性读写** | `0x1014` | `GetDevicePropDesc` | 获取某属性当前值、只读/可写位 (`getSet`) 及当前机身/镜头下的合法枚举列表或范围 |
| **属性读写** | `0x1015` / `0x1016` | `GetDevicePropValue` / `SetDevicePropValue` | 读取 / 写入单个属性值 |
| **缩略图** | `0x1008` / `0x100A` | `GetObjectInfo` / `GetThumb` | 收到 `0x4002 ObjectAdded` 后拉取嵌入式 JPEG 缩略图，避免直接拉取几十 MB 原图 |
| **对焦控制** | `0x90C1` / `0x9206` | `Nikon_AfDrive` / `AfDriveCancel` | 触发或取消自动对焦，需配合 `0x90C8 DeviceReady` 等待对焦完成 |
| **拍照 / B门** | `0x9207` | `Nikon_InitiateCaptureRecInMedia` | 2 参数：`param1` = `0xFFFFFFFE`（拍前 AF）或 `0xFFFFFFFF`（无 AF 直接释放）；`param2` = `0`（存存储卡）或 `1`（存 SDRAM） |
| **B 门结束** | `0x920C` | `Nikon_TerminateCapture` | 2 参数（`0, 0`）：结束持续拍摄并关闭 B 门快门，随后轮询 `0x90C8` |
| **LiveView** | `0x9201` / `0x9202` | `StartLiveView` / `EndLiveView` | 启停 LiveView（部分机型录像前置条件需要） |
| **录像控制** | `0x920A` / `0x920B` | `StartMovieRecInCard` / `EndMovieRecInCard` | 启停视频录制至存储卡（高依赖前置条件与 `0xD1F0` / 物理拨杆） |
| **事件与同步** | `0x90C7` | `Nikon_GetEvent` | 返回事件数组：`uint16 count`，随后重复 `[uint16 eventCode, uint32 param]` |
| **状态就绪** | `0x90C8` | `Nikon_DeviceReady` | 轮询异步动作完成；返回 `0x2019 DeviceBusy` 时退避重试，直至 `0x2001 OK` |
| **控制权切换** | `0x90C2` | `Nikon_ChangeCameraMode` | `1` = Host Mode（主机控制，机身按键通常锁定）；`0` = Camera Mode（释放机身物理按键） |

### 4.3 核心设备属性码（DevicePropCodes）

| PropCode | 含义 | 编码规则与注意点 |
| :--- | :--- | :--- |
| `0x500E` | 曝光模式 (Exposure Program Mode) | 区分 M / A / S / P（决定光圈、快门、EV 是否可写） |
| `0x5007` | 光圈 (F-Number) | `uint16`，值为实际 F 值 × 100（如 `280` = `f/2.8`） |
| `0xD100` | 尼康快门速度 (Exposure Time) | `uint32`：高 16 位分子 / 低 16 位分母（如 `0x000103E8` = `1/1000s`）；特殊哨兵：`0xFFFFFFFF` = **Bulb**，`0xFFFFFFFD` = **Time**，`0xFFFFFFFC` = **X200** |
| `0x500D` | 标准快门速度（回退） | 仅在个别状态未暴露 `0xD100` 时作为兼容回退 |
| `0x500F` | ISO 感光度 | 直接数值（如 `100`、`6400`），配合 `0xD054` Auto ISO 判断 |
| `0x5010` | 曝光补偿 (EV Bias) | 有符号千分位整数（如 `-333` = `-0.3 EV`，`+1000` = `+1.0 EV`） |
| `0x5001` | 相机电池电量 | `uint8` 百分比（0–100） |
| `0xD1A2` / `0xD1A4` / `0xD1A6` / `0xD1A8` | 视频/扩展控制属性 | 探测 Z 系列视频档位下光圈、ISO、LiveView 选择器与视频快门映射 |
| `0xD1F0` / `0xD1F1` | Application Mode / Recording Media | 录像及高级宿主控制前的模式状态位 |

---

## 5. Pixel 手表 ↔ 手机通信协议与交互设计

### 5.1 Wearable Data Layer 路径规范

| 通道 API | Path | 方向 | 用途 |
| :--- | :--- | :--- | :--- |
| `CapabilityClient` | `nikon_camera_host` | 手机声明 / 手表监听 | 检测手机宿主节点在线状态 |
| `DataClient` | `/camera/capabilities` | 手机 → 手表 | 低频同步：机身型号、支持状态、各参数完整合法枚举列表 |
| `DataClient` | `/camera/state` | 手机 → 手表 | 轻量同步（< 500B）：连接态、电量、模式、各参数当前索引、录像/B门/延时运行态 |
| `DataClient` | `/camera/thumb` | 手机 → 手表 | 携带缩放后 JPEG `Asset`（最长边 ≤ 320px，15–25KB）+ 参数摘要 + 时间戳 |
| `MessageClient` | `/cmd/shutter`, `/cmd/af`, `/cmd/prop/set`, `/cmd/bulb/*`, `/cmd/movie/*`, `/cmd/interval/*`, `/cmd/host_mode` | 手表 → 手机 | 低延迟控制指令，带递增 `seq` |
| `MessageClient` | `/cmd/ack` | 手机 → 手表 | 指令执行回执与明确中文错误提示（如 Zf 拨盘提醒、切视频模式提示） |

### 5.2 Pixel Watch 表冠交互准则
- 使用 Wear Compose Material 3（`AppScaffold` / `ScreenScaffold`）与 `rotaryScrollable` + `FocusRequester`。
- 旋转表冠调参采用 **步进累加器 + 乐观 UI 更新 + 每步轻触震动 + 120ms 防抖合并（Debounce/Conflate）**，保证高速旋钮不积压 USB PTP 事务，遇拒绝回执时自动回弹。
- B 门与间隔摄影页面支持 Ambient Mode 常亮省电读秒，手机端持有 `PARTIAL_WAKE_LOCK` 与通知栏紧急停止按钮兜底。

---

## 6. 分阶段实施路线

- **阶段 0（当前阶段）**：初始化 4 模块工程与 `:shared` / `:ptp-nikon` 协议引擎 + 手机端 **Nikon Z USB PTP 协议探针**，在 Pixel 手机上实测 Z5 / Zf / Z8 三台机身并导出完整能力快照。
- **阶段 1**：固化三机实测验证的 `NikonZDriver`，上线手机 `CameraHostService` 与 Pixel Watch 主控/表冠调参界面。
- **阶段 2**：完善拍后缩略图回看、录像启停、B 门权威计时（含 Zf/Z8 原生扩展慢门优先）与手机托管间隔摄影。
- **阶段 3**：Ambient Mode、Wear Tile 快捷入口、USB 拔插自愈与全机型回归打磨。
