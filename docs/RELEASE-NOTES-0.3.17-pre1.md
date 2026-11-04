# DiPlay v0.3.17-pre1 — 安卓模式收敛为 DiAuto 唯一实现（预发布）

本版是**预发布**：不会通过自动更新下发（见文末「预发布说明」）。测试用户请手动安装 APK。

## 本次更新内容

### 1. 安卓模式从四种实现收敛为一种

- **删除 CarLife、自研 AAP 栈、ADB 投屏与旧 `aa` 兜底**（共 87 个文件、约 1.2 万行），安卓模式只剩合并进来的 DiAuto 接收器。`shared/.../mirroring/` 保留给 CarPlay 与安卓择路；`shared/adb` 的 `AdbKeys` / `LocalAdb` / `AdbPacket` 因车控、热点、方向盘、诊断仍在用而保留。
- **协议表从 5 项收缩到 4 项**，且 `PhoneLinkProtocol` 拆成 `available` / `wired` / `exposed` 三个独立判断——某个协议不会再出现「界面上列着、代码已经没了」的情况。
- 被删实现的规格降级为设计记录，留在 [phone link protocols](PHONE_LINK_PROTOCOLS.md) 与 [zero-install mirroring](ZERO_INSTALL_MIRRORING.md)。

### 2. 自动更新的新版提示不再遮挡设置页

自动检查发现新版时，只在 About 卡片里显示一行 `v0.3.16 is available · Tap to view`；只有手动检查、或主动点这一行才弹对话框。之前冷启动有网时会用模态框盖住用户刚打开的设置页。

### 3. 接收器界面跟随 DiPlay 的语言设置

Android 13 以下，DiPlay 的语言存在 `diplay/app_language`，而接收器原先读 DiAuto 自己的 `settings/app-language`，两套键互不相通——设置页是中文、投影界面却是系统语言。现在优先读 DiPlay 的选择，并把 `zh` 显式映射到 `zh-CN`，否则 `Locale("zh")` 不会稳定落到 `values-zh-rCN`。

### 4. 实验性开关移入 Advanced

安卓模式开关与状态行从连接流程挪到 **Advanced → Advanced connection**。开关关闭时，接收器的任何组件都不初始化。

### 5. 投影界面不再无限转圈

- 没有手机连接时，投影界面在 **12 秒**后把「Android Auto 启动中…」换成「未检测到手机连接」，并列出该检查的项（USB 线、AARE 是否安装并信任、安卓模式是否打开）。
- 「返回」按钮**从进入界面起就常驻**——API 19 沉浸式全屏下第一次 BACK 会被系统吃掉，之前没有可见出口。
- 真正的首帧到达时，超时被取消、按钮隐藏，回到原来的行为。

### 6. 其它修复

- 关闭安卓模式时的崩溃：接收器的通知渠道由上游 `Application` 创建，而安卓模式默认关闭导致该分支不执行，`startForeground` 直接抛异常。现在启动前自行确保通知渠道存在。
- #373：阶段与倒车门槛的年龄改用单调时钟计算，避免系统时间跳变时的误判。

## 已知限制

- **视频首帧未在模拟器闭环**。AARE（手机侧 AA 实现）在模拟器上会完成全部 AAP 协商、开视频通道、拿到 video focus、建 H.264 编码器与 `AARE car` 虚拟屏，但它的车内 UI 图层可见区域为空、不产生合成帧，因此一个编码字节都没发出；用官方参考 headunit 交叉验证同样收到 0 字节。与车机实现、车机 API 级别无关，属模拟器环境限制。真机 USB AOA 端到端仍需验证。详见 [M5 模拟器验证记录](AA_M5_EMULATOR_VALIDATION.md)。
- 安卓模式下，官方 Google Android Auto 客户端连不上（它只信任 Google 签发的车机证书），手机端需装 AARE 并首次点一次 Trust；纯血鸿蒙 NEXT 不支持 APK，走不了这条路。

## 验证与测试建议

- **版本标识**：`versionName 0.3.17-hud-test` / `versionCode 137`，最低支持 Android 4.2（API 17）。
- **测试重点**：
  1. API 19 / API 21 车机上打开 Advanced → Advanced connection 的安卓模式开关，确认状态行文案是中文且与 DiPlay 语言一致；
  2. 插上装了 AARE 的手机，确认投影界面进入后「返回」按钮可见、12 秒内无连接会切换成提示文案；
  3. 关闭安卓模式，确认不再崩溃、通知消失；
  4. 冷启动时有网，确认设置页不会再被更新对话框盖住（About 卡片内出现一行提示即可）。

## 本包说明（debug 签名测试包）

本次构建 **没有使用正式 release 证书**——`release-signing.jks` 的口令不在本机，按 `docs/RELEASE_SIGNING.md`
的口令要求不能凭空生成兼容签名，因此先用 debug 签名出测试包：

| 项 | 值 |
| --- | --- |
| 文件名 | `DiPlay-v0.3.17-pre1-hudtest-debug.apk` |
| 包名 | `com.shihab.diplay.hudtest`（debug 变体，**可与正式版共存**） |
| 应用名 | DiPlay HUD Test |
| 签名 | Android Debug 证书，SHA-256 `68b4917216c743bdf46c81c32e24349ec6eb1ac0572cda95ba4bb75ee203ef84` |
| 大小 | 30,229,031 字节 |
| SHA-256 | `5e19e3bb67944acab4d19d318f8ef491f358a01a4322b558748e9eba9a6b5eb7` |

**限制**：debug 签名与正式版证书不同，**不能覆盖升级正式版 DiPlay**；测试时请把它当独立应用安装。
验证通过后，需要在有 `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD`
的环境里重新跑 `:mobile:verifyReleaseSigningIdentity` + `:mobile:assembleStandaloneRelease`，
出正式签名的预发布包再分发给测试用户。

## 预发布说明

按 [自动更新文档](AUTO_UPDATE.md#testing-a-build-before-everyone-gets-it--先给测试用户的预发布)：

- GitHub Release 必须标记为 **pre-release**；
- tag 必须带后缀（`v0.3.17-pre1`），因为 Atom 订阅兜底路径看不到 pre-release 标记，只拒绝带后缀的 tag；
- 测试用户手动安装 APK；验证通过后再以正式 `v0.3.17` 标签发布稳定版。
