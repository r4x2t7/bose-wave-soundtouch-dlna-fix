# Bose Wave SoundTouch 改造工具集 v1.4.0（最新）

本版本把 Mac 端在真机上验证通过的 **QPlay v5.1 修复**合并进主项目，并更新安卓 APP 到 **WaveTouch v1.4.0**（versionCode 5）。

## 本版核心更新

### 1. QPlay v5.1 修复（源码位于仓库 `qplay-v5.1/`）
- **进度条拖动真正生效**：原厂 `UpnpSource` 的 `HandleAvtSeek_` 是空实现；v5.1 通过 `wave-bridge` 把 `REL_TIME/ABS_TIME` 换算成 MP3 字节偏移并让 APServer 用 HTTP Range 从新位置重新拉流（暂停时拖动保持暂停）。真机实测 320kbps CBR MP3 拖到 2:36 / 3:07 / 3:17，解码器实际从 6,240,000 / 7,480,000 / 7,880,000 字节读取。
- **切下一曲不再断开**：修正 QQ 音乐下发 256/257 字节长 URL 时原厂 `GetMediaInfo` 的 `CurrentURI` 仍可能指向上一首的问题；支持预排 `NextURI` 曲终自动衔接。真机实测同一连接内连切 4 次不再取消订阅，连续两次自然播完都自动进入下一首。
- **新守护更克制**：不再根据 AUX 状态自动按电源键，也不改写用户选择的音源；音频仍由 Bose 自己拉取，修复程序不转发音乐。
- 维护工具：`qplay-v5.1/wave.py status|install|restore`（默认 192.168.10.5，可用 `--ip` 指定）。仅适配本台 7.2.21、已打原 v4 补丁、设备 ID `000C8ADBE1B2` 的 Wave SoundTouch。

### 2. 安卓 APP WaveTouch v1.4.0
- 新增 QPlay v5.1 状态识别：参数页显示「QPlay 修复版本：v5.1（进度条跳转 + 长地址下一曲修复）运行中/已安装未激活」。
- **防覆盖保护**：检测到 `/mnt/nv/qplay51/wave-bridge` 后，自动禁用旧版 v4 守护的「安装/修复并开启守护」与「停止守护」，避免把 v5.1 覆盖回 v4；阶段 2 也会跳过旧版附加组件写入。
- 延续 v1.3.0：全参数挖掘页（Wi-Fi SSID/信号/掩码/网关/DNS/CPU/内存/APServer 状态等）、改名、语言切换、网络自检、SSDP + 子网自动发现、真实 kHz/kbps 显示。

### 3. 固件与工具
- 官方原版 7.2.21 `Update.stu`（SHA256 `2cfad67deb1c1d47b7001cd061c9bdc4c3425ca900a25916e7249594a336c221`）
- 阶段 1 Root Telnet 固件 `Stage1_Root_Telnet_Update.zip`、阶段 2 三合一 UBI `Stage2_AllInOne_UBI_Image.zip`
- 配套内核 `linux_patched.uimage`
- Windows 一键解锁工具 `BoseWaveUnlocker.exe`
- 旧版增量包 `QPlay_Gapless_AntiNoise_Patch.zip`（仅用于未安装 v5.1 的旧设备；**已装 v5.1 的设备不要运行，会覆盖回 v4**）

## 下载资产

| 文件 | 说明 |
|---|---|
| `BoseWaveTouch.apk` | 安卓 APP v1.4.0（3,916,523 字节，SHA256 `c15b5eb1a42eba78af2a98ef3e63a6b3f36e5d53ca2fd02a0f4c18cf198bc539`） |
| `Bose_QPlay_v5.1.zip` | QPlay v5.1 修复包（Go 源码、汇编补丁、预编译 `wave-bridge.gz`、`wave.py`、安装/回退脚本、验证记录） |
| `BoseWaveUnlocker.exe` | Windows 电脑端一键解锁工具（阶段 1/2） |
| `Firmware_7.2.21_Official_STU.zip` | 官方原版 7.2.21 STU |
| `Stage1_Root_Telnet_Update.zip` | 阶段 1：解锁 Root Telnet 的 STU |
| `Stage2_AllInOne_UBI_Image.zip` | 阶段 2：三合一 UBI 镜像（telnet + 45678 + Select URL 修复） |
| `linux_patched.uimage` | 7.2.21 配套内核 |
| `QPlay_Gapless_AntiNoise_Patch.zip` | 旧版 v4 增量补丁（历史兼容，v5.1 设备勿用） |

> 历史版本 v1.1.0 / v1.0.0 保留作为存档，最新代码与发布请以本 v1.4.0 为准。
