# DiPlay v0.3.19-pre12 — 修复 CarLife 投屏卡在 Logo、输入缓冲区饥饿死锁与握手挂起

DiPlay v0.3.19-pre12 针对小米等 Android 14 / HyperOS 手机在 Baidu CarLife+ 无线投屏连接中出现的“一直卡在正在连接”以及“连接成功且触摸有反应但车机屏幕冻结在 Logo”的核心痛点进行了深度重构与彻底修复。

---

## 核心修复与改进

### 1. 彻底解决视频解码输入/输出缓冲区死锁与卡 Logo 问题
- **输出前置抽空机制（Pre-Drain）**：在每次调用 `dequeueInputBuffer` 获取输入缓冲区之前，强制先执行 `drain(codec)` 释放已完成解码的输出帧。彻底消除了因输入缓冲区获取失败直接退出而无法抽空输出缓冲区、进而导致解码器管线因输出被占满而陷入输入缓冲区永久饥饿（0 输入帧可用）的死锁。
- **动态重配后关键帧等待与重试机制**：将 `dequeueInputBuffer` 的超时时间从 0 优化为 `10,000µs`（10 毫秒）；针对在带内检测到新 SPS/PPS 动态重建 `MediaCodec` 实例后、硬件初始化尚未就绪的极短时间窗口，增加多轮重试机制（最多 5 次，总计 50 毫秒），确保与 SPS/PPS 一并送入的 IDR 关键帧绝对不会被丢弃。避免了因首关键帧丢失导致后续所有 P 帧无法参考解码、车机屏幕一直停留在开屏 Logo 的问题。
- **分辨率与 Surface 变更时保留 SPS/PPS 状态**：在 `setSurface(surface, width, height)` 发生变更时保留已获取的有效 SPS/PPS 参数集，解码器重建时可立即生效启动，无需盲目等待手机下一轮关键帧。
- **更平滑的看门狗与容错阈值**：将连续丢帧重置阈值从 15 帧（仅 0.5s）提升至 60 帧（2s），将输出停滞超时提升至 90 帧与 3 秒，防止手机应用切屏或 GC 短暂波动引发频繁不必要的解码器销毁重建。

### 2. 修复 CarLife 协议握手阻塞与连接挂起
- **分片读超时防护**：为 `CarLifeStream` 增加 `setReadTimeout(timeoutMillis)` 支持，在 CMD 协议版本握手与编码器协商期间将单次阻塞读取限制在 1,000ms 片段，彻底消除当手机端 CarLife 处于旧状态或无响应时车机永久卡死在“正在连接手机 (IP)...”界面的问题。
- **协议版本重新下发重试**：握手超过 2.5 秒未收到版本确认时自动重新补发 `HU_PROTOCOL_VERSION`，提升偶发丢包或手机后台启动较慢时的建连成功率。

### 3. Annex-B 视频数据通道优化与直通流保障
- **移除有损分片锁死**：移除 `pumpVideo` 中 `splitterActive` 的单向锁死逻辑，所有携带 Annex-B 起始码的完整访问单元均直接透传解码器，只有异常拆包的零散帧才通过 `AnnexBSplitter` 缓冲组包，杜绝尾帧扣留与多 NAL 单元割裂。
- **前台启动信号多点同步**：手机发送 `MD_FOREGROUND`、认证回调或触发重置时，同步下发 `VIDEO_ENCODER_START`、`GO_TO_FOREGROUND` 与 `VEHICLE_FOREGROUND`，确保手机端持续保持前台推流。

### 4. 实时诊断追踪与日志穿透
- 将 CarLife 握手、帧率状态、解码器事件及分辨率切换日志全量打通至 `AapDiagnostics.log("carlife", ...)`，点击悬浮球诊断窗口即可实时观察当前 CarLife 投屏解码与数据流状态。

---

## 升级与测试说明

- 本版本包含完整的测试用例验证 (`AndroidAutoPlanFeaturesTest`) 与 Debug 调试构建 APK。
- 建议小米 / HyperOS 用户在车机与手机连接同一 Wi-Fi 或车机热点后，打开手机「百度 CarLife+」App 并点击车机「启动 CarLife 投屏」进行测试体验。
