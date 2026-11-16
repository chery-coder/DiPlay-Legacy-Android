# DiPlay 支持安卓互联（Android Auto & 国产手机方案）开发计划

> **适用仓库**：`DiPlay-Legacy-Android`  
> **基线分支**：`feature/android-mirroring`（已包含 `:autoreceiver` DiAuto 栈、自研纯 Kotlin AAP 栈、CarLife 协议层、ADB 传输层与手机分类器）  
> **目标**：基于现有分支代码补齐端到端能力，兼顾**外版手机（官方 Android Auto/GMS 生态）**与**国产手机（无 GMS/国行定制 ROM/CarLife）**，并规范化发布 Pre-release 版本。  
> **落库位置**：`docs/ANDROID_AUTO_PLAN.md`

---

## 0. 核心结论与技术选型总览

1. **核心定位**："安卓版的 CarPlay"不能采用单一协议死磕到底。由于国内外的生态割裂，必须采用**分层双轨并行**策略：
   - **外版手机（含 GMS）**：以 **Android Auto 投影协议（AAP）** 为主线。官方 Android Auto（Gearhead）要求 Google 官方车机证书，第三方自签车机无法直接通过官方客户端无感连接，需配合手机端开发者模式（车机服务器 TCP 5277 / 辅助代理）或开源 AARE 发送端。
   - **国产手机（无 GMS / 小米 HyperOS / OPPO ColorOS / vivo OriginOS / 荣耀 MagicOS / 华为 HarmonyOS 4.x）**：
     - **首选轨道（体验最好）**：**AAP 协议 + 免 GMS 客户端（AARE）**。手机端单次安装开源 AARE APK，不依赖 Google 服务，由手机渲染虚拟车载屏，通过标准 AAP 协议与车机端通信，车机呈现完整的车载大屏 UI、双向触摸与音频。
     - **高普适轨道（安装最简）**：**百度 CarLife+ 协议**。国内手机均可在主流应用商店一键安装百度 CarLife App。分支中已有完整的车机端六通道协议实现与 25 例单测，仅需补齐界面层（`CarLifeActivity`）与视频解码接线即可闭环。
     - **兜底轨道（免装 App）**：**ADB 零安装镜像（scrcpy / screenrecord 模式）**。手机仅需开启 USB 调试，但因国内部分 ROM（如 MIUI/HyperOS）对注入权限限制严格、缺乏原生音频且仅为屏幕镜像，作为终极逃生通道保留底层接口。
     - **不可行边界**：华为**纯血鸿蒙 NEXT**不支持运行 APK，且华为 HiCar 为封闭认证生态，第三方开源车机无法实现。
2. **已有代码基线（拒绝从零开始）**：
   在 `feature/android-mirroring` 分支上，项目已经完成了多轮深度演进并形成了大量成熟资产：
   - **DiAuto 接收器（`:autoreceiver` 模块）**：完整移植 Open Headunit（AGPL-3.0），支持有线 USB AOA 自动握手、双向 TLS（自签证书 + TOFU）、视频与输入通道，插线后可由 `CarPlayHostActivity` 中的 `MirrorRuntime` 自动拉起。
   - **自研原生 AAP 栈（`shared/.../aap` + `AndroidAutoActivity`）**：全纯 Kotlin 实现，包含帧层、消息 ID、服务发现、双向 TLS、AOA 握手、WPP 蓝牙引导与 63 例 JVM 单元测试，并已在【设置】→【连接】中提供「打开 Android Auto 桌面」手动入口（监听 TCP 5277）。
   - **百度 CarLife 协议栈（`shared/.../carlife`）**：完整实现了六通道、帧头解析、手写 protobuf 与触摸结构体，25 例单测全绿；会话层 `CarLifeAdbSession` 依赖已恢复的 `shared/.../adb` 传输层。
   - **手机分类与架构仲裁（`PhoneClassifier` / `MirrorArbiter` / `PhoneLinkProtocol`）**：实现了 iPhone 与安卓设备的插入自动识别与分流机制。
