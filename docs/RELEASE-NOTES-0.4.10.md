# DiPlay v0.4.10 — 恢复 Android 4.2 无线 CarPlay 音频输出选项与同步双仓发布

## 主要修复

- **恢复 Android 4.2（API 17）无线 CarPlay 音频能力声明（IKYVZE）**：
  - 实车日志证实 iOS 无线 CarPlay 协议强制要求 `/info` 中包含 `type=102 AAC_LC` 声明，否则 iPhone 控制中心会隐藏 CarPlay 音频输出选项、不再协商无线音频流；
  - 本版本恢复 `aacAudioOutput = true`，确保 Android 4.2 设备在 iOS 控制中心正常显示 CarPlay 音频输出（对于原厂 ROM `SoftAAC2` 自身异常的老车机，可配合「设置 → 高级 → 视频与音频」里的「通过车机蓝牙播放 CarPlay 音频」+「自动打开车机蓝牙音乐」使用）。

## 下载与校验

- 安装包：`DiPlay-v0.4.10-legacy-release.apk`
- 校验文件：`DiPlay-v0.4.10-legacy-release.apk.sha256`
