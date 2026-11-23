# DiPlay v0.3.19-pre14 — 新增 CarLife 双指捏合缩放手势与独立音频通道车机出声修复

DiPlay v0.3.19-pre14 在 `pre13` 稳定出图的基础上，补齐了**双指捏合缩放地图（多点触控）**与**独立音频通道（音乐与导航语音转车机扬声器播放）**支持。

---

## 核心新增与修复

### 1. 支持双指捏合缩放（CarLife 多点触控 `0x00068001`）
- 在 `CarLifeTouch` 新增标准 Protobuf 复合触控编码 `encodeAction(action, x, y)`（`CarlifeTouchAction { action = 1; x = 2; y = 3; }`）。
- `CarLifeActivity.onVideoTouch` 升级为完整多点触控分发：
  - 单指滑动沿用轻量的单点触控通道（`0x00068002`–`0x00068004`）；
  - 当第二根手指按下（`ACTION_POINTER_DOWN`）时自动切换至 `TOUCH_ACTION (0x00068001)` 多点触控通道，按 Android `MotionEvent` 指针索引高位编码透传双指按下、双指同步移动（捏合/展开缩放）及抬起事件，地图双指缩放丝滑跟手。
- 同步修复 `TOUCH_CAR_HARD_KEY_CODE (0x00068008)` 硬件按键编码为标准 Protobuf `CarlifeCarHardKeyCode`。

### 2. 修复音乐与导航语音从手机外放、改为车机扬声器出声
- 将特性配置 `CarlifeFeatureConfigList` 中的 `AUDIO_TRANSMISSION_MODE` 从 `0`（蓝牙/手机系统音频）调整为 **`1`（独立 TCP 音频通道，MEDIA `9240` + TTS `9241` PCM 直连车机）**；
- 在握手阶段即主动向手机下发 `HU_FEATURE_CONFIG_RESPONSE_V2 (0x00018052)`，确保手机端百度 CarLife+ 建连后立刻将媒体音乐与导航播报音频流推送至车机播放；
- 在实时诊断日志中增加 `MEDIA_DATA` 与 `TTS_DATA` 首包接收日志，方便在悬浮栏「诊断日志」里一键确认车机音频流状态。
  > 提示：若手机端百度 CarLife+ App 设置中手动锁定了“蓝牙音频”，请在手机 CarLife+ 的 **设置 → 声音/音频通道** 中确认未强制走蓝牙（或同时连接车机蓝牙即可让第三方独立音乐 App 也走车机音响）。
