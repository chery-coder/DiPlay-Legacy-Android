# OpenHC（华为 HiCar）并入 DiPlay —— M0–M4 架构、合规与运维指南

本文记录将开源华为 HiCar 车机接收端架构引入 DiPlay（独立库模块 `:hicarreceiver` + 原生 View 投屏壳 `HiCarActivity` + 宿主会话桥 `HiCarSessionBridge`）的许可证归属、凭据零入库与导入指南、M1–M4 核心能力及验收测试结果。

---

## 1. 上游来源与开源协议（GPL-3.0）

- **架构与协议参考**：
  - [`GGBondLab/OpenHC`](https://github.com/GGBondLab/OpenHC)（纯 Kotlin/JVM 协议分层 `:core:{common,nearby,auth,dmsdp,hisight,session}` + Android `:platform`）
  - [`LinkeZhang/OpenHC`](https://github.com/LinkeZhang/OpenHC)（社区分支：HarmonyOS 4.x 握手 TLV 差异、IPv4 SoftAP 回退与低版本 Android 6–9 兼容参考）
- **许可证**：**GNU General Public License v3.0 (GPL-3.0)**，与 DiPlay 已合并的 `:autoreceiver`（AGPL-3.0）及 `:common` 兼容。
- **相对上游的有意差异**：
  - 跳过 Jetpack Compose UI，全部界面使用 DiPlay 原生 View 实现，保持 `minSdk = 17` 与包体精简；
  - 仓库内**零私密凭据**、零闭源二进制，完全通过 `:mobile:rejectBundledCredentials` 门禁。

---

## 2. 模块能力总览（M0–M4）

| 里程碑 | 核心组件 | 说明 |
| :--- | :--- | :--- |
| **M0 骨架与合规** | `HiCarIdentityStore`、`HiCarCompatibility`、`HiCarReceiverFacade` | 凭据双优先级加载与校验、API 23/26 门控、状态机与日志脱敏 |
| **M1 有线 USB** | `HiCarUsbTransport`、`AndroidHiCarUsbPortBackend` | 过滤华为/荣耀 USB VID（`0x12D1`/`0x12D2`/`0x35B3`）、6 位 PIN 码配对、API 23+ 门控与插拔释放 |
| **M2 无线扫码与蓝牙回连** | `HiCarWirelessTransport`、`HiCarQrEncoder`、`HiCarBluetoothAutoConnector` | SoftAP 热点启动、`hicar://pair?...` 二维码矩阵生成与展示、退出自动恢复车机 Wi-Fi、可信蓝牙设备防抖自动回连（API 26+） |
| **M3 双声道音频与方控** | `HiCarAudioRouter`、`HiCarWheelKeyMapper`、`HiCarSessionBridge` | 媒体 / 导航 TTS 双通道分离（支持 BYD 独立导航声道编号）、静音不抢占的延迟音频焦点策略、方向盘按键映射、`MirroringSessionCoordinator.Protocol.HICAR` 与 `DiPlaySessionService.MODE_HICAR` 互斥保活 |
| **M4 鸿蒙 4.x 兼容与自愈** | `HiCarProtocolCompat`、`HiCarVideoWatchdog`、`OpenHcTransportBridge` | `AUTO` / `HARMONY_4X` / `HARMONY_NEXT` 握手适配、Android 6–9 30fps 降级、视频空转看门狗与限流 IDR 关键帧恢复、全链路 `AapDiagnostics.log("hicar", ...)` |

---

## 3. `openhc-identity.json` 注入与运行时导入指南

**合规红线：严禁将任何私密 `openhc-identity.json` 提交至 Git 仓库或公开发行分支。**

### 3.1 必填字段校验规则
- 必填标识：`deviceId`（或 `device_id`）、`modelId`（或 `model_id` / `productId`）
- 必填凭据（至少一项非空）：`authKey` / `certificate` / `cert` / `certChain` / `privateKey` / `publicKey` / `p2pKey` / `pinCode`
- 可选字段：`manufacturer`、`modelName`、`brMac`（用于无线蓝牙回连）

### 3.2 加载优先级
1. **运行时车机导入（最高优先级）**：`<filesDir>/openhc/openhc-identity.json`
   - 在 `HiCarActivity` 检测到缺失凭据时点击 **「导入凭据」**：
     - Android 4.4+ (API 19+)：可通过系统文件选择器（`ACTION_OPEN_DOCUMENT`）直接选择车机本地 `openhc-identity.json`；
     - 全版本（含 API 17–18）：支持弹窗粘贴 JSON 内容，校验通过后原子落盘至应用私有目录，并自动恢复连接。
2. **本地构建期注入（仅限本地，不入库）**：`assets/openhc-identity.json`
   - 在项目根目录 `local.properties` 添加：
     ```properties
     openhc.identity.dir=D:/path/to/local-openhc-identity
     ```
   - 或设置环境变量 `OPENHC_IDENTITY_DIR`，或放入本地忽略目录 `.private/openhc-identity/`。
3. **脱敏保证**：所有日志和 UI 提示仅输出 `HiCarIdentity.redactedSummary()`，绝不打印私钥或完整设备号。

---

## 4. API 级别门控策略（`minSdk = 17`）

| 传输模式 | 最低系统要求 | 低版本行为 |
| :--- | :--- | :--- |
| 有线 USB（`HiCarTransportMode.USB`） | **Android 6.0 (API 23+)** | API 17–22 返回 `HiCarError.CODE_UNSUPPORTED_SDK`，安全降级展示系统版本提示，不崩溃 |
| 无线扫码 / 蓝牙自动回连（`WIRELESS_QR` / `BLUETOOTH_AUTO`） | **Android 8.0 (API 26+)** | API 17–25 安全拦截无线模式；API 23–25 自动推荐使用有线 USB |

---

## 5. 单元测试覆盖与验证结果

验证命令：
```sh
./gradlew :hicarreceiver:testDebugUnitTest :hicarreceiver:assembleDebug :common:compileDebugKotlin
```

覆盖测试套件（全部纯 JVM 快速运行）：
- `HiCarIdentityStoreTest`（5 项）：缺失返回 `MissingIdentity`、构建 Asset 回退、运行时导入优先级与清除回退、非法 JSON 拒收且不覆盖旧文件、日志脱敏校验
- `HiCarCompatibilityTest`（3 项）：API 17–22 / 23–25 / 26+ 分级门控与推荐模式
- `HiCarReceiverFacadeTest`（3 项）：SDK 门控拦截、凭据导入自动恢复、完整状态机 + 多点触控 + 双声道 + 方控
- `HiCarTransportTest`（3 项）：USB 华为/荣耀 VID 发现与 PIN 码配对、无线二维码生成 + 退出自动恢复车机 Wi-Fi、蓝牙可信设备与冷却防抖自动回连
- `HiCarAudioAndWatchdogTest`（3 项）：双声道与延迟音频焦点释放、视频空转看门狗与冷却限流、方向盘按键映射与 HarmonyOS 4.x / NEXT 协议配置
