# DiPlay v0.3.19-pre10 — 安卓互联开发计划全量闭环：音频焦点压低、方控昼夜联动、前台保活与弱解码器自愈

本版是 **预发布**（Pre-release）：不会通过自动更新下发，测试用户请手动安装 APK。

---

## 本次更新内容

### 1. 音频多通道压低混音、系统音频焦点协同与麦克风降噪（P1 全闭环）
- **三路音频角色区分与导航压低（Ducking）**：升级 `AapAudioPlayer` 支持 `MEDIA` / `GUIDANCE` / `SYSTEM` 独立音频属性与 API 17+ 兼容增益控制；在 Android Auto 导航播报或 CarLife TTS 播报期间自动将音乐流平滑压低至 28%，播报结束后自动恢复 100%；
- **车机系统音频焦点协同（`AapAudioFocusHelper`）**：完整兼容 Android 4.2+（API 17~37），在倒车雷达、原车收音机或通话抢占音频焦点时自动压低/静音投屏音频，并在焦点归还后自动恢复；
- **麦克风硬件回声消除与降噪**：`AapMicrophone` 自动挂载系统 `AcousticEchoCanceler` 与 `NoiseSuppressor`，提升车载语音助手与通话收音清晰度。

---

### 2. 车机原生系统深度集成（P3 全闭环）
- **方向盘全物理按键补齐**：`AndroidAutoActivity` 统一转发语音助手（`VOICE_ASSIST` / `ASSIST` / `SEARCH`）、电话（`CALL` / `ENDCALL` / `HEADSETHOOK`）、媒体（上一曲/下一曲/播放/暂停/停止/快进快退）及主页/返回按键；
- **昼夜模式与环境光传感器联动**：接入 `CarPlayNightModeController` 与 `AndroidAmbientLight`，支持随车辆系统、环境光传感器、定时或固定日夜间策略实时同步给手机地图切换深浅色主题；
- **前台服务保活托管**：扩展 `DiPlaySessionService` 支持 `MODE_ANDROID_AUTO` 与 `MODE_CARLIFE` 专属前台保活通知，避免切后台被车机低内存清理，支持点击通知一键回返或断开；
- **诊断报告扩展与脱敏**：`AapDiagnostics` 结构化采集协议类型、时长、协商分辨率、编码格式、渲染帧/丢帧、解码器重置与音频统计，接入诊断报告导出并全量经 `DiagnosticRedactor` 敏感信息脱敏。

---

### 3. 老车机弱解码器自适应降级与连续掉帧自愈（P4 全闭环）
- **低配/老旧车机默认分辨率保护**：针对 Android 5.1 及以下（API ≤ 21，如全志 T3）或小屏车机，默认优先协商 `800×480 @ 30fps`，降低硬件解码器 OOM 与卡死风险；
- **连续掉帧自动重启恢复**：`AapVideoDecoder` 连续掉帧达 15 帧时自动重置硬件解码器并通知手机重新下发 IDR 关键帧，消除花屏/绿屏与画面定格。

---

## 构建与发布文件校验

| 项 | 值 |
| --- | --- |
| Release 标题 | `DiPlay v0.3.19-pre10 — 安卓互联开发计划全量闭环：音频焦点压低、方控昼夜联动、前台保活与弱解码器自愈` |
| 标签（Tag） | `v0.3.19-pre10` |
| 文件名 | `DiPlay-v0.3.19-pre10-hudtest-debug.apk` |
| 包名 | `com.shihab.diplay.hudtest`（**可与正式版共存**） |
| 文件大小 | 30,597,411 字节 (29.18 MB) |
| SHA-256 | `d6e2641f30cb1a2ffd067d49e4d38116fc2c10812fb388ec4eaefa5bed9f6acc` |
| 校验文件 | `checksums/DiPlay-v0.3.19-pre10-hudtest-debug.apk.sha256` |
