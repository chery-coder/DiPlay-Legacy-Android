# DiPlay v0.3.19-pre2 — 百度 CarLife 界面闭环与国产手机互联落地（预发布）

本版是 **预发布**（Pre-release）：不会通过自动更新下发，测试用户请手动安装 APK。

---

## 本次更新内容

### 1. 落地 `CarLifeActivity`，完成百度 CarLife 协议端到端闭环

在上一版 `v0.3.19-pre1` 中，CarLife 虽然恢复了六通道协议层与 25 例单测，但仍缺少界面层，处于 `wired && !exposed` 状态。
本次更新彻底补齐了画面层与交互层：

- **全新 `CarLifeActivity`**：
  - 基于全屏 `SurfaceView` 实现，具备自适应 Letterbox 居中等比缩放布局；
  - 接入 `CarLifeAdbSession`：建立 ADB 隧道，握手协商视频分辨率（800×480 / 1280×720 @ 30fps）；
  - 视频解码：复用成熟的 Annex-B H.264 硬件解码流水线，将 NAL 裸流实时解码上屏；
  - 触摸映射：将车机屏幕触摸落点按视频实际帧坐标转换后注回手机（支持按下、移动、抬起）；
  - 按键与返回：支持硬按键（返回键、Home 键）回传，并提供车载风格的退出胶囊底栏与等待连接面板。
- **ADB 传输层闭环**：
  - 恢复 `UsbAdbTransport` 与 `TcpAdbTransport`，支持有线 USB 批量端点与 TCP 网络两种模式。
- **设置页与协议表就绪**：
  - 【设置】→【连接】新增「打开 百度 CarLife」桌面快捷入口；
  - `PhoneLinkProtocol.CARLIFE` 状态由 `wired && !exposed` 正式升级为 `exposed = true`，承诺给车主可用的互联通道；
  - 补全 7 国语言资源（英语、中文简体、中文繁体、阿拉伯语、西班牙语、俄语、乌克兰语）。

---

### 2. 完善国产手机 vs 外版手机多轨接入架构方案

在 `docs/ANDROID_AUTO_PLAN.md` 中，建立了完整的国内外双轨互联技术方案：

- **外版手机（含 GMS）**：以标准 Android Auto（AAP）为主线。针对官方客户端证书强校验问题，提供免证书门槛的开源 AARE APK 方案，或通过连点版本号开启开发者模式下的「车机服务器」（监听 TCP 5277）；
- **国产主流手机（无 GMS / 小米 HyperOS / OPPO ColorOS / vivo OriginOS / 荣耀 MagicOS / 华为 HarmonyOS 4.x）**：
  - **首选路线**：安装开源 AARE APK，体验完整的原生车载卡片大屏交互；
  - **普适路线**：手机端直接从各官方应用商店下载「百度 CarLife」App，插线即可快速投屏互联，无需复杂的系统权限配置。

---

### 3. 构建与签名

本次测试包采用 debug 签名（可与正式版共存，用于真机与车机实测）：

| 项 | 值 |
| --- | --- |
| 文件名 | `DiPlay-v0.3.19-pre2-hudtest-debug.apk` |
| 包名 | `com.shihab.diplay.hudtest`（**可与正式版共存**） |
| 应用名 | DiPlay HUD Test |
| versionName / Code | `0.3.19-hud-test` / 140 |
| minSdk / targetSdk | 17 / 37 |
| 大小 | 30,458,747 字节 |
| SHA-256 | `20ab0b0521223c9ae85cf63e6cee8fa1be98d41df18ad43cce31e9c15b322db6` |
| 签名 | Android Debug 证书 |

---

## 建议测试重点

1. **CarLife 界面启动与连接**：
   - 在【设置】→【连接】中点击「打开 百度 CarLife」，确认能顺利进入连接等待页面，文案显示正常；
   - 国产安卓手机打开「百度 CarLife」App，开启 USB 调试连接车机，确认握手成功并显示投屏画面；
   - 测试地图拖动、图标点按及底栏退出按钮。
2. **Android Auto 桌面与 DiAuto 接收器**：
   - 验证原有「打开 Android Auto 桌面」（TCP 5277）入口与 USB AOA 自动接入功能不受影响。
3. **CarPlay 原有链路回归**：
   - 插入 iPhone，验证 CarPlay 有线与无线功能正常。