3. **后续开发核心目标**：
   - 解决真机首帧渲染与解码闭环（避开模拟器虚拟屏无帧输出的限制）；
   - 打通音频通道（媒体/导航/系统音）至既有的 `AudioRenderer`，实现与车机原声音频焦点及混音策略协同；
   - 补齐 `CarLifeActivity`，完成国行手机高覆盖度双轨支持；
   - 规范发布 `v0.3.19-pre2`（或后续预发布版本），输出带独立包名、可与正式版共存的 Debug 签名包及 Release 预发布制品。

---

## 1. 手机生态深度剖析：外版手机 vs 国产手机

针对不同来源的安卓手机，其系统机制、安全限制和投屏支持存在本质差异，必须实施针对性方案：

| 手机阵营 | 代表机型与系统 | 系统特点与限制 | 推荐方案与连车形态 | 用户操作成本 |
|---|---|---|---|---|
| **外版手机（含 GMS）** | Google Pixel, 三星 Galaxy (国际版), 摩托罗拉, 索尼 Xperia 等 | 内置完整的 Google 移动服务（GMS）与官方 Android Auto（Gearhead）。<br>**阻碍**：官方 AA 强制校验车机证书，非 Google 认证的自建车机证书会被拒绝。 | **方案 A（首选）**：安装 AARE APK，走标准 AAP 协议，免受 Google 认证约束。<br>**方案 B（官方 AA）**：手机开启 AA 开发者模式（连点版本号 10 次）→ 开启「未知来源」与「启动车机服务器」，走 TCP 5277 连接车机。 | 方案 A：装一次 APK，点一次 Trust。<br>方案 B：需开启开发者设置。 |
| **国产主流安卓（无 GMS）** | 小米/Redmi (HyperOS/MIUI), OPPO/一加/realme (ColorOS), vivo/iQOO (OriginOS), 荣耀 (MagicOS) | 无内置可用 GMS，无法运行官方 Android Auto。<br>系统为标准 AOSP 定制，**可自由安装第三方 APK**。<br>系统自带的互联（如 CarWith / Carlink）采用联盟封闭 SDK，开源车机无法对接。 | **双轨并行**：<br>1. **AAP + AARE**：安装开源 AARE，车机呈现原生车载大屏 UI，体验最接近 CarPlay。<br>2. **百度 CarLife+**：从应用商店下载官方百度 CarLife App，插线即连，用户接受度极高。 | 方案 1：安装 AARE APK。<br>方案 2：应用商店搜索安装百度 CarLife。 |
| **华为鸿蒙 4.x / 早期机型** | 华为 Mate 60 以前系列、P 系列、部分平板等（基于 AOSP 内核） | 无 GMS，官方 AA 无法运行；HiCar 为系统私有闭门协议。<br>**优势**：能正常安装普通 Android APK。 | **AAP + AARE** 或 **百度 CarLife+**。 | 与普通国产安卓一致，装对应 App 即可。 |
| **华为纯血鸿蒙 NEXT** | HarmonyOS NEXT（5.0+，完全移除了 AOSP 代码） | **完全无法运行 APK 文件**，无法安装 AARE 或百度 CarLife。<br>系统唯一的互联方式为华为私有 HiCar。 | **无法支持**（需华为官方认证及合作准入，非技术开源问题）。 | 提示暂不支持，引导使用蓝牙电话/音乐。 |
| **老旧/小众安卓（不愿装 App）** | 各类原生或极简系统（Android 5.0~9.0） | 用户不愿意安装任何投屏客户端，或企业管控机型禁止装 App。 | **ADB 零安装镜像（scrcpy/screenrecord）**：开启 USB 调试，直接拉取屏幕视频裸流。<br>**局限**：MIUI 等需开启安全调试，延迟稍高且无原生车机音频，仅作最后兜底。 | 需要开启开发者选项与 USB 调试。 |

---

## 2. 现状盘点：`feature/android-mirroring` 代码资产结构

