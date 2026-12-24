# DiPlay v0.4.24 — 修复倒车后切回持续黑屏，保留 Android 4.4 Bonjour 与主题跟随修复

## 更新内容

- **修复倒车后切回 CarPlay 一直黑屏。** 老芯片/Android 4.4 的倒车延迟冷启动会在倒车进入时释放主屏解码器并隐藏 `SurfaceView`。倒车退出后如果窗口焦点回来的较晚（超过原来的 2.5 秒 + 4×800 毫秒重试预算），旧逻辑会把倒车状态清掉却不再调用 `resumeVideoFromReverse`，也不恢复 `SurfaceView` 可见性，之后焦点恢复只会对已挂起的解码器请求关键帧，导致一直黑屏。本次在重试耗尽后保留待恢复状态，由窗口焦点恢复完成解码器重启和画面恢复；增加“未收到倒车退出广播”时焦点回到 DiPlay 3 秒后的兜底恢复；倒车期间会话结束或退出广播晚到时也会恢复 SurfaceView 可见性，避免遗留隐藏状态。
- **保留 v0.4.23 的修复**：Android 4.4 Bonjour 启动失败（`wireless bonjour start failed: null`）的地址族保留 / 系统 NSD 回退 / API 19 `setHost` 保护，以及「界面主题跟随 CarPlay」直接跟随实际下发状态并补充 `uiMode` 轮询。
- **保留 v0.4.22 的外置 USB 蓝牙 CM591 寻呼修复**：`Write_Page_Timeout` 10.24 秒、Page Scan Repetition Mode R2、2.56 秒 page-scan 冷却及 page timeout 日志。

## 验证与适用范围

保留 Android 4.2 / 4.4 安装支持。已运行倒车接收器与旧芯片冷启动相关单元测试，Release APK 版本/签名校验通过。请重点复测：进入倒车再挂回前进/停车挡后，CarPlay 是否自动恢复画面；如果仍黑屏，请在复现后立即导出诊断报告，日志中搜索 `Display: legacy cold start`、`Display: reverse camera stopped` 与 `Display: focus gained while reverse camera is active` 判断所在分支。

## 下载与校验

- 安装包 `DiPlay-v0.4.24-legacy-release.apk`
- 校验文件 `DiPlay-v0.4.24-legacy-release.apk.sha256`
