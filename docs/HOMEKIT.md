# HomeKit / Home Assistant 接入规划（Roadmap）

很多用户把两个名字混在一起：

- **HomeKit**（苹果智能家居平台，底层协议 **HAP — HomeKit Accessory Protocol**，就是“苹果那个智能家居协议”）：iPhone「家庭」App 通过 HAP（局域网 IP 方式走 TCP/UDP + Curve25519/ChaCha20-Poly1305 加密配对，Bonjour `_hap._tcp` 发现）控制配件。
- **Home Assistant**（开源智能家居平台，常缩写 **HA**）：可以装在电脑、NAS、树莓派或 Home Assistant OS 盒子上。

## 1. 不刷固件也能接入 HomeKit（最快方案，5 分钟）

音箱本来就开放 **SoundTouch HTTP API（`http://<音箱IP>:8090`）**，支持开关机、音量、静音、切换音源（AUX/CD/AirPlay/网络电台）、播放/暂停、上一首/下一首、曲目信息。有两种方式接进苹果「家庭」App：

### 方式 A：Home Assistant + HomeKit Bridge（推荐）

1. 在常开设备（电脑 / NAS / 树莓派）上安装 **Home Assistant**。
2. 在 HA 里添加官方集成 **Bose SoundTouch**（配置项只要填音箱 IP，例如 `192.168.10.5`，端口 8090）。HA 会自动生成 `media_player` 实体。
3. 在 HA 里添加 **HomeKit Bridge** 集成，勾选暴露这个 `media_player`。
4. 打开 iPhone「家庭」App → 添加配件 → 扫描 HA 给出的 HomeKit 配对码。
5. 完成后，Siri / iPhone 家庭 App 就能控制这台 Bose 的音量、播放暂停和音源（比如让它切到 AirPlay 或 CD）。

### 方式 B：HA 的 AirPlay / Music Assistant 扩展

QQ 音乐 App 本身也有 AirPlay 投放（苹果设备直接投，不走 DLNA），或者通过 **Music Assistant**（HA 插件）把 QQ 音乐/流媒体推给 AirPlay 音箱。

## 2. 在音箱本地跑 HAP（高级玩法，后续目标）

现在我们已经拿到了 **永久 root telnet** 和 A/B 双槽自定义固件能力。这台机器是 AM335x ARMv7 Linux（内核 3.2.0），128 MB RAM 剩余约 25–50 MB、SD/UBI 可用空间不大（`/mnt/nv` 剩余约 25 MB）。理论上可以：

- 交叉编译一个精简的 HAP 服务器（例如 `hap` / `homekit` 的 C 实现或 Go 实现静态交叉编译 `GOARCH=arm GOARM=5`，裁剪到几 MB）放到 `/mnt/nv`；
- 让 HAP 通过 `localhost:8090`（SoundTouch API）或 `localhost:45678`（本地 DLNA AVTransport）来开关机、调音量、播放/暂停；
- 开机脚本在 A/B 双槽 init 里加一行 `sh /mnt/nv/hap_start.sh &` 持久自启。

限制（做的时候要注意）：

- 内存只有 128 MB，跑 Python3 太吃力，建议用 **Go（arm5 静态编译）** 或 **C** 写轻量守护进程。
- 音箱深度待机时 CPU/网络部分关闭，所以 HomeKit 里更适合做“已就绪时控制”，开机建议配合物理按键或 WoL（实测 WoL 未生效）。

## 3. 傻瓜程序中预留的入口

`BoseWaveUnlocker.exe` 的第二个标签页已经留好了「Apple HomeKit (后续)」页面。下一步会在里面加：
- 【检测音箱 SoundTouch API】按钮（读取 `/info` 和 `/sources`）；
- 【一键复制 HA configuration.yaml 配置】按钮；
- 如果后续做了音箱本地 HAP 守护进程，再加【安装/卸载 HomeKit 本地配件】按钮。