在 `feature/android-mirroring` 分支上，工程结构已经演进为成熟的模块化形态：

```
┌───────────────────────────────── common ────────────────────────────────┐
│ DiPlayActivity（设置页）               CarPlayHostActivity（CarPlay 宿主）│
│ AndroidAutoActivity（自研 AAP 桌面）   DiAutoReceiver 绑定（:autoreceiver）│
│ [待实现] CarLifeActivity（CarLife 界面）  AapProjectionController / Video  │
└────────────────────────────────────┬────────────────────────────────────┘
                                     │
       ┌─────────────────────────────┼─────────────────────────────┐
       │                             │                             │
┌──────▼───────┐             ┌───────▼────────┐            ┌───────▼──────┐
│:autoreceiver │             │ shared/.../aap │            │shared/.../   │
│(Open Headunit│             │(自研轻量 AAP 栈)│            │  carlife     │
│ 完整移植)    │             │                │            │(CarLife 协议)│
│• AOA 握手    │             │• AapFrame 编解码│            │• 6 通道端口表│
│• 双向 TLS    │             │• AapSession    │            │• 帧头编解码  │
│• 视频/输入通道│            │• 证书与 WPP 蓝牙│            │• protobuf 线 │
│• 自动接管    │             │• 63 例测试全绿 │            │• 25 例单测全绿│
└──────┬───────┘             └───────┬────────┘            └───────┬──────┘
       │                             │                             │
       └─────────────────────────────┼─────────────────────────────┘
                                     │ 复用
┌────────────────────────────────────▼────────────────────────────────────┐
│ shared 核心底层组件：                                                    │
│ • transport/UsbHost（AOA 切换、批量端点传输）                            │
│ • shared/adb（AdbSession / AdbTransport / AnnexB 切流）                 │
│ • media/AndroidMediaSink（H.264 硬件解码、AudioRenderer 音频三路输出）   │
│ • mirroring/PhoneClassifier & MirrorArbiter（手机类型分类与会话仲裁）    │
│ • link/PhoneLinkProtocol（协议能力表：available / wired / exposed）      │
└─────────────────────────────────────────────────────────────────────────┘
```

### 2.1 各模块成熟度与职责定位

1. **`:autoreceiver`（DiAuto 栈）**：
   - **定位**：当前**日常自动接管安卓手机**的主力接收器。
   - **特点**：集成了 Open Headunit 的完整协议逻辑，专为车载 Android 打造。当手机插入 USB 口且安卓模式打开时，`MirrorRuntime` 触发其启动，走 AOA 批量端点通信。
2. **`shared/.../aap` + `AndroidAutoActivity`（自研 AAP 栈）**：
   - **定位**：**轻量级原生 Kotlin 实现**，独立清晰，不依赖大型三方库。
   - **特点**：包含 63 个纯 JVM 单测，覆盖了 TLS 握手、帧拆装、服务发现与 WPP。当前通过【设置】→【连接】→「打开 Android Auto 桌面」手动拉起，监听 TCP 5277（通过 `adb forward tcp:5277 localabstract:aare_hu` 对接），方便开发者抓包分析协议行为。
3. **`shared/.../carlife`（百度 CarLife 协议栈）**：
   - **定位**：**国行手机主力补充通道**。
   - **特点**：六通道协议已就绪，已通过 25 例字节级单测验证。目前处于 `wired && !exposed` 状态，只差一个 `CarLifeActivity` 承载渲染与触摸。
4. **`shared/.../adb`（ADB 基础传输）**：
   - **定位**：底层管道。为 CarLife 的 ADB 会话（`CarLifeAdbSession`）提供多路复用连接支持。

---

## 3. 详细研发里程碑（面向 Pre-release 版本）

里程碑规划以 `feature/android-mirroring` 的现有代码为起点，分为 6 个阶段（P0 ~ P5）。

