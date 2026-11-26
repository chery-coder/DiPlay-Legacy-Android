# DiPlay v0.4.3 — 修复无线 IPv6 链路误判、横屏互联页遮挡与华为 HiCar 二维码规范对齐

## 更新内容

### 1. 修复无线 IPv6 AirPlay 会话误判为有线（IKTCRS）
- **精准区分无线与有线 IPv6 Link-Local 地址**：修复 `AirPlayTransportTag.fromAddress()` 将 Wi-Fi 热点/P2P 上的 `fe80::` IPv6 link-local 地址全部判定为 `WIRED` 的问题；现在优先依据网络接口名（`wlan`/`ap`/`p2p` vs `tun`/`usb`/`ncm`）及标准有线 TUN 地址（`fe80::2`）严格判定传输类型。
- **修正会话链日志**：`CarPlayVpnService` 仅在实际有线链路建连时输出 `WIRED-CHAIN [16/16]`，不再在纯无线热点会话中误打有线标签及 `audio route selected=usb-ipod`。

### 2. 开机前台看门狗诊断信息补全（IKTCRS）
- `BootReceiver` 的开机自启看门狗现在会将每次判定的真实依据（`fg=<前台包名>,focus=<窗口焦点状态>`）一并写入 `StartupDiagnosticSnapshot` 的 `bootWatchdog` 字段，方便在诊断报告头部直接定位自启拉起与焦点判定问题。

### 3. 修复车机横屏安卓互联中心布局遮挡
- 修复车机横屏模式下安卓互联中心卡片高度撑满导致百度 CarLife+ 与 Android Auto 入口卡片无法正常显示的问题。

### 4. 华为 HiCar（OpenHC）连接二维码规范对齐
- 对齐上游 OpenHC 标准无线连接二维码格式，完善扫码参数解析兼容性。

## 验证

- 版本 `0.4.3` / `versionCode 161`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量单元测试（含新增 `AirPlayTransportTagTest`）、Lint 与 Debug/Release 构建校验全部通过。
