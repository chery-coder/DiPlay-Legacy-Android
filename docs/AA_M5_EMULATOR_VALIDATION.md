# Android Auto 合并 — M5 收尾：本机模拟器验证记录

日期：2026-11-03（首轮）/ 2026-11-04（功能验证轮） · 分支 `feature/android-mirroring` · 构建 `mobile-debug.apk`（versionName `0.3.11-hud-test`，minSdk 17 / targetSdk 37）

> **阅读顺序**：本文按时间顺序追加，越往下越新。前面几节记录的是**已经删除的界面与端口**
> （`AndroidAutoActivity`、5277 监听、ADB 投屏入口），保留为历史证据，不代表当前实现；
> **当前状态与最新一轮验证见文末「只保留 DiAuto 之后的回归」。**

## 范围说明

M5 计划的完整矩阵是「车机 × 手机 × 有线/无线」。本环境没有真机，按“使用本机的模拟器进行测试”执行：
用 3 个 AVD 覆盖**车机侧（接收端）**的系统版本维度——API 17（Android 4.4，对应老款车机 minSdk 下限）、
API 30（Android 11，对应 DiLink 类车机）、API 34（Android 14，对应新车型）。
**手机侧（发送端）**维度无法在模拟器覆盖，真实 AOA/AAP 连接矩阵仍为未做项（见文末）。

## 模拟器矩阵结果

| 车机替代（AVD） | 安装 | 启动 | 前台运行 | 崩溃 | 设置页渲染 | 安卓模式开关交互 |
| --- | --- | --- | --- | --- | --- | --- |
| API 17（Android 4.4，minSdk 下限） | ✅ Success | ✅ | ✅ `mCurrentFocus=DiPlayActivity` | 无（仅离线导致的更新检查超时） | 屏幕 capture 为黑（API 17 headless 帧缓冲限制），改用 `uiautomator dump` 验证，见「功能验证（第二轮）」 | ✅ 已逐项点验（第二轮） |
| API 30（Android 11） | ✅ Success | ✅ | ✅ | 无 | ✅ 主页/设置概览/连接分类全部正常（中文） | ✅ 开关可开；状态行随开关刷新（发现 1 处延迟刷新，已修复） |
| API 34（Android 14） | ✅ Success | ✅ | ✅ | 无 | ✅ 主页正常（英文） | 未逐项点验 |

### API 30 上逐项核对的设置内容（连接分类 · 连接设置卡）

- 「安卓模式（实验性）」开关：默认关闭；描述文案正确（“默认关闭，关闭时 CarPlay 与现在完全一致”）。
- 「Android Auto 接收器」状态行：开关关闭时显示「已关闭」。
- 「手机类型 · 自动」选择器（M1）：选项与 `PhoneTypePreference`（自动 / 仅 CarPlay / 仅安卓）一致；提示文案正确说明接收端走 AOA、手机上无需开启调试。
- 「安卓模式接收端（实验性）」（adbd 镜像入口）、「手机地址 · 127.0.0.1:5555」、「打开 Android Auto 桌面」（AAP 接收端入口）均正常渲染。

### 验证过程中发现并修复的问题

1. **接收器状态行不随主开关刷新**：打开「安卓模式」后状态行仍停留「已关闭」，直到下一次接收器事件。
   修复：开关回调里主动 `updateAndroidReceiverStatus(...)`（`DiPlayActivity.kt`）。
   修复后用重编译的 APK 在 API 30 复验：ON→「待机」、OFF→「已关闭」，双向即时刷新（`m5_shots/api30_flip*.png`）。
2. **`AskEnableUsbDebugging` 从未被调用（死代码）**：M1 计划要求“USB 调试未开时用 AskEnableUsbDebugging 给出提示”。
   修复：接入 `AdbMirrorActivity.connectOverUsb`（adbd 镜像 USB 路径），替代原先只有一行文字的 hint，对话框同时提供跳转开发者选项的按钮。AAP 接收器路径走 AOA、不需要 USB 调试，属设计预期。
3. **M4 回归：`lateinit var mirrorRuntime` 未在测试中初始化**（跑完整 `:common` 套件才发现）。M4 把 `mirrorRuntime` 的赋值放在 `onCreate` 里，但 `CarPlayHostSettingsTest` / `CarPlayHostDisplaySizeTest` / `SmoothVideoHostLifecycleTest` 用
   `Robolectric.buildActivity(...).get()` **不触发 `onCreate`** 就直接反射调用内部方法，最终经 `adoptBackgroundSession → maybeStartCarPlay → startCarPlay` 访问 `mirrorRuntime`，
   抛出 `UninitializedPropertyAccessException`（9 例失败）。上一轮只跑了定向子集，未覆盖这几个类。
   修复：`CarPlayHostActivity` 把 `mirrorRuntime` 改为 `by lazy { MirrorRuntime(...) }`，首次访问即构造，不再依赖 `onCreate`；删除 `onCreate` 里的重复赋值。
