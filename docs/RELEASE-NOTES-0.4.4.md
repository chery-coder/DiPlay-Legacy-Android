# DiPlay v0.4.4 — 修复断线重连 EADDRNOTAVAIL 卡死、全应用深浅色主题与老车机样式深度优化

## 更新内容

### 1. 修复无线 CarPlay 手机端断开后无法重连（IKYTK6）
- **监听地址失效自动回退通配监听**：修复手机端主动断开无线 CarPlay 后，因热点/P2P 网卡地址暂时变化或回收触发 `AirPlay control bind failed: EADDRNOTAVAIL (Cannot assign requested address)` 导致后续重试永久卡死的问题。
- `AirPlayPortSelector` 遇到 `EADDRNOTAVAIL` 时不再误判为端口占用空转 11 个端口；`CarPlayVpnService` 捕获后自动回退到通配地址（`0.0.0.0` / `::`）监听，手机重新靠近即可正常回连。

### 2. 老车机夜间自动切换深色主题（Android 4.2–9）
- Android 10（API 29）以下系统无原生系统深色开关，`uiMode` 长期上报日间模式；现在为 API < 29 车机（如全志 T3 Android 4.4.2）默认开启本地时间窗口兜底（`18:30–06:00` 自动深色、白天自动浅色），用户仍可在「设置 → 显示」自由开关或调整时段。

### 3. 全应用弹窗主题统一与引导页视觉升级
- **有线/无线连接选择弹窗重构**：去除 Android 4.4 Holo 系统弹窗外壳，改为无标题圆角卡片自定义弹窗，新增步骤徽章与带图标/标题/说明/箭头的双卡片选项，完整跟随深/浅色主题并适配横屏车机宽度。
- **全屏平台引导页（iOS / Android）适配双主题**：`PlatformOnboardingDialog` 接入 `SettingsTheme`，浅色与深色模式均保持高对比度。
- **全应用 53 处 `AlertDialog` 统一主题化**：通过 `SettingsTheme.alertDialogBuilder()` 统一按当前深/浅色主题选用对应对话框样式，彻底消除老车机浅色模式下文字与黑底错位的问题。

### 4. 修复 Android 4.4（API 19）浅色主题图标着色失效与硬编码暗色块
- 将全仓库普通 `ImageView` 上在 API 19 无效的 `ImageViewCompat.setImageTintList` 全部替换为 `setColorFilter(..., PorterDuff.Mode.SRC_IN)`，左侧选中菜单图标与选中文字严格保持一致高亮色，未选中图标与正文同色。
- 修复权限帮助页命令框与仪表盘安全区编辑页残留的硬编码暗色底/纯白文字，全面对齐主题令牌。

## 验证

- 版本 `0.4.4` / `versionCode 162`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量单元测试（含新增 `AirPlayAddressUnavailableTest` 与 `AppThemeModeTest`）、Lint 与 Debug/Release 构建校验全部通过。
