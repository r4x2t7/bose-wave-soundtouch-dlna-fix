# Bose Wave SoundTouch (shelby / lisa) 开启 QQ 音乐 QPlay / DLNA 的完整逆向与固件补丁

> 让一台 2014 年的 **Bose Wave SoundTouch（AirPlay 1 版，固件 7.2.37）** 支持 QQ 音乐「设备投放 / QPlay」的 DLNA 推送。
> 已实测：**QQ 音乐能搜索到设备并显示“已连接”，`SetAVTransportURI` 正常下发歌曲 URL，音箱可拉流播放。**

## 🚀 小白一键工具（免安装，Windows 双击即用）

**下载**：到 [Releases 页面](https://github.com/r4x2t7/bose-wave-soundtouch-dlna-fix/releases) 下载 `BoseWaveUnlocker.exe`（已内嵌所有依赖，无需装 Python）。

打开后只有两个按钮，按顺序点就行：
1. 输入音箱 IP（或点「扫描局域网音箱」自动找 IP），点 **【① 阶段 1：解锁 Root Telnet】** —— 自动下载/校验官方 7.2.21 固件（国内下载失败可在代理栏填 `http://127.0.0.1:7897`）、打 telnet 补丁、上传到 17008 并等它重启验证 root。
2. 阶段 1 成功后，点 **【② 阶段 2：开启 QQ 音乐 DLNA】** —— 自动打三合一补丁、自检 MD5、写入 A/B 备用槽、刷后挂载校验无误再切回重启。
3. 完成后打开 **QQ 音乐 → 我的 → 设备投放（QPlay）**，约 30 秒出现 `LISA - 你的音箱名`，点连接即可。

> 刷机全程保持音箱**通电**；原系统保留在另一个 A/B 槽里可回退。
> 第二阶段分步教程帖（中英双语）：
> - [Stage 1: 解锁 Root Telnet（中文 + English）](docs/stage1_root_telnet_post.md)

### AI Agent Skill（DeepSeek Harness / Claude Code 兼容 SKILL.md 规范）

本仓库自带 Skill：`skill/bose-wave-soundtouch/SKILL.md`（内置 CLI 脚本 `scripts/bose_tool.py` + 绿色 `lzo.pyd`）。
- **DSH 本地安装**：把整个 `skill/bose-wave-soundtouch` 目录复制到 `~/.dsh/skills/` 下，重启/刷新会话后，在对话里提到“Bose Wave SoundTouch 改 QQ 音乐 / 解锁 root”会自动加载本 Skill。
- 命令行手动调用示例：
  ```bash
  python skill/bose-wave-soundtouch/scripts/bose_tool.py scan
  python skill/bose-wave-soundtouch/scripts/bose_tool.py info --host 192.168.10.5
  ```

### 后续接入 HomeKit / Home Assistant

见 **[docs/HOMEKIT.md](docs/HOMEKIT.md)**：
- **最快方式（不用刷机）**：Home Assistant（HA）里装官方 `Bose SoundTouch` 集成（走本机 `8090` API），再开 `HomeKit Bridge` 桥接，iPhone「家庭」App 和 Siri 就能控制音量/音源/开关。
- 如果你说的“苹果那个 HA 协议”指的是 **Apple HomeKit（HAP 协议）** 本身，后续也支持直接在音箱上用 root 跑一个轻量 HAP 服务（工具里已预留 HomeKit 标签页）。

![音箱实物](docs/speaker.jpg)

## 效果

![QQ音乐已连接](docs/qqmusic_connected.jpg)

设备在局域网内的 DLNA/UPnP MediaRenderer 对 QQ 音乐可见、可连、可接收播放地址。

---

## 一、为什么原版 QQ 音乐连不上这台音箱？

排查下来是**四层叠加的问题**，缺一不可：

| 层 | 问题 | 说明 |
|---|---|---|
| 1 | **BCO/SMSC 模块拦截端口 8091** | 音箱主控（AM335x）与无线/AirPlay 模块（BCO/SMSC）通过 USB CDC 以太网相连。BCO 对 LAN 做端口转发，**只转发 ≥32768 的端口和少量白名单**（23/80/82/443/1024/8080/8090/17000/17004/17008/40000-40020/50204 等）。UPnP MediaRenderer 默认在 **8091**，BCO 直接拒收，SSDP 里广播的 `Location` 指向 8091 但连不上。 |
| 2 | **SSDP 的 M-SEARCH 回复不正常** | 固件的 Allegro SSDP 栈有 30 秒批处理定时器/槽位限制，M-SEARCH 回复常常发给设备自己（`192.168.10.5`）而不是控制点。但设备**每 ~30 秒周期性发送的 SSDP `NOTIFY (ssdp:alive)` 组播能正常到达局域网**，QQ 音乐可以靠 NOTIFY 发现设备。 |
| 3 | **固件 `Select(url)` 空 URL bug** | `CMediaRenderer::HandleAvtSetURI_` 把裸 URL 直接传给 `CExtAudioInterface::Select(url)`；但 `Select` 内部调用 `ProtoToMarkup::FromXML(url, TrackInfo*)`，把参数当 **protobuf TrackInfo 的 XML** 解析。裸 URL 解析失败，最后发给音频服务 `APServer` 的是 **空 URL**（日志 `SetUrl ... url=, result=false`），QQ 音乐随即报“网络错误”。 |
| 4 | **`Update.stu` 更新包只校验 CRC32，无签名** | `SoftwareUpdate` / `SoftwareUpdateInstaller` 没有链接 OpenSSL 验签。STU 只有三层 CRC32：前导 CRC、块头 CRC、payload CRC。`SoftwareUpdateValidator` 验证的是服务器下发的 XML 清单。因此可以**改包重算 CRC 刷入**。 |

另外补充两点实测结论：

- **“未通过 TME Connect 认证，部分受限”**：这是 QQ 音乐/腾讯侧对未授权音箱品牌的提示。实测中 QQ 音乐依然会给音箱下发带签名的 `.mp3` 播放地址（`http://aqqmusic.tc.qq.com/...mp3?guid=...&vkey=...`）。之前播不了是因为第 3 条的空 URL bug，修复后 URL 能正确给到 APServer。至于腾讯是否对某些高音质格式限流，由 QQ 音乐侧决定，与音箱固件无关。
- **CD 模式/“机械卡住声”排查**：刷机本身不会影响 CD。过程中出现的 CD/音频失声和硬件保护静音，是手动调试时 `killall scmmond` 导致 **APServer 崩溃后无人拉起**（CD 和 DLNA 共用 APServer 音频通道）以及按键触摸 ADC 超量程保护静音（`tscafe_interrupt: TSCADC_IRQENB_OUT_OF_RANGE panic muteoutn amps`）造成的。**让 scmmond 正常启动设备即可恢复 CD**。如果你的光盘播放卡顿，多半是光头/盘片老化（读盘路径完全不走 UpnpSource 补丁代码）。

---

## 二、硬件与系统参数（实测读取）

内部代号 **shelby-lisa**（`/proc/cpuinfo` Machine 为 `shelby`，dmesg 打印 `The board is a Shelby-lisa.`），详细参数见 **[docs/HARDWARE.md](docs/HARDWARE.md)**，摘要如下：

| 项目 | 参数 |
|---|---|
| 型号 | Bose Wave SoundTouch（Wave SoundTouch Music System，AirPlay 1 版，无蓝牙音频） |
| SoC | TI Sitara **AM335x ES2.0**，ARM Cortex-A8 r2p2（ARMv7-A，NEON / VFPv3） |
| CPU 频率 | 600 MHz 运行（cpufreq 支持 300 / 600 / 800 MHz，governor=performance） |
| 内存 | **128 MB DDR**（可用 124 MB） |
| 闪存 | **256 MB SLC NAND** — Micron **MT29F2G08ABBEAH4**（2Kb page 2KB，block 128KB），UBI/UBIFS |
| PMIC | TI TPS65910（I²C `3-002d` / `3-0012`），24C02 EEPROM（`1-0050`），电池监测 `batmon`（`1-000b`） |
| 音频 | **TI TLV320AIC3256** DAC（内核模块 `snd_aic3256`）+ Bose `snd_shelby` 驱动 + `abl` 模块 |
| 显示 | SPI OLED，128×100（`ssdspi` framebuffer） |
| 网络架构 | 主控 `eth0` 是通过 **USB CDC 以太网** 连到 BCO/SMSC 模块（MAC `00:0C:8A:DB:E1:B2`）；BCO（LAN MAC `00:0C:8A:DB:E1:B7`）负责 Wi-Fi/以太网/AirPlay 和 NAT 转发 |
| 内核 | Linux **3.2.0+ #52**（Bose 编译，GCC 4.5.3），U-Boot `2012.10-04334-g5752a96` |
| 原版固件 | SCM `7.2.37.19575.1125106`，AirPlay/SMSC `I2014101420409423; B201306111041 081008C 2014101420409423` |
| 补丁后固件 | 基于官方 **7.2.21.18505.1022282** rootfs（与补丁内核配套，稳定且能打三处补丁） |
| 主要端口 | 80 初始设置页 / 1024 AirPlay RTSP / 8080 WebSocket / 8090 SoundTouch API / **45678 补丁后的 DLNA HTTP** / 17000 CLI(TAP) / 17004 实时日志 / 17008 固件上传 / 23 telnet |

### 关键服务进程（由 `scmmond` 守护）

```
init -> scmmond -> BoseApp (8090 API / UI / 源状态机), APServer (音频通道/CD/DLNA 解码), UpnpSource (DLNA/UPnP), WebServer, CLIServer (17000/17004), SoftwareUpdate (17008), ABLServer
```

---

## 三、补丁内容（三合一）

全部打在官方 **7.2.21.18505.1022282** 的 `Update.stu` 里：

1. **`/etc/init.d/telnetd`**：把 `test -e /etc/remote_services ... || exit 0` 等长替换为一行合法空操作 `true #...`，使 telnetd 开机自启，root 空密码直接登录。
2. **`/opt/Bose/UpnpSource` 端口**：`DLNATask::StartAllegro_` 里传给 `Allegro::Wrapper::Startup(ip, 8091)` 的字面量 `0x1F9B` 改为 `0xB26E`（**45678**）。SSDP 的 `Location` 和 HTTP 服务会自动跟随该端口变为 `http://<ip>:45678/XD/BO5EBO5E-F00D-F00D-FEED-...`。
   - 位置：文件偏移 `0x128314`（`9b 1f 00 00` → `6e b2 00 00`）。
3. **`UpnpSource` 的 `CExtAudioInterface::Select` 修复**：把 `0x141AF8` 处解析 `FromXML` 的 4 条指令替换为直接把 URL `assign` 到 `TrackInfo.url_`（`std::string*`）再跳回原生流程：
   ```asm
   ldr r5, [sp, #0x78]     ; r5 = TrackInfo.url_ (std::string*)
   mov r1, r4              ; r1 = 传入的 URL 字符串参数
   mov r0, r5
   bl  std::string::assign ; TrackInfo.url_.assign(url)
   ```
   随后原函数把 `TrackInfo.url_` 赋给 `AudioServerMsgSetURL.url_` 并发给 APServer。TrackInfo 的构造/析构完全保持原生，内存安全。
   - 位置：文件偏移 `0x139AF8`，16 字节替换：
     `04 00 a0 e1 58 10 8d e2 00 20 a0 e3 1f 3f 03 eb`
     → `78 50 9d e5 04 10 a0 e1 05 00 a0 e1 6a dc fe eb`
   - 重压缩 LZO9 恰好 **2740 字节**，与 UBIFS 原节点压缩长度完全一致，因此可以**原地替换节点数据 + 重算节点 CRC32**（内核 crc32 约定：`(zlib.crc32(node[8:nlen]) ^ 0xFFFFFFFF)`），不需要改动 UBIFS 索引树。

---

## 四、完整刷机步骤（两阶段，已在真机验证）

### 准备

- 电脑安装 Python 3 + `python-lzo`（`pip install python-lzo`）。
- 下载官方 Bose Wave SoundTouch 固件 **7.2.21** 包 `AirPlay 1 [WST] 7.2.21.zip`（内含 `Update.stu`，大小 **95,118,823** 字节）。
- 音箱与电脑在同一局域网；全程保持通电，不要断电。

> ⚠️ **注意刷机顺序**：直接给 7.2.37 设备上传带补丁的 7.2.21 STU，或者从 7.2.21 的 17008 页二次上传 STU，都可能遇到 `SW_UPDATE_START_NOT_ALLOWED` 或流超时。下面的“先拿 root，再用 root 写双槽 NAND”的方法最稳。

### 阶段 1：刷入 telnet 补丁包，获得 root shell

```bash
python tools/make_telnet_stu.py Update.stu -o Update_telnet.stu
python tools/flash_stu.py Update_telnet.stu
```

- 上传需要几分钟（约 95 MB），完成后音箱会自动重启进入更新，再等约 2 分钟。
- 重启后检查 telnet 是否开放：

```bash
python tools/telnet_cmd.py "id" "cat /proc/cmdline" "cat /etc/FS_VERSION"
# uid=0(root) ... root@lisa:root#
```

### 阶段 2：生成三合一 UBI 镜像并写入另一个 A/B 槽

本仓库的 `tools/patch_ubi.py` 输出与实测正在运行的镜像**逐字节一致**（MD5：`cd570769c852150e4ff05c69eb86c3fe`）：

```bash
python tools/patch_ubi.py Update.stu -o ubi_patched.img
# 输出: inode 905 / inode 291 block 296 / block 313 三处节点修改成功
# 输出 MD5: cd570769c852150e4ff05c69eb86c3fe
```

现在设备运行的是阶段 1 写入的槽（假设在 **Pong：mtd9 / `ubi.mtd=9`**）。我们把三合一镜像写到**另一个槽（Ping：mtd8）**，再切回 Ping 启动。Ping 槽的内核（mtd6）在阶段 1 已写成 7.2.21 内核（与镜像配套）。

在电脑上起一个临时 HTTP 服务（让设备自己拉取镜像，避免依赖上传接口）：

```bash
python -m http.server 8000
```

在设备的 root shell（或用 `telnet_cmd.py`）里执行（把 `192.168.10.200` 换成你电脑在局域网的 IP）：

```bash
# 1. 确认当前从哪个槽启动（root=ubi0:rootfs ubi.mtd=9 表示当前在 Pong/mtd9，目标写 mtd8）
cat /proc/cmdline

# 2. 准备 fw_setenv（固件自带 fw_printenv，只读；软链同名二进制即可写环境变量）
ln -sf /usr/bin/fw_printenv /mnt/nv/fw_setenv

# 3. 流式写入另一个槽（mtd8 = File System Ping）
wget -O - http://192.168.10.200:8000/ubi_patched.img | ubiformat /dev/mtd8 -f - -S 74973184 -y

# 4. 确认 mtd6 内核与补丁内核一致（阶段 1 的 STU 会把 mtd6 写成 7.2.21 内核；若不确定可核对前 64 字节 uImage 头）
dd if=/dev/mtd6 bs=4096 count=1 2>/dev/null | hexdump -C | head -3

# 5. 切换 bootcmd 到 Ping 并强制重启（普通 reboot 在这台机器上容易卡在 runlevel 6，用 reboot -f 最可靠）
/mnt/nv/fw_setenv bootcmd "run nand_boot"
sync
busybox reboot -f
```

> 如果你当前在 Ping（`ubi.mtd=8`）启动，则把上面的 `mtd8` 换成 `mtd9`、`bootcmd` 改为 `"run nand_boot2"`。

### 刷后验证

```bash
# 电脑执行：45678 返回 200 的 UPnP 设备描述 XML
curl http://192.168.10.5:45678/XD/BO5EBO5E-F00D-F00D-FEED-000C8ADBE1B2
```

- 描述中的服务路径为 `/XD/BO5EBO5E-F00D-F00D-FEED-000C8ADBE1B2/...`，SOAP 控制地址为 `/UD/...?0`（RenderingControl）、`?1`（ConnectionManager）、`?2`（AVTransport）。
- 打开 **QQ 音乐 → 我的 → 设备投放（QPlay）**，约 30 秒内（等一次 SSDP NOTIFY 广播周期）会出现 **`LISA - 电竞房`**（名字前半段是固件写死的 `LISA`），点击连接即可。

### 回退

本方案利用 A/B 双槽，**另一个槽仍保留刷机前的系统**：

- 切回另一槽：在 root shell 执行 `/mnt/nv/fw_setenv bootcmd "run nand_boot2"`（或 `"run nand_boot"`）后 `busybox reboot -f`。
- 若已无法进系统，U-Boot 也可通过串口/U盘方式刷回（`fw_env.config` 在 `/etc/fw_env.config`，环境变量位于 mtd5）。

---

## 五、调试技巧

- **17000 Bose CLI（TAP）**：TCP 直连 17000，回显提示符 `->`。常用命令：
  - `sys reboot`（优雅重启）、`sys power`、`sys list sources`、`swupdate abort`、`loglevel 7`
  - 注意：**不要手动 `scm restart UpnpSource`**，容易卡死进程，需要 `sys reboot` 恢复。
- **17004 实时日志**：TCP 直连即可收到 DPrint 日志流。跨重启抓开机日志需要每 2 秒强制重连一次。
- **手动调试 UpnpSource 时**：必须先 `killall scmmond` 防止它守护拉起旧进程，同时留意 **APServer 也需要 scmmond 守护**；测试完记得恢复 scmmond 或重启，否则 CD/音频无声。

## 目录结构

```
tools/
  make_telnet_stu.py   阶段 1：生成只改 telnetd 的 Update.stu（重算全部 STU CRC）
  flash_stu.py         阶段 1：向 17008/update.html 上传 STU（multipart 字段名 filename）
  patch_ubi.py         阶段 2：生成三合一补丁 UBI 镜像（内置极简 UBIFS 节点扫描与 LZO 重压缩）
  telnet_cmd.py        通用 telnet root 命令执行辅助工具
docs/
  HARDWARE.md          硬件参数、端口/进程架构、BCO 端口转发规则、踩坑细节
  speaker.jpg          实物图
  qqmusic_connected.jpg QQ音乐“已连接”截图
```
