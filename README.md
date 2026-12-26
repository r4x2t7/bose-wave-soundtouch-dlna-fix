# Bose Wave SoundTouch (shelby / lisa) — QQ 音乐 QPlay / DLNA 解锁与替代控制 App

> 适用机型：**Bose Wave SoundTouch Music System（AirPlay 1 款，无蓝牙音频，内部平台代号 `shelby` / `lisa`，SoC TI AM335x）**。
> 实测已打通：QQ 音乐「设备投放」可发现、可连接，DLNA 歌曲地址正常下发并拉流播放；并编写了替代官方旧 App 的现代 UI 安卓控制器 + 手机端一键解锁 QPlay 工具。

![音箱实物](docs/speaker.jpg)

> **QPlay v5.1 合并版（2026-12-26，Mac 端修复，当前推荐）**：已合并 Mac 端在真机上验证通过的 `QPlay v5.1`（源码与安装包见仓库 [`qplay-v5.1/`](qplay-v5.1/)，Release 资产 `Bose_QPlay_v5.1.zip`）：
> - **进度条拖动真正生效**：原厂 `HandleAvtSeek_` 是空函数（返回成功但没把目标位置传给播放器）。v5.1 通过 `UpnpSource` 的独立副本（仅在内存中临时 bind mount，不改系统分区、不改原文件）把 `REL_TIME/ABS_TIME` 换算成 MP3 字节偏移并让 APServer 以 HTTP Range 从新位置重新拉流；暂停时拖动保持暂停，继续播放才从新位置出声。已用真实 320kbps CBR MP3 在真机上验证（拖到 2:36/3:07/3:17 分别实际读取 6,240,000 / 7,480,000 / 7,880,000 字节）。
> - **下一曲不再断开**：根因是 QQ 音乐下发的 URL 为 256/257 字节长地址时，原厂 `GetMediaInfo` 的 `CurrentURI` 可能还指向上一首，手机轮询发现后立即取消投播订阅。v5.1 的 Go 守护 `wave-bridge`（监听 18093，通过 iptables DNAT 接管 45678）实时校正 `CurrentURI`/`TrackURI` 并支持预排 `NextURI` 曲终衔接。真机实测同一连接内手动连切 4 次、连续两次自然播完都自动进入下一首。
> - **新守护更克制**：不再根据 AUX 状态自动按电源键，也不改写用户选择的音源；旧守护中这两项行为停用。修复程序不转发音乐，音频仍由 Bose 自己读取。
> - **⚠️ 重要**：v5.1 复用了 `/mnt/nv/qplay_fix_daemon.sh` 这个路径，旧版 WaveTouch v1.3.0 的「安装/修复并开启守护」或旧版 `QPlay_Gapless_AntiNoise_Patch.zip` 会把它覆盖回 v4。**v1.4.0 版 APP 已加入检测保护**：发现 v5.1 后自动禁用旧版守护的安装/停止，只读显示 v5.1 状态；阶段 2 也不会覆盖 v5.1。管理 v5.1 请用 `qplay-v5.1/wave.py status|install|restore`。
>
> **v1.3.0 全参数挖掘版（2026-12）**：新增第三个标签页「**参数与设置**」，把音箱底层真正有用的参数全部挖出并可视化，无意义/空值字段一律不加：
> - **Wi-Fi 实况（BCO 无线芯片级）**：当前连接的 SSID、信号强度等级（Excellent / Good / Marginal / Weak 分档）、加密方式（AES/WPA2）、DHCP 状态、子网掩码、网关 IP、DNS 服务器、网络连接类型。
> - **硬件与固件档案**：主控 SCM 固件完整版本、功放板固件版本（SpeakerPackage `04.01.00`）、无线模块固件版本（SMSC/BCO）、机身序列号（`K416...`）、产品序列号、双 MAC（主控 + 无线模块）。
> - **系统运行状态（Root 下）**：CPU 当前/最高频率与调速器（默认锁在 300 MHz 会自动恢复显示）、系统 1/5/15 分钟负载、可用/已用内存、开机运行时长、音频引擎 APServer 实时播放/缓冲状态、当前拉流服务器域名、AirPlay 音频时间线延迟偏移值。
> - **实用设置功能**：给音箱改名（`POST /name` 同步到 QQ 音乐与 AirPlay 列表）、屏幕语言一键切换（简体中文/英文/繁体中文，支持全部 25 种语言代码）、**一键网络自检**（自动测试音箱 IP 获取、DNS 解析、外网 Ping、云端服务器连接）、连播与消噪守护在线安装/启动/停止管理。
> - **正在播放页增强**：新增实时音频流 URL 显示（长按直接复制音频流地址）。
>
> **v1.2.0 更新**：
> 1. **修复 QPlay 播完一曲提示「设备断开」**：固件 `UpnpSource` 原本 `SetAVTransportURI` 只等 **2.56 秒**拉流，超时直接回 UPnP `501 (Action Failed)`，QQ 音乐收到 501 即判设备断开重连；现已延长为 **10 秒**且超时也返回 `200 OK`，同时新增常驻**自动连播与消噪守护脚本**（预发 `NextURI` 时自动无缝衔接下一曲）。
> 2. **根除“不播放时有齿轮卡住声（随音量变化）”**：根源是 DLNA 播完后 BoseApp 自动恢复到 `AUX` 空线路源播放 `aux://stream.pcm` 模拟输入底噪；现已修复持久化默认源为静音的 `AIRPLAY`，并由守护脚本自动拦截空闲 `AUX` 空源自激。
> 3. **APP 按键全部修好**：修正固件真实按键名（`PREV_TRACK` / `NEXT_TRACK` 而非 `PREVIOUS` / `NEXT`），控制命令严格单线程下发、每个请求独立短连接，绝不被 `/select` 慢响应堵死；AirPlay/AUX 切换全部秒响应。
> 4. **采样率/码率实测显示**：重写 Telnet 客户端（持久会话 + 唯一回显结束标记），直接从 `APServer` 解码器实时日志读取 `44.1 kHz · 320 kbps`（或 MP3/FLAC 流头解析）。
> 5. **跨网段全自动发现**：新增 SSDP 组播发现 + 手机当前 Wi-Fi 子网自适应扫描，打开 App 或点【自动搜索】即可在任何家庭网络自动找到音箱，无需手输 IP。
> - 已解锁 Root 的用户无需重刷机，直接下载 Release 里的 **`QPlay_Gapless_AntiNoise_Patch.zip`** 运行里面的 `python patch_qplay_now.py <音箱IP>` 即可原地升级连播补丁和消噪守护；或直接安装新版 **`BoseWaveTouch.apk`**（签名已固定，支持直接覆盖安装）。

