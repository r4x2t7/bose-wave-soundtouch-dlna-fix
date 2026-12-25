# Stage 1: Unlock Root Telnet on Bose Wave SoundTouch (shelby / lisa) — 两阶段解锁第一步

> 适用设备：Bose Wave SoundTouch Music System（AirPlay 1 版，内部平台代号 **shelby / lisa**，SoC **TI Sitara AM335x**，固件 7.2.x）
> Target: Bose Wave SoundTouch Music System (AirPlay 1 only, codename `shelby` / `lisa`, TI Sitara AM335x).

![speaker](speaker.jpg)

---

## 中文说明

很多老款 Bose Wave SoundTouch（2013–2015 年 AirPlay 1 款，无蓝牙）在最新 QQ 音乐里**找不到设备 / 无法 QPlay 投放**。这台机器其实自带完整的 Linux + DLNA MediaRenderer，只是默认被几个设计/bug 挡住了。这个系列分两步走：

- **第 1 步（本篇）**：给系统打开 **Root Telnet（23 端口）**，拿到永久 root shell。
- **第 2 步**：在 root 权限下把 DLNA 的 `UpnpSource` 端口改到 **45678**（绕过无线模块的端口转发封锁），并修复固件自身的 `Select(url)` 空地址 bug，让 QQ 音乐正常点播。

### 为什么能刷自定义固件？

逆向 `SoftwareUpdate` 和 `SoftwareUpdateInstaller` 二进制可知：

- Bose 的 STU 固件容器（`Update.stu`）**没有数字签名校验**。`libcrypto` 只被 `libcurl` 用于 HTTPS，`SoftwareUpdateValidator` 只解析服务器下发的 XML 清单。
- STU 包只有三层 **CRC32**：文件头前导 CRC、每个块头前 0x120 字节的 CRC、每个块 payload 的 CRC32。只要重算 CRC，刷机器就会接受。
- 默认 `/etc/init.d/telnetd` 会在 `/etc/remote_services` 不存在时 `exit 0`。我们把它等长替换成一行合法空操作 `true #...`，重启后 telnetd 就会在 runlevel 5 自启。`/etc/passwd` 中 root 本来就是**空密码**。

### 操作步骤

1. 下载官方固件 **7.2.21**（`Airplay-1_WST_07.02.21.zip`，内含 `AirPlay 1 [WST] 7.2.21/Update.stu`，95,118,823 字节，SHA256 `2cfad67deb1c1d47b7001cd061c9bdc4c3425ca900a25916e7249594a336c221`）。
2. 运行 `tools/make_telnet_stu.py`（或直接双击我打包好的 `BoseWaveUnlocker.exe` 点【① 阶段 1】），脚本会：
   - 解压并取出 `ubi.img`，在 UBIFS 里把 `/etc/init.d/telnetd` 的条件行替换为等长的 `true #4V2/t5Y7HYHxRr#uidjo` + 47 空格 + `\n`（整段 LZO9 重压缩后仍是 280 字节，节点长度不变）；
   - 重算 UBIFS 节点 CRC、ubi.img 块 CRC、STU 前导 CRC；
   - 把 `ubi.img` 块头版本号改成 `7.2.38.19576.1125107`，避免设备以“7.2.21 版本过低/降级”拒绝安装。
3. 上传到 `http://<音箱IP>:17008/update.html`（multipart 字段名必须为 `filename`）。约 5 分钟上传完，设备自动进入 Update 状态并重启，再等约 2 分钟。
4. 验证：

```bash
telnet <音箱IP>
# login: root   (直接回车，无密码)
# id -> uid=0(root) gid=0(root)
# uname -a -> Linux lisa 3.2.0+ #52 ... armv7l
```

> 注意：这一步之后音箱固件版本变为 **7.2.21**（基于补丁后的 rootfs），AM335x 内核为 3.2.0+。另一个 NAND 槽（Ping/Pong A/B 分区之一）仍保留原来的固件，可用于回退。

### 接下来（第 2 步预告）

拿到 root 后，直接把打好三合一补丁（telnet + 45678 + `Select(url)` 修复）的 UBI 镜像用 `ubiformat` 写进另一个 A/B 槽，切换 `bootcmd` 重启即可持久运行，QQ 音乐 QPlay 可发现可播放。完整细节见仓库 [README](../README.md)。

---

## English Version (for international XDA / Reddit / OpenBMC-style threads)

**Title: Root shell & QQ Music (QPlay/DLNA) on Bose Wave SoundTouch (AirPlay 1, "lisa" / AM335x) — Stage 1: Root Telnet**

Hi all — I spent a few nights reverse-engineering my old **Bose Wave SoundTouch Music System (2014, AirPlay 1 revision, model codename `shelby` / board variant `lisa`)**. These units were locked down to Bose's own streaming services and AirPlay 1 only, and **QQ Music's QPlay (DLNA) casting fails** out of the box.

Here is **Stage 1: getting a permanent root telnet shell** on stock hardware with no serial cable, USB stick, or soldering required.

### 1. Hardware & platform summary (read via root shell after unlocking)

