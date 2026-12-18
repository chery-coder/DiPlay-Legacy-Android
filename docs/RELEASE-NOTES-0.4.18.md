# DiPlay v0.4.18 — 修复 4 KiB 页老车机闪退，支持自定义导航压低音量与校时抗跳时

## 更新内容

- **修复 v0.4.17 在部分 4 KiB 页老车机上无限黑屏闪烁的问题（Gitee IL3MOB）。** 保留原生库 16 KiB `PT_LOAD` 对齐以兼容新系统，同时将 `PT_GNU_RELRO` 对齐恢复为 4 KiB（`-Wl,-z,common-page-size=4096`），并在发布校验脚本中同时检查 4 KiB 与 16 KiB 页边界，避免 Android 4.x–6.0 等 4 KiB 页设备加载 `libopus_microphone.so` 等原生库时触发链接器越界崩溃循环。
- **新增「导航播报时音乐音量」自定义调节（Gitee IL2357）。** 在 **「设置 → 音频」** 新增 0%–100%（默认 20%，步进 5%）实时生效滑块与快捷加减按钮，同时作用于 CarPlay `duckAudio` 指令、系统音频焦点闪避与播报压低逻辑，无需重连即可适配不同车机声道混音比例。
- **优化车机校时跳变场景下的无线重连与超时稳定性（Gitee IL3K5F）。** 将无线 iAP2 `StartSession` 重发计时、蓝牙后台引导等待、ARP/蓝牙/RFCOMM/SDP 超时以及实时定位新鲜度判断从系统墙上时钟切换为单调时钟（`System.nanoTime()`），避免老车机断电后 RTC 归零并突然前跳校时导致提前超时或误触发重发。
- **核心架构模块拆解。** 拆解整理 `CarPlayHostActivity`、`DiPlayActivity`、`CarPlayController` 等大类为高内聚独立模块，保持 Android 4.2/4.4 Dalvik 类加载兼容性与完整单元测试覆盖。

## 验证与适用范围

保留 Android 4.2 和 4.4 的安装支持。已在本地完成全部单元测试、Lint 检查以及 4 KiB / 16 KiB 原生库 RELRO 页对齐自动化校验；实际车机表现仍受系统 ROM、热点与蓝牙驱动差异影响。建议在安全停车状态下实测冷启动进入投屏、导航播报时音乐压低比例调节以及校时后的连接稳定性。如遇问题请附车机型号、系统版本、手机型号与「设置 → 诊断」导出的完整日志（分享前隐去隐私信息）。

## 下载与校验

- 安装包 `DiPlay-v0.4.18-legacy-release.apk`
- 校验文件 `DiPlay-v0.4.18-legacy-release.apk.sha256`
