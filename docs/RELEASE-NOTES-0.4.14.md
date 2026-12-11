# DiPlay v0.4.14 — 修复 CSR8510 外置蓝牙事件掩码导致 SSP 配对失败及 0x17 锁定

## 主要修复

- **修复 CSR8510（`0x0a12:0x0001`）外置 USB 蓝牙棒配对失败（`status=0x5` / `status=0x17`）（#IL00PK）**：
  - 此前初始化下发的 `HCI_Set_Event_Mask` 使用全 1 掩码 `0xFFFFFFFFFFFFFFFF`（包含蓝牙规范保留位 45–47、54、57、62–63），CSR8510 固件严格校验后会以 `0x12 (Invalid HCI Command Parameters)` 拒绝该命令，导致芯片维持上电默认掩码（仅开放 0–44 位），把 **SSP 安全简易配对事件（48–53 位：`IO_Capability_Request` 等）全部屏蔽**，收到否定链路密钥后 2 ms 即直接报 `status=0x5` 认证失败，无法弹出配对确认框；
  - 现改为符合 Bluetooth Core Spec 的标准 BR/EDR + SSP 事件掩码 `0x003F_1FFF_FFFF_FFFF`（保留位全部清零），确保 CSR8510 正常上报 SSP 配对事件并弹出 iPhone 配对确认框。
- **修复外置蓝牙 SSP 完成事件解析并增加 `0x17` 锁定冷却退避（#IL00PK）**：
  - 修复 `UsbBtPairingAgent.onSimplePairingComplete` 将 7 字节事件误判为 `< 8` 字节且地址偏移错位 1 字节的解析问题；
  - 将 `HCI init` 中的非致命失败步骤写入 `bluetooth-diagnostic.log`，遇到芯片 `status=0x17 (Repeated Attempts)` 锁定时自动冷却退避 3 秒，避免连续重试重置惩罚计时器。

## 下载与校验

- 安装包：`DiPlay-v0.4.14-legacy-release.apk`
- 校验文件：`DiPlay-v0.4.14-legacy-release.apk.sha256`
