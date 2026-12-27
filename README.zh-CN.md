<div align="center">
  <img src="site/assets/icon.png" width="72" height="72" alt="DiPlay icon" />
  <h1>DiPlay Legacy Android</h1>
  <p>
    <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/releases/latest"><img src="https://img.shields.io/github/v/release/chery-coder/DiPlay-Legacy-Android?label=release" alt="Latest release" /></a>
    <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/releases"><img src="https://img.shields.io/github/downloads/chery-coder/DiPlay-Legacy-Android/total" alt="Downloads" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue" alt="License: GPL-3.0" /></a>
  </p>
  <p>
    <!-- readme-languages-start -->
    <a href="README.md">English</a> · <strong>简体中文</strong>
    <!-- readme-languages-end -->
  </p>
  <p>
    <a href="https://chery-coder.github.io/DiPlay-Legacy-Android/zh-Hans/">官网与下载</a> ·
    <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/releases">GitHub Releases</a> ·
    <a href="https://gitee.com/JingRuirui/DiPlay-Legacy-Android/releases">Gitee Releases</a> ·
    <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/issues/new/choose">提交问题</a> ·
    <a href="https://t.me/+FQCcR9w17mJkM2Q0">Telegram 交流群</a>
  </p>
</div>

> 本项目基于开源项目 [shihabal3amri/DiPlay](https://github.com/shihabal3amri/DiPlay) 面向老旧车机与后装定制系统进行深度兼容与底层重构。
>
> **关于与上游原版的定位差异**：
> - 上游原项目在近期版本要求 **Android 7.0+ (API 24)**，主要面向现代 64 位比亚迪车机平台。
> - 本项目将安装门槛下探至 **Android 4.2+ (API 17)**，重点攻克 **Android 4.4 KitKat (API 19) 至 Android 6.0** 极老车机、32 位老旧车载芯片（`armeabi-v7a`、`x86`、全志 T3、联发科 MT3561 / AC8227L、瑞芯微、展讯等）、Linux `usbfs` 底层驱动抢占脱钩、外置 USB 蓝牙适配器用户态 HCI 驱动，以及东风日产航盛（HSAE）等专有蓝牙协议栈兼容。
>
> 上游原项目地址：https://github.com/shihabal3amri/DiPlay

**为老旧 Android 车机及兼容比亚迪车型提供有线（USB）与无线 CarPlay，并集成 Android Auto、ICCOA CarLink、华为 HiCar 与百度 CarLife+ 多协议手机互联。** 独立应用包名：`com.shihab.diplay`。

**验证边界——最低可安装版本不等于全机型真机连接保证**：针对全志 T3 / Android 4.4 等老平台的适配基于 API 级兼容兜底、单元/模拟器专项校验以及社区实车日志持续修复；内置实验性附件身份在本地签名成功，也不代表所有 iPhone 或未来 iOS 版本必然接受。专项验证详情见 [T3 Android 4.4 验证记录](docs/T3-ANDROID44-VALIDATION.md) 与 [硬件验证记录](docs/VALIDATION.md)。

![DiPlay 主界面](site/assets/home.png)

---

<!-- release-version-start -->
## 当前版本 — v0.4.24

- **安装包**：`DiPlay-v0.4.24-legacy-release.apk`（四架构通用正式签名包 + `.sha256` 校验文件）
- **下载与说明**：[GitHub Release v0.4.24](https://github.com/chery-coder/DiPlay-Legacy-Android/releases/tag/v0.4.24) · [Gitee Release v0.4.24](https://gitee.com/JingRuirui/DiPlay-Legacy-Android/releases/tag/v0.4.24) · [v0.4.24 发布说明](docs/RELEASE-NOTES-0.4.24.md) · [完整更新日志](CHANGELOG.md)
<!-- release-version-end -->

请将应用安装在**车机端**，而非手机端。日常使用无需越狱、无需购买外置 CarPlay 盒子、无需 Mac、无需注册账号或配置远程认证服务器。核心 CarPlay 与安卓互联无需开启 ADB；可选的比亚迪仪表盘地图、电量、轮速及驻车视频联动功能在支持的固件上需要 ADB 授权。

- **广泛的系统与芯片覆盖**：支持 Android 4.2+ (API 17) 安装运行，兼顾 Android 4.4–6.0 老旧车机与 Android 7.0–16 新老系统，单包原生覆盖 `arm64-v8a`、`armeabi-v7a`、`x86_64`、`x86` 四大架构。
- **灵活的有线与无线连接**：支持 USB 有线 CarPlay、车机自带热点（支持 Android 4.2–16 免 ADB 自动开热点）、Wi-Fi Direct（含 [Android 9 传统 Wi-Fi Direct 路径](docs/ANDROID9_WIFI_DIRECT.md)）、[已有 Wi-Fi / 同一局域网](docs/EXISTING_WIFI.md)，以及面向框架无法开热点已 Root 车机的实验性 `hostapd` 模式。
- **音频、显示与离线校时加固**：提供四路独立音量与导航压低比例滑块（媒体、导航、通话/Siri、压低衰减）、`100 ms` 无线低延迟音频缓冲、Android 4.2 LPCM 直通与软解回退、定时或跟随高德地图车机版 / CarPlay 的日夜主题联动（支持 iAP2 `DeviceTimeUpdate` `0x4E0B` 手机授时与 GPS/NTP 离线校时兜底），以及老车机倒车退回后的解码器冷启动黑屏自愈。
- **本地隐私优先的诊断导出**：诊断报告仅在本地生成保存（自动同步写入 `/mnt/sdcard/DiPlay/` 及外接 U 盘/SD 卡），绝不后台自动上传。

本项目**并非 Apple、Google 或华为官方认证产品**。正式版安装包在发版构建时注入了本地实验性运行时认证材料（不在公开 Git 源码树中提交），无法保证在未来系统升级或所有定制车机固件上永久有效；Android Auto 功能由合并入本项目的开源 DiAuto / Open Headunit 接收器提供。

---

## 核心改进与特性

相比主要面向 Android 7.0+ 及现代 64 位平台的上游原版，本项目针对老车机进行了全方位底层加固与重构：

### 1. 深度适配低版本 Android 系统 (Android 4.2 ~ Android 7.0)
- **系统门槛下探至 Android 4.2 (API 17) / Android 4.4 (API 19)**：
  - 修复 Android 7.0 以下因 `Configuration.locales` 引发的 `NoSuchFieldError` 启动闪退。
  - 修复 Android 6.0 以下因调用 `Context.getSystemService(Class)` 引发的 `NoSuchMethodError` 闪退。
  - 修复 Android 5.0 以下 `Theme.Material` 主题缺失导致的膨胀异常，平滑回退 Holo 主题，并统一修复 API 17–37 浅色/深色弹窗输入框文字可读性与横屏双栏排版。
  - 修复无 `BluetoothLeScanner` 低版本系统的蓝牙扫描，支持手动输入蓝牙 MAC 地址配对连接。
  - 修复非比亚迪 AOSP 老车机音频通道（默认 stream 14 异常时自适应降级为标准 `STREAM_MUSIC`），补齐 `AudioTrack.getAudioAttributes()` 异常防护及 Android 4.2 LPCM / 软解回退。

### 2. 双重签名机制 (v1 JAR + v2 APK Signature)
- 仅含 v2 签名的现代安装包在 Android 4.4–6.0 老车机上会直接报错“解析程序包时出现问题”。
- 本项目所有正式版均采用固定发布证书（自 `v0.2.21` 起保持一致）同时写入 **v1 与 v2 双签名**，既兼容低版本系统安装校验，又支持后续正式版直接覆盖升级。

### 3. 全架构 CPU 原生支持（含 32 位老车机芯片）
- 单安装包原生编译并内置 `armeabi-v7a`（32 位 ARM）、`x86`（32 位 Intel）、`arm64-v8a`、`x86_64` 四种架构 `.so` 库，同时兼顾 4 KiB 老内核页对齐与 16 KiB 新内核页对齐要求。

### 4. 内置离线认证与音视频链路增强
- 正式版安装包内置离线认证材料，无需搭建外部认证服务器或外接认证芯片。
- 支持四路独立音量滑块与导航播报压低比例实时调节、`100 ms` 低延迟无线音频抗抖动同步，以及老车机倒车画面切回后的解码器冷启动与 `SurfaceView` 恢复。

### 5. USB 底层连接优化与驱动冲突脱钩 (`usbfs`)
- **自动内核驱动脱钩（解决 `iPhone USB configuration is busy` / errno 16）**：C 语言底层在切换 iPhone Configuration 6 遇到 `EBUSY` 时，自动探测并执行 `USBDEVFS_DISCONNECT` 卸载抢占接口的内核驱动并重试。
- **全志 T3 等芯片专属单 `fd` 共享**：USBMUX 与 NCM 数据通道复用同一已授权设备文件描述符，避免二次 `openDevice` 触发内核 `ENOENT` / `EBUSY`。

### 6. 外置 USB 蓝牙用户态 HCI 驱动与车企私有蓝牙栈适配
- **外置 USB 蓝牙棒即插即用**：内置用户态 USB HCI 蓝牙协议栈，支持在自带蓝牙被阉割（如 IVT / BlueSoleil 无法建立标准 RFCOMM/iAP2 通道）的老车机上直接插入 CSR8510、瑞昱 Realtek、炬芯 ATS2851（绿联 CM591）等免驱 USB 蓝牙适配器完成无线 CarPlay 引导。
- **东风日产航盛（HSAE P170/P660）混合蓝牙栈**：运行时动态探测并绑定日产逍客、轩逸、奇骏、天籁等车型的航盛私有 AIDL 服务（`com.hsae.bluetoothservice` 与 `com.anwsdk.service`），在非日产机型上 100% 无感回退标准 Android 蓝牙，并修复 Linux 4.9 内核热点 IPv6 路由黑洞导致的无线握手卡死。

### 7. 全品牌多协议手机互联与原车融合
- 首次启动向导或「设置 → 连接」中可随时切换主力手机平台：
  - **Apple CarPlay**：支持 USB 有线及多种无线连接模式（车机热点、Wi-Fi Direct、同一局域网 Wi-Fi）。
  - **安卓手机互联**：集成开源 **Android Auto** 接收器（`:autoreceiver`）、**ICCOA CarLink**、**华为 HiCar**（OpenHC 协议栈）、无线 **百度 CarLife+**，以及免安装浏览器同机/局域网投屏。
- **原车联动**：支持已验证固件上的比亚迪 HUD 抬头显示转向箭头、距离与路名（详见 [比亚迪导航说明](docs/BYD_NAVIGATION.md)）、方向盘按键映射，以及在车机断网开机时间重置（如 `2010-01-01 08:00`）场景下依靠 iAP2 手机时间同步实现的日夜主题精准跟随。

---

## 安装与升级重要说明

> [!IMPORTANT]
> **首次切换至本项目版本前，请先卸载其他来源的旧版 DiPlay！**
>
> 根据 Android 系统签名校验机制，不同构建来源的 APK 签名证书互不兼容：
> 1. 上游原版、第三方修改版、Debug 测试包与本项目的 **Release 正式签名密钥不同**。
> 2. 若车机已安装其他签名来源的 DiPlay，直接覆盖安装会提示 **“签名冲突 / 应用未安装 / 与已安装应用签名不一致”**。
> 3. **解决方法**：首次切换时请在车机【应用管理】中**完全卸载旧版 DiPlay**，再安装本项目最新 Release 安装包；此后升级本项目发布的任何后续正式版均可直接覆盖安装并保留设置。

> [!TIP]
> **车机真实 Android 版本检测（排查“解析程序包出现问题”）**：
> 许多后装/改装车机在系统设置中显示的“Android 10 / 11 / 12”属于商家虚标（真实底层常为 Android 4.4、5.1 或 6.0 魔改系统）。
> 若遇到安装失败，可使用 [@493330227-wq](https://github.com/493330227-wq) 提供的检测工具查看车机真实 Android 版本与 API Level：
> 👉 **[headunit-version-inspector（车机真实版本检测工具）](https://github.com/493330227-wq/headunit-version-inspector)**

### 通用单安装包说明
每个版本仅发布**一个四架构通用安装包**，同时内置 `arm64-v8a`、`armeabi-v7a`、`x86_64`、`x86` 原生库，安装时 Android 系统会自动提取与车机 CPU 匹配的架构——全志 T3、AC8227L、展讯、联发科等 32 位老车机以及 Intel x86 车机均直接安装该通用包即可，无需按芯片挑版本。除非后续个别设备出现通用包无法兼顾的限制，否则暂不拆分单架构包。

---

## 连接使用与排查建议

### 有线 (USB) 连接
1. **优先关闭原车自带互联守护进程**：
   - 许多车机出厂预装了 **亿连（EasyConn）**、**CarLife**、**Zlink** 等后台常驻服务，开机会抢先独占 iPhone 的 USB 接口。
   - 使用有线 CarPlay 前，建议前往车机【设置】→【应用管理】，将原厂“亿连 / CarLife / Zlink”点击**【强行停止】**（或关闭其开机自启与默认 USB 关联）。
2. **标准连接步骤**：
   - 先拔下手机数据线；
   - 打开 DiPlay 进入等待连接界面；
   - 将手机插入车机的 **USB 数据/OTG 接口**（注意区分仅支持充电的供电口）；
   - iPhone 弹出“要信任此电脑吗？”时点击**【信任】**，并在车机弹窗中允许 USB 访问权限。

### 无线连接
- 支持 **车机热点（Car Hotspot）**、**Wi-Fi Direct** 与 **已有 Wi-Fi / 同一局域网（Same LAN）**（以及「设置 → 高级」中的实验性 Root `hostapd` 模式）。
- 在不支持 BLE 蓝牙广播扫描的老车机上，可在设置中手动填入车机蓝牙 MAC 地址，或直接插入兼容的外置 USB 蓝牙适配器完成无线握手。

---

## 文档导航与多语言支持

- [安装与连接指南](docs/INSTALL.md)
- [兼容性与常见问题排查](docs/COMPATIBILITY.md)
- [已有 Wi-Fi / 同一局域网配置](docs/EXISTING_WIFI.md)
- [无线流畅度调优指南](docs/SMOOTH_WIRELESS.md)
- [Android 9 Wi-Fi Direct 说明](docs/ANDROID9_WIFI_DIRECT.md)
- [比亚迪 HUD 与仪表导航联动](docs/BYD_NAVIGATION.md)
- [全志 T3 / Android 4.4 专项验证记录](docs/T3-ANDROID44-VALIDATION.md)
- [安卓互联模式设计](docs/ANDROID_MODE.md) · [DiAuto 合并说明](docs/AA_MERGE_M0.md) · [手机互联协议对照说明](docs/PHONE_LINK_PROTOCOLS.md)
- [实车与模拟器验证汇总](docs/VALIDATION.md)
- [隐私说明与诊断报告规范](docs/PRIVACY.md)
- [从源码构建](docs/BUILD.md) —— 主程序请选择 `mobile` 模块（`maphost` 与 `home` 为示例工程）
- [完整版本更新日志](CHANGELOG.md)
- [开源致谢与第三方许可证](docs/THIRD_PARTY_NOTICES.md)

### 多语言支持
- **仓库 README 文档语言**：[English](README.md) · [简体中文](README.zh-CN.md)
- **应用界面与官方下载站支持语言（7 种语言）**：
  [English](https://chery-coder.github.io/DiPlay-Legacy-Android/) ·
  [简体中文](https://chery-coder.github.io/DiPlay-Legacy-Android/zh-Hans/) ·
  [繁體中文（台灣）](https://chery-coder.github.io/DiPlay-Legacy-Android/zh-Hant/) ·
  [العربية](https://chery-coder.github.io/DiPlay-Legacy-Android/ar/) ·
  [Русский](https://chery-coder.github.io/DiPlay-Legacy-Android/ru/) ·
  [Українська](https://chery-coder.github.io/DiPlay-Legacy-Android/uk/) ·
  [Español](https://chery-coder.github.io/DiPlay-Legacy-Android/es/)

繁体中文采用台湾常用术语，同时自动识别香港、澳门及显式 `Hant` 语言环境。可在 DiPlay「设置」内自由切换界面语言；在 Android 13+ 系统上与系统级单应用语言设置保持自动同步。

---

## 问题反馈与社区交流

- **Telegram 交流群**：欢迎加入 [Telegram 群](https://t.me/+FQCcR9w17mJkM2Q0) 交流车机适配经验与排查问题。
- **Issues 问题反馈**：遇到连接、音视频或兼容性问题，欢迎在 [GitHub Issues](https://github.com/chery-coder/DiPlay-Legacy-Android/issues) 或 [Gitee Issues](https://gitee.com/JingRuirui/DiPlay-Legacy-Android/issues) 提交反馈。
- **附带诊断报告**：请先在**当前最新正式版**上复现问题，再依次打开 DiPlay【设置】→【诊断】→【保存诊断报告】（报告会自动同步导出至 `/mnt/sdcard/DiPlay/` 及外接 U 盘/SD 卡；Android 10+ 亦会保存在 `Downloads/DiPlay`）。发帖前请检查 `.txt` 报告并隐去个人热点密码，同时注明车机芯片平台、真实 Android 版本、手机型号与系统版本、连接方式以及故障发生时间点。
- **欢迎提交 PR**：老车机硬件平台繁多、固件差异巨大，非常欢迎有经验的开发者提交 Pull Request 共同完善兼容支持！
- ⭐ **Star 支持**：如果本项目让你的老车机重获新生，欢迎顺手点亮一颗 **Star** 支持我们！

---

## 开源协议与鸣谢

- 本项目基于 [xcertplay](https://github.com/shilapi/xcertplay) 与 [shihabal3amri/DiPlay](https://github.com/shihabal3amri/DiPlay) 开发，主工程遵循 [GNU GPL v3.0](LICENSE) 开源协议。
- 首页/设置交互界面及合并的 `:autoreceiver` Android Auto 接收器模块衍生自 [DiAuto](https://github.com/shihabal3amri/DiAuto) / Open Headunit，遵循 [GNU AGPL v3.0](docs/licenses/DiAuto-AGPL-3.0.txt) 协议；完整版权声明与第三方依赖许可证位于 [docs/THIRD_PARTY_NOTICES.md](docs/THIRD_PARTY_NOTICES.md)，分发修改版本时请完整保留相关声明。
- 本仓库公开提供与每次正式版对应的完整源码，唯一例外是发版构建时本地注入的实验性运行时认证材料不包含在公开源码树中，因此仅凭公开源码编译的构建不包含离线附件认证能力（详见 [docs/BUILD.md](docs/BUILD.md) 与 [docs/RELEASE_SIGNING.md](docs/RELEASE_SIGNING.md)）。
- CarPlay 为 Apple Inc. 注册商标，Android Auto 为 Google LLC 商标，HiCar 为华为技术有限公司商标，CarLife 为百度公司商标；本项目为独立开源技术研究与车载兼容性工程，与 Apple、Google、华为、百度及比亚迪无任何隶属、合作或官方背书关系。
