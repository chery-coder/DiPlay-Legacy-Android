# Android Auto 合并 — M5 收尾：本机模拟器验证记录

日期：2026-11-03 · 分支 `feature/android-mirroring` · 构建 `mobile-debug.apk`（versionName `0.3.11-hud-test`，minSdk 17 / targetSdk 37）

## 范围说明

M5 计划的完整矩阵是「车机 × 手机 × 有线/无线」。本环境没有真机，按“使用本机的模拟器进行测试”执行：
用 3 个 AVD 覆盖**车机侧（接收端）**的系统版本维度——API 17（Android 4.4，对应老款车机 minSdk 下限）、
API 30（Android 11，对应 DiLink 类车机）、API 34（Android 14，对应新车型）。
**手机侧（发送端）**维度无法在模拟器覆盖，真实 AOA/AAP 连接矩阵仍为未做项（见文末）。

## 模拟器矩阵结果

| 车机替代（AVD） | 安装 | 启动 | 前台运行 | 崩溃 | 设置页渲染 | 安卓模式开关交互 |
| --- | --- | --- | --- | --- | --- | --- |
| API 17（Android 4.4，minSdk 下限） | ✅ Success | ✅ | ✅ `mCurrentFocus=DiPlayActivity` | 无（仅离线导致的更新检查超时） | 屏幕 capture 为黑（API 17 headless 帧缓冲限制），以 window manager 焦点为准 | 未逐项点验（无可见画面） |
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

## 截图

`m5_shots/`（未入库）：`api30_hudtest_toggle.png`（开关+状态+手机类型完整卡）、`api30_hudtest_toggle_on.png`（开关开启）、`api34_hudtest_home.png`、`api17_*`（黑帧，供参考）。