```mermaid
flowchart TD
    P0["P0: 分支代码梳理与真机首帧打通<br>(真机 USB AOA 闭环)"]
    P1["P1: 音频、麦克风与焦点协调<br>(AudioRenderer 接线)"]
    P2["P2: 国产手机 CarLife 界面闭环<br>(CarLifeActivity 落地)"]
    P3["P3: 车机原生集成与体验优化<br>(方控/昼夜/前台保活/设置项)"]
    P4["P4: 老车机兼容性与性能调优<br>(全志 T3/API 19/弱解码器)"]
    P5["P5: 门禁检查与 Pre-release 发布<br>(v0.3.19-pre2 / 测试包)"]

    P0 --> P1
    P0 --> P2
    P1 --> P3
    P2 --> P3
    P3 --> P4
    P4 --> P5
```

---

### P0：真机 USB AOA 视频首帧与渲染闭环（关键攻坚）

> **现状与问题**：在先前的模拟器验证中，由于 AARE 虚拟屏在模拟器里无有效绘制区域，导致编码器首帧输出为 0 字节（见 `AA_M5_EMULATOR_VALIDATION.md`）。本阶段必须在真实安卓手机与开发板/车机上完成端到端出图。

- [ ] **真机联调环境搭建**：
  - 准备一台刷有国行系统的主流手机（小米/OPPO/vivo 均可）并安装 AARE 最新 APK；
  - 准备一台外版手机（Pixel 或三星）作为官方 AA 协议对照组；
  - 准备 USB OTG 测试线，车机端开启 DiPlay。
- [ ] **AOA 自动枚举与鉴权验证**：
  - 验证手机插上 USB 后，`PhoneClassifier` 准确识别为 Android 设备；
  - 验证车机发起 AOA 请求后，手机自动切换为 `0x18D1:0x2D00` / `0x2D01` 配件模式；
  - 验证 `usb_device_filter.xml` 权限免确认逻辑顺利放行。
- [ ] **双向 TLS 与服务发现调优**：
  - 确认车机自签证书与私钥在真机上的兼容性，手机端 AARE 弹出信任提示后能持久化信任状态（TOFU 策略）；
  - 确保服务发现回复的视频参数（1280×720 / 800×480，30/60 fps）被手机端正确接受。
- [ ] **视频首帧解码上屏**：
  - 手机端 AARE 正常申请 `VirtualDisplay` 并启动 `MediaCodec` 编码 H.264 Annex B 数据；
  - 车机端 `:autoreceiver` / 自研栈接收 NAL 单元并喂入 `AndroidMediaSink`（`MediaCodec` 硬件解码器）；
  - 解决可能出现的首帧 SPS/PPS 解析异常、色彩格式（YUV420）错位或尺寸跳变；
  - 屏幕触摸事件通过 `CarPlayTouchMapper` / `AapTouchMapper` 映射为 AAP 像素坐标并成功注回手机。

**验收标准**：
- 真实手机插线后 5 秒内出现车载桌面，地图拖动、图标点按流畅无卡死；
- 连续操作 15 分钟画面无花屏、无绿屏、无内存泄漏。

---

### P1：音频输出、麦克风上行与车机音频焦点打通

> **目标**：彻底解决"有画面无声音"问题，把 AAP 的三路音频和麦克风接到 DiPlay 已有的成熟媒体架构。

- [ ] **音频流与通道划分**：
  - **媒体音乐流（Media）**：48 kHz 立体声 PCM，接入 `AudioRenderer` 的媒体通道；
  - **导航引导语音（Nav Guidance）**：16 kHz 单声道 PCM，接入 `AudioRenderer` 的独立导航通道；
  - **系统提示音与通知（System）**：独立通知通道，避免与音乐冲突。
- [ ] **复用现有车机混音与压低逻辑**：
  - 导航播报触发时，自动激活 `AudioRenderer` 原有的「压低音乐」衰减比例（保留渐入、渐出）；
  - 保留声道映射与左右平衡控制逻辑。
