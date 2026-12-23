# DiPlay v0.4.22 — 修复外置 USB 蓝牙 CM591 息屏后无法自动连接，优化寻呼超时与重试节奏

## 更新内容

- **修复外置 USB 蓝牙（UGREEN CM591 / ATS2851）息屏后无法自动回连。** 实测日志显示冷启动、重启车机或升级后，DiPlay 会反复出现 `ACL connection failed ... status=0x4`（HCI Page Timeout），直到打开 iPhone 蓝牙设置界面才成功。本次将 `HCI_Create_Connection` 的 Page Scan Repetition Mode 改为 **R2**（适配息屏手机最长 2.56 秒的寻呼扫描间隔），为控制器写入 **10.24 秒** `Write_Page_Timeout`，并相应把连接等待上限调到 15 秒。
- **修正寻呼失败后的重试节奏与手机主动回连处理。** 适配器在 page timeout 后保留一次 2.56 秒 page-scan 冷却，主循环与 late bootstrap 不再在其上重复叠加 1.5 秒 / 5 秒等待，避免刚唤醒的 iPhone 被额外拖延；冷却期间若手机主动发起 ACL，连接会按 inbound 正确接管，不再被误判为失败外呼的迟到结果。
- **增强蓝牙诊断日志。** 启用日志记录 `pageTimeoutMs=10240 pageScanRepetition=R2` 及 `HCI init Write_Page_Timeout: OK/FAIL`，方便下一份诊断报告确认控制器是否实际接受新参数。

## 验证与适用范围

保留 Android 4.2 和 4.4 的安装支持。已通过 `HciProtocolTest`、`UsbBtAclRecoveryPolicyTest`、`BluetoothPagingRetryTest`（共 25 项 USB 蓝牙相关用例）及 `:shared:testDebugUnitTest` 全量测试；Lint、Debug 三模块构建及 Release 签名 / 校验流程按项目规范执行。

本次日志覆盖的是**冷启动与二次连接时的 CM591 寻呼超时**，仍需在 Allwinner T3 + UGREEN CM591 实车安装本版本复测。Issue #3 中提到的“连续使用 1–2 小时偶发断开一次”在这份日志里没有捕获对应事件，本次未据此改动；如再次出现，请在断开后立即从「设置 → 诊断 → 保存诊断报告」导出完整日志。

## 下载与校验

- 安装包 `DiPlay-v0.4.22-legacy-release.apk`
- 校验文件 `DiPlay-v0.4.22-legacy-release.apk.sha256`
