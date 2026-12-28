# DiPlay v0.4.25 — 无 Wi-Fi 服务虚拟机车机与 VLAN 热点支持，及无线定位/热点重连与 Android Auto 底层加固

## 更新内容

- **支持无 Android Wi-Fi 服务的虚拟机车机与可选热点网络接口（DiPlay #1400 / #573）**：
  - `ManualHotspotManager` 将 `WifiManager` 改为可选依赖，在宿主机托管 Wi-Fi、Android 虚拟机内无 `WIFI_SERVICE` 的车机上不再启动报错，直接通过内核网卡与网络服务探测热点接口并输出脱敏安全的诊断行。
  - 在「连接设置 → 车机自带热点 → 编辑已保存的热点」新增 **「热点网络接口（可选）」** 字段，支持将热点经有线/VLAN 桥接进 Android 系统的车机（如部分吉利、领克及其他高通平台的 `eth0.3` / `eth0.11`），允许已确认的热点接口使用非私网 IPv4（如 `198.18.34.x`），并补齐全部 7 种语言的失败引导文案。
- **已有 Wi-Fi / 同一局域网瞬断 3 秒宽限期加固（上游 PR #1479 评审改进）**：
  - 仅在 CarPlay 画面实际建立后（`onCarPlayConfirmed()`）启用 3 秒瞬断宽限，建连初期断网立即失败不空等；恢复探测时通过 `network != lost` 排除刚断开的旧网络句柄，并在接管新网络前清理宽限标记与二次校验等价链路，同时完整保留 `minSdk = 17` 与 USB 共享网络兼容路径。
- **CarPlay 实时定位新鲜度与休眠单调时钟修复（上游 PR #1480 评审改进）**：
  - 将定位新鲜度判断从 `System.nanoTime()` 切换为包含深度休眠时长的 `SystemClock.elapsedRealtimeNanos()`（API 17 原生支持）；过滤车机 GPS HAL 重复上报相同时间戳与经纬度的卡死定位防止无限续期；确保实时定位优先于 `lastKnownLocation` 种子定位，同时保留 GPS 对 `TrustedWallClock` 的授时校准。
- **Android Auto 底层稳定性增强**：
  - `CommManager.startHandshake()` 使用 `_connectionState.getAndUpdate` 原子抢占 `Connected -> StartingTransport`，避免并发握手在同一 Socket 上重复发送版本协商帧。
  - `AudioTrackWrapper.cleanup()` 入口清除因打断阻塞 `AudioTrack.write` 残留的线程中断标志，减少导航语音播报尾音被提前截断的概率。
- **文档与发版门禁**：
  - 中英文 `README` 1:1 全面同步，新增顶部居中标题与 `release` / `downloads` / `license` 角标，并将 `README` 当前版本一致性校验纳入发版门禁（`sync_release_docs.py` + `verify_release_apk.py`）。

## 验证与适用范围

保留 Android 4.2（API 17）及 Android 4.4（API 19）老车机安装与运行支持。已通过全部 2,918 条单元测试（`:shared` / `:common` / `:home` / `:autoreceiver`）、Lint 静态检查、脚本发版门禁测试与 Release APK 签名/源码零差异校验。

## 下载与校验

- 安装包 `DiPlay-v0.4.25-legacy-release.apk`
- 校验文件 `DiPlay-v0.4.25-legacy-release.apk.sha256`