- [ ] **音频焦点（Audio Focus）协同**：
  - 当车机原车收音机、倒车影像（RVC）或倒车雷达发声时，通过 `AudioFocusCoordinator` 申请系统焦点；
  - 车机焦点被夺走时，向手机发送 AAP 音频抑制/暂停消息；恢复时自动通知手机续播。
- [ ] **麦克风语音输入（Mic Uplink）**：
  - 手机请求开麦（语音助手 / 通话）时，拉起 `MicrophoneUplink`；
  - 采集 16 kHz 单声道 16-bit PCM，走 AAP 麦克风通道打包上传；
  - 开启现有的 `SpeexEchoCanceller` 回声消除与 `VoiceFilter` 人声滤波支持。

**验收标准**：
- 播放音乐时播报导航，音乐自动被平滑压低并在播报后回升；
- 对车机说出语音指令，手机端语音助手能准确识别并执行。

---

### P2：国产手机 CarLife 界面闭环（`CarLifeActivity` 落地）

> **目标**：让不愿安装 AARE 的国行车主，通过手机应用商店直接下载百度 CarLife App 也能实现一键投屏。

- [ ] **新建 `CarLifeActivity`**：
  - 继承于基础宿主结构，提供全屏 `SurfaceView`，处理 Letterbox 黑边与屏幕比例适配；
  - 捕获车机屏幕触摸事件，经 `CarLifeProto` 转换为小端 8 字节定长结构体（`S_TOUCH_ACTION_DOWN` / `MOVE` / `UP`），经控制通道发送。
- [ ] **接入 `CarLifeAdbSession` 与视频解码**：
  - 会话建立后，经 ADB 端口将手机端视频 NAL 流拉取回车机；
  - 复用 `shared/.../adb/AnnexB.kt` 进行 NAL 切分，喂给 `AndroidMediaSink` 或独立的轻量 `MediaCodec` 解码器；
  - 确保处理好 `VIDEO_ENCODER_INIT_DONE` 与 `START` 的严格握手时序。
- [ ] **音频接入**：
  - 将 CarLife 的 MEDIA 通道与 TTS 通道分别接到 `AudioRenderer`。
- [ ] **协议状态更新**：
  - 将 `PhoneLinkProtocol.CARLIFE` 的状态从 `wired && !exposed` 调整为 `exposed`，设置页中展示「百度 CarLife」开关。

**验收标准**：
- 国产手机打开百度 CarLife App 并插线，车机自动进入 `CarLifeActivity` 显示完整车载界面；
- 界面触摸响应灵敏，音频输出正常。

---

### P3：车机系统深度集成（方控、昼夜、传感器与前台服务）

- [ ] **多功能方向盘按键与面板按键**：
  - 接入 `WheelKeyService`、`CarPlayMediaKeys`，将车机物理按键映射为 AAP / CarLife 按键码：
    - 上一曲 / 下一曲 / 播放 / 暂停；
    - 语音助手唤起键；
    - 电话接听 / 挂断；
    - 主页（Home）/ 返回（Back）。
- [ ] **昼夜模式（Day / Night Mode）与环境光感知**：
  - 接入 `CarPlayNightMode` 与 `AndroidAmbientLight`，当车辆开大灯或环境光变化时，通过 AAP 传感器通道上报 Day/Night 状态，手机地图自动切换深色/浅色配色。
- [ ] **前台服务保活与状态通知**：
  - 在 `DiPlaySessionService` 中增加对安卓互联会话的状态托管；
  - 通知栏清晰指示当前会话状态（如「DiPlay — Android Auto 连接中」），确保后台不被系统低内存杀进程（OOM Killer）。
- [ ] **诊断报告（Diagnostic Report）扩展**：
  - `DiagnosticReportProvider` 增加 Android Auto / CarLife 会话块；
  - 记录连接时长、协商分辨率、当前编码格式、丢帧与欠载计数；
  - 包含关键错误日志并经过 `DiagnosticRedactor` 敏感信息脱敏。

---

### P4：老车机硬件兼容与极端场景调优

