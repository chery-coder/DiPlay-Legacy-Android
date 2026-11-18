# DiPlay v0.3.19-pre3 — 百度 CarLife 协议修复、Android 4.2+ 兼容与双端实测闭环

本版是 **预发布**（Pre-release）：不会通过自动更新下发，测试用户请手动安装 APK。

---

## 本次更新内容

### 1. Android 4.2+ (API 17) 老旧车机系统全兼容适配

针对车机硬件系统跨度大（老车机基于 Android 4.2 / Jelly Bean MR1，API 17）的需求，对新增投屏交互与音视频解码链路完成了向后兼容适配：
- **MediaCodec 视频硬解低版本兼容**：`MediaCodec.getInputBuffer(int)`（Android 5.0+ API 21 引入）在 Android 4.2~4.4 系统上提供 `inputBuffers[index]` 兜底，防止低版本车机抛出 `NoSuchMethodError` 闪退崩溃；
- **编码器优先级参数保护**：对 `MediaFormat.KEY_PRIORITY`（Android 6.0+ API 23 引入）增加系统版本守卫判定，低版本车机安全跳过；
- **全屏沉浸式 UI 兼容**：Android 4.2 系统对 `SYSTEM_UI_FLAG_IMMERSIVE_STICKY`（API 19 引入）做安全降级，采用 `SYSTEM_UI_FLAG_LOW_PROFILE` + 全屏与隐藏导航栏，确保在 Android 4.2 车机桌面与导航栏正常隐藏；
- **车载硬件动态参数读取**：CarLife 握手报文自动动态读取系统实际 `Build.CPU_ABI` 与 `Build.VERSION.SDK_INT` 参数。

---

### 2. 百度 CarLife 底层协议深度修正（对齐百度正版协议规范）

在真实手机运行官方「百度 CarLife」App 与车机互通测试中，我们通过字节级逆向分析对齐了原生协议，彻底解决了先前实现中的协议差异与握手卡死问题：

- **大端网络字节序修正**：CarLife 官方通信协议规范严格采用大端字节序（Big-Endian），而非小端序；修正了报文头与 Protobuf 载荷的编码/解码顺序。
- **差异化报文头结构**：控制通道（CMD/CTRL）使用 8 字节紧凑报头 `[uint16 length, uint16 reserved, uint32 type]`；音视频媒体通道（VIDEO/MEDIA）使用 12 字节带时间戳报头 `[uint32 length, uint32 timestamp, uint32 type]`。
- **协议握手闭环**：补齐 `MD_FEATURE_CONFIG_REQUEST` (`0x00010018`) 与 `HU_FEATURE_CONFIG_RESPONSE` (`0x00018018`)，并对齐版本协商状态值（状态 1 为版本匹配通过）。
- **前台保活与状态同步**：支持响应手机端 `MD_FOREGROUND` 并建立 2s 周期性前台保活信令（`VEHICLE_FOREGROUND` / `GO_TO_FOREGROUND`），避免车载模式意外切至后台。
- **视频流心跳处理**：视频通道仅为手机单向推流，对手机下发的 12 字节 `VIDEO_HEARTBEAT` 视频心跳包自动跳过，不再反向盲写以避免 TCP 缓冲区积压。

---

### 3. 车机端画面解码与触摸交互彻底打通

- **触摸事件 Protobuf 序列化结构对齐**：
  - 手机端 `CarlifeTouchManager` 期望解析 `CarlifeTouchSinglePoint` Protobuf 报文（Tag 1 `x`, Tag 2 `y`），彻底修复因小端裸字节流导致手机端解析 `InvalidProtocolBufferException` 报错的问题。
- **H.264 硬件解码流水线优化**：
  - 自动识别首个 I 帧内嵌的 SPS / PPS 参数集并初始化硬件解码器；
  - 视频流分片器自动补齐 Annex-B `0x00000001` 起始码，解决硬件解码器报错黑屏问题。
- **触摸交互与坐标缩放**：
  - 将车机屏幕触摸精确按 SurfaceView 实际视频画面像素换算为手机端帧坐标（支持按下、移动、抬起）；
  - 控制指令（Touch / HardKey）通过后台独立单线程池异步写入，根治 Android `NetworkOnMainThreadException` 异常。
- **UI 布局稳定性**：
  - 修复全屏触摸触发条 `touchStrip` 布局重入 bug，避免引发无限 `requestLayout` 循环，确保界面流畅不掉帧。

---

### 4. 双模拟器环境实测验证

本次更新在 Android 模拟器双机环境（宿主模拟器运行正版百度 CarLife App，车机端运行 DiPlay）中完成端到端联调实测：
- 画面实时流畅解码呈现；
- 车机点击与滑动事件毫秒级同步回传手机端。

---

### 5. 构建与版本信息

| 项 | 值 |
| --- | --- |
| Release 标题 | `DiPlay v0.3.19-pre3 — 百度 CarLife 协议修复、Android 4.2+ 兼容与双端实测闭环` |
| 文件名 | `DiPlay-v0.3.19-pre3-hudtest-debug.apk` |
| 包名 | `com.shihab.diplay.hudtest`（**可与正式版共存**） |
| 应用名 | DiPlay HUD Test |
| versionName / Code | `0.3.19-hud-test` / 141 |
| minSdk / targetSdk | 17 / 37 |
| 大小 | 35,071,173 字节 |
| SHA-256 | `16cd0efce3f68862014b20f4257f97f708edab57d08dc244e34e62ea960c127e` |
| 签名 | Android Debug 证书 |

---

## 建议测试重点

1. **CarLife 协议握手与投屏**：
   - 车机打开【设置】→【连接】→「打开 百度 CarLife」；
   - 手机端打开正版「百度 CarLife」App，开启 USB 调试连接车机；
   - 确认版本匹配顺利完成，车机端流畅显示投屏画面（1280×720 / 800×480）。
2. **触摸与按键控制**：
   - 在车机 SurfaceView 上滑动与点击地图、音乐、导航等控件，确认手机端实时响应；
   - 测试车机返回键与底栏退出胶囊按钮。
3. **Android Auto 桌面与 CarPlay 链路回归**：
   - 确认原有「打开 Android Auto 桌面」（TCP 5277）入口与 CarPlay 有线/无线互联功能正常。
