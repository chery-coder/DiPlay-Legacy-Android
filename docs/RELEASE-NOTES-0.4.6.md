# DiPlay v0.4.6 — 修复 IPv6 通配绑定 scope 报错重连失败与 Android 4.2 无线音乐无声

## 更新内容

### 1. 修复无线 CarPlay 断线重连报 `without a scope id` 导致无法重连（IKYTK6）
- **多级通配地址回退**：在老版本 Android 内核上，当热点/P2P 网卡地址回收后回退到裸 IPv6 通配地址 `::` 时，内核会拒绝并抛出 `Can't bind to a link-local address without a scope id`。
- `AirPlaySocketBinder` 新增 `isLinkLocalScopeError` 识别，`CarPlayVpnService` 捕获 `EADDRNOTAVAIL` 或 scope id 报错后依次尝试通配地址并在 `::` 失败时自动回退至 IPv4 `0.0.0.0` 监听，确保断线后稳定重连。

### 2. 修复 Android 4.2.2 / AutoChips AC83xx 无线 CarPlay 播放音乐无声（IKYVZE）
- **AAC 解码器首帧前 `IllegalStateException` 自动切换纯 Raw-AAC 模式**：修复 Android 4.2.2 的 `OMX.google.aac.decoder`（`SoftAAC2`）在同时传入 `KEY_IS_ADTS=1` 与 `csd-0` 时首帧报错导致音频渲染线程直接退出的问题。
- 现在首帧前若解码器抛出 `IllegalStateException`，音频线程不再退出，自动原地重建解码器并切换为纯 Raw-AAC（仅 `csd-0`、不设 `KEY_IS_ADTS`）模式继续解码出声。

## 验证

- 版本 `0.4.6` / `versionCode 164`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量单元测试（含新增 `isLinkLocalScopeError` 用例）、Lint 与 Debug/Release 构建校验全部通过。
