#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
无需 Gradle / Maven 离线构建 WaveTouch APK（依赖 Android SDK build-tools + JDK17 keytool/javac）。
用法：python build_apk.py [ANDROID_SDK_ROOT]
"""
import glob
import os
import shutil
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
IS_WIN = (os.name == "nt")

def default_sdk():
    if IS_WIN:
        return os.environ.get("ANDROID_HOME", r"C:\Users\jw\.local\share\android-sdk")
    # macOS / Linux 默认 Android Studio SDK 位置
    mac_sdk = os.path.expanduser("~/Library/Android/sdk")
    if os.path.exists(mac_sdk):
        return os.environ.get("ANDROID_HOME", mac_sdk)
    return os.environ.get("ANDROID_HOME", os.path.expanduser("~/Android/Sdk"))

SDK = sys.argv[1] if len(sys.argv) > 1 else default_sdk()
if not os.path.isdir(BT := os.path.join(SDK, "build-tools", "35.0.0")) and not IS_WIN:
    # 自动选择已安装的最高版本 build-tools
    bt_root = os.path.join(SDK, "build-tools")
    if os.path.isdir(bt_root):
        versions = sorted(os.listdir(bt_root), reverse=True)
        if versions:
            BT = os.path.join(bt_root, versions[0])
if not os.path.exists(ANDROID_JAR := os.path.join(SDK, "platforms", "android-35", "android.jar")) and not IS_WIN:
    plat_root = os.path.join(SDK, "platforms")
    if os.path.isdir(plat_root):
        plats = sorted([p for p in os.listdir(plat_root) if p.startswith("android-")], reverse=True)
        if plats:
            ANDROID_JAR = os.path.join(plat_root, plats[0], "android.jar")
# aapt2 不支持非 ASCII 路径，将源码与构建产物复制到纯英文临时目录
import tempfile
WORK = os.path.join(tempfile.gettempdir(), "wavetouch_apk_build")
if os.path.exists(WORK):
    shutil.rmtree(WORK)
os.makedirs(WORK)
APP_DIR = os.path.join(WORK, "app")
shutil.copytree(os.path.join(ROOT, "app", "src", "main"), APP_DIR)
BUILD = os.path.join(WORK, "out")

os.makedirs(BUILD, exist_ok=True)
os.makedirs(os.path.join(BUILD, "gen"), exist_ok=True)
os.makedirs(os.path.join(BUILD, "classes"), exist_ok=True)

# 内核二进制不放进 Git 源码，缺失时从 Release 下载到 assets 供打包
kpath = os.path.join(APP_DIR_SRC := os.path.join(ROOT, "app", "src", "main"), "assets", "kernel_7.2.21.uimage")
if not os.path.exists(kpath):
    import urllib.request
    os.makedirs(os.path.dirname(kpath), exist_ok=True)
    kurl = "https://github.com/r4x2t7/bose-wave-soundtouch-dlna-fix/releases/download/v1.1.0/linux_patched.uimage"
    print("Downloading kernel asset from Release:", kurl)
    urllib.request.urlretrieve(kurl, kpath)

def run(cmd):
    print(">>", " ".join(os.path.basename(c) if c.endswith(".exe") or c.endswith(".bat") else c for c in cmd[:2]), "...")
    r = subprocess.run(cmd, capture_output=True, encoding="utf-8", errors="replace")
    if r.returncode != 0:
        sys.stdout.buffer.write((r.stdout + "\n" + r.stderr).encode("utf-8", "replace"))
        sys.stdout.flush()
        sys.exit(r.returncode)
    return r.stdout

aapt2 = os.path.join(BT, "aapt2.exe" if os.name == "nt" else "aapt2")
d8 = os.path.join(BT, "d8.bat" if os.name == "nt" else "d8")
zipalign = os.path.join(BT, "zipalign.exe" if os.name == "nt" else "zipalign")
apksigner = os.path.join(BT, "apksigner.bat" if os.name == "nt" else "apksigner")
def find_java_tool(name):
    exe = name + (".exe" if IS_WIN else "")
    jhome = os.environ.get("JAVA_HOME")
    if jhome and os.path.exists(os.path.join(jhome, "bin", exe)):
        return os.path.join(jhome, "bin", exe)
    if IS_WIN:
        win_jdk = r"C:\Users\jw\.local\share\jdk\jdk-17.0.20.1+1"
        if os.path.exists(os.path.join(win_jdk, "bin", exe)):
            return os.path.join(win_jdk, "bin", exe)
    return name  # 走系统 PATH（macOS 安装 JDK 后 /usr/bin/javac、keytool 都在 PATH）

javac = find_java_tool("javac")
keytool = find_java_tool("keytool")

linked = os.path.join(BUILD, "app_linked.apk")
run([aapt2, "compile", "--dir", os.path.join(APP_DIR, "res"), "-o", os.path.join(BUILD, "res.zip")])

manifest = os.path.join(APP_DIR, "AndroidManifest.xml")
cmd = [aapt2, "link", "-o", linked, "-I", ANDROID_JAR, "--manifest", manifest,
       "-R", os.path.join(BUILD, "res.zip"), "--java", os.path.join(BUILD, "gen"),
       "--min-sdk-version", "21", "--target-sdk-version", "31", "--auto-add-overlay", "-A", os.path.join(APP_DIR, "assets")]
run(cmd)

# 复制生成的 R.java
sources = glob.glob(os.path.join(APP_DIR, "java", "**", "*.java"), recursive=True) + \
          glob.glob(os.path.join(BUILD, "gen", "**", "*.java"), recursive=True)

run([javac, "-source", "8", "-target", "8", "-encoding", "UTF-8", "-cp", ANDROID_JAR,
     "-d", os.path.join(BUILD, "classes")] + sources)

cls_files = glob.glob(os.path.join(BUILD, "classes", "**", "*.class"), recursive=True)
dex = os.path.join(BUILD, "dex")
os.makedirs(dex, exist_ok=True)
run([d8, "--lib", ANDROID_JAR, "--output", dex] + cls_files)

apk_unsigned = os.path.join(BUILD, "app_unsigned.apk")
shutil.copyfile(linked, apk_unsigned)
with zipfile.ZipFile(apk_unsigned, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(os.path.join(dex, "classes.dex"), "classes.dex")

aligned = os.path.join(BUILD, "app_aligned.apk")
run([zipalign, "-f", "-p", "4", apk_unsigned, aligned])

# 固定密钥库路径：保证后续版本签名一致，用户可直接覆盖安装无需卸载
# 仓库内 keystore/wavetouch.keystore 若存在则优先使用（方便 Mac / Windows 跨平台共用同一签名）
repo_ks = os.path.join(ROOT, "keystore", "wavetouch.keystore")
ks = repo_ks if os.path.exists(repo_ks) else os.path.join(os.path.expanduser("~"), "wavetouch.keystore")
if not os.path.exists(ks):
    legacy = os.path.join(BUILD, "wavetouch.keystore")
    if os.path.exists(legacy):
        os.makedirs(os.path.dirname(ks), exist_ok=True)
        shutil.copyfile(legacy, ks)
if not os.path.exists(ks):
    run([keytool, "-genkeypair", "-v", "-keystore", ks, "-storepass", "wavetouch123",
         "-alias", "wavetouch", "-keypass", "wavetouch123", "-keyalg", "RSA", "-keysize", "2048",
         "-validity", "10000", "-dname", "CN=WaveTouch, OU=Audio, O=WaveTouch, C=CN"])

out_apk = os.path.join(ROOT, "..", "release", "BoseWaveTouch.apk")
os.makedirs(os.path.dirname(out_apk), exist_ok=True)
run([apksigner, "sign", "--ks", ks, "--ks-pass", "pass:wavetouch123",
     "--key-pass", "pass:wavetouch123", "--out", out_apk, aligned])
run([apksigner, "verify", "--print-certs", out_apk])
print("APK READY:", os.path.abspath(out_apk), os.path.getsize(out_apk), "bytes")
