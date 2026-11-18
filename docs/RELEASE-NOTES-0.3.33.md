# DiPlay v0.3.33 — 无系统蓝牙车机寻呼手机、开机前台门控与热点重载容灾

## 更新内容

### 1. 无系统蓝牙适配器车机按地址寻呼手机（IKUZ2R）
- **专有车载蓝牙方案体验拉齐**：
  - 部分车机（如外挂 MCU 或专有协议盒方案）未向 Android 系统框架注册标准的 `BluetoothAdapter`；
  - 针对此类硬件，现支持通过已保存手机列表中记录的蓝牙物理地址（MAC）直接构造寻呼目标，发起无线握手引导；
  - 界面设置在未检测到系统蓝牙适配器时，依然正常展示并维护已配对手机别名列表。

### 2. 开机前台看门狗门控（IKTCRS 1）与前台拉起通道优化
- **智能开机前台判断**：
  - 引入 `BootFrontingPolicy` 与 `HomeScreenMonitor`，开机拉起看门狗会检测当前处于前台的应用；
  - 若用户已经处于原车主界面或正在使用导航等其他前台应用，看门狗将智能让行，不再强行抢占焦点；
- **Launcher Activity 中转前台**：
  - Wi-Fi 触发前台拉起逻辑统一经由带有 `FLAG_ACTIVITY_NEW_TASK` 的桌面 Launcher Activity 中转，彻底解决部分厂商系统（如比亚迪 DiLink、亿联等）下后台 Service 无法直接拉起界面的限制。

### 3. 车机热点射频重载容灾加固（IKVWMF）
- **热点失败路径双重恢复**：
  - 车机热点在启动异常或重载失败时，增加对射频状态的二次校验与重试；
  - 当通过 Android 框架 API 操作 Wi-Fi Radio 失败时，无缝回退至提权辅助守护进程（privileged helper）执行低层重置，大幅减少热点起不来需手动重启车机的概率。

### 4. 链路诊断提示与 USB 蓝牙状态回退
- **无线步骤 11 明确诊断提示**：无线建连步骤 11 等待超过 10 秒后，自检指示行明确提示「检查 iPhone 蓝牙」，指引用户排查手机端蓝牙开关（IKTCRS）；
- **USB 蓝牙热插拔平滑回退**：未接入外置 USB 蓝牙适配器或被拔出时，自动平滑回退至车机内置蓝牙栈；
- **开机在位 USB 设备快速识别**：增强对开机阶段即已插入车机的 USB 设备枚举扫描与自动拉起逻辑。

## 验证

- 版本 `0.3.33` / `versionCode 153`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量自动化测试（含 `BootFrontingPolicyTest`、`WirelessBootstrapTargetsTest`、`WifiRadioHelperTest`、`WifiForegroundTriggerTest`）、各模块 Lint 静态检查及各应用变体构建验证全部通过。
