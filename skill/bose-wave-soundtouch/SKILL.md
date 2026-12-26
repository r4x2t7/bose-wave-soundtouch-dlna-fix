---
name: bose-wave-soundtouch
description: "管理并逆向改造 Bose Wave SoundTouch（AirPlay 1 老款，代号 shelby/lisa，AM335x）音箱：两阶段开启 QQ 音乐 QPlay/DLNA、解锁 Root Telnet、读写 A/B NAND 双槽固件、排查无声/端口拦截/空 URL bug，并预留 HomeKit(HAP)/Home Assistant 接入。用户提到 Bose Wave SoundTouch、老 Bose 音箱 QQ 音乐连不上、QPlay、8091/45678、telnet root 解锁、17008 刷机时使用。"
---

# Bose Wave SoundTouch（shelby / lisa）改造 Skill

适用硬件：Bose Wave SoundTouch（AirPlay 1 款，无蓝牙，Linux AM335x，平台代号 `shelby`，变体 `lisa`）。

## 1. 核心结论（先读，少走弯路）

这台音箱 QQ 音乐投不了有 **三层原因**，缺一不可：

1. **BCO/SMSC 无线模块拦截端口 8091**：主控通过 USB CDC 以太网（`eth0`）接 BCO 模块上 LAN，BCO 只转发 **≥32768 端口 + 白名单低端口**（8090、17000、17004、17008、40000-40020 等）。UPnP 默认 8091 被拦 → 需把 UpnpSource 端口改为 **45678**。
2. **固件 `Select(url)` 空地址 bug**：`HandleAvtSetURI_` 传裸 URL 给 `CExtAudioInterface::Select`，但 `Select` 内部用 `ProtoToMarkup::FromXML` 解析 `TrackInfo` XML，解析失败后给 APServer 发送 `url=` 空串（QQ 音乐报“网络错误”）→ 需打 16 字节 `assign` 补丁。
3. **SSDP M-SEARCH 回复乱**：Bose Allegro 栈 30 秒批处理回复，但 **SSDP NOTIFY（ssdp:alive）组播正常到局域网**，QQ 音乐可据此发现。

补充事实：

- `Update.stu` **无数字签名，只有三层 CRC32**（前导 CRC +0x10，块 payload CRC +0x118，块头 CRC +0x120）。
- 普通重启在打了补丁的系统上容易卡 `init [6]`，在 root shell 里用 **`busybox reboot -f`** 最稳。
- **不要**手动 `scm restart UpnpSource`，也不要轻易 `killall scmmond`（APServer 会失去守护，CD 和音频都会失声）。
- “未通过 TME Connect 认证，部分受限”是腾讯侧提示，实测 QQ 音乐仍会下发签名 mp3 地址，只要 Select URL 补丁生效就能拉流播放。

## 2. 内置脚本用法（`scripts/bose_tool.py`）

执行前先切到 Skill 目录或用绝对路径。Windows 下用 `python`（脚本同目录已附带 `lzo.pyd`）。

### 扫描与查看设备

```bash
python scripts/bose_tool.py scan
python scripts/bose_tool.py info --host <音箱IP>
```

### 阶段 1：解锁 Root Telnet（root 空密码，开机自启）

1. 准备官方原版 `Update.stu`（7.2.21，大小 95,118,823，SHA256 `2cfad67deb1c1d47b7001cd061c9bdc4c3425ca900a25916e7249594a336c221`）。
   自动下载源（国内可配代理 `http://127.0.0.1:7897`）：
   `https://archive.org/download/bose-soundtouch-software-and-firmware/Firmware/2013-2015_No_Bluetooth/Airplay-1_Wave_SoundTouch/Airplay-1_WST_07.02.21.zip`
2. 生成补丁 STU：

   ```bash
   python scripts/bose_tool.py build-stage1-stu --stu Update.stu -o Update_telnet.stu
   ```

3. 上传到 `http://<IP>:17008/update.html`（multipart 字段名 `filename`，不要带 `Expect: 100-continue`）。也可用仓库/发布页的 `BoseWaveUnlocker.exe` 点击阶段 1。
4. 等上传与重启（约 5~8 分钟），验证：

   ```bash
   python scripts/bose_tool.py telnet --host <音箱IP> --cmd "id" --cmd "cat /proc/cmdline"
   ```

### 阶段 2：开启 QQ 音乐 DLNA（三合一补丁写入备用 A/B 槽）

1. 生成三合一 UBI 镜像（必须输出 `md5=cd570769c852150e4ff05c69eb86c3fe`）：

   ```bash
   python scripts/bose_tool.py build-stage2-ubi --stu Update.stu -o ubi_patched.img
   ```

