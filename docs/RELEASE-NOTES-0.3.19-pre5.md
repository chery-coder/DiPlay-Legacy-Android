# DiPlay v0.3.19-pre5 — 双轨互联（AAP 桌面 + CarLife）全链路落地、音频多通道接入与方控适配

本版是 **预发布**（Pre-release）：不会通过自动更新下发，测试用户请手动安装 APK。

---

## 本次更新内容

### 1. 安卓互联双轨战略全链路落地（AAP 桌面轨 + 百度 CarLife 轨）
完整兑现 `docs/ANDROID_AUTO_PLAN.md` 规划，构建兼顾外版手机与国产主流机型的分层双轨互联能力：
- **原生车载大屏轨（AAP 协议 + AARE / 官方 AA 车机服务器）**：
  - 支持免 Google 服务的 AARE 客户端，通过纯 Kotlin 自研 AAP 栈渲染原生虚拟车载屏；
  - 待机界面新增 **【设置手机 IP】**（弹窗输入手机 IP，支持输入手机热点默认 `192.168.43.1` 或局域网 IP，并自动持久化记忆到本地偏好）；
  - 支持车机监听模式（默认 TCP 5277）与车机拨号连接模式，自由适配开发者车机服务器与 AARE。
- **高普适国产手机轨（百度 CarLife+）**：
  - 手机端从主流应用商店直接安装正版百度 CarLife App，插线或连接 Wi-Fi / 热点即连；
  - 支持纯 TCP Socket 无线连接（7240 控制 / 8240 视频 / 9340 触控）与 ADB 隧道连接。

---

### 2. 音频通道打通：MEDIA 音乐与 TTS 导航双路音频接入
彻底解决投屏“有画面无声音”的痛点：
- **CarLife 媒体流与导航流接线**：
  - 异步建立 `MEDIA`（端口 9240）与 `TTS`（端口 9241）双通道，不阻碍主视频解码推流初始化；
  - 响应 `MEDIA_INIT`（动态协商采样率、声道与采样位深）并接入高性能音频播放队列；
  - 响应 `TTS_INIT`（导航语音流）独立输出，确保导航播报与背景音乐清晰稳定；
  - 增强会话生命周期管理，优雅停止播放器并释放底层音频资源。

---

### 3. 多功能方向盘与面板物理按键（方控）映射打通
针对车载驾驶场景，完成 Android 按键事件到车机标准 HardKey 的双向映射：
- **方控常用按键全支持**：
  - 媒体控制：播放 / 暂停（`KEYCODE_MEDIA_PLAY_PAUSE`）、下一曲（`KEYCODE_MEDIA_NEXT`）、上一曲（`KEYCODE_MEDIA_PREVIOUS`）；
  - 基础操作：返回（`KEYCODE_BACK`）、主页（`KEYCODE_HOME`）、确认（`KEYCODE_DPAD_CENTER` / `ENTER`）；
  - 方向按键：上 / 下 / 左 / 右（`KEYCODE_DPAD_*`）；
  - 音量控制：音量加（`KEYCODE_VOLUME_UP`）、音量减（`KEYCODE_VOLUME_DOWN`）、静音（`KEYCODE_VOLUME_MUTE`）；
  - 通讯与语音：电话接听（`KEYCODE_CALL`）、电话挂断（`KEYCODE_ENDCALL`）、语音助手唤起（`KEYCODE_VOICE_ASSIST`）；
- 物理按键与方向盘按键直接下发到手机端 CarLife / AAP，无需频繁点按屏幕，行车更安全。

---

### 4. 老旧车机系统（Android 4.2+ API 17）安全适配
- **版本守卫统一纠正**：设置页「连接」卡片解除先前硬编码的 API 21 限制，统一采用 `realSdkInt() >= 17` 判定，使老旧 Android 4.2+ 车机设备亦能完整使用 Android Auto 桌面；
- **全屏沉浸式安全降级**：`AndroidAutoActivity` 全屏机制针对低版本系统提供 `SYSTEM_UI_FLAG_LOW_PROFILE` 优雅降级，防止在 Android 4.2~4.3 老车机上引发异常。

---

### 5. 双模拟器桌面脚本升级（全端口一键映射）
- 更新桌面脚本 `启动双模拟器并连接.bat`：
  - 自动映射 CarLife 端口（7240 / 8240 / 9340 / 9240 / 9241）与 Android Auto 端口（5277）；
  - 标准 CRLF 换行规整与 UTF-8 编码，实现双端无缝一键测试。

---

## 构建与发布文件校验

| 项 | 值 |
| --- | --- |
| Release 标题 | `DiPlay v0.3.19-pre5 — 双轨互联（AAP 桌面 + CarLife）全链路落地、音频多通道接入与方控适配` |
| 标签（Tag） | `v0.3.19-pre5` |
| 文件名 | `DiPlay-v0.3.19-pre5-hudtest-debug.apk` |
| 包名 | `com.shihab.diplay.hudtest`（**可与正式版共存**） |
| 文件大小 | 30,488,661 字节 (29.08 MB) |
| SHA-256 | `973c303b75b81dbb5dff7926388eab6ca5d9096da6b74235de4c1b978b03dc17` |
| 校验文件 | `checksums/DiPlay-v0.3.19-pre5-hudtest-debug.apk.sha256` |