4. **关闭「安卓模式」直接让进程崩溃**（2026-11-04 功能验证轮发现，API 30）。现象：开关从 ON 拨回 OFF 后应用消失回到桌面，
   logcat 为 `RemoteServiceException: Bad notification for startForeground`，前一行是
   `invalid channel for service notification: Notification(channel=headunit_service_v2 ...)`。
   根因：并入的接收器把通知渠道放在它自己的 `Application.onCreate` 里创建，而 `App.onCreate` 在
   `if (!androidModeEnabled) return` 处就返回了。冷启动时开关总是关的，所以 `headunit_service_v2` 从来没被创建过；
   之后打开开关不会重跑 `Application.onCreate`，于是一旦 `DiAutoReceiver.stop()` 走
   `startForegroundService(AapService)`，服务 `startForeground` 找不到渠道就把进程带崩。
   修复：在 DiPlay 自己的适配层 `DiAutoReceiver.start()/stop()` 开头调用幂等的 `ensureNotificationChannels()`，
   补齐 `headunit_service_v2`、`media_v2`、导航渠道与 `headunit_boot_start`（渠道创建与开关时序解耦）；
   同时给 `BootCompleteReceiver` / `AutoStartReceiver` / `WifiAutoStartReceiver` 加
   `if (!App.androidModeEnabled) return` 守卫，避免遗留的 DiAuto 自动启动规则在安卓模式关闭时把服务拉起来。
   复验：开关 ON→「待机」、OFF→「已关闭」，全程无 `FATAL EXCEPTION`；`dumpsys notification` 可见
   `headunit_service_v2` 且 `mFgServiceShown=true`（前台通知确实成功展示），日志有
   `AapService creating... → destroying...`，进程 PID 全程未变。

## 功能验证（第二轮，2026-11-04）

首轮只确认了「能装、能起、设置页能渲染」。这一轮按功能逐项点验，并用 `uiautomator dump` 读取控件树
（比截图可靠：API 17 的 headless 帧缓冲截出来是黑的，但控件树完整）。每项都核对控件文本、`checked` 状态，
必要时直接读 `shared_prefs/diplay.xml` 与 `dumpsys notification` 作为旁证。

### API 30（Android 11）

| # | 验证项 | 操作 | 结果 |
| --- | --- | --- | --- |
| 1 | 冷启动 | `pm clear` 后 `am start -W` | ✅ `LaunchState: COLD`，1245 ms，无崩溃 |
| 2 | 默认状态 | 进入「设置 → 连接」 | ✅ 开关 `checked=false`、状态行「Off」、手机类型「Automatic」 |
| 3 | 开关开启 | 点开关 | ✅ `checked=true`，状态行**即时**变「Idle」 |
| 4 | 开关关闭 | 再点开关 | ✅ `checked=false`，状态行即时回「Off」，**无崩溃**（修复前此步必崩，见问题 4） |
| 5 | 前台服务通知 | 上述开关过程 | ✅ `dumpsys notification` 中 `headunit_service_v2` 的 `mFgServiceShown=true` |
| 6 | 手机类型切换 | 对话框选「CarPlay only」→ 保存 | ✅ 按钮变「Phone type · CarPlay only」，`diplay.xml` 写入 `phone_type=carplay_only` |
| 7 | adbd 镜像入口 | 点「Android mode receiver (experimental)」 | ✅ 打开 `AdbMirrorActivity`；显示 `adb connect failed ... ECONNREFUSED`（模拟器无 USB 手机/无 5555 adbd，属预期） |
| 8 | AAP 桌面入口 | 点「Open the Android Auto desktop」 | ✅ 打开 `AndroidAutoActivity`，显示「正在监听 5277 端口」；`ss -ltn` 确认 `*:5277` LISTEN |
| 9 | 全程稳定性 | 上述全部操作 | ✅ `FATAL EXCEPTION` 计数 0，进程 PID 全程未变 |

### API 17（Android 4.4，minSdk 下限）

| # | 验证项 | 操作 | 结果 |
| --- | --- | --- | --- |
| 1 | 启动 | `am start -W` + 解锁 | ✅ 4453 ms，`mCurrentFocus=DiPlayActivity`，无崩溃 |
| 2 | 主界面渲染 | `uiautomator dump` | ✅ 控件树完整（CarPlay/DiPlay/Connect phone/Connect with USB/Settings） |
| 3 | 默认状态 | 设置 → 连接 | ✅ 开关 `checked=false`、状态「Off」、手机类型「Automatic」 |
| 4 | **SDK<21 降级分支** | 查看连接卡片底部 | ✅ 显示「Android mode needs Android 5.0 or newer」「The Android Auto link needs Android 5.0 or newer」，**不渲染** adbd 镜像与 AAP 桌面按钮 |
| 5 | 开关开启 | 点开关 | ✅ `checked=true`，状态「Idle」，无崩溃 |
| 6 | 手机类型切换 | 对话框选「Android only (experimental)」→ 保存 | ✅ 三选项齐全且带 experimental 后缀；按钮更新，`diplay.xml` 写入 `phone_type=android_only` |
| 7 | 全程稳定性 | 上述全部操作 | ✅ 无 `FATAL EXCEPTION` |

> API 17 不涉及问题 4 的崩溃：通知渠道只在 API 26+ 才有，`startForeground` 的单参数重载在 4.4 上不需要渠道。

### API 34（Android 14）

| # | 验证项 | 操作 | 结果 |
| --- | --- | --- | --- |
| 1 | 冷启动 | `pm clear` 后 `am start -W` | ✅ COLD，11950 ms（首启 + 软件渲染偏慢），无崩溃 |
| 2 | 默认状态 | 设置 → 连接 | ✅ 开关 `checked=false`、状态「Off」、手机类型「Automatic」 |
| 3 | 开关循环 | ON → OFF | ✅ ON→「Idle」、OFF→「Off」；Android 14 的前台服务限制下未出现 `ForegroundServiceStartNotAllowed` / `SecurityException` |
| 4 | 通知渠道 | `dumpsys notification` | ✅ `headunit_service_v2` 已注册 |
| 5 | 稳定性 | 上述全部操作 | ✅ `FATAL EXCEPTION` 计数 0，`AapService creating... → destroying...` 同一 PID 2826 |

