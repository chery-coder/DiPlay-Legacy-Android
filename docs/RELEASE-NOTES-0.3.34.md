# DiPlay v0.3.34 — 视频解码销毁防死循环、旧会话状态过滤与双链路流选通仲裁

## 更新内容

### 1. 视频解码销毁防死循环（IKU53B）
- **SurfaceView 销毁保护**：
  - 当 Activity 进入后台或停止导致 SurfaceView 的 Surface 被销毁后，后台解码 Worker 不再对已失效的 Surface 强行调用 `configureDecoder`；
  - 增加 `Surface.isValid()` 门控，彻底消除此前因持有死 Surface 导致 native_configure 反复抛出 `IllegalArgumentException`、OMX 层死循环报错刷屏的问题；
  - 静默等待前台新的可用 Surface 到达并自动重新唤醒渲染。

### 2. 蓝牙引导旧会话残留过滤（IKU53B）
- **握手与轮询状态严谨性校验**：
  - 修复快速重启或重新连接时，上一轮残留的 AirPlay 会话（由于 `onSessionEnded` 异步延迟到达）被误判为当前活跃连接的隐患；
  - 避免因旧会话引用导致引导循环与延迟轮询双双提前退出、虽然报告 Wi-Fi 成功但无视频画面输出的假死现象；
  - 在每次引导执行之初记录会话快照，严格以全新会话作为建连有效判定基准。

### 3. 双链路模式音视频流选通仲裁与通话后音频恢复（IKTCRS §2 / §5）
- **多传输通道流仲裁器（MediaRouteArbiter）**：
  - 针对有线 USB 与无线 Wi-Fi 同时连通的双链路场景，引入流级别仲裁，确保两端音频/视频流按用户首选策略选通，避免同一渲染器受到多路流数据交错干扰；
- **音频卡死自动恢复加固**：
  - 通话结束或短播报交替时，若检测到音频包正常接收但底层播放进度停滞，触发轻量级重建恢复，保障音频连续性。

## 验证

- 版本 `0.3.34` / `versionCode 154`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量自动化测试（含 `MediaRouteArbiterTest`、`LocalAdbApprovalTest`、`BootFrontingPolicyTest`、`WifiForegroundTriggerTest`）、各模块 Lint 静态检查及各应用变体构建验证全部通过。
