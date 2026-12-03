# DiPlay v0.4.9 — 修复 Android 4.2 无线音乐无声（LPCM 直通）与外置蓝牙二次打火回连卡顿

## 主要修复

- **修复 Android 4.2.2（API 17，如 AC8317）无线 CarPlay 音乐无声（IKYVZE）**：
  - 实测日志证实 Android 4.2 的 `OMX.google.aac.decoder` 在纯 ADTS、原始 AAC、ADTS+csd-0 三种模式下均对 CarPlay `type=102 AAC_LC` 抛出 `IllegalStateException`，而无压缩 `LPCM` 播放完全正常；
  - 本版本新增 `AirPlayConfig.aacAudioOutput`，在 Android 4.2（API ≤ 17）上自动关闭 `type=102 AAC_LC` 能力声明（同时关闭依赖 AAC 的缓冲音乐），让 iPhone 直接协商 `type=100 media LPCM` 无损直出 `AudioTrack`，彻底绕过 API 17 异常的 AAC `MediaCodec`。
- **修复外置 USB 蓝牙棒（如绿联 CM591）二次打火回连卡在最后一步（IKZXH8）**：
  - 定位到无线回连循环在调用 `openRfcommStream` **之前**就记录了 `lastLateAttemptMillis`，遇到 HCI `status=0x4 (Page Timeout)` 耗时 5.12 秒后，3.5 秒退避已提前过期，导致仅隔 ~590ms 就再次发起主动寻呼，把外置蓝牙棒 90% 的时间锁死在出站 Paging、几乎没有留给 iPhone 入站连接的 Page Scan 窗口；
  - 现改为在连接尝试失败后才更新时间戳，并对 `status=0x4` / `busy` 保持完整 5 秒静默窗口。

## 下载与校验

- 安装包：`DiPlay-v0.4.9-legacy-release.apk`
- 校验文件：`DiPlay-v0.4.9-legacy-release.apk.sha256`