> API 34 是前台服务限制最严的一档（Android 14 要求声明 `foregroundServiceType` 并持有对应权限），
> 修复后的渠道创建在该版本同样生效，说明问题 4 的修复对 API 26+ 全区间有效。

### 本轮观察到的既有现象 → 已修复（2026-11-04）

两条都是上轮验证记录下来的既有现象，本轮一并修掉：

**1. 冷启动的更新弹窗**

- 原因：`DiPlayUpdater.check(manual = false)` 发现新版本后直接 `showRelease()`，而自动检查在 `onCreate` 后 4 秒触发，
  弹窗正好盖住刚打开的设置页，必须先点 Cancel。
- 修复：自动检查只把结果记成「可用版本」并通知设置页；设置页的「软件更新」卡片多一行按钮
  `update_available_row`（「新版本 vX 可用 · 点按查看」），点了才打开原来的下载对话框。
  「检查更新」按钮（manual）仍直接弹对话框。会话中/重启 Activity 也不再补弹。
- 验证（API 30，en-US）：`pm clear` 后冷启动，12 秒后 `mCurrentFocus` 仍是
  `DiPlayActivity`，无任何对话框；`shared_prefs/diplay_updates.xml` 中 `last_attempt`
  已写入，证明 4 秒后的自动检查确实跑过（该模拟器与宿主均无法访问 GitHub，检查本身失败）。
  关于页点「Check for updates」仍弹出 `Update failed` 对话框，manual 路径正常。
- 「发现新版本 → 出现行」这一支因本机网络不可达 GitHub 无法端到端复现，转而由
  `UpdatePromptPolicyTest` 锁住决策本身（自动检查永不弹框，手动检查才弹）。

**2. `AndroidAutoActivity` 中英混排**

- 原因：`AapProjectionController` 的 `notify(...)` 文案是中文硬编码，而等待页的标题/说明来自已本地化的
  `aa_desktop_*`；英文系统上就成「中文状态行 + 英文说明」。
- 修复：新增 `aa_status.xml`（7 语言：en / zh-rCN / zh-rTW / ar / es / ru / uk）承载状态行与 USB/AOA 错误文案，
  controller 统一走 `context.getString`；协议阶段（version/handshake/auth/discovery/running）不再占用状态行，
  只写诊断日志，避免状态行高频跳变；`onEnded` 的原因用 `aa_status_session_ended` 包装。
  `AapProjectionActivity` 里 4 处硬编码（准备中/手机已拔出/等待 USB 授权/视频通道已就绪）同样改为资源。
- 验证：同一台 API 30 切 `persist.sys.locale` 两轮，控件树文本：
  - en-US → `Listening on port 5277, waiting for the phone` + 英文说明 + `Back to DiPlay` / `Log`
  - zh-CN → `正在监听 5277 端口，等待手机连接` + 中文说明 + `返回 DiPlay` / `日志`


## 单元测试（M1 验收）

- `:shared:testDebugUnitTest` 全绿：`MirrorTransportSelectorTest`(7)、`PhoneClassifierTest`(7)、`MirrorArbiterTest`(15)、`MirrorSessionCoordinatorTest`(5)、`AaSessionTest`(7)、`AaWireTest`(9)。
- `:common:testDebugUnitTest`（完整套件 **1010** 例）：修复 M4 回归后仅剩 **1 例既有失败** ——
  `CarPlayControllerUsbServiceTest.availableWiredUsbStillRegistersAndClosesAllIphoneReceivers`（`assertEquals(3, context.receivers.size)`，测试间 UsbContext 计数被污染），
  在干净 HEAD（无本次改动）上同样失败，与 M1/M2/M5 无关。
- `SettingsLayoutPolicyTest` / `SettingsTranslationsTest` 均在上述完整套件中通过（本次未新增 `settings_*` 文案，也未新增分区）。

## 发布文档（M5）

- README：删除“与 DiAuto 分开安装”提示，改为“Android Auto 接收器已内置（合并自 DiAuto），实验性、默认关闭，CarPlay 与 Android Auto 不会同时运行”；新增“非 Google 认证 Android Auto 实现”免责声明；致谢区补充 Android Auto 商标归 Google LLC，不暗示 Apple/Google/比亚迪认可。
- `docs/THIRD_PARTY_NOTICES.md` 已有 `:autoreceiver` 合并记录（upstream `f304672`，0.3.12、AGPL-3.0、Open Headunit 版权保留），无需改动。

## 未做项（需真机）

- USB AOA 路径与 AAP 端到端连接（需要一部开 USB 调试/装发送端的安卓手机 + 真车机）。
- 老款车机（Android 4.4–9）上的 TLS/解码性能数据。
- 无线（蓝牙 WPP + 热点）路径。
- 预发布 tag 与 GitHub Release（待真机矩阵有结果后再走 AGENTS.md Release Verification）。

## 截图与控件树

`m5_shots/`（未入库）：