- [ ] **全志 T3 / Android 4.4 (API 19) 深度适配**：
  - 确保新引入代码完全不调用 API 21+ 的专有接口（严格遵守 `RealSdkInt` 判断）；
  - 在 API 19 模拟器与真实全志 T3 车机上执行握手与内存压力测试。
- [ ] **弱解码器自适应降级**：
  - 针对老旧车载芯片（如 AC8227L、T3），默认协商分辨率为 800×480 @ 30fps；
  - 增加解码延迟监视器，如果连续出现硬件解码掉帧，动态降低码率或下发 I 帧重置请求。
- [ ] **USB 异常插拔鲁棒性**：
  - 模拟手机休眠、USB 线缆接触不良、拔线重插等场景，测试连续 30 次拔插；
  - 确保会话线程、解码器和 USB Claim 资源能够 100% 优雅释放，无内存泄漏与死锁。

---

### P5：门禁检查与 Pre-release 版本发布

> 严格遵照项目的 `AGENTS.md`、`RELEASE-NOTES` 规范及发布流水线执行。

- [ ] **CI 与本地门禁全量回归**：
  执行项目 CI 命令，确保**全绿**无一报错：
  ```sh
  ./gradlew :shared:testDebugUnitTest :common:testDebugUnitTest :home:testDebugUnitTest \
    :mobile:lintDebug :home:lintDebug :maphost:lintDebug \
    :mobile:assembleDebug :home:assembleDebug :maphost:assembleDebug
  ```
- [ ] **生成共存版 Debug 预发布包**：
  - 包名：`com.shihab.diplay.hudtest`（可与正式版共存，不影响用户正常使用）；
  - 版本号规则：`v0.3.19-pre2`（或针对当前版本顺延的 pre-release 编号）；
  - 构建命令：`./gradlew :mobile:assembleDebug`。
- [ ] **生成正式签名 Release 预发布包（当具备签名环境时）**：
  - 运行 `./gradlew :mobile:extractReleaseVersionControlInfo --rerun-tasks :mobile:assembleRelease`；
  - 运行 `node scripts/verify_release_apk.js` 校验 0 diff。
- [ ] **整理校验与文档**：
  - 将生成的 APK SHA-256 校验和存放至 `checksums/` 目录（例如 `checksums/DiPlay-v0.3.19-pre2-hudtest-debug.apk.sha256`）；
  - 编写详尽的 `docs/RELEASE-NOTES-0.3.19-pre2.md`，标题严格遵循规范：
    `# DiPlay vX.Y.Z-preN — <中文亮点概述>`；
  - 在 `CHANGELOG.md` 顶部追加预发布版本记录。
- [ ] **GitHub / Gitee Release 发布**：
  - 发布时务必将 `.apk` 与 `.sha256` 文件一同挂载到 assets 附件中；
  - 标记为 `pre-release`，提醒测试人员手动安装验证。

---

## 4. 手机端连接引导与操作手册（面向用户）

为了让测试用户与车主清晰了解如何连接，需在应用内置帮助与文档中提供指引：

```
                              ┌─────────────┐
                              │ 插入安卓手机 │
                              └──────┬──────┘
                                     │
                        ┌────────────┴────────────┐
                        ▼                         ▼
                 【国产机型/无GMS】         【外版机型/含GMS】
                        │                         │
            ┌───────────┴───────────┐             ├──────────────────────────┐
            ▼                       ▼             ▼                          ▼
     【路径 1: AARE】       【路径 2: CarLife】 【路径 A: AARE】       【路径 B: 官方AA】
     • 手机装 AARE APK      • 手机装百度 CarLife • 手机装 AARE APK      • 手机连点 AA 版本号 10 次
     • 插入 USB 自动握手    • 打开 App 插线      • 体验完整车载卡片     • 启动「车机服务器」
     • 首次点一次 Trust     • 即插即用           • 免证书校验限制       • 连入 TCP 5277 端口
```

