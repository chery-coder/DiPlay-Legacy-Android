# DiPlay v0.4.7 — 修复 AC83xx HEVC 花屏、Android 4.2 音频软解模式与音频/开机诊断

## 主要修复与改进

- **修复 AutoChips AC83xx 车机开启 HEVC 花屏/掉帧（IKU53B）**：
  - 将已知异常硬件解码器过滤规则 `isKnownBrokenHardwareDecoder` 从仅覆盖 `video/avc` 扩展到同时覆盖 `video/hevc`，在 AC83xx（如飞歌 X1 / Xenon1）上自动跳过 `OMX.atc.video.decoder.hevc` 并优先使用 `OMX.google.hevc.decoder`。
- **修复 Android 4.2.2（API 17）无线音乐 AAC 软解模式不兼容（IKYVZE）**：
  - Android 4.2 的 `SoftAAC2`（`OMX.google.aac.decoder`）对 `ADTS + csd-0` 组合敏感。本次新增三级 AAC 软解模式自动切换（`ADTS_WITHOUT_CSD0` → `RAW_WITH_CSD0` → `ADTS_WITH_CSD0`），API 17 默认直接以纯 ADTS（不带 `csd-0`）起播；
  - 将 `MediaCodec.getName()` 隔离到 API 21+ 辅助方法，修复 API 17 Dalvik 类校验吞掉 `Audio: decoder ready` 日志的问题。
- **优化 Android 4.4 及以下 Opus 语音流解码路径（IKTCRS）**：
  - Android 5.0（API 21）之前系统无原生 Opus `MediaCodec`，改为在 API < 21 直接使用内置 `NativeOpusDecoder`，不再触发必败的 `MediaCodec.native_setup` `IOException` 及误导性 `Audio: renderer failed` 日志。
- **补全音频线程卡死与开机广播诊断（IKTCRS）**：
  - 在 UDP 收包侧新增音频工作线程卡死看门狗：若音频线程因 `AudioTrack.write` 等调用阻塞超过 10 秒，每 15 秒自动输出 `Audio: worker stalled` 并附带当前阻塞阶段（`stage`）、队列深度与丢包数；
  - `BootReceiver.onReceive` 收到 `BOOT_COMPLETED` 时无条件向 `diplay.log` 落盘一行包含 `elapsedSinceBootMs` 与 `pid` 的记录，便于精确区分广播迟到或未派发。

## 下载与校验

- 安装包：`DiPlay-v0.4.7-legacy-release.apk`
- 校验文件：`DiPlay-v0.4.7-legacy-release.apk.sha256`