- 首轮：`api30_hudtest_toggle.png`（开关+状态+手机类型完整卡）、`api30_hudtest_toggle_on.png`、`api34_hudtest_home.png`、`api17_*`（黑帧，供参考）。
- 第二轮：`v2_a_api30_default.png`（干净默认态）、`v2_b_api30_toggle_on.png`、`v2_c_api30_toggle_off.png`、
  `v2_d_api30_on_fixed.png`、`v2_e_api30_adbmirror.png`（adbd 镜像页）、`v2_f_api30_aapdesktop.png`（5277 监听页），
  以及 `ui30_*.xml` / `ui30_fresh.xml`（`uiautomator` 控件树，API 17 的主要证据来源）。
- 采集脚本 `m5_shots/u.sh`：对指定设备做一次 `uiautomator dump` 并打印所有带文字节点的中心坐标，用于精确定位与断言。

## 评审加固（2026-11-04）

评审指出两个 AA 界面 `exported="true"`，其中 `AapProjectionActivity` 会按 intent 里的 host 直接拨号。
处理与证据：

| 项 | 结果 |
| --- | --- |
| `AapProjectionActivity` / `AndroidAutoActivity` | 主 manifest 改 `exported="false"` |
| release 合并 manifest | 两处均为 `false`（`mobile/build/intermediates/merged_manifest/release/...`） |
| debug 合并 manifest | 两处为 `true`（`mobile/src/debug/AndroidManifest.xml` 用 `tools:replace`，沿用既有 ADB/Aa 调试页的做法） |
| API 30 模拟器 debug 包 | `am start -n …AndroidAutoActivity` → `Status: ok`，焦点在 AA 桌面，`ss -ltn` 见 `*:5277` LISTEN |

同轮清理：`settings_phone_type_android_unavailable`（"本版本尚未包含安卓模式"）改为
`settings_phone_type_android_mode_off`（7 语言，"安卓模式已关闭"），因为该 Toast 只在
**开关关闭**时触发，旧文案与事实相反；`CarPlayHostActivity` 里 START_ANDROID_AUTO 分支的 "走 adbd"
注释改为 AOA；`shared/…/mirror/` 与 `mirroring/` 重复，前者零引用，整包删除。

`:shared:testDebugUnitTest` 与 `:common:testDebugUnitTest` 全绿；`:mobile:assembleDebug` 通过。

同轮后续（评审方向确认后）：

- 安卓模式开关连状态行从 Connection setup 移到 **Advanced → Advanced connection**（AGENTS.md：实验性开关归
  Advanced）。API 30 复验：该卡片内为「Android mode (experimental)」+ 说明 +「Android Auto receiver / Off」，
  与相邻开关同一版式；手机类型选择、ADB 投屏、AAP 桌面入口仍留在 Connection（ADB 是零安装主线）。
- `AapProjectionActivity`（335 行，全仓零引用）连同 manifest 声明删除，`am start` 复验返回
  `Activity class … does not exist`；`AndroidAutoActivity` 仍可 `am start`（debug 构建）。
- 分支已 rebase 到 `origin/main`（原 26 ahead / 26 behind → 0 / 25），唯一冲突 `CarPlayHostActivity.onNewIntent`
  按「保留 main 的 `clearStartupRetryStop()` 与 `requestStartupPrerequisites()`，叠加本分支的
  `mirrorRuntime.stopAndroidOnly()`」合并；rebase 后 `:mobile:assembleDebug`、`:shared` 与 `:common` 单测全绿。

## 只保留 DiAuto 之后（2026-11-04，提交 ca16bb5）

用户决定安卓侧只保留合并进来的 DiAuto 接收器，其余三套实现（CarLife、自研 AAP、ADB 投屏）与
旧 `aa` 调试兜底整体删除。API 30 复验：

| 项 | 结果 |
| --- | --- |
| 冷启动 | `LaunchState: COLD`，3485 ms，无崩溃 |
| Connection 卡片 | 只剩 Car Bluetooth address / Phone type / External USB Bluetooth；「安卓投屏」「AAP 桌面」两个按钮与地址按钮消失 |
| Diagnostics 卡片 | 「Android mode sender (test phone)」消失，其余（查看日志、保存诊断报告）不变 |
| Advanced → Android connection | 「Android mode (experimental)」开关 + 「Android Auto receiver」状态行在位，默认 `Off` |
| 开关循环 | `Off → Idle → Off`，无 `FATAL EXCEPTION` / `Bad notification for startForeground` |
| 旧入口 | `am start …AndroidAutoActivity`、`…adb.AdbMirrorActivity` 均 `Error type 3: does not exist` |
| DiAuto 入口（debug） | `am start …openheadunit.aap.AapProjectionActivity` → `Status: ok`，焦点在该界面 |

注：DiAuto 的桌面界面本身不监听 TCP 端口（AAP 走 USB/AOA，无线路径由 `AapService.ACTION_START_WIRELESS`
启动），所以这一轮 `ss -ltn` 没有 5277——之前的 5277 是自研 AAP 的监听端口，随实现一起删除了。

## 只保留 DiAuto 之后的回归（2026-11-04，第二次）

按 AGENTS.md 的门禁范围（`:shared/:common/:home` 单测、`:mobile/:home/:maphost` 的 lint 与 debug 构建）
重跑一遍，确认删掉四套实现后仍然可跑通：

| 项 | 结果 |
| --- | --- |
| CI 等价任务 | `BUILD SUCCESSFUL`；`:shared` 1413 用例、`:common` 1006 用例，失败 0 错误 0（`:home` 无测试源） |
| `:shared:lintDebug` | 205 errors（174 NewApi / 48 InlinedApi 等），**既有历史问题**，CI 不含该任务，不是本轮回归 |

