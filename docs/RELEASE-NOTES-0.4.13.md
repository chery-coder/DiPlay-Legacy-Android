# DiPlay v0.4.13 — 修复 SurfaceView 侧边栏自动隐藏导致的触控横向偏移与 Android 6.0 免 ADB 自动开热点

## 主要修复

- **修复老车机 `SurfaceView` 模式下 CarPlay 触控横向偏移一个侧边栏宽度（#IL1C0F）**：
  - 在 Android 4.2/4.4 等使用 `SurfaceView`（硬件图层渲染）的车机上开启「自动隐藏侧边栏」时，系统合成器会将负左边距（如 `-153 px`）钳制回 `X=0` 绘制完整画面，而触控映射仍按放大平移后的坐标计算，导致每次点击固定右偏一个侧边栏宽度；
  - 现将侧边栏负边距平移限定在 `TextureView`（GPU 矩阵变换）模式下生效，`SurfaceView` 下保持 1:1 坐标严格对齐。
- **支持 Android 6.0（API 23）非比亚迪车机免 ADB 自动开启车机热点（#IL2357）**：
  - 将免 ADB 热点直启支持范围由 `API <= 22` 扩展至 `API <= 23`（覆盖联发科 MT3561 等 Android 6.0 车机），在「设置 → 连接」打开「自动开启车机热点」时自动引导授予系统「修改系统设置（`WRITE_SETTINGS`）」权限；
  - 调用 `WifiManager.setWifiApEnabled` 时优先传入 `getWifiApConfiguration()` 已保存热点配置，提升联发科 Android 6.0 固件启动成功率。

## 下载与校验

- 安装包：`DiPlay-v0.4.13-legacy-release.apk`
- 校验文件：`DiPlay-v0.4.13-legacy-release.apk.sha256`
