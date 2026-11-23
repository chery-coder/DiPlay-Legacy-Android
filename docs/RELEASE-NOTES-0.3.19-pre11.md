# DiPlay v0.3.19-pre11 — 修复安卓互联双卡片等高对齐与 CarLife 投屏卡启动页问题

本版是 **预发布**（Pre-release）：不会通过自动更新下发，测试用户请手动安装 APK。

---

## 本次更新内容

### 1. 安卓手机互联中心双卡片等高对齐修复
- **外边框严格等高**：横屏模式下将「百度 CarLife+」与「Android Auto」双卡片父容器设为 `isBaselineAligned = false`，两张卡片高度统一为 `MATCH_PARENT`，彻底消除因左侧特性文案换行导致的左右边框一高一低问题；
- **底部按钮行水平齐平**：在特性列表与操作按钮行之间加入 `weight = 1f` 弹性占位，两张卡片底部的操作按钮保持完全水平对齐。

---

### 2. 修复 CarLife 投屏卡在启动 Logo、触摸正常但画面不更新
针对小米等手机在 CarLife+ 从启动 Logo 切入「极致横屏中」地图画面后，车机端一直定格在 `Baidu CarLife+` 图标、但手指拖动屏幕手机端地图正常跟随滑动的问题，完成三层根治：
- **中途中转重新编码指令响应**：`CarLifeSession` 命令循环新增会话中再次到达的 `VIDEO_ENCODER_INIT_DONE` / `VIDEO_ENCODER_READY` 与鉴权消息处理，实时同步新分辨率并立即回发 `VIDEO_ENCODER_START` + `GO_TO_FOREGROUND` + `VEHICLE_FOREGROUND`；
- **完整 Annex-B 访问单元直通**：`pumpVideo` 对已带 Annex-B 起始码的完整 `VIDEO_DATA` 帧直接透传解码器，消除 `AnnexBSplitter` 拆散 `SPS+PPS+IDR` 及扣留尾帧的隐患；
- **解码器动态重配与输出停滞自愈**：`AapVideoDecoder` 实时检测带内 SPS/PPS 变更并自动释放重建 `MediaCodec`（不再把纯 SPS/PPS 当普通视频帧送入）；新增输出停滞检测（连续入队 30 帧且 2 秒无渲染输出时自动重置解码器并通过 `CarLifeSession.requestVideoReset()` 请求手机重发关键帧）。

---

## 构建与发布文件校验

| 项 | 值 |
| --- | --- |
| Release 标题 | `DiPlay v0.3.19-pre11 — 修复安卓互联双卡片等高对齐与 CarLife 投屏卡启动页问题` |
| 标签（Tag） | `v0.3.19-pre11` |
| 文件名 | `DiPlay-v0.3.19-pre11-hudtest-debug.apk` |
| 包名 | `com.shihab.diplay.hudtest`（**可与正式版共存**） |
| 文件大小 | 30,599,773 字节 (29.18 MB) |
| SHA-256 | `556b213eea8bda870204f7044751bc1e9dd985fdbf4ad9cc3638b2870facfae0` |
| 校验文件 | `checksums/DiPlay-v0.3.19-pre11-hudtest-debug.apk.sha256` |