### 冷启动不再被更新对话框盖住

要真正走到“有新版本”的分支，模拟器装了临时降到 `0.3.15` 的 debug 包（验完已还原 `0.3.16` / 136）。
模拟器本身没有默认路由，`svc wifi enable` 后 ping 通，但直连 GitHub 仍 `Read timed out`；
给模拟器设 `settings put global http_proxy 10.0.2.2:7890` 借用主机代理后 `last_success` 写入成功。

| 项 | 结果 |
| --- | --- |
| 冷启动 | `LaunchState: COLD`，1671 / 2251 ms |
| 20 秒后焦点 | `mCurrentFocus=…DiPlayActivity`，**没有对话框** |
| 更新提示落位 | 设置页底部 About 卡片内一行：`v0.3.16 is available · Tap to view` |
| 主动点击该行 | 弹 `Update available` 面板（含 What's new），BACK 可关闭 |

### 语言一致

设置页在 en-US 与 zh-CN 下各自全篇一致（`iPhone` / `CarPlay` 是品牌名，不算混排）。

发现并修掉一个真实缺口：DiPlay 的语言存在 `diplay/app_language`，DiAuto 的 `LocaleHelper` 读的是
`settings/app-language`，两套键在 Android 13 以下互不相通，于是设置页已是中文、接收器界面仍是系统语言。
修法是 `LocaleHelper.applyLocale` 先取 DiPlay 的选择（`zh` 显式映射到 `zh-CN`，避免 `Locale("zh")`
落不到 `values-zh-rCN`），取不到再退回 DiAuto 自己的设置。Android 13+ 两边都走 `LocaleManager`，
本来就一致，不需要改。

| 项 | 结果 |
| --- | --- |
| API 30，App 语言 = 简体中文 | 接收器界面 `Android Auto 启动中…` |
| API 30，App 语言 = English | 冷启动接收器界面 `Android Auto is starting…` |
| API 19，`app_language=zh` | 主界面 `一切就绪 / 连接手机 / 通过 USB 连接 / 设置`；接收器界面 `Android Auto 启动中…` |

已知边界：语言切换只 `recreate` 当前 Activity，已停在栈里的接收器界面要等下次进入才换语言。

### 其余初始需求项

| 项 | 结果 |
| --- | --- |
| 安卓模式默认关闭 | Advanced → Advanced connection：`安卓模式（实验性）` + 状态 `已关闭` |
| 开关循环 | `已关闭 → 待机 → 已关闭`，无 `FATAL EXCEPTION` / `Bad notification for startForeground` |
| 旧入口 | `AndroidAutoActivity` / `AdbMirrorActivity` / 旧 `AapProjectionActivity` 均 `Error type 3 … does not exist` |
| DiAuto 入口（debug） | `am start …openheadunit.aap.AapProjectionActivity` → 焦点在该界面 |
| 老车机（API 19 / minSdk 17） | 安装 `Success`，冷启动 5084 ms，主界面与接收器界面均正常，无崩溃 |

API 19 的接收器界面顶部会有一条系统自带的 `Swipe down from the top to exit full screen.` 提示，
那是 Android 4.4 全屏模式的框架文案，跟随系统语言（该模拟器是 en-US），不属于应用字符串。

### 已知现象：直接拉起投影界面会一直停在「Android Auto 启动中…」

`am start …openheadunit.aap.AapProjectionActivity` 只是 debug 调试入口，**跳过了**
`DiAutoReceiver` → `AapService` 的正常启动链。API 19 上复现的日志与状态：

| 检查 | 结果 |
| --- | --- |
| `dumpsys activity services` | 无 `AapService` 在运行 |
| `AapProjectionActivity` 日志 | `Ignoring initial Disconnected state from StateFlow replay.`，`connectionState` 始终 `Disconnected` |
| 首帧与加载层 | `hideLoadingOverlay()` 只在 `videoDecoder.onFirstFrameListener` 里调用；没有手机经 USB AOA 送来视频帧就永不消失 |
| 崩溃 | 无，`FATAL EXCEPTION` 计数 0；不是死循环也不是卡死 |

结论：这是**在等手机的视频流**，模拟器没有真实手机与 USB AOA 设备，转圈属预期。正常产品路径不会
直接进这个界面——安卓模式开关只让接收器待命，USB 插入并完成 AOA 握手后由 `AapService` 拉起投影界面。
「有手机就能出画」仍缺真机端到端证据（M5 真机矩阵未做）。

退出方式：BACK 第一次被沉浸式全屏吃掉（只退出全屏），**再按一次**弹「退出 Android Auto」对话框
（已截图确认）；也可 `am force-stop`。初始 loading 态本身没有退出按钮——`disconnect_button`
只在 `showReconnectingOverlay()` 时设为 VISIBLE。若用户插了线却没装 AARE、或握手失败，真机上同样
会看到这个无限转圈且没有明确提示，**该待改进项已实现，见文末「无连接超时提示 + 可见返回按钮」。**

> 注：本节是修复前的观察；初始 loading 态现已常驻「返回」按钮。

## 追加：无连接超时提示 + 可见返回按钮已实现（2026-11-04，第三次）

上面「已知现象」里的待改进项已落地，改动只在 `:autoreceiver` 的 DiAuto 投影界面，不碰正常产品链路：

