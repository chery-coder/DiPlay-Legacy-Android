# DiPlay v0.3.35 — 开机看门狗窗口焦点校验、链路传输接口记录与USB扫描类枚举

## 更新内容

### 1. 开机前台看门狗窗口焦点校验（IKTCRS §1）
- **解决 OEM 桌面遮挡误判前台隐患**：
  - 部分车机系统在开机后 OEM 桌面遮挡在最上层时，系统 `getRunningTasks` 仍可能报告 DiPlay 处于前台任务栈顶；
  - 此前看门狗仅依据任务栈顶判定，误将遮挡状态判定为 `already-front` 导致看门狗提前终止，未能将应用拉回最前台；
  - 现由主 Activity 主动发布实际的窗口焦点状态（`hasWindowFocus`），看门狗策略仅在窗口真正获得焦点时才判定为前台就绪，否则持续拉起，确保开机后可靠置顶。

### 2. 有线传输链路到达接口精确记录（WIRED-CHAIN 诊断）
- **区分 Wi-Fi 与 USB 热点流量**：
  - 由于 VPN 监听服务绑定在通配地址（0.0.0.0），可能同时接收来自 Wi-Fi 的 TCP 流量，此前单纯依据链路完成不能确切证明走的是 USB 传输；
  - 现在诊断日志中精确记录客户端接入 Socket 的本地接收地址（Local IP），以便在诊断报告中清晰甄别热点连接与 USB 真实有线链路。

### 3. USB 蓝牙扫描设备接口类枚举诊断（IKUZ2R）
- **未识别 USB 设备类细化排查**：
  - 在外置 USB 蓝牙适配器探测流程中，当设备未命中已知 PID 表或未匹配到 Bluetooth 接口时，将设备包含的所有接口类（`bInterfaceClass` 列表）完整输出至扫描日志；
  - 便于排查未列入支持库但具备相应协议的特定硬件转接模块。

## 验证

- 版本 `0.3.35` / `versionCode 155`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量自动化测试（含 `BootFrontingPolicyTest`、`MediaRouteArbiterTest`、`LocalAdbApprovalTest`、`WifiForegroundTriggerTest`）、各模块 Lint 静态检查及各应用变体构建验证全部通过。
