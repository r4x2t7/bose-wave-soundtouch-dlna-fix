# macOS 使用与开发指南（Bose Wave SoundTouch 逆向与改造）

这份目录专门给 Mac 端使用，**不需要装 `python-lzo`**（macOS 编译 C 扩展经常踩坑，我们直接用预压缩好的 UBIFS 节点原位写入，字节级验证与原版工具输出完全一致）。

## 一、Mac 从 NAS 获取代码

### 方式 A：通过 Git 从 NAS 裸仓库拉取（推荐改代码用，方便提交、回退、与 GitHub 同步）
假设 NAS 的 SMB 已挂载到 `/Volumes/home`（访达 → 前往 → 连接服务器 → `smb://192.168.10.210/home`）：

```bash
# 1. 把代码克隆到 Mac 本地（APFS/原生目录，Git 权限位最干净）
git clone /Volumes/home/ai/bose-wave-soundtouch/bose-wave-soundtouch.git ~/bose-wave-soundtouch

cd ~/bose-wave-soundtouch

# 2. 同时把 GitHub 远程仓库加进来，方便双向同步
git remote add github https://github.com/r4x2t7/bose-wave-soundtouch-dlna-fix.git
```

> 小提示：Mac 通过 SMB 挂载 NTFS/EXT4 时，不要在 SMB 挂载目录里直接开发大型 Git 项目（macOS 会自动生成 `.DS_Store` 和 `._*` 资源叉文件污染工作区）。**推荐 `git clone` 到 Mac 本地硬盘改，改完 `git push` 回 NAS 裸仓库**。我们也同步放了一份非 git 的干净文件树 `repo/` 供直接浏览。

## 二、Mac 上生成固件补丁（纯 Python3 标准库）

官方原版 `Update.stu` 路径在 NAS：
`firmware-and-releases/Firmware_7.2.21_Official_STU.zip` 解压出来的 `Update.stu`。

### 1. 生成阶段 1（只解锁 Root Telnet 的 `Update_telnet.stu`）
```bash
python3 mac-tools/mac_patch_firmware.py stage1 \
  --stu /path/to/Update.stu \
  -o Update_telnet.stu
```
输出 MD5 应为：`148efb445f22289b374a7f510e602203`。

然后**在 Mac 上一键上传刷入**：
```bash
chmod +x mac-tools/*.sh
./mac-tools/mac_flash_stage1.sh <音箱IP> ./Update_telnet.stu
```
刷完约 5～8 分钟，用 `nc <音箱IP> 23` 连上后输入 `root` 回车即可进入 root shell（空密码）。

### 2. 生成阶段 2 三合一 UBI 镜像（开启 QPlay）
```bash
python3 mac-tools/mac_patch_firmware.py stage2-ubi \
  --stu /path/to/Update.stu \
  -o ubi_patched.img
```
输出 MD5 应为：`cd570769c852150e4ff05c69eb86c3fe`。

一键写入备用 A/B 槽并切换启动（不影响当前运行系统）：
```bash
./mac-tools/mac_flash_stage2.sh <音箱IP> ./ubi_patched.img
```

### 3. 免刷机连播/消噪增量补丁
音箱已有 Root Telnet 时，直接运行根目录 `patch_qplay_now.py`（见固件与资源目录的 `QPlay_Gapless_AntiNoise_Patch.zip`）即可原地升级到 v4 连播与消噪守护。

## 三、Mac 上编译安卓 APK（替代官方 App 源码在 `android/`）

前置条件：
1. 安装 **JDK 17**（推荐 `brew install --cask temurin@17` 或 Android Studio 自带 JBR）。
2. 安装 **Android SDK Command-line Tools**，装好后执行：
   ```bash
   sdkmanager "build-tools;35.0.0" "platforms;android-35"
   ```
3. 编译打包（脚本已适配 macOS 路径，自动查找 `~/Library/Android/sdk` 或 `ANDROID_HOME`）：
   ```bash
   cd android
   python3 build_apk.py
   ```
   生成的 APK 位于 `../release/BoseWaveTouch.apk`。
   - 签名文件 `android/keystore/wavetouch.keystore` 已随仓库提供（密码 `wavetouch123`），Mac 编出来的包和 Windows 编出来的签名完全一致，可直接互相覆盖安装。

## 四、Telnet 与调试常用命令（Mac 终端自带）

```bash
# 连接 root shell（提示 login: 时输入 root，密码直接回车）
nc 192.168.10.5 23

# 检测 45678 UPnP 端口
nc -zv 192.168.10.5 45678

# 局域网 SSDP 发现测试（Mac 可用 Python 脚本 mac-tools/discover_bose.py）
python3 mac-tools/discover_bose.py
```