- `AapProjectionActivity` 新增 `OverlayState.NO_CONNECTION` 与 12 秒 `noConnectionRunnable`：
  STARTING 态且没有首帧、且 `commManager.isConnected == false` 时，把转圈换成明确提示。
- `activity_headunit.xml`：进度条加 `loading_spinner` id；`disconnect_button` 由 `gone` 改为初始
  `visible`，文案用新增的 `no_connection_exit`（「返回」/ "Back"），点击仍走原有
  `commManager.disconnect() + finish()`（已断开时 `disconnect()` 直接 return，安全）。
  超时态复用这个按钮；`showReconnectingOverlay()` 仍把它改回「断开连接」。
- 新增 3 条字符串，放 `values` / `values-zh-rCN` / `values-zh-rTW`，其余语言 fallback 英文。
- 首帧到达时 `hideLoadingOverlay()` 取消超时回调并隐藏按钮；握手恢复时
  `dismissNoConnectionOverlay()` 还原「启动中」；`onPause` 清理回调。超时态先
  `fallbackToDefaultOverlay()`，自定义启动图/视频不会盖住提示。

### 验证（API 19 / Android 4.4 模拟器，中文）

| 检查 | 结果 |
| --- | --- |
| 构建 | `:autoreceiver:assembleDebug` + `:mobile:assembleDebug` + `:mobile:lintDebug` `BUILD SUCCESSFUL`（2m48s），lint 无新增 error |
| 初始态 | 控件树：`loading_spinner` 可见、`overlay_text=Android Auto 启动中…`、`disconnect_button=返回` 且 `clickable=true` |
| 12 秒后 | 日志 `No first frame after 12s and no live connection; showing no-connection guidance.`；截图显示「未检测到手机连接」+ 排查说明 +「返回」，进度条消失 |
| 中文 | 未检测到手机连接 / 请检查 USB 连接，确认手机已安装并信任 AARE，且车机已开启安卓模式；也可返回后重试。 / 返回 |
| 英文 | No phone connected / Check the USB cable… / Back（临时切 `app_language=en` 验证，验完恢复 `zh`） |
| 退出 | 初始态与超时态各点一次「返回」，焦点都从 `AapProjectionActivity` 回到 `DiPlayActivity` |
| 崩溃 | `FATAL EXCEPTION` 计数 0 |

截图：`m5_shots/api19_initial2.png`（初始态）、`m5_shots/api19_timeout.png`（超时态）。

**仍未闭环**：正常「USB 插入 → AOA 握手 → AapService → 首帧」没有真机视频流，
`hideLoadingOverlay()` 隐藏按钮 / 取消超时回调这条路径只做了代码审查，没有端到端实测（M5 真机矩阵）。

---

## 追加：AARE 双模拟器互联验证（2026-11-04，第四次）

### 要回答的问题

> 「按现在的实现，发送端 AARE 相关代码还需要保留吗？构建对应 APK 后是否就能像 CarPlay 一样
> 手机与车机互联？如果是，那就构建 AARE 的 APK，在安卓模拟器上模拟一个手机、一个车机来做真实
> 测试场景的互联。」

**结论先说**：

1. **本仓库没有 AARE 发送端源码可「保留」**。全仓 grep `AARE|aare` 只命中 README、docs、
   strings、协议说明与验证文档，没有任何 AARE 源码目录。AARE 是外部开源项目
   `prototux/AARE`（GPL-3.0-or-later）发布的**手机侧 APK**，不是本仓库模块。当前仓库保留的是
   **接收端**：`:autoreceiver` 里合并进来的 DiAuto（AAP 车机实现）。
2. **不是「插线即用的 CarPlay」**。手机端要装一次 AARE（`minSdk 26` / Android 8+，无需 GMS），
   首次连接要在 AARE 里点一次 `Trust`（TOFU 信任车机自签证书），车机要开启安卓模式；
   纯血鸿蒙 NEXT 不支持 APK，走不了这条路。真 USB AOA 端到端仍需真机。
3. **两个 Android 模拟器不能复现真实 USB AOA / 蓝牙 bootstrap / Wi-Fi Direct**，但通过 host 侧
   `adb forward` 可以跑通 **LAN/adb-forward TCP 5277 的 AAP 协议链路**。本次把协议层跑穿了，
   **视频首帧没有闭环**。原因已定位并经官方参考 headunit 交叉验证：AARE 在模拟器上自己的车内 UI
   从未真正上屏，编码器输入 surface 拿不到 buffer，**一个编码字节都没发出**，与车机侧无关（见下）。

### 环境

| 角色 | 模拟器 | API | 安装 |
| --- | --- | --- | --- |
| 手机 | `emulator-5554` | 30 (Android 11) | `net.prototux.aare` v1.2.0（versionCode 10200，minSdk 26，targetSdk 37） |
| 车机 | `emulator-5556` | 19 (Android 4.4.2) | `com.shihab.diplay.hudtest`（DiPlay debug，含 DiAuto 接收器） |

AARE v1.2.0 Release（tag `v1.2.0`，published 2026-11-01），官方资产已下载并校验：

- `aare-1.2.0.apk` → SHA-256 `fd675cee4d1bcb0d6e3a6535d87b3b69a3dbd4ab4962c2fe707e8d380c34a41a`
- `aare-headunit-1.2.0.zip` → SHA-256 `d07663d5f2ce5cf7292d16fe49fa31da3644809a2fadfcae4bd88bf82f4535af`

### 桥接与配置

