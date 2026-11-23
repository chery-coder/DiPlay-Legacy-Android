# DiPlay v0.3.19-pre15 — 修复 pre14 握手被拒问题（保留双指捏合缩放与独立音频通道）

DiPlay v0.3.19-pre15 立即修复了 `pre14` 中握手阶段提前主动下发 `HU_FEATURE_CONFIG_RESPONSE_V2 (0x00018052)` 导致手机端 CarLife+ 拒绝握手（`CarLife protocol handshake timed out or refused`）的回归问题，同时完整保留了双指捏合缩放与独立音频通道支持。

---

## 核心修复与改进

1. **恢复正常握手时序**：移除握手阶段在收到手机 `MD_FEATURE_CONFIG_LIST (0x00010051)` 前的抢发 `HU_FEATURE_CONFIG_RESPONSE_V2 (0x00018052)`，严格按 CarLife 协议仅在手机发起特性协商请求时应答 `AUDIO_TRANSMISSION_MODE = 1`。
2. **保留双指捏合缩放**：完整保留 `pre14` 新增的 `TOUCH_ACTION (0x00068001)` 多点触控支持与 Protobuf 硬件按键编码。
3. **等待/断连界面增加「诊断日志」按钮**：即使未进入投屏桌面，也可在等待或断连页一键查看实时握手日志。
