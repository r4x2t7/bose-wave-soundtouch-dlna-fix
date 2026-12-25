# Bose Wave SoundTouch (shelby / lisa) — QQ 音乐 QPlay / DLNA 解锁与替代控制 App

> 适用机型：**Bose Wave SoundTouch Music System（AirPlay 1 款，无蓝牙音频，内部平台代号 `shelby` / `lisa`，SoC TI AM335x）**。
> 实测已打通：QQ 音乐「设备投放」可发现、可连接，DLNA 歌曲地址正常下发并拉流播放；并编写了替代官方旧 App 的现代 UI 安卓控制器 + 手机端一键解锁 QPlay 工具。

![音箱实物](docs/speaker.jpg)

---

## 一、下载全部资源（全部放在 Releases Assets，不放 Git 源码仓库里）

👉 **[前往 Releases 下载 v1.1.0 全部文件](https://github.com/r4x2t7/bose-wave-soundtouch-dlna-fix/releases/tag/v1.1.0)**

| 文件名 | 用途 |
|---|---|
| **`BoseWaveTouch.apk`** | **安卓 App（替代官方 App）**：Spotify 风格深色现代 UI、正在播放/封面/播放状态、音量与 Bass、音源切换、**实时 kHz / kbps 音质显示**；内置手机端**两阶段一键解锁 Root Telnet / QQ 音乐 QPlay**。约 2.8 MB，Android 5.0+ 可装。 |
| `BoseWaveUnlocker.exe` | Windows 电脑端一键解锁工具（双击即用，内嵌 LZO，2 阶段图形界面）。 |
| `Firmware_7.2.21_Official_STU.zip` | 官方原版 7.2.21 `Update.stu`（压缩后约 64 MB，SHA256 已核验，省去 archive.org 直连困难）。 |
| `Stage1_Root_Telnet_Update.zip` | **第一阶段固件**：预打好 telnet 补丁的 `Update_telnet.stu`，可直接上传 `17008` 开启 Root Telnet。 |
| `Stage2_AllInOne_UBI_Image.zip` | **第二阶段固件**：三合一补丁 `ubi_patched.img`（telnet + 45678 + Select URL 修复），用于 root 下写 A/B 备用槽。 |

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