关键命令（**在手机模拟器上**建立 adb forward，host 的 5277 → 手机的 `@aare_hu`）：

```bash
adb -s emulator-5554 forward tcp:5277 localabstract:aare_hu
```

AARE 手机侧 `Advanced`：`Head unit server = ON`、`Accept from the network = ON`、
`Turn off network mode after a session = OFF`、`Phone screen on the server = OFF`。
车机侧 `NetworkDiscovery` 在模拟器上会额外探测 `10.0.2.2`，因此能发现 `10.0.2.2:5277`。

注入车机调试 prefs（仅本地验证，不入库）：

```xml
<!-- diplay.xml -->   <boolean name="android_mode_enabled" value="true" />
<!-- settings.xml --> <int name="wifi-connection-mode" value="1" />
```

`wifi-connection-mode` 默认是 3（Native AA，`DiscoveryModePolicy` 判定不走 `NetworkDiscovery`），
必须改成 1（Auto / Headunit Server）才会扫 TCP 5277。车机服务由 shell 直接拉起：

```bash
adb -s emulator-5556 shell am startservice \
  -n com.shihab.diplay.hudtest/com.andrerinas.openheadunit.aap.AapService \
  -a com.andrerinas.openheadunit.ACTION_START_WIRELESS
```

**错误桥接（已踩坑）**：`adb -s emulator-5554 forward tcp:5277 tcp:5277` 会让 AARE 认为连接
来自手机本机并拒绝 `head unit server: refused a TCP connection from this phone`，表现为车机
`Handshake: No VERSION_RESPONSE within 2s`。必须用 `localabstract:aare_hu`。

### 跑通的部分（协议层）

| 阶段 | 证据 |
| --- | --- |
| 网络发现 | `NetworkDiscovery: Found Headunit Server on 10.0.2.2:5277` → `Auto-connecting ... (reusing socket)` |
| 版本 / TLS | `Handshake: Version response received (ret=12, attempt=1)`；AARE 手机是 TLS server，DiAuto 车机是 client |
| TOFU | AARE 首次报 `head unit certificate for tcp not trusted`（SHA-256 `e323cc6d…`），首页点 `Trust this head unit` 后 `trusted head unit certificate for tcp`，AARE 显示 `Projecting to Google Desktop Head Unit 2025 1` |
| 服务发现 | 车机回 `ServiceDiscoveryResponse`（1080x1920 / H.264 BP）；AARE 侧 `session running: 9/9 channels open` |
| 媒体通道 | VIDEO / AUDIO / AUDIO1 / AUDIO2 / MIC 五个 `Media Sink Setup Request` 全部回 `Config response: status: HEADUNIT`；`Media Start Request VIDEO: session=1, config_index=0` |
| 视频焦点 | `RX: Video Focus Request ... VIDEO_FOCUS_PROJECTED` → 车机 `Video focus granted on request` |
| 投影界面 | `AapProjectionActivity` 拉起，日志 `Link is up but no first frame yet; keeping starting overlay.` —— 12 秒无连接提示**没有误报**，因为 `commManager.isConnected == true` |
| 手机侧编码 | 重连后 `AareVideoEnc: encoder OMX.google.h264.encoder 1080x1920@60 8000 kb/s`；`Display device added: "AARE car" ... VIRTUAL FLAG_PRIVATE`；降档后 `720x1280@30 3317 kb/s` |

### 未闭环：视频首帧

车机持续 `Watchdog: No video received yet. Requesting Keyframe (Unsolicited Focus)...`，
投影界面停在「Android Auto 启动中…」（+ 常驻「返回」）。**车机一个视频包都没收到**。

**纠正上一轮的误判**：上一轮把
`[ServiceDiscovery] No decoder capability available for video/avc at 1080x1920` 当成根因。
实际 `ServiceDiscoveryResponse.logNegotiatedCodecCapability()` 的注释明确写着
"Nothing acts on the answer" —— 那只是一条诊断日志，`availableType` 与 `addVideoConfigs`
照常构造，AARE 也确实按协商结果创建了编码器。该日志出现只是因为
`DecoderCapabilityReport.query()` 在 `SDK_INT < LOLLIPOP` 直接返回 `null`，**不参与协商、
也不影响推流**。

本轮逐项排除：

| 假设 | 结果 |
| --- | --- |
| 车机 API19 无 H.264 解码能力 | 否。车机根本没收到视频包；AARE 已按协商分辨率成功创建编码器 |
| 车机 12 秒超时逻辑误触发 | 否。日志明确 `Link is up but no first frame yet; keeping starting overlay.` |
| AARE 编码器初始化失败 | 否。首次配置确实被 `OMX.google.h264.encoder` 拒绝（`prepend-sps-pps-to-idr-frames` / `latency` 参数），**重连后降级配置成功**；降到 720x1280@30 也成功 |
| 分辨率 / 帧率过高 | 否。`resolutionId=1` + `fps-limit=30` 降到 720x1280@30 后仍无帧 |
| AARE 权限 / `Finish setting up` 未完成 | 否。剩余 Set up 项均为权限 / 通知 / 音频类；`Car screen` 已完成，`CarPreviewActivity` 能渲染 car screen |
| AARE 前台 / 后台状态 | 否。按 HOME 退到后台后仍无帧 |
| 官方 desktop head unit 对照 | **已执行**，见下一节。上一轮判定「无法进行」是错的 |

### 控制实验：官方 desktop head unit（2026-11-04 复跑，推翻上一条否定结论）

