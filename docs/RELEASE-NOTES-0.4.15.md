# DiPlay v0.4.15 — 放开非比亚迪 Android 7.0–16 车机免 ADB 自动开启热点与 7.x 反射兼容

## 主要修复

- **放开非比亚迪 Android 7.0–16（API 24–36）车机的「自动开启车机热点」开关（#IL2357）**：
  - 此前免 ADB 自动开启热点仅开放至 `API <= 23`（Android 6.0 及以下），导致所有非比亚迪 Android 7.0 及以上车机在 **「设置 → 连接」** 中完全看不到「自动开启车机热点」按钮；
  - 现统一对所有非比亚迪车机（`API < 37`）在车机自带热点模式下展示免 ADB「自动开启车机热点」开关，首次打开时自动跳转引导授予 **「修改系统设置（`WRITE_SETTINGS`）」**（并兼容无包名 URI 兜底），且开启「车机启动后打开」时不再错误触发比亚迪 ADB 授权流程；比亚迪车机保持原有 BYD ADB 授权链路不变。
- **补齐 Android 7.0 / 7.1（API 24–25）底层自动开热点反射兼容（#IL2357）**：
  - `CarHotspotTethering` 在尝试 4 参数 `IConnectivityManager.startTethering(type, receiver, showUi, pkg)`（Android 8+）失败后，自动回退尝试 Android 7.x 的 3 参数 `startTethering(type, receiver, showUi)`，并在 `API <= 25` 遇到权限拒绝或接口缺失时平滑回退到 `WifiManager.setWifiApEnabled(savedConfig, true)`，提高老旧与中代车机自动开启车机自带热点的成功率。

## 下载与校验

- 安装包：`DiPlay-v0.4.15-legacy-release.apk`
- 校验文件：`DiPlay-v0.4.15-legacy-release.apk.sha256`