2. 确认当前槽位：`cat /proc/cmdline` 里 `ubi.mtd=8` 则备用槽是 **mtd9**、启动脚本 `run nand_boot2`；`ubi.mtd=9` 则备用槽是 **mtd8**、启动脚本 `run nand_boot`。Ping 槽内核（mtd6）需为 7.2.21 内核（阶段 1 已写入；若当前在 Pong 且 mtd6 未知，确保 stage1 是从 7.2.37 刷到 7.2.21 Ping 的流程）。
3. 推送、写闪存、校验、切槽并自动重启：

   ```bash
   python scripts/bose_tool.py push-ubi --host <音箱IP> --img ubi_patched.img --target-mtd <8或9> --boot "run nand_boot 或 run nand_boot2"
   ```

4. 重启后等约 2 分钟，验证：

   ```bash
   python scripts/bose_tool.py info --host <音箱IP>
   ```

   要求：`45678 OPEN`、23/8090 OPEN；若 APserver 40013 没在监听则不要继续播放，检查 `ps | grep APServer`。

## 2.5 QPlay v5.1（2026-12-26 Mac 端真机验证，当前推荐）

- 源码与安装包在仓库 `qplay-v5.1/`（Release 资产 `Bose_QPlay_v5.1.zip`）。仅适配这台 7.2.21、已打原 v4 补丁、设备 ID `000C8ADBE1B2` 的 Wave SoundTouch。
- **进度条拖动**：原厂 `HandleAvtSeek_` 是空实现；v5.1 的 Go 守护 `wave-bridge`（监听 18093，iptables DNAT 接管 45678）在 `SetAVTransportURI` 前把 `REL_TIME/ABS_TIME` 换算为 MP3 字节偏移写入 `/tmp/qplay_fix/offset`，由临时 bind mount 的 `UpnpSource.seek` 副本读取偏移并让 APServer 用 HTTP Range 重拉。
- **下一曲不再断开**：QQ 音乐下发 256/257 字节长 URL 时原厂 `GetMediaInfo` 的 `CurrentURI` 可能还指向上一首；bridge 实时校正 `CurrentURI`/`TrackURI`，并在自然曲终时衔接预排的 `NextURI`。
- **新守护更克制**：不再根据 AUX 状态自动按电源键，也不改写用户选择的音源。
- 维护：`python3 qplay-v5.1/wave.py status|install|restore`（默认 IP 192.168.10.5，可用 `--ip` 改）。
- **注意**：v5.1 复用 `/mnt/nv/qplay_fix_daemon.sh` 路径，旧版 v4 守护脚本（`QPlay_Gapless_AntiNoise_Patch.zip` 或旧 WaveTouch v1.3.0 的“安装/修复并开启守护”）会覆盖回 v4；v1.4.0+ APP 已加检测保护，检测到 `/mnt/nv/qplay51/wave-bridge` 后禁用旧版守护安装/停止，阶段 2 也跳过旧组件写入。

## 3. 排错速查

- **23 端口不通**：可能低功耗深度待机，先让用户按电源键开机；或阶段 1 未完成/上传超时。查日志 `logread | grep SoftwareUpdate | tail -30`。
- **17008 报 SW_UPDATE_START_NOT_ALLOWED**：更新状态卡住，17000 CLI 发 `swupdate abort` 后重启。
- **QQ 音乐显示“网络错误”**：telnet 里 `logread | grep -E 'SetUrl|UpnpAudioIF' | tail -20`，若看到 `url=,`（空）说明 Select 补丁没生效；若 URL 完整但 `result=false` 或拉流超时，是 QQ 链接过期/网络拉流失败，重试推送。
- **CD 或所有源都没声**：telnet 执行 `ps | grep -E 'APServer|scmmond' | grep -v grep`，APServer 不在则重启设备（让 scmmond 正常拉起）。也可用 SoundTouch API 发 `MUTE`/`VOLUME_UP` 检查静音。

## 4. 后续扩展：HomeKit（苹果 HAP 协议）与 Home Assistant

用户说“苹果那个 ha 协议”时，先区分：
- **Home Assistant（HA）**：装 HA 后添加官方 **Bose SoundTouch** 集成（走 8090 API），再开 **HomeKit Bridge** 桥接到 iPhone「家庭」App。这是推荐、零风险路线。
- **Apple HAP 本地配件**：如用户要求脱离 HA 直接在音箱上跑 HAP 服务，可交叉编译静态 Go/C HAP 守护进程（ARMv7 soft-float/arm5，体积控制在几 MB）放 `/mnt/nv`，调用本机 `localhost:8090` 控制开关/音量/音源，并在 A/B init 脚本自启。注意 128MB 内存限制。
