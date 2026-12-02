# DiPlay v0.4.8 — 三星车联适配、浏览器投屏同机直投与 iOS 侧载支持

## 主要新增与改进

- **新增三星车联（Samsung CarLink / One UI CarLife+）适配**：
  - 支持三星 One UI 车联协议配置（`CarLifeProfile.SAMSUNG_CARLINK`）、独立 TCP 音频通道切换、`MD_INFO` 三星设备识别与蓝牙配对回复（`MD_BT_PAIR_INFO` → `HU_BT_PAIR_INFO`）；
  - 新增三星无线发现（UDP 7999 信标与热点网段扫描）、导航/音乐/电话硬键映射（`KEY_NAVI` / `KEY_MEDIA` / `KEY_PHONE`）及主界面/设置入口。
- **新增浏览器投屏模式（支持 Android & iOS 接收与触屏反控）**：
  - 内置局域网 HTTP + WebSocket（RFC 6455）+ fMP4（ISO-BMFF）实时推流服务（默认端口 `8899`，支持端口自动回退与二维码扫码接入），兼容车机浏览器、iOS 17.1+ Safari（`ManagedMediaSource` + `srcObject` + 自动播放兜底）及桌面浏览器；
  - 支持浏览器端触屏反控（点击/滑动手势与主页/返回/导航/音乐/语音/媒体切歌按键）及 Web Audio PCM 伴音转发开关。
- **按 CarWithin 架构实现 CarLife 2.0 加密握手与本机同机直投（`127.0.0.1`）**：
  - 新增纯 Kotlin/API 17+ 兼容的 CarLife 2.0 身份挑战/MD5 证明、RSA-2048 公钥交换与 AES/ECB/PKCS5Padding 内容加密（兼容 OPPO `Car+` 8.6.8+、CarWith、三星车联与百度 CarLife+）；
  - 浏览器投屏页新增「本机车联直投（Car+ / CarLife+ / 三星）」入口，启动后自动拉起系统 `Car+`（`com.oplus.ocar/.CarlifeActivity`）并连接 `127.0.0.1:7240` 推流至局域网浏览器；
  - 修复 `CarPlayHostActivity` 在无 iPhone 接入时提前注册浏览器投屏目标导致的误报「正在请求视频关键帧」问题。
- **新增 iOS 侧载无签名 `.ipa` 云端打包配置（Codemagic）**：
  - 新增 `codemagic.yaml`（`ios-sideload-ipa` 工作流），支持基于 CarWithin iOS 工程一键构建 arm64 无签名侧载包 `DiPlay-CarWithin-iOS-unsigned.ipa`。

## 下载与校验

- Android 安装包：`DiPlay-v0.4.8-legacy-release.apk`
- Android 校验文件：`DiPlay-v0.4.8-legacy-release.apk.sha256`
- iOS 侧载无签名包：`DiPlay-CarWithin-iOS-unsigned.ipa`
- iOS 校验文件：`DiPlay-CarWithin-iOS-unsigned.ipa.sha256`
