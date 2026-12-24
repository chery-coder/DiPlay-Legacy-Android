# DiPlay v0.4.23 — 修复 Android 4.4 Bonjour 启动失败与界面主题跟随 CarPlay 状态不同步

## 更新内容

- **修复 Android 4.4 车机 Bonjour 启动失败。** 实车日志每次无线启动都出现 `wireless bonjour start failed: null`，随后 `mdnsFamilies=none`、`bonjourAdded=0`、`connectProbes=0`，即使 iPhone 已经在热点 Wi-Fi 上发送 mDNS 响应也无法被 DiPlay 发现和探测。本次让 JmDNS 在单个地址族抛出运行时异常/Error 时保留已经成功绑定的地址族，只有全部地址族绑定失败才回退系统 NSD；同时为 Android 4.4 不存在的 API 21 `NsdServiceInfo.setHost` 调用加上版本保护，并在失败日志里输出异常类名，避免再次出现无信息的 `null`。
- **修复「界面主题跟随 CarPlay 日夜模式」在 19:00 等定时切换场景下仍显示浅色的问题。** 跟随逻辑现在直接使用 `CarPlayHostActivity` 最近一次实际下发给 iPhone 的日夜状态，不再单独按模式/时间/车机 uiMode 重算；`DiPlayActivity` 也补上每秒一次的 `uiMode` 轮询，兼容从浅色切到深色时不发送 `onConfigurationChanged` 的老车机。
- **保留 v0.4.22 的外置 USB 蓝牙 CM591 寻呼修复。** `Write_Page_Timeout` 10.24 秒、Page Scan Repetition Mode R2、2.56 秒 page-scan 冷却等改动继续保留；若 CM591 仍不能在锁屏时自动回连，请确认 iPhone 已开启 **「设置 → 通用 → CarPlay → 锁定时允许使用 CarPlay」**，并对比尝试 CM390 适配器。

## 验证与适用范围

保留 Android 4.2 和 4.4 的安装支持。已完成主题相关单元测试、CarPlay 夜间模式控制器测试、Bonjour 回退测试、`:shared:testDebugUnitTest` 全量测试、Lint、Release 构建与签名校验。实际车机复测请重点确认：19:00 后 DiPlay 界面与 CarPlay 是否同时切换深色；冷启动无线连接日志里是否不再出现 `wireless bonjour start failed`，以及 CM591 是否需要打开 iPhone 蓝牙界面才能连接。

## 下载与校验

- 安装包 `DiPlay-v0.4.23-legacy-release.apk`
- 校验文件 `DiPlay-v0.4.23-legacy-release.apk.sha256`
