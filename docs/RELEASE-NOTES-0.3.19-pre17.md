# DiPlay v0.3.19-pre17 — 修复 CarLife 抢占音频焦点导致蓝牙音频被车机静音并新增双指展开模拟放大

DiPlay v0.3.19-pre17 精准修复了“车机与手机已连接蓝牙但声音仍从手机外放”的音频焦点抢占问题，并新增了双指展开手势模拟双击放大地图的功能。

---

## 核心修复与新增

### 1. 彻底解决“蓝牙已连但声音仍走手机外放”
- **根因**：此前 `CarLifeActivity` 在握手完成后立刻无条件向系统申请 `AUDIOFOCUS_GAIN`（实机日志可见 `audio focus request granted=true`）。在比亚迪 DiLink 车机上，DiPlay 抢走 `AUDIOFOCUS_GAIN` 会直接把车机系统自带的**蓝牙音乐（A2DP Sink）**静音/挂起，导致手机音频被迫回落到手机扬声器；同时 `AUDIO_TRANSMISSION_MODE=1` 也阻止了手机端走蓝牙音频通道。
- **修复**：
  - 改为**延迟按需申请音频焦点**（`onTcpAudioActive`）：只有当手机端真正通过 TCP `9240`/`9241` 推送 PCM 音频时才申请焦点；默认不再抢占车机蓝牙 A2DP 通道的音频焦点；
  - 将无线 CarLife 特性协商恢复为标准蓝牙音频模式（`AUDIO_TRANSMISSION_MODE = 0`），让手机端导航语音、网易云音乐、抖音等所有音频直接经由已连接的车机蓝牙音响播放。

### 2. 新增双指展开模拟双击放大地图
- 在 `CarLifeActivity` 引入 `ScaleGestureDetector` 检测双指展开手势（缩放比 `>= 1.18`）；
- 检测到双指展开时自动平滑结束当前单指拖动，并在双指中心点向手机合成标准快速双击事件（`CarLifeSession.sendDoubleTap`），实现百度地图双指展开放大。
