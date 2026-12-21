# DiPlay v0.4.21 — 接入 iAP2 手机时间同步（0x4E0B），修复离线车机「界面主题跟随 CarPlay 日夜模式」不随手机时间切换

## 更新内容

- **接入 iAP2 官方 `DeviceTimeUpdate`（`0x4E0B`）手机时间与时区同步。** 实车验证发现，`v0.4.20` 监听的 AirPlay 定时端口（`NtpClock`）回传的是 iPhone 开机单调时钟（非 UTC 墙上时间），且无车机 GPS 实时定位时 `TrustedWallClock` 无法获取真实时间，导致离线车机时钟停在 `08:10` 时「界面主题 · 跟随 CarPlay 日夜模式」仍停留在浅色。本次在有线与无线 iAP2 握手（`Iap2IdentificationClient`）正式声明接收 `0x4E0B DeviceTimeUpdate`，并在 Identification、MFi 鉴权与有线/无线主循环三处统一安全解码（兼容 Apple 2001 参考纪元与 Unix 1970 纪元，并同步解析 `timeZoneOffsetMinutes` 与 `daylightSavingsOffsetMinutes`），每次连上 iPhone 即可立刻拿到手机真实本地时间并刷新昼夜主题。
- **增强离线车机校时兜底（`TrustedWallClock.localCalendar()`）。** 除覆盖时钟回退至 2020 年前（如 `2010-01-01 08:00`）的老车机外，当车机系统时间虽大于 2020 年但与 iPhone 时间偏差超过 5 分钟（如重启回退到 ROM 编译日期）或车机系统时区重置为 UTC+0 时，也会自动采用 iPhone 的真实本地时间与时区偏移驱动定时切换；并在诊断日志中记录 `iap2 rx=0x4e0b device-time-update` 校时结果，便于排查核对。

## 验证与适用范围

保留 Android 4.2 和 4.4 的安装支持。已在本地完成全部单元测试（新增 `Iap2DeviceTimeTest` 覆盖有线/无线 `0x4E0B` 声明、Apple 2001 / Unix 1970 纪元与时区/夏令时解码、畸形报文防护，以及 `TrustedWallClockTest` 大偏差与跨时区覆写用例）、Lint 检查、Debug 三模块构建及 4 KiB / 16 KiB 原生库页对齐与签名自动化校验；实际车机表现需在离线车机实车连上 CarPlay 后复测确认。建议在车机系统时间仍停在 `08:00`、手机处于夜间时段时升级实测 **「设置 → 显示 → 界面主题：跟随 CarPlay 日夜模式」**，如仍异常请附「设置 → 诊断」导出的完整日志（隐去隐私信息）。

## 下载与校验

- 安装包 `DiPlay-v0.4.21-legacy-release.apk`
- 校验文件 `DiPlay-v0.4.21-legacy-release.apk.sha256`
