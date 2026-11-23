# DiPlay v0.3.19-pre4 — 百度 CarLife 纯无线连接（Wi-Fi/热点直连）与全链路老旧车机兼容升级

本版是 **预发布**（Pre-release）：不会通过自动更新下发，测试用户请手动安装 APK。

---

## 本次更新内容

### 1. 百度 CarLife 纯无线连接（Wi-Fi / 热点 Socket 直连）
彻底解耦底层 ADB 会话通道，引入轻量化纯 TCP Socket 传输引擎，支持车机与手机在同一局域网（连接同一 Wi-Fi 或手机开启热点车机连接）下纯无线互联：
- **三通道直接建立**：直接连接手机端 CarLife 官方监听端口：
  - `7240`（CMD 命令控制通道）
  - `8240`（VIDEO 视频硬解流通道）
  - `9340`（CTRL 触摸与按键通道）
- **传输层抽象设计**：设计统一传输通道接口 `CarLifeTransport` / `CarLifeStream`，同时支持 `CarLifeSocketTransport`（无线 Socket 直连）与 `CarLifeAdbTransport`（有线 USB / ADB 隧道）。
- **显式 IPv4 寻址与防网络不可达**：针对部分 Android 低版本或车机网络栈默认尝试 IPv6 寻址导致抛出 `ENETUNREACH (Network is unreachable)` 的问题，显式解析 IPv4 地址并绑定，保障无线直连高稳定性。

---

### 2. 多场景局域网 IP 自动发现与灵活手动配置
为了让车机在各种无线车载网络拓扑下无需繁琐配置即可自动发现手机，实现了多场景自动探测机制：
- **热点网关自动探测**：若手机作为 Wi-Fi 热点、车机作为 Client，自动优先探测默认网关（如 `192.168.43.1`）；
- **ARP 表动态解析**：若车机开热点、手机接入，通过解析 `/proc/net/arp` 动态定位手机局域网 IP；
- **UDP 7999 局域网广播监听**：车机被动监听官方 CarLife `"CarlifeHost"` 广播信标，毫秒级捕获手机 IP；
- **模拟器网关候选支持**：自动适配开发测试场景（`10.0.2.2`）；
- **待机界面一键交互与偏好持久化**：
  - 待机与断连界面新增 **【重试连接】**、**【设置手机 IP】** 与 **【返回 DiPlay】** 操作按键；
  - 提供弹窗式 IP 输入对话框，记忆上一次连接成功的手机 IP 并自动保存至本地偏好设置。

---

### 3. 视频硬解码双向心跳与推流链路保活
针对官方百度 CarLife App 推流机制中对视频连接的心跳要求：
- **双向视频心跳响应**：在 `VIDEO` 通道实时侦测并回应官方 `0x00020002`（`VIDEO_HEARTBEAT`）心跳包，防止手机端 MediaCodec 编码推流管道因超时挂起；
- **后台心跳定时维持**：会话保活线程定期向视频通道发送心跳，确保推流流水线持续稳定、不黑屏不卡死；
- **H.264 Annex-B 关键帧平滑重组**：强化 NAL 起始码分片组装，保障实时解码与画面零花屏。

---

### 4. 老旧车机系统（Android 4.2+ API 17）深度向后兼容
确保在车机系统版本参差不齐（老旧硬件运行 Android 4.2 / Jelly Bean MR1，API 17）的环境下 100% 稳定运行：
- **MediaCodec 视频解码向下兼容**：`MediaCodec.getInputBuffer(int)`（API 21+ 引入）在 Android 4.2~4.4 系统上平滑回退为 `inputBuffers[index]`，根治低版本车机 `NoSuchMethodError` 崩溃；
- **系统版本守卫安全化**：`MediaFormat.KEY_PRIORITY`（API 23+ 引入）增加系统版本判定守卫，低版本车机安全忽略；
- **全屏沉浸式 UI 兼容**：Android 4.2 系统对 `SYSTEM_UI_FLAG_IMMERSIVE_STICKY`（API 19 引入）做安全降级适配，采用 `SYSTEM_UI_FLAG_LOW_PROFILE` + 全屏隐藏导航栏，保证老车机桌面与导航栏正常隐藏；
- **版本守卫统一采用 realSdkInt()**：消除部分老车机厂商魔改系统引发的 SDK 版本判断偏差。

---

### 5. 双模拟器自动化启动脚本修复与端到端实测闭环
- **桌面双模拟器脚本修复**：正规化转换 `启动双模拟器并连接.bat` 为标准 Windows CRLF 换行符，新增 `chcp 65001 >nul`，并在启动流程中自动建立 7240 / 8240 / 9340 端口映射并自动调起 DiPlay 无线 CarLife 界面；
- **双端真机/模拟器联调实测**：车机模拟器（API 30）与手机模拟器（API 34 运行官方正版百度 CarLife App）通过纯 TCP Socket 端口直连，视频实时稳定解码呈现，车机端点击与滑动事件毫秒级回传手机端，页面切换流畅无误。

---

## 构建与发布文件校验

| 项 | 值 |
| --- | --- |
| Release 标题 | `DiPlay v0.3.19-pre4 — 百度 CarLife 纯无线连接（Wi-Fi/热点直连）与全链路老旧车机兼容升级` |
| 标签（Tag） | `v0.3.19-pre4` |
| 文件名 | `DiPlay-v0.3.19-pre4-hudtest-debug.apk` |
| 包名 | `com.shihab.diplay.hudtest`（**可与正式版共存**） |
| 文件大小 | 30,484,340 字节 (29.07 MB) |
| SHA-256 | `30507c28520ba342cdb94e20f48ef010fbe89ba3d0f1f2d5263e2b6a4625377e` |
| 校验文件 | `checksums/DiPlay-v0.3.19-pre4-hudtest-debug.apk.sha256` |