---

## 一、下载全部资源（全部放在 Releases Assets，不放 Git 源码仓库里）

👉 **[前往 Releases 下载 v1.4.0 全部文件（最新）](https://github.com/r4x2t7/bose-wave-soundtouch-dlna-fix/releases/tag/v1.4.0)**

| 文件名 | 用途 |
|---|---|
| **`BoseWaveTouch.apk`** | **安卓 App（替代官方 App）**：Spotify 风格深色现代 UI、正在播放/封面/播放状态、音量与 Bass、音源切换、**实时 kHz / kbps 音质显示**；内置手机端**两阶段一键解锁 Root Telnet / QQ 音乐 QPlay**。约 2.8 MB，Android 5.0+ 可装。 |
| `BoseWaveUnlocker.exe` | Windows 电脑端一键解锁工具（双击即用，内嵌 LZO，2 阶段图形界面）。 |
| `Firmware_7.2.21_Official_STU.zip` | 官方原版 7.2.21 `Update.stu`（压缩后约 64 MB，SHA256 已核验，省去 archive.org 直连困难）。 |
| `Stage1_Root_Telnet_Update.zip` | **第一阶段固件**：预打好 telnet 补丁的 `Update_telnet.stu`，可直接上传 `17008` 开启 Root Telnet。 |
| `Stage2_AllInOne_UBI_Image.zip` | **第二阶段固件**：三合一补丁 `ubi_patched.img`（telnet + 45678 + Select URL 修复），用于 root 下写 A/B 备用槽。 |
| **`QPlay_Gapless_AntiNoise_Patch.zip`** | **v1.2.0 连播与消噪增量补丁（旧版）**：仅用于还没装 v5.1 且已开启 Root Telnet 的设备；**已装 v5.1 的设备不要再运行它，会覆盖回 v4**。 |
| **`Bose_QPlay_v5.1.zip`** | **v5.1 真机验证修复包（推荐）**：进度条拖动跳转 + 256/257 字节长地址下一曲修复 + 新连播守护；内含 Go 源码 `bridge/`、汇编补丁 `native/`、`wave.py` 维护工具、安装/回退脚本与验证记录。仅适配这台 7.2.21 原 v4 环境的 Wave SoundTouch。 |

> 本仓库 Git 源码目录里**不包含任何 Bose 原厂固件二进制**，所有固件二进制均发布在 GitHub Releases 的 Assets 中。

---

## 二、安卓 App：WaveTouch（替代官方 App）

### 功能亮点

1. **Spotify 风现代 UI**：深色底 + 标志绿强调色、圆角大封面、双标签（`正在播放` / `QPlay 解锁工具`），无任何广告/账号登录/云服务依赖。
2. **正在播放信息**：自动读取 `8090` SoundTouch API 的 `/info`、`/now_playing`、`/volume`、`/bass` 以及 `45678` UPnP AVTransport 状态，显示曲目、歌手、专辑/电台名、封面图片、播放/暂停状态、播放进度与总时长。
3. **音质显示（kHz / kbps）**：
   - **已解锁 Root（默认）**：通过本机 telnet 读取音箱音频服务 `APServer` 解码器日志中的真实解码参数（例如 QQ 音乐实测 `44.1 kHz · 320 kbps`）。
   - **未解锁时**：直接从当前音频流 URL 抓头部字节解析 MP3/FLAC 帧头得到真实采样率与码率。
4. **控制功能**：播放 / 暂停 / 上一首 / 下一首 / 停止、音量滑条、静音、Bass 低音调节、常用音源（CD/本地、AirPlay 1、AUX 线路、网络电台、唤醒/待机）一键切换。
5. **手机直接给音箱解锁 QPlay（不依赖电脑）**：在「QPlay 解锁工具」页点击阶段 1 / 阶段 2 按钮即可：
   - 阶段 1：APP 内已预置 3 段等长预压缩 UBIFS 补丁节点（仅 5.4 KB），在手机本地把官方 `Update.stu` 原地替换节点并重算 CRC32（无需 Python / LZO 库），再通过 HTTP POST 上传到音箱 `17008` 并等重启验证 root。
   - 阶段 2：在手机本地生成完整三合一 UBI 镜像，并通过 telnet 启动音箱 `ubiformat` 从手机临时 HTTP 服务器拉取写入 **A/B 备用槽**（同时刷入配套内核到备用内核分区），写后挂载逐字节校验补丁，通过后自动切换 `bootcmd` 重启。

### 关于“安卓是否也能给设备解锁 QPlay”

**完全可以。** 解锁协议只用了普通局域网 TCP/HTTP：
- 阶段 1 是向 `http://音箱IP:17008/update.html` POST 一个 `multipart/form-data`（字段名 `filename`）的 STU 文件。
- 阶段 2 是在 telnet 23 端口执行 root shell 命令，并开手机临时 HTTP 服务让音箱用自带的 `wget` 拉取镜像写入备用槽。

整个过程手机与音箱连同一个 Wi-Fi 即可（不要开手机 AP 热点隔离）。

### 自己重新编译 APK

`android/` 下附带了 `build_apk.py`，**不需要 Gradle / Maven 联网下载任何库**（纯 Java 用系统 Android API 编写），只要有 JDK 17 和 Android SDK `build-tools 35.0.0` / `platforms;android-35`：

```bash
python android/build_apk.py "你的Android SDK路径"
```

---

## 三、为什么原版 QQ 音乐连不上这台音箱？

| 层 | 问题 | 说明 |
|---|---|---|
| 1 | **BCO/SMSC 模块拦截端口 8091** | 主控（AM335x）与无线模块通过 USB CDC 以太网相连，BCO 对 LAN 只转发 **≥32768 端口 + 少量白名单**。UPnP MediaRenderer 默认在 **8091**，BCO 直接拒收。 |
| 2 | **SSDP M-SEARCH 回复不稳定** | 固件的 30 秒批处理定时器使 M-SEARCH 回复常发给设备自身，但 **SSDP NOTIFY (ssdp:alive) 组播每 ~30 秒正常广播到局域网**，QQ 音乐靠 NOTIFY 发现设备。 |
| 3 | **固件 `Select(url)` 空地址 bug** | `HandleAvtSetURI_` 把裸 URL 传给 `CExtAudioInterface::Select`，而后者用 `ProtoToMarkup::FromXML` 解析 `TrackInfo` XML，失败导致发给 APServer 的 `url=` 为空串 → QQ 音乐报“网络错误”。 |
| 4 | **`Update.stu` 无数字签名** | STU 只有 CRC32 校验，因此可以自行打补丁并重算 CRC 后刷入。 |

补充：
- **“未通过 TME Connect 认证，部分受限”**：是 QQ 音乐对未授权音箱品牌的提示，实测仍会下发带签名的 `.mp3` 播放地址。之前不能播是因为第 3 条空 URL bug；修复后能正常拉流。
- **CD 模式**：CD 音频不经过 `UpnpSource` 补丁代码。如果之前测试中 CD/所有源没声，是因为手动调试时杀掉 `scmmond` 导致 `APServer` 退出后无人守护，重启设备即可恢复。

---

## 四、硬件参数摘要（详见 [docs/HARDWARE.md](docs/HARDWARE.md)）

| 项目 | 参数 |
|---|---|
| SoC | TI Sitara AM335x ES2.0（Cortex-A8 r2p2，600 MHz，可调 300/600/800） |
| 内存 | 128 MB DDR |
| 闪存 | 256 MB SLC NAND（Micron MT29F2G08ABBEAH4），UBI/UBIFS，A/B Ping-Pong 双槽 |
| 音频 | TI TLV320AIC3256 + Bose `snd_shelby` 驱动 |
| 显示 | 128×100 SPI OLED |
| 内核 | Linux 3.2.0+（ARMv7） |

---

## 五、源码结构

```
android/                 安卓 App WaveTouch 源码（纯 Java，零第三方依赖）+ 离线构建脚本
app/bose_unlocker.py     Windows 电脑端一键工具源码
tools/                   Python 命令行构建/刷机工具
skill/bose-wave-soundtouch/  AI Agent 用 Skill（含 SKILL.md 和 bose_tool.py）
docs/                    教程帖（中英双语）、硬件参数、HomeKit / Home Assistant 规划
```

## 六、后续：HomeKit / Home Assistant

- **Home Assistant（HA）**：安装官方 Bose SoundTouch 集成（走 8090 API）+ HomeKit Bridge 即可把音箱接入 iPhone「家庭」App 与 Siri。
- **Apple HomeKit（HAP 协议）**：后续计划基于已解锁的 root telnet，在音箱本地运行轻量 HAP 守护进程直接暴露给 HomeKit。详见 [docs/HOMEKIT.md](docs/HOMEKIT.md)。
