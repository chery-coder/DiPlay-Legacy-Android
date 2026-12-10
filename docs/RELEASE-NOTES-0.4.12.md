# DiPlay v0.4.12 — 修复老车机触控误判旋钮黑框、API 17 全屏标志、有线 HiCar 端口分配及开机诊断

## 主要修复

- **修复 Android 4.2/4.4 老车机 CarPlay 出现默认黑色旋钮选定框导致无法精准点选（#IL1C0F）**：
  - 部分飞歌 / AC822X Android 4.2.2 车机 ROM 将 `Configuration.touchscreen` 误报为 `TOUCHSCREEN_NOTOUCH (1)`，导致 DiPlay 向 iPhone 声明 `primaryInputDevice = knob`，触发 CarPlay 旋钮聚焦黑框并干扰直接点击；
  - 现改为在非 Android TV 设备上进一步检查系统真实底层 `InputDevice.SOURCE_TOUCHSCREEN` 触控输入设备，存在触控屏即保持 `touch` 主输入模式。
- **修复 Android 4.2/4.3（API 17–18）隐藏顶部状态栏标志位兼容问题（#IL1C0F）**：
  - 将仅在 API 19+ 存在的 `SYSTEM_UI_FLAG_IMMERSIVE_STICKY` 限制在 KitKat 及以上使用，在 Jelly Bean（API 17–18）上使用标准 `SYSTEM_UI_FLAG_FULLSCREEN | SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | SYSTEM_UI_FLAG_LOW_PROFILE` 配合 `FLAG_FULLSCREEN`。
- **修复 Android 4.2（API 17）有线 HiCar 报错 `error[2001]: 无法分配有线 HiCar 控制监听端口`（#IL1EUS）**：
  - 将 `OpenHcTransportBridge.allocateEphemeralPort()` 改为后台线程显式绑定 IPv4 `0.0.0.0`，避免 API 17 主线程网络限制或 IPv6 双栈绑定异常，并增加端口兜底。
- **增强开机自启看门狗诊断日志（#IKTCRS）**：
  - 将 `BootReceiver` 的 `startActivity` 执行结果与每次看门狗的 `foreground`、`windowFocused`、`homePackages`、`decision` 和开机耗时持久化写入 `diplay.log`，便于精确定位原厂桌面抢前台行为。

## 下载与校验

- 安装包：`DiPlay-v0.4.12-legacy-release.apk`
- 校验文件：`DiPlay-v0.4.12-legacy-release.apk.sha256`
