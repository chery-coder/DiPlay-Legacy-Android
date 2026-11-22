# DiPlay v0.3.37 — 修复 Android 5.1 及以下视频解码器原生闪退并增强配置诊断

## 更新内容

### 1. 修复 Android 5.1 及以下（API ≤ 22）视频解码器配置原生闪退
- **规避 ACodec 原生缓冲区断言崩溃**：
  - 在 Android 4.2 ~ 5.1（API ≤ 22）的 AOSP `ACodec::setMinBufferSize` 中，强制设置 `KEY_MAX_INPUT_SIZE = 8 MB` 超过部分老款硬件 OMX 解码器（如高通 MSM8960 / APQ8064 的 `OMX.qcom.video.decoder.avc`、海思 K3v2 等）的端口容量上限时，会直接触发底层 `CHECK(def.nBufferSize >= size)` 原生 `SIGABRT` 闪退；
  - 现对所有 API ≤ 22 设备统一跳过强制 8 MB 输入缓冲区与 API 23 才生效的 `KEY_PRIORITY` 配置，直接使用解码器原生端口尺寸初始化，并在硬解抛出异常时平滑回退至软件解码（`OMX.google.h264.decoder`）。

### 2. 保持已知异常硬解芯片软解优先策略
- 对 AutoChips AC83xx 等已知异常硬解芯片在低版本 Android 上继续优先走软件解码，同时确保其硬解兜底路径也遵循原生端口尺寸配置。

### 3. 解码器配置前诊断日志增强
- 在调用 `MediaCodec.configure()` 之前记录目标解码器名称、调优模式（`tuned`）与分辨率尺寸，便于排查老旧车机与三方 ROM 上的底层解码异常。

## 验证

- 版本 `0.3.37` / `versionCode 157`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量自动化测试（含新增与扩展的 `BrokenHardwareAvcDecoderTest` 9/9 通过）、各模块 Lint 静态检查及各应用变体构建验证全部通过。
