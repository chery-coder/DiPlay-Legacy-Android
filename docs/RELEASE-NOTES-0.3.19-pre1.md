# DiPlay v0.3.19-pre1 — 取回 CarLife 与自研 AAP 栈（预发布）

本版是**预发布**：不会通过自动更新下发（见文末「预发布说明」）。测试用户请手动安装 APK。

## 本次更新内容

### 1. CarLife 与自研 AAP 栈回到仓库

2026-11-04 的 `ca16bb5` 曾把安卓侧收敛成 DiAuto 一套，CarLife、自研 AAP、ADB 投屏与旧 `aa` 一起删掉。
这一版按需要取回其中两条（78 个文件、+12,037 行，提交 `60ab9d2`）：

- **CarLife**：`shared/.../carlife/` 四个文件（六通道端口表、两种帧头、手写 protobuf、触摸载荷）+
  `common/.../carlife/CarLifeAdbSession.kt`（会话：开通道、版本握手、拉视频 NAL、发触摸）+ 25 例单测。
  它**仍然没有界面入口**，`PhoneLinkProtocol.CARLIFE` 保持 `wired && !exposed`，`wiredButHidden()`
  单独列它——表里不会承诺一个点不动的按钮。
- **自研 AAP 栈**：`shared/.../aap/` 全部 18 个文件（帧层、消息 ID、服务发现、双向 TLS、AOA、蓝牙 WPP、
  车机证书）+ common 侧 `AapProjectionController` / `AapVideoDecoder` / `AapAudioPlayer` /
  `AapMicrophone` / `AapIdentityStore` / `AapDiagnostics` / `AndroidAutoActivity` + `:aapphone`
  发送端样例 + 63 例单测。它与 DiAuto 是同一协议的两套实现，互不替代。
- 为 CarLife 取回 `shared/.../adb` 的传输层（`AdbSession` / `AdbTransport` / `AnnexB` / `AdbCommands`）。
  **ADB 投屏的界面层与旧 `aa` TCP 协议栈保持删除**。

### 2. 新增手动入口「打开 Android Auto 桌面」

【设置】→【连接】→「打开 Android Auto 桌面」启动自研 AAP 栈，监听
`adb forward tcp:5277 localabstract:aare_hu`。插线后自动接管安卓手机的仍然是 DiAuto（USB AOA），
两者走不同传输，不会抢同一个 USB 设备。

**不要同时开**：DiAuto 的无线连接与自测模式也访问 `127.0.0.1:5277`，同时开会有一方绑定失败。

### 3. 带上 main 的 v0.3.18 内容

分支已合并 main（`7c611d7`），因此本包也包含 v0.3.18 的三条 IKTCRS 修复：

- 断开时结算稳定会话的重试预算，避免锁存的恢复死锁；
- 连续 15 秒没有收到音频包时打一条 starved 事件，便于快速定位静音；
- USB 争用取件：claim 失败与权限窗口的计时埋点。

### 4. 验证

| 门禁 | 结果 |
| --- | --- |
| `:shared:testDebugUnitTest` | 通过（CarLife 25 / 自研 AAP 63 / 协议表 7） |
| `:common:testDebugUnitTest` | 通过 |
| `:mobile:assembleDebug` | 通过 |
| `:mobile:lintDebug` | 通过 |
| `:aapphone:assembleDebug` | 通过 |

> 过程中 `RemoteMfiAuthenticationClientTest` 出现一次 `Read timed out`（并发跑 6 个夹具时偶发），
> 单独重跑与全量重跑均通过，且这次合并没有改动 `mfi` 目录，判定为环境抖动而非回归。

## 已知限制

- **CarLife 还跑不起来**：缺 `CarLifeActivity`（SurfaceView + letterbox + 触摸归一化）与
  `AnnexBDecoder`（`MediaCodec` 解码，随 ADB 投屏一起删掉的），协议层齐了、画面层缺。清单见
  [手机互联协议](PHONE_LINK_PROTOCOLS.md) 第四节。这条路径至今**没上过真机**。
- **视频首帧仍未在模拟器闭环**：AARE 完成全部协商、开视频通道、建编码器与 `AARE car` 虚拟屏，
  但虚拟屏图层可见区域为空、编码器拿不到 buffer，一个字节都没发出；官方 desktop head unit 交叉验证
  同样 0 字节。属模拟器环境限制，与车机实现和 API 级别无关。真机 USB AOA 端到端仍需验证。
  详见 [M5 模拟器验证记录](AA_M5_EMULATOR_VALIDATION.md)。
- 安卓模式下，官方 Google Android Auto 客户端连不上（只信任 Google 签发的车机证书），手机端需装
  AARE 并首次点一次 Trust；纯血鸿蒙 NEXT 不支持 APK，走不了这条路。

## 构建与签名

本次构建**没有使用正式 release 证书**——`release-signing.jks` 的口令不在本机，按
`docs/RELEASE_SIGNING.md` 的要求不能凭空生成兼容签名，因此先用 debug 签名出测试包：

| 项 | 值 |
| --- | --- |
| 文件名 | `DiPlay-v0.3.19-pre1-hudtest-debug.apk` |
| 包名 | `com.shihab.diplay.hudtest`（debug 变体，**可与正式版共存**） |
| 应用名 | DiPlay HUD Test |
| versionName / Code | `0.3.19-hud-test` / 139 |
| minSdk / targetSdk | 17 / 37 |
| 签名 | Android Debug 证书，SHA-256 `68b4917216c743bdf46c81c32e24349ec6eb1ac0572cda95ba4bb75ee203ef84`（与 v0.3.17-pre1 同一把，可覆盖升级上一个预发布） |
| 大小 | 30,434,255 字节 |
| SHA-256 | `94f9d30e12b4e4542178b9c3b431d3da3a3dc8b10577305d69c8d88c22e2fbc4` |

**限制**：debug 签名与正式版证书不同，**不能覆盖升级正式版 DiPlay**；测试时请把它当独立应用安装。
验证通过后，需要在有 `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD`
的环境里重新跑 `:mobile:verifyReleaseSigningIdentity` + `:mobile:assembleStandaloneRelease`，
出正式签名的预发布包再分发给测试用户。

## 建议的测试重点

1. **原有链路没被破坏**：插 iPhone 走 CarPlay 正常；插安卓手机、开着安卓模式时 DiAuto 正常接管，
   投影界面的 12 秒无连接提示与「返回」按钮仍在。
2. **新入口可打开**：设置 → 连接 → 「打开 Android Auto 桌面」，界面能进入并显示
   「Waiting for the phone on this port (adb forward tcp:5277 localabstract:aare_hu)」；
   按提示 `adb -s <phone> forward tcp:5277 localabstract:aare_hu` 后手机侧 AARE 能完成 TLS 与信任。
3. **端口互斥**：打开 AAP 桌面时再触发 DiAuto 无线连接，确认失败一侧有日志而不是崩溃。
4. **语言**：中文系统下新入口与 AAP 桌面各状态行（Listening / Negotiating / Video 宽×高）应当是中文。
5. **CarLife 只验编译期**：设置页不应出现任何 CarLife 入口（`wiredButHidden()` 不作为可选项渲染）。

## 预发布说明

按 [自动更新文档](AUTO_UPDATE.md#testing-a-build-before-everyone-gets-it--先给测试用户的预发布)：

- Gitee Release 标记为 **pre-release**；
- tag 带后缀（`v0.3.19-pre1`），因为 Atom 订阅的兜底路径看不到 pre-release 标记，只拒绝带后缀的 tag；
- 测试用户手动安装 APK；验证通过后再以正式 `v0.3.19` 标签发布稳定版。
