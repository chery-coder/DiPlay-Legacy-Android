# DiPlay v0.4.2 — 【重大更新】全品牌互联矩阵上线：新增 ICCOA CarLink 与华为 HiCar，外置 USB 蓝牙待机优化

## 更新内容

### 1. 【重大更新】新增 ICCOA CarLink 原生无线/有线互联（小米 CarWith / OPPO Car+ / vivo Jovi InCar）
- **完整接入 `UCarAdapter` 互联协议栈与后台传输服务**：
  - 新增 `:carlinkcontract` 与 `:carlinkreceiver` 独立模块及原生 View 投屏壳 `CarLinkActivity`（兼容 Android 4.2+ API 17，64 位设备可用，32 位车机安全降级提示）；
  - 注册 `ShareLinkService`、`BluetoothLeService`、`WifiApService`、`WifiP2pService` 四大底层服务及 AOA/P2P 广播接收器，并集成 `libusbio.so` JNI 桩解决 AOA 初始化崩溃；
  - 支持 6 位随机 PIN 配对码展示、BLE UnionShare 广播防丢看门狗（30 秒周期自愈）、P2P 忙/超时指数退避重试（10003/10006/10008）、UIBC 多点触控与双指缩放、方向盘方控映射、懒加载音频焦点及安全 Surface 切换；
  - 正式发布包构建期已自动注入 `icar-sdk.dex` 与 `libusbio.so`，安装即用。

### 2. 【重大更新】新增华为 HiCar（OpenHC）全栈接收端框架（华为 / 鸿蒙 / 荣耀）
- **全面打通有线 USB / 无线热点扫码 / 蓝牙无感自动回连架构**：
  - 新增 `:hicarreceiver` 模块与原生 View 投屏界面 `HiCarActivity`，支持 HarmonyOS 4.x 与纯血鸿蒙（NEXT）握手配置切换；
  - 支持有线 USB（华为/荣耀 VID 自动识别，API 23+）、无线 SoftAP 二维码扫码配对与退出自动恢复车机 Wi-Fi（API 26+）、蓝牙自动回连、媒体/导航双声道独立路由、方向盘按键映射及视频卡死看门狗自愈；
  - 严格遵循开源合规零内置私密凭据原则，支持车机端在界面点击「导入凭据」直接加载本地 `openhc-identity.json`（或粘贴 JSON），也支持开发者构建期通过 `openhc.identity.dir` 本地注入。

### 3. 安卓手机互联中心升级与跨协议独占协调
- **全品牌五模车机互联矩阵**：
  - 主界面「安卓手机互联中心」升级整合 **ICCOA CarLink + 华为 HiCar + 百度 CarLife+ + Android Auto**，与主力 **iOS CarPlay** 构成全品牌互联方案；
  - 新增 `MirroringSessionCoordinator` 与 `DiPlaySessionService` 跨协议独占协调机制，切换协议时自动释放前序蓝牙/Wi-Fi P2P/USB 与音频焦点，避免抢占冲突；
  - 全量补齐全部 7 种语言（简中/繁中/英/俄/乌/西/阿）的设置与提示文案。

### 4. 外置 USB 蓝牙待机保持与 0xd 恢复优化
- 支持无线 CarPlay 交接完成后保持外置 USB 蓝牙适配器待机状态，并优化 `0xd` 异常后的自动恢复稳定性。

## 验证

- 版本 `0.4.2` / `versionCode 160`，包名 `com.shihab.diplay`，最低兼容 Android 4.2（API 17）。
- 全量单元测试全部通过：`:carlinkreceiver:testDebugUnitTest`（10 套件 29 项单测）、`:hicarreceiver:testDebugUnitTest`（5 套件 17 项单测）、`:shared`、`:common`（含 `CarLinkSessionBridgeTest`、`SettingsLayoutPolicyTest`、`SettingsTranslationsTest`）、`:home` 全部绿标通过；各模块 Lint 与 Debug/Release 构建校验通过。
