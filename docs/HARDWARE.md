# 硬件参数与内部架构

## 1. 设备身份

- **市售型号**：Bose Wave SoundTouch Music System（带 CD 光驱的 Wave SoundTouch 桌面一体机，AirPlay 1 版，无蓝牙音频）
- **内部平台代号**：`shelby`（主板平台），变体 `lisa`（`/proc/cpuinfo` 显示 `Hardware: shelby`，dmesg `The board is a Shelby-lisa.`；DLNA 描述里 friendlyName 写死为 `LISA - <用户设置的名称>`）
- **内核 cmdline 示例**：`console=ttyO3,115200n8 quiet root=ubi0:rootfs ro ubi.mtd=8,2048 noinitrd rootfstype=ubifs rootwait=1 ip= variant=lisa variant_raw=830 variant_mode=normal`

## 2. CPU / 内存 / 存储

- SoC：**TI Sitara AM335x ES2.0**（dmesg: `AM335X ES2.0 (neon )`，`/proc/cpuinfo` CPU part `0xc08` 即 Cortex-A8，CPU revision 2）
- 频率：`/sys/devices/system/cpu/cpu0/cpufreq/` 可用频率 `300000 600000 800000`，governor 为 `performance`，当前 `600000` kHz
- 内存：128 MB（`MemTotal: 124464 kB`），无 swap
- NAND：Micron `MT29F2G08ABBEAH4`（Chip ID 0x2C / 0xAA），256 MB，擦除块 128 KB（0x20000），页 2 KB

### MTD 分区表（`/proc/mtd`）

| MTD | 名称 | 大小 | 用途 |
|---|---|---|---|
| mtd0 | SPL | 128 KB | SPL 主 |
| mtd1 | SPL.backup1 | 128 KB | SPL 备份 1 |
| mtd2 | SPL.backup2 | 128 KB | SPL 备份 2 |
| mtd3 | SPL.backup3 | 128 KB | SPL 备份 3 |
| mtd4 | U-Boot | 1.875 MB | U-Boot 2012.10-04334-g5752a96 |
| mtd5 | U-Boot Env | 128 KB | U-Boot 环境变量（`fw_printenv`/`fw_setenv` 读写这里） |
| mtd6 | Kernel Ping | 5 MB | A 槽内核（uImage） |
| mtd7 | Kernel Pong | 5 MB | B 槽内核（uImage） |
| mtd8 | File System Ping | 96 MB | A 槽 UBI 卷（卷名 `rootfs`） |
| mtd9 | File System Pong | 96 MB | B 槽 UBI 卷（卷名 `rootfs`） |
| mtd10 | Persistent Storage | 38 MB | `/mnt/nv`（UBIFS，持久配置 `/mnt/nv/BoseApp-Persistence/1/*.xml`） |
| mtd11 | Update Staging | 11.5 MB | `/mnt/update`（UBIFS，存放更新安装器 `SoftwareUpdateInstaller`） |
| mtd12 | Manufacturing Data | 2 MB | 出厂信息 |

### U-Boot 关键环境变量

```
bootcmd=run nand_boot
nand_boot=echo Booting from nand ping...; run nand_args; nboot.e ${kloadaddr} 0 ${kernel0_nand_address}; fixsig; bootm ${kloadaddr}
nand_boot2=echo Booting from nand pong...; run nand_args2; nboot.e ${kloadaddr} 0 ${kernel1_nand_address}; fixsig; bootm ${kloadaddr}
nand_args=... root=ubi0:rootfs ${rootfs_perms} ubi.mtd=8,2048 ...
nand_args2=... root=ubi0:rootfs ${rootfs_perms} ubi.mtd=9,2048 ...
```

刷固件用 `/usr/bin/fw_printenv`（软链为 `/mnt/nv/fw_setenv` 即可按 argv[0] 执行写模式，配置读 `/etc/fw_env.config`）。

## 3. 外设与接口

