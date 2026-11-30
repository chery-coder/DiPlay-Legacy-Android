# DiPlay v0.4.5 — 华为 HiCar OpenHC 全协议栈接入与 Android 4.2 老车机闪退修复

## 更新内容

### 1. 华为 HiCar（OpenHC）全协议栈正式接入
- **完整集成 `io.github.gcbond.openhc` 核心协议与传输桥**：
  - 接入 HiChain 认证握手、信任存储（`FileTrustStore`）、加密 DMSDP 音视频与多点触控通道、音频焦点与媒体渲染管线；
  - 支持有线 USB CDC-NCM 虚拟网卡隧道（`WiredVpnService` / `NcmDataPath`）及无线 SoftAP / Wi-Fi Direct 传输切换；
  - 完善 `HiCarActivity`、`HiCarIdentityStore` 与 `OpenHcTransportBridge`，支持本地 `.private/openhc-identity` 构建期注入，并补全 `:hicarreceiver` 单元测试。

### 2. 修复 Android 4.2（API 17 / AC8227）启用安卓模式后重开必现“停止运行”
- `ConscryptInitializer` 改为捕获 `Throwable`，防止老架构车机加载 `libconscrypt_jni.so` 抛 `UnsatisfiedLinkError` 拉崩冷启动进程；
- `AppComponent` 内的 `settings`、`videoDecoder`、`audioDecoder`、`commManager`、`carKeysManager` 全面改为 `by lazy` 按需初始化，避免仅使用 CarLife+ 时冷启动触发 Android Auto SSL 与解码器构造；
- 对 `App.onCreate()` 的安卓模式初始化增加全局容错隔离，并将 `DiPlayApplication.setupCrashHandler()` 提前至 `super.onCreate()` 之前，保证启动异常自动落盘至 `diplay_crash.log`。

### 3. 修复 Android 4.2.2 / AutoChips AC83xx 无线 CarPlay 音频起音原生闪退（IKYVZE）
- `AudioRenderer` 在 Android ≤ 5.1（API ≤ 22）上跳过强制设置 `KEY_MAX_INPUT_SIZE = 64KB`，避免原生 OMX AAC 解码器触发 `ACodec::setMinBufferSize` 原生 `SIGABRT`；
- AutoChips AC83xx 平台优先使用软件 AAC 解码器（`OMX.google.aac.decoder`），并在 API < 21 上安全输出解码器就绪诊断日志。

## 验证

- 版本 `0.4.5` / `versionCode 163`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量单元测试（`:shared`、`:common`、`:home`、`:hicarreceiver`）、Lint 与 Debug/Release 构建校验全部通过。
