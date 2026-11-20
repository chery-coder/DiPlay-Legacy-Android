# DiPlay v0.3.36 — 视频静默主动探测看门狗、多通道 TCP 保活与会话隔离清理

## 更新内容

### 1. 主屏视频静默主动探测看门狗（VideoIdleWatchdog）
- **断链无 FIN/RST 场景主动探测与自愈**：
  - 持续监测主屏视频帧与配置包活跃度，正常画面流零额外开销；静默超过 10 秒时自动下发有界 `forceKeyFrame` 关键帧探测（最多 2 次，间隔 4 秒），正常静态画面收到 IDR 帧后无感复位；
  - 多次探测均无视频响应时结合控制/事件通道活跃时间智能分流：控制通道同步失联则关闭僵尸会话，控制通道存活则仅重建卡死的视频流以触发重新 SETUP。

### 2. 多通道 TCP 保活扩展与低版本回退诊断（TcpLiveness）
- **全通道保活覆盖**：将 `TcpLiveness` 扩展至 `control`、`event`、`screen` 三条 TCP 通道并按通道输出诊断日志；
- **低版本 Android 兼容提示**：通过 `realSdkInt()` 判断 API < 29 跳过内核参数调优，明确回退交由视频静默看门狗兜底。

### 3. 媒体引擎按会话粒度隔离清理（CarPlayMediaEngine）
- **多会话/双链路互不误伤**：在流结束、TEARDOWN 及 `onSessionClosed` 时，仅在不存在同类型活跃流时通知渲染端关闭，且 `audioMeta`、`pendingMicrophone`、`audioCaptures` 改为严格按当前会话精确清理。

## 验证

- 版本 `0.3.36` / `versionCode 156`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量自动化测试（含新增 `VideoIdleWatchdogTest`、`VideoIdleWatchdogIntegrationTest` 及既有 `BootFrontingPolicyTest`、`MediaRouteArbiterTest` 等）、各模块 Lint 静态检查及各应用变体构建验证全部通过。