- **PMIC**：TI TPS65910（I²C bus 3，地址 `0x2d` 和 `0x12`），`print_constraints: VRTC`；RTC 为 `am33xx-rtc`
- **EEPROM**：`24c02`（I²C 1，地址 `0x50`）
- **电池监测**：`batmon`（I²C 1，地址 `0x0b`）
- **音频 Codec**：TI `TLV320AIC3256`（内核模块 `snd_aic3256`），配合 Bose `snd_shelby` 模块；设备节点 `/dev/snd/snd_aic3256`、`/dev/snd/snd_shelby`（非 ALSA `/dev/snd/pcm*` 结构）。内核还内置 `abl` 模块与 `ABLServer` 用户进程负责功放/音频链路（ABL）管理。
- **按键/旋钮 ADC 保护静音**：内核 `tscafe`（挂在 `afe` 平台设备下）监控 ADC 输入，若出现超量程（`TSCADC_IRQENB_OUT_OF_RANGE`）会触发 `panic muteoutn amps` 拉低功放静音 GPIO（`muteoutn`），默认 4 秒后 `tscafe_mute_timeout` 自动恢复。Sysfs 开关：`/sys/devices/platform/omap/afe/panicMuteEnabled`。
- **显示**：SPI OLED `ssdspi`（`spi1.0`/`spi1.1`/`spi2.0`），framebuffer `fb0`，`virtual_size` 为 `128,100`。
- **USB**：
  - `musb0`（外设/gadget 模式）：通过 `g_multi` 提供 `eth0`（USB CDC 以太网，连接 BCO）和 `usb0`（USB 直连电脑调试用，IP `203.0.113.1`）。
  - `musb1`（host 模式）：接外部 USB 存储/U 盘更新。
- **BCO / SMSC 无线模块**（Bose Wi-Fi + AirPlay 子模块）：
  - LAN 侧 MAC `00:0C:8A:DB:E1:B7`，主控侧 `eth0` MAC `00:0C:8A:DB:E1:B2`（两个 MAC 同时出现在 `/info` 里）。
  - 模块固件版本（SCM `/info` 报告）：`I2014101420409423; B201306111041 081008C 2014101420409423`。
  - 与主控通过 USB CDC 以太网传数据、通过 SPI 传控制消息（日志里的 `AirplaySPI`、`DCPDriver`）。

## 4. BCO 端口转发规则（本逆向中最关键的网络发现）

主控 `eth0` 并不是直接挂在路由器上的物理网卡，而是挂在 BCO 后面的 USB 以太网口。BCO 对来自 LAN 的连接做 DNAT/转发到主控：

- **TCP 转发规则**：会转发 **所有 ≥ 32768** 的端口，外加一批白名单低端口：
  `23, 80, 82, 443, 1024, 8080, 8090, 17000, 17004, 17008, 40000, 40002, 40004, 40006, 40007, 40008, 40010, 40013, 40014, 40020, 50204` 等。
- **8091 不在白名单内**：因此即使 UpnpSource 在 0.0.0.0:8091 正常监听，外部访问 `192.168.10.5:8091` 依然被拒绝/超时。
- **解决办法**：把 UpnpSource 监听的 HTTP 端口改为 32768 以上的端口（本补丁选 **45678**），SSDP `Location` 会自动携带该端口，控制端点一切正常。
- **UDP/SSDP 注意事项**：组播 M-SEARCH（发往 `239.255.255.250:1900`）能到达 UpnpSource 和 BoseApp，但 UpnpSource 的 Allegro SSDP 栈有 30 秒批处理回复定时器，回复经常发给“最后一个请求的地址”（通常是设备自身循环收到的 M-SEARCH），导致外部单播 M-SEARCH 收不到回复。不过设备周期性发出的 **SSDP NOTIFY（`ssdp:alive`）组播包可以正常穿过 BCO 到达局域网**，QQ 音乐能通过 NOTIFY 发现设备。

## 5. 主要监听端口（补丁后）

| 端口 | 进程 | 用途 |
|---|---|---|
| 23 | telnetd | root shell（补丁后自启，空密码） |
| 80 | BCO / WebServer | 初始设置页（setup） |
| 82 | Spotify | Spotify Connect |
| 1024 | BCO | AirPlay 1 RTSP |
| 8080 | WebServer | libwebsockets |
| 8090 | BoseApp | SoundTouch HTTP API（`/info`、`/volume`、`/key`、`/select`、`/now_playing`、`/sources` 等） |
| **45678** | UpnpSource | **补丁后的 UPnP/DLNA MediaRenderer HTTP（描述 XML、SCPD、SOAP）** |
| 17000 | CLIServer | Bose CLI / TAP 控制台（无需认证） |
| 17004 | BoseApp | DPrint 实时日志流 |
| 17008 | SoftwareUpdate | 固件上传页 `update.html` |
| 40000 / 40013 | APServer | 音频服务 IPC（BoseApp / UpnpSource 通过它下发 SetUrl / Play / Stop） |
| 40010 | UpnpSource | ESServer（UPnP 内部事件路由） |
