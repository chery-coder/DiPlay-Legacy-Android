# OpenHC（华为 HiCar）并入 DiPlay —— M0/M1 架构与合规清单

本文记录将开源华为 HiCar 车机接收端架构引入 DiPlay（作为独立库模块 `:hicarreceiver` + 原生 View 壳 `HiCarActivity`）的许可证归属、凭据零入库规范、API 门控策略以及主工程接线清单。

---

## 1. 上游来源与开源协议（GPL-3.0）

- **架构与协议参考**：
  - [`GGBondLab/OpenHC`](https://github.com/GGBondLab/OpenHC)（纯 Kotlin/JVM 协议分层 `:core:{common,nearby,auth,dmsdp,hisight,session}` + Android `:platform`）
  - [`LinkeZhang/OpenHC`](https://github.com/LinkeZhang/OpenHC)（社区分支：HarmonyOS 4.x 握手差异与低版本 Android 兼容参考）
- **许可证**：**GNU General Public License v3.0 (GPL-3.0)**。
  - 与 DiPlay 已合并的 `:autoreceiver`（AGPL-3.0）和 `:common` 兼容。
  - `:hicarreceiver` 内所有源码均保留 GPL-3.0 版权头与来源注明。
- **相对上游的有意差异**：
  - 不引入 Jetpack Compose UI，避免包体膨胀并保持 DiPlay `minSdk = 17` 兼容；界面统一由 `common/.../hicar/HiCarActivity.kt` 采用原生 View 实现。
  - 不打包任何私密凭据或闭源二进制。

---

## 2. 模块边界与对外入口

| 模块 / 文件 | 职责 | 对外入口类 |
| :--- | :--- | :--- |
| `:hicarreceiver` | OpenHC 协议门面、凭据加载与校验、API 门控、状态机与桥接契约 | `com.shilapi.xcertplay.hicarreceiver.HiCarReceiverFacade`<br/>`com.shilapi.xcertplay.hicarreceiver.HiCarIdentityStore`<br/>`com.shilapi.xcertplay.hicarreceiver.HiCarCompatibility`<br/>`com.shilapi.xcertplay.hicarreceiver.HiCarSessionState`<br/>`com.shilapi.xcertplay.hicarreceiver.HiCarSessionListener`<br/>`com.shilapi.xcertplay.hicarreceiver.HiCarTransportBridge` |
| `:common` (`hicar/`) | 原生 View 投屏 Activity（USB/无线切换、6 位连接码、凭据导入引导、多点触控透传、方向盘键、实时日志与胶囊控制栏） | `com.shilapi.xcertplay.hicar.HiCarActivity` |

---

## 3. `openhc-identity.json` 凭据合规与加载优先级

**红线：严禁将任何私密 `openhc-identity.json` 提交至 Git 仓库或内置进公开发行分支。**

`HiCarIdentityStore` 按以下严格优先级加载并校验（必填：`deviceId`、`modelId` 以及有效认证凭据字段）：

1. **优先级 1（运行时用户导入）**：`<filesDir>/openhc/openhc-identity.json`
   - 车机端在 `HiCarActivity` 检测到缺失凭据时展示「导入凭据」入口，支持 API 19+ 系统文件选择器（`ACTION_OPEN_DOCUMENT`）与全版本 JSON 粘贴校验后原子落盘。
2. **优先级 2（构建期本地注入）**：`assets/openhc-identity.json`
   - 在 `hicarreceiver/build.gradle.kts` 中支持通过以下任意一种**仅限本地**方式将目录挂载为 `assets`：
     - 环境变量 `OPENHC_IDENTITY_DIR`
     - `local.properties` 配置 `openhc.identity.dir=/path/to/local-openhc-dir`
     - 本地忽略目录 `.private/openhc-identity`
3. **均缺失时**：返回结构化 `IdentityLoadResult.MissingIdentity`，状态机进入 `HiCarSessionState.WAITING_IDENTITY`，不崩溃、不静默失败。
4. **日志脱敏**：所有诊断日志仅调用 `HiCarIdentity.redactedSummary()`，严禁输出私钥/证书/完整设备 ID。

---

## 4. API 级别门控策略（`minSdk = 17`）

DiPlay 必须持续兼容老款车机（Android 4.2–5.x），`HiCarCompatibility` 对不同传输模式执行严格门控：

| 传输模式 | 最低系统要求 | 低版本行为 |
| :--- | :--- | :--- |
| 有线 USB（`HiCarTransportMode.USB`） | **Android 6.0 (API 23+)** | API 17–22 返回 `HiCarError.CODE_UNSUPPORTED_SDK` 并展示清晰系统版本提示，安全降级不崩溃 |
| 无线扫码 / 蓝牙自动回连（`WIRELESS_QR` / `BLUETOOTH_AUTO`） | **Android 8.0 (API 26+)** | API 17–25 安全拦截无线模式；API 23–25 自动推荐使用有线 USB |

---

## 5. 主工程接线清单（供 Coordinator 统一合入）

1. **`settings.gradle.kts`**：添加 `include(":hicarreceiver")`。
2. **`common/build.gradle.kts`**：添加 `implementation(project(":hicarreceiver"))`。
3. **`common/src/main/AndroidManifest.xml`**（或 `mobile` 清单）：注册 `com.shilapi.xcertplay.hicar.HiCarActivity`（`exported="false"`，与 `CarLifeActivity` 一致的横屏/configChanges 配置）。
4. **`DiPlaySessionService.kt`**：新增 `MODE_HICAR` 前台保活模式并路由通知点击回 `HiCarActivity`。
5. **`DiPlayActivity.kt`**：在安卓互联中心卡片点击入口调用 `HiCarActivity.intentForAuto(this)` / `intentForUsb(this)` / `intentForWireless(this)`。