| Component | Details |
|---|---|
| SoC | TI Sitara **AM335x ES2.0**, ARM Cortex-A8 r2p2 (ARMv7-A, NEON/VFPv3) |
| CPU clock | 600 MHz active (cpufreq allows 300 / 600 / 800 MHz) |
| RAM | **128 MB** DDR (124 MB usable) |
| Flash | **256 MB SLC NAND** Micron `MT29F2G08ABBEAH4`, 128 KB eraseblock, UBI/UBIFS |
| PMIC | TI **TPS65910** (I²C 3-0x2d), 24C02 EEPROM, `batmon` |
| Audio codec | TI **TLV320AIC3256** (`snd_aic3256`) + Bose `snd_shelby` driver & `abl` module |
| Display | SPI OLED `ssdspi` framebuffer, **128×100** |
| Networking | Main CPU `eth0` is a **USB CDC Ethernet link** to a separate **BCO/SMSC** Wi-Fi/AirPlay module (MAC `00:0C:8A:DB:E1:B7` on LAN). The BCO performs NAT/port-forwarding: **it only forwards TCP ports >= 32768 and a small whitelist — default DLNA port 8091 is blocked!** |
| Kernel | Linux **3.2.0+** (#52, built with GCC 4.5.3), U-Boot 2012.10 with A/B Ping/Pong NAND slots |
| Default firmware | SCM 7.2.37.19575.1125106 (tested unit), patched to 7.2.21 rootfs |

### 2. Why firmware modding works — `Update.stu` has NO signature

I reverse-engineered `/opt/Bose/SoftwareUpdate` and `SoftwareUpdateInstaller` from an official 7.2.21 STU:

- Neither binary links OpenSSL or performs RSA/signature verification of `Update.stu`. `SoftwareUpdateValidator` only validates server XML manifests.
- The STU container is purely **CRC32-protected**:
  - Preamble 20 bytes (`00 00 00 14` + `"BOSE"` + total size BE + `0x124` + CRC32 of bytes `0x00..0x10` at `0x10`).
  - Repeating `[0x124-byte block header + payload]`:
    - `+0x04` name (`SoftwareUpdateInstaller`, `linuxPatched`, `ubi.img`, …)
    - `+0x84` payload size (BE u32)
    - `+0x94` version string (e.g. `7.2.21.18505.1022282` for `ubi.img`)
    - `+0x118` payload CRC32 (BE u32)
    - `+0x120` CRC32 of bytes `0x00..0x120` of the header (BE u32)
- The root filesystem inside `ubi.img` is **UBIFS over UBI** (LEB size 126,976 bytes, data offset `0x1000` inside 131,072-byte PEBs, volume `rootfs` in PEB 2..571). UBIFS node CRC32 follows the kernel convention: `crc32_le(0xFFFFFFFF, node[8:nlen])` = `zlib.crc32(node[8:nlen]) ^ 0xFFFFFFFF`.

### 3. The patch (`/etc/init.d/telnetd`)

`/etc/init.d/telnetd` (inode 905) contains:

```sh
test -e /etc/remote_services || test -e /mnt/nv/remote_services || exit 0
```

Both conditions fail on stock units, so `telnetd` never starts. Replace that exact 74-byte line with:

```sh
true #4V2/t5Y7HYHxRr#uidjo                                               \n
```

It is a valid no-op shell command with a comment padding to 74 bytes, and **recompresses with LZO level 9 to the exact original 280-byte compressed length** — so the UBIFS data node length stays 328 bytes and the UBIFS index tree never needs to be modified! Only the compressed payload and the node CRC are rewritten in place.

Also bump the `ubi.img` block-header version string to `7.2.38.19576.1125107` (20 bytes, same length) so the updater on 7.2.37 doesn't reject it as a downgrade, then recompute the `ubi.img` payload CRC, header CRC, and STU preamble CRC.

### 4. Flashing Stage 1

1. Grab the official Bose **7.2.21** package (`Airplay-1_WST_07.02.21.zip`, `Update.stu` size 95,118,823 bytes, SHA256 `2cfad67deb1c1d47b7001cd061c9bdc4c3425ca900a25916e7249594a336c221`).
2. Build `Update_telnet.stu` with `tools/make_telnet_stu.py` in the repo (or use the prebuilt `BoseWaveUnlocker.exe` GUI).
3. Upload it to **`http://<speaker-ip>:17008/update.html`** as `multipart/form-data` with field name `filename` (filename should match `Update_<version>.stu`). Do not send `Expect: 100-continue` (the Bose server sends a non-standard `HTTP/1.1 100-continue` line).
4. After ~95 MB upload finishes, the speaker transitions to `Update` and reboots (~3 minutes total).
5. Verify root:

```sh
telnet 192.168.10.5
# login: root   (empty password)
# id -> uid=0(root) gid=0(root)
# uname -a -> Linux lisa 3.2.0+ #52 Mon Nov 17 00:41:58 EST 2014 armv7l
```

### 5. Useful built-in interfaces

- `17000` TCP — Bose TAP CLI (`sys reboot`, `sys list sources`, `swupdate abort`, `loglevel 7`, ...). Note: do **not** run `scm restart UpnpSource`, it tends to wedge the process; use `sys reboot` instead.
- `17004` TCP — live DPrint log stream.
- `8090` TCP — SoundTouch HTTP API (`/info`, `/now_playing`, `/volume`, `/key`, `/select`).
- `23` TCP — telnetd (after Stage 1).

### 6. Next up (Stage 2)

Stage 2 patches `UpnpSource` to listen on **45678** (so the BCO forwards it to the LAN) and fixes a nasty firmware bug where `CMediaRenderer::HandleAvtSetURI_` passes a raw URL to `CExtAudioInterface::Select()`, which internally parses `ProtoToMarkup::FromXML` expecting a `TrackInfo` protobuf XML — causing every DLNA `SetAVTransportURI` to send an **empty URL** to `APServer`! With both patched, QQ Music QPlay/DLNA works end-to-end.
