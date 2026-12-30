# DiPlay v0.4.26 — 修复 Android 7.x 自动开启车机热点无 IPv4/DHCP 卡第 11 步问题

## 更新内容

- **修复 Android 7.0 / 7.1（API 24–25）车机自动开启热点后卡在第 11 步超时（Gitee #IL6VER）**：
  - 在部分 AOSP Android 7.x 车机（如全志 T3 `7.1.1`）上，应用层调用 `IConnectivityManager.startTethering` 因缺少系统特权被拒后，旧版回退调用 `WifiManager.setWifiApEnabled` 会仅拉起 `hostapd` 射频而不启动系统 `Tethering` / `dnsmasq` DHCP 服务，导致热点网卡仅有 IPv6 link-local 地址（`ipv4Usable=0`），iPhone 连上后无法获取 IPv4 地址、始终卡在第 11 步（`FIRST_TCP_TIMEOUT`），必须手动关开一次热点才能恢复。
  - 本次在 API 24–25 触发 `setWifiApEnabled` 回退开启热点后，自动探测无线热点网卡是否在 3.5 秒内获得可用局域网 IPv4 地址；若未获得 IPv4/DHCP，立即调用 `setWifiApEnabled(null, false)` 回滚关闭僵尸热点，优先尝试本地 ADB 兜底开启，否则直接提示前往车机热点设置一键开启，彻底避免僵尸热点占用射频并白等 2 分钟超时；同时在诊断日志中记录 `startTethering` 失败异常类型便于排查。
  - Android 4.2–6.0（API 17–23）及支持 `startTethering` 的 ROM 保持原有自动开启路径不变。

## 验证与适用范围

保留 Android 4.2（API 17）及 Android 4.4（API 19）老车机安装与运行支持。已通过全部 2,921 条单元测试（含新增 3 条 Android 7.x 僵尸热点探测、回滚及 ADB 恢复单测）、Lint 静态检查与 Release APK 签名/源码零差异门禁校验。

## 下载与校验

- 安装包 `DiPlay-v0.4.26-legacy-release.apk`
- 校验文件 `DiPlay-v0.4.26-legacy-release.apk.sha256`
