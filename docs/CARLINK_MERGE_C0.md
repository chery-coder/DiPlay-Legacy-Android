# ICCOA CarLink 接收器并入 DiPlay —— C0/C1/C2 架构与合规清单

本文记录 DiPlay 全品牌互联项目中 **ICCOA CarLink（小米 CarWith / OPPO Car+ / vivo Jovi InCar）** 的模块拆分、AGPL-3.0 许可归属、外置 SDK 注入规范以及关键真机稳定性设计。

---

## 1. 许可证与开源参考归属

- **模块许可证**：`:carlinkreceiver` 胶水层与 `:carlinkcontract` 契约层均遵循 **AGPL-3.0**（与 DiPlay 界面层及 `:autoreceiver` 保持一致）。
- **核心开源参考项目**：
  1. [`PiggyBackBayonet/MiAuto`](https://github.com/PiggyBackBayonet/MiAuto)（**AGPL-3.0**）：与 DiPlay `:autoreceiver` 同源，提供 ICCOA CarLink 无线 BLE 发现 + Wi-Fi P2P、6 位配对码、UIBC 多点触控与 **30 秒重播看门狗** 实测经验。
  2. [`guo-zhc/MiAuto`](https://gitee.com/guo-zhc/MiAuto)（**AGPL-3.0**）：提供两项关键真机修复——**真实画布尺寸测量与横竖屏归序**，以及针对无线建链失败码 `10003`/`10006`/`10008` 的 **指数退避重连**（`1.2s → 2.4s → 4.8s`，封顶 `8s`）。

---

## 2. 模块边界与目录结构

| 模块 / 路径 | 职责 | 依赖与合规特性 |
| :--- | :--- | :--- |
| `:carlinkcontract` | 纯 Kotlin 契约层：`CarLinkState`、`CarLinkAvailability`、`CarLinkConfig`、`CarLinkTouchPointer`/`CarLinkTouchEvent`、`CarLinkCallback`、`CarLinkEngine` | 零 Android 框架依赖、零闭源 SDK 依赖；未来若出现纯净室开源 ICCOA 协议栈，可直接替换实现而不改动 UI |
| `:carlinkreceiver` | Android Library（`minSdk = 17`，AGPL-3.0）：`CarLinkAvailabilityChecker`、`CarLinkSessionManager`、`CarLinkBroadcastWatchdog`、`CarLinkRetryBackoff`、`CarLinkCanvasNormalizer`、`CarLinkUibcCodec`、`ReflectiveCarLinkSdkBridge` | 显式引入 `androidx.room:room-runtime:2.4.3`（ICCOA SDK Peer 持久化表依赖）；仅在本地存在 `stubs/icar-sdk-stubs.jar` 时 `compileOnly` 引入；无外部 SDK 时可正常编译与跑绿全部单测 |
| `common/.../carlink/CarLinkActivity.kt` | 原生 View 投屏界面（兼容 API 17，不用 Compose）：6 位配对码展示、设备广播名称、ABI/SDK 缺失引导、顶部常驻拉手、悬浮胶囊栏（刷新配对码 / 诊断日志 / 返回 DiPlay）、`SurfaceView` UIBC 多点触控透传 | 通过 `CarLinkSessionBridge` 对接 `DiPlaySessionService`（`MODE_CARLINK`）与射频互斥钩子 |

---

## 3. 合规红线与 `local.properties` 外置 SDK 注入规范

1. **严禁向公开仓库提交闭源二进制**：
   - `icar-sdk.dex`、`arm64-v8a/*.so` 及任何受 ICCOA NDA 约束的文件**严禁入库**（与 DiPlay 现有的 `rejectBundledCredentials` 校验和 OpenHC `openhc-identity.json` 机制保持一致）。
2. **本地联调注入方式**：
   - 开发者在本地 `local.properties` 中配置：
     ```properties
     iccoa.sdk.dir=D:/path/to/local-iccoa-sdk
     ```
   - 该目录仅存在于本机（`.gitignore` 忽略），预期包含：
     - `icar-sdk.dex`
     - `lib/arm64-v8a/*.so`
   - 由 `:mobile` 的可选后置任务 `injectIccoaDex` 检测到 `iccoa.sdk.dir` 时自动追加 `classesN.dex` + 打包 `arm64-v8a` `.so` + `zipalign` + `apksigner`；**未配置时自动跳过**，CI 与常规源码构建 100% 绿灯通过。
3. **强制保留 `androidx.room:room-runtime:2.4.3`**：
   - ICCOA SDK 内部使用 Room 维护信任设备（Peer）表，但其 `dex` 未打包 `androidx/room/*`；若缺失该依赖，首次初始化广播将触发 `NoClassDefFoundError`。

---

## 4. 关键工程稳定性策略（C0–C2 已内置）

1. **64 位 ABI 守卫（`CarLinkAvailabilityChecker`）**：
   - 启动前检测 `Build.SUPPORTED_64_BIT_ABIS` 是否包含 `arm64-v8a`，再反射探测 ICCOA SDK 入口类。
   - 32 位老车机（`armeabi-v7a`）或未注入 SDK 的构建均**安全降级**并展示友好引导（32 位提供一键切换「百度 CarLife+」入口），绝不崩溃。
2. **严禁宣称车机热点（`CarLinkConfig` 契约强约束）**：
   - `CarLinkConfig` 构造期强制校验 `require(!advertiseCarHotspot)`，杜绝小米 CarWith / OPPO Car+ 在连接协商 10% 处卡死；无线链路严格走 **BLE 发现 + Wi-Fi P2P**。
3. **30 秒未连接重播看门狗（`CarLinkBroadcastWatchdog`）**：
   - 仅在 `ADVERTISING` / `PAIRING` 状态每 30 秒执行 `stopAdvertising -> startAdvertising`，重新唤起手机端误关的配对弹窗；一旦进入 `CONNECTING` 或 `PROJECTING` 立即挂起，绝不打断会话。
4. **连续建连失败指数退避（`CarLinkRetryBackoff`）**：
   - 覆盖 `10003`、`10006`、`10008`，按 `1.2s → 2.4s → 4.8s → 8s`（上限 `8s`）退避重试，避免与手机端 Wi-Fi P2P Group 回收冲突。
5. **真实画布尺寸归序与安全 Surface 切换**：
   - `CarLinkCanvasNormalizer` 按真实 View 宽高做偶数对齐与横竖屏归序；尺寸或方向变化时安全停渲染、解绑再重初始化。
   - `detachSurface()` 与 Surface 切换均严格遵循 **`stopRendering() -> detachSurface()`** 顺序，根治前后台切换黑屏。
6. **UIBC 真多点触控（`CarLinkUibcCodec`）**：
   - 完整打包所有 active pointer 的 ID 与归一化坐标，支持双指捏合缩放与旋转。

---

## 5. 主 Agent（coordinator）接线清单

主 Agent 在统一收口时只需完成以下 5 处接线：
1. `settings.gradle.kts`：`include(":carlinkcontract")` 与 `include(":carlinkreceiver")`。
2. `common/build.gradle.kts`：`api(project(":carlinkcontract"))` 与 `implementation(project(":carlinkreceiver"))`。
3. `DiPlaySessionService.kt`：补充 `MODE_CARLINK = "carlink"` 分支指向 `CarLinkActivity::class.java`。
4. `common/src/main/AndroidManifest.xml`：注册 `com.shilapi.xcertplay.carlink.CarLinkActivity`（`exported="false"`，`configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode"`）。
5. `DiPlayActivity.kt`：全品牌互联中心卡片点击启动 `CarLinkActivity.intent(this)`（`CarLinkSessionBridge` 已直接对接 `MirroringSessionCoordinator.Protocol.CARLINK` 与 `DiPlaySessionService`）。
