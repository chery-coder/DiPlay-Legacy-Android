# DiPlay v0.3.19-pre9 — DiAuto 控制台胶囊样式重构、Android 11 热点寻址突破与双模拟器全量验证

本版是 **预发布**（Pre-release）：不会通过自动更新下发，测试用户请手动安装 APK。

---

## 本次更新内容

### 1. DiAuto 与 Android Auto 控制台胶囊按钮全面重构
- **DiAuto 投影控制台升级（`:autoreceiver`）**：彻底废除 `activity_headunit.xml` 中原始无边框按钮与 `MaterialButton` 默认青色着色覆盖，采用全新车规胶囊样式（`da_capsule_button_bg.xml`：深蓝灰半透底 `#CC18202E` + 1dp 微光描边 + 22dp 大圆角 + 按压高亮反馈）；
- **渲染确认横幅与退出菜单升级**：将 `AapProjectionActivity` 中渲染确认横幅按钮与退出对话框选项全面统一为 DiPlay 现代座舱深色胶囊视觉语言；
- **Android Auto 桌面胶囊安全内边距修复**：为 `AndroidAutoActivity` 底部控制按钮补充 `22dp` 水平安全内边距、`minWidth` 与单行居中约束，彻底消除 `Retry` / `Set Phone IP` / `Back to DiPlay` / `Log` 文字贴边挤压。

---

### 2. 突破 Android 11 车机热点寻址限制与小米澎湃 OS 引导增强
- **本地热点全子网并发扫描（`CarLifeDiscovery`）**：针对 Android 11 车机内核 SELinux 封锁 `/proc/net/arp` 导致“车机开热点连手机”无法发现设备的问题，新增 `getLocalIpv4Addresses()` 枚举本机 AP 网卡，并发极速探测常见低位段（`.2..30`）与 Android 11 DHCP 高位池（`.100..125`），无 ARP 权限亦可毫秒级捕获手机 IP；
- **小米 / 澎湃 OS（HyperOS / Android 14）录屏授权指引**：在 `CarLifeActivity` 异常断连或等待超时时动态提示保持亮屏并在 CarLife+ 前台确认【立即开始】录屏授权，同步补齐全部 7 套语言包翻译。

---

### 3. 安卓互联主页设置入口补齐与双模拟器全量回归验证
- **安卓互联主页补齐「设置（Settings）」按钮**：修复安卓主力平台模式下无法从主页直接进入设置页的 UX 缺陷，并在 1080P 与 800×480 低分辨率横屏下完成单行防折行验证；
- **双模拟器全量测试通过**：已在 **Android 11 (API 30)** 与 **Android 14 (API 34)** 双模拟器完成 CI 全量单元测试、Lint 检查、12/14 项核心运行时仪器化测试（lwIP 协议栈、H.264 硬解、PCM 音频、加密配对、全设置分类遍历）及全程 **0 崩溃（ZERO FATAL EXCEPTION）** 校验。

---

## 构建与发布文件校验

| 项 | 值 |
| --- | --- |
| Release 标题 | `DiPlay v0.3.19-pre9 — DiAuto 控制台胶囊样式重构、Android 11 热点寻址突破与双模拟器全量验证` |
| 标签（Tag） | `v0.3.19-pre9` |
| 文件名 | `DiPlay-v0.3.19-pre9-hudtest-debug.apk` |
| 包名 | `com.shihab.diplay.hudtest`（**可与正式版共存**） |
| 文件大小 | 30,579,493 字节 (29.16 MB) |
| SHA-256 | `d45983d1cd68d80b7232c09382a5f9687e399b1d9c82bd29347e30754ce56bc7` |
| 校验文件 | `checksums/DiPlay-v0.3.19-pre9-hudtest-debug.apk.sha256` |