### 4.1 国产手机推荐操作流程
- **推荐方案 A（AARE 原生车载体验）**：
  1. 在手机上下载并安装开源 `AARE.apk`；
  2. 用 USB 数据线将手机与车机连接；
  3. 车机端打开【设置】→【高级设置】中的「Android Auto（实验性）」开关；
  4. 手机端弹出请求时勾选「始终允许/信任此车机」；
  5. 车机自动进入 Android Auto 大屏界面。
- **推荐方案 B（百度 CarLife 极速方案）**：
  1. 手机各大应用商店搜索并安装「百度 CarLife」App；
  2. 打开手机端 CarLife App 并插上 USB 数据线；
  3. 车机端点击进入「百度 CarLife」即可投屏。

### 4.2 外版手机推荐操作流程
- **方案 A（免受证书困扰）**：与国产机方案 A 相同，直接使用 AARE 建立连接。
- **方案 B（使用官方 Google Android Auto）**：
  1. 进入手机【系统设置】→【已安装应用】→ 找到【Android Auto】；
  2. 连续点击最下方的「版本号」10 次，开启开发者模式；
  3. 点击右上角三点菜单，进入【开发者设置】；
  4. 勾选【未知来源】，并点击【启动车机服务器】（Start head unit server）；
  5. 手机连接车机热点或在同一局域网下，或通过 USB 数据线绑定 TCP 5277 即可握手。

---

## 5. 风险防范与回归测试矩阵

| 风险类别 | 具体风险表现 | 应对措施与兜底设计 |
|---|---|---|
| **主功能回归** | 修改底层媒体或 USB 导致 CarPlay 失常 | • 安卓代码全部隔离在 `com.shilapi.xcertplay.aap` 与 `autoreceiver` 中；<br>• `CarPlayController` 核心逻辑完全不改动；<br>• 对共享类 `AndroidMediaSink` 仅扩展新增方法，不改动 RTP 老路径；<br>• 功能总开关默认关闭；<br>• 每次交付前必跑 `AGENTS.md` 规定的全部回归单测。 |
| **手机生态碎片化** | 华为、小米、vivo 等不同 ROM 权限限制不同 | • 提供「AARE (AAP)」与「百度 CarLife」双路线；<br>• 遇到权限问题时，给出对应品牌 ROM 的明确指引（如 MIUI 安全权限提示）。 |
| **老车机资源耗尽** | 解码高分辨率导致 OOM 或芯片卡死 | • 默认启动分辨率固定为 800×480 @ 30fps，低功耗保底；<br>• 复用已有的解码器卡死重启与防黑屏重建机制。 |
| **USB 设备争抢** | 车机 USB 守护进程（如原车 CarLife/Zlink）占用端口 | • 沿用成熟的 `UsbPermissionSetup` 与 `UsbAutoConfirmService`；<br>• 识别冲突并弹出排查弹窗（引导用户冻结原车投屏应用）。 |

---

## 6. 总结与下一步可执行行动项

当前代码已经完成了最艰难的协议层实现和单测验证，下一步的落地路线非常明确：

1. **第一步（落库与基线确认）**：
   - 将本文档保存为 `docs/ANDROID_AUTO_PLAN.md` 并提交。
   - 确认工作分支为 `feature/android-mirroring`。
2. **第二步（攻克真机视频流）**：
   - 针对真机 USB AOA 场景调试 `VirtualDisplay` 与首帧 NAL 处理，消除黑屏，完成 P0 闭环。
3. **第三步（补齐 CarLife 界面）**：
   - 创建 `CarLifeActivity`，将已有的 25 例单测代码接通到车机 UI，完成国行手机高覆盖 P2 目标。
4. **第四步（音频与按键打通）**：
   - 完成 P1（音频多通道路由）与 P3（方向盘按键与前台服务保活）。
5. **第五步（发布 Pre-release）**：
   - 严格执行 CI 门禁、版本号升版、校验和生成，打包输出 `v0.3.19-pre2` 预发布版本供车主实测。