上一轮判定「官方 headunit 跑不起来」的依据是本机只有 JRE 11。实际本机有 Android Studio JBR
（OpenJDK 25），`class file version 61.0` 完全可运行，`--headless DIR` 还能把车屏按 3 秒节流
存成 PNG。因此可以拿**已知良好的参考车机**做控制实验，判定「不推流」到底在 AARE 侧还是
DiAuto 车机侧。

**仪器陷阱（必须记住）**：headunit 用 `ProcessBuilder("ffmpeg", ...)` 在 PATH 上找 ffmpeg 解码车屏，
参数为 `-probesize 4096 -analyzeduration 0 -f h264 -i pipe:0 ... -f rawvideo -pix_fmt bgr24 pipe:1`。
两个本机构建的行为完全不同：

| ffmpeg | 空 stdin 行为 | 能否作为判据 |
| --- | --- | --- |
| `Android_Dex_Windows\ffmpeg.exe`（N-126574, 2026-09-15） | **立刻**退出：`[out#0/rawvideo] Output file does not contain any stream` / `Error opening output file pipe:1. Invalid argument` | **不能**。解码器在首字节到达前就死了，会把「还没发」误判成「不发」 |
| `JianyingPro\11.6.0.14552\ffmpeg.exe` | 阻塞等待，写端关闭（5s）后才报同样的错 | **能**。有帧就解，没帧就一直等 |

两个构建把自造的 `test.h264`（1280x720@30, 2s）都能解出 **60 帧 = 165,888,000 字节**，
`-fps_mode passthrough` 与 `-vsync passthrough` 两条分支都成立 —— 解码管线自身没问题。

用有效仪器（剪映 ffmpeg）复跑，headunit 侧：

```text
head unit certificate: C:\Users\A\AppData\Roaming\aare\headunit\cert.pem   ← 已信任，免 TOFU
status: Connected to Google sdk_gphone_x86_64
video started 1280x720
phone: signal 3/4  ·  电池 100%                                            ← 控制通道/telemetry 正常
```

之后 ffmpeg **持续阻塞约 2 分钟、收到 0 字节、`headunit_shots/` 零快照**，直到手动结束会话。

同期在手机侧现场取证（`emulator-5554`）：

```text
I AareAap     : channel 1 (video) open
I AareSession : video focus: projected
I AareVideoEnc: encoder OMX.google.h264.encoder 1280x720@30 3317 kb/s
I DisplayManagerService: Display device added: DisplayDeviceInfo{"AARE car" ... 1280 x 720 ... type VIRTUAL ... FLAG_PRIVATE}
```

SurfaceFlinger 侧（会话进行中）：

```text
isVirtual=true                                  ← AARE car 虚拟屏确实存在
#0 net.prototux.aare#0  activeBuffer=[1280x720:1280,RGBA_8888]  queued-frames=0
   VisibleRegion (this=0 count=0)               ← 可见区域为空，只有未合成的初始 buffer
```

**排除模拟器 GPU/编码通路**：同一台模拟器上 `adb shell screenrecord --time-limit 5 --size 640x360`
能正常产出 mp4 —— 它走的就是「虚拟屏 + MediaCodec 输入 surface」同一条通路，说明该通路本身可用。
所以问题不在 `-gpu swiftshader_indirect`，而在 AARE 自己的车内 UI 没有真正上屏。

**结论（定案）**：AARE v1.2.0 在 Android 模拟器上会完成全部 AAP 协商、打开视频通道、拿到
`video focus`、创建 H.264 编码器与 `AARE car` 虚拟屏，但它的车内 UI 图层可见区域为空、
不产生合成帧，编码器输入 surface 始终拿不到 buffer，因此**一个编码字节都没发出**。
两个车机（DiAuto API19、官方参考 headunit）表现完全一致 —— 与车机实现、车机 API 级别、
DiAuto 的媒体协商都无关。这是 AARE 在模拟器环境下的问题，DiPlay 侧无可修项。
真机 USB AOA 端到端仍未验证。

### 边界与遗留

- 双模拟器验证的是 **TCP 5277 / adb-forward 协议链路**，不是 USB AOA、蓝牙 bootstrap 或 Wi-Fi Direct。
- **「未起 API21+ 车机做对照」这一项以控制实验替代**，不打算再补：`ServiceDiscoveryResponse`
  的视频配置与解码能力分支在 API19 / API21+ 载荷一致（`DecoderCapabilityReport` 在
  `SDK_INT < LOLLIPOP` 返回 `null` 只影响一条诊断日志），而更严格的对照（官方参考 headunit）
  同样收到 0 字节。再换一台车机的 API 只会重复同一结果，不增加判别力。
- 未运行 `:aap:runPhoneSim`（AARE 仓库自带、注入测试 H.264 流的手机侧模拟器）。
- 官方 headunit 已跑通（JDK 25 + 阻塞式 ffmpeg），`./headunit.sh` 未用是因为 Windows 上直接
  `java -cp` 更可控；`--headless` 快照是判定「是否收到帧」的可靠判据。
- 需真机验证：真机 USB AOA 下 AARE 能否真正上屏并推流，以及
  `AapProjectionActivity.hideLoadingOverlay()` 首帧到达时取消超时 / 隐藏按钮的完整路径。

本地产物在 `.workbuddy/aare_test/`（APK、SHA-256 校验、UI dump、截图、`headunit_run*.log`、
`test.h264` 自检码流），不入库。

