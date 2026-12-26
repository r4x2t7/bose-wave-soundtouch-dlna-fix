#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Bose Wave SoundTouch (shelby / lisa) 一键解锁助手 / One-Click DLNA Unlocker
两阶段图形界面（Windows）：
  阶段 1（解锁 Root Telnet）: 自动下载/本地选择官方 7.2.21 Update.stu，打 telnetd 补丁并上传到 17008，
                              重启后自动验证 telnet 23 root 登录。
  阶段 2（开启 QQ 音乐 DLNA）: 打三合一补丁（telnetd + 45678 端口 + Select URL 修复）写入 A/B 备用槽，
                              自动切回并重启，最终验证端口 45678 与 SSDP 广播。
预留：第三阶段 Apple HomeKit（HAP / Home Assistant）扩展说明。
"""
import hashlib
import http.client
import os
import queue
import re
import socket
import struct
import sys
import threading
import time
import tkinter as tk
from tkinter import ttk, filedialog, messagebox
import urllib.request
import uuid
import zipfile
import zlib

# ---- 依赖处理（兼容 exe 打包与同目录绿色 lzo.pyd）----
HERE = os.path.dirname(os.path.abspath(sys.argv[0]))
_BUNDLED = os.path.join(HERE, "vendor")
if os.path.isdir(_BUNDLED):
    sys.path.insert(0, _BUNDLED)
try:
    import lzo
except ImportError:
    lzo = None

# ---- 常量 ----
STU_URL = "https://github.com/r4x2t7/bose-wave-soundtouch-dlna-fix/releases/download/v1.4.0/Firmware_7.2.21_Official_STU.zip"
STU_URL_FALLBACK = "https://archive.org/download/bose-soundtouch-software-and-firmware/Firmware/2013-2015_No_Bluetooth/Airplay-1_Wave_SoundTouch/Airplay-1_WST_07.02.21.zip"
STU_ZIP_NAME = "Firmware_7.2.21_Official_STU.zip"
OFFICIAL_ZIP_SHA256 = "3d8f744cb6828a34"
OFFICIAL_ZIP_SHA256_FULL = None
OFFICIAL_ZIP_SIZE = 67001755
OFFICIAL_STU_SHA256 = "2cfad67deb1c1d47b7001cd061c9bdc4c3425ca900a25916e7249594a336c221"
OFFICIAL_STU_SIZE = 95118823

PEB_SIZE = 131072
DATA_OFF = 0x1000
UBIFS_MAGIC = 0x06101831

PORT_LITERAL_FILE_OFF = 0x128314
SELECT_CODE_FILE_OFF = 0x139AF8
SELECT_PATCH = bytes.fromhex("78509de50410a0e10500a0e16adcfeeb")

TELNETD_OLD = b"test -e /etc/remote_services || test -e /mnt/nv/remote_services || exit 0\n"
TELNETD_NEW = b"true #4V2/t5Y7HYHxRr#uidjo" + b" " * (73 - 26) + b"\n"
UBI_IMG_SIZE = 74973184


# ================= 核心补丁逻辑 =================

def lzodec(buf, usize):
    if lzo is None:
        raise RuntimeError("缺少 LZO 组件 (lzo.pyd)")
    return lzo.decompress(bytes(buf), False, usize)


def extract_ubi(stu_bytes):
    if len(stu_bytes) != OFFICIAL_STU_SIZE:
        raise RuntimeError(f"Update.stu 大小 {len(stu_bytes)} 不正确（应为 {OFFICIAL_STU_SIZE}）")
    if hashlib.sha256(stu_bytes).hexdigest() != OFFICIAL_STU_SHA256:
        raise RuntimeError("Update.stu 的 SHA256 与官方原版不符，请使用官方 7.2.21 文件")
    off = 0x14
    while off + 0x124 <= len(stu_bytes):
        h = stu_bytes[off:off + 0x124]
        name = h[4:36].split(b"\x00")[0].decode("latin1")
        sz = struct.unpack_from(">I", h, 0x84)[0]
        if name == "ubi.img":
            ubi = bytearray(stu_bytes[off + 0x124: off + 0x124 + sz])
            pcrc = struct.unpack_from(">I", h, 0x118)[0]
            if (zlib.crc32(bytes(ubi)) & 0xffffffff) != pcrc:
                raise RuntimeError("ubi.img 块 CRC 校验失败")
            return ubi
        off += 0x124 + sz
    raise RuntimeError("STU 中未找到 ubi.img 块")


def find_node(ubi, inode, block=None, contain=None):
    for peb in range(2, len(ubi) // PEB_SIZE):
        base = peb * PEB_SIZE + DATA_OFF
        off = 0
        while off + 24 <= 126976:
            p = base + off
            if struct.unpack_from("<I", ubi, p)[0] != UBIFS_MAGIC:
                break
            nlen = struct.unpack_from("<I", ubi, p + 16)[0]
            ntype = ubi[p + 20]
            if nlen < 24 or off + nlen > 126976:
                break
            if ntype == 1:
                ino = struct.unpack_from("<I", ubi, p + 24)[0]
                blk = struct.unpack_from("<I", ubi, p + 28)[0] & 0x1FFFFFFF
                if ino == inode and (block is None or blk == block):
                    usize = struct.unpack_from("<I", ubi, p + 40)[0]
                    ctype = struct.unpack_from("<H", ubi, p + 44)[0]
                    if ctype != 1:
                        raise RuntimeError(f"不支持的 UBIFS 压缩类型 {ctype}")
                    raw = lzodec(ubi[p + 0x30:p + nlen], usize)
                    if contain is None or contain in raw:
                        return p, nlen, raw
            off += (nlen + 7) & ~7
    raise RuntimeError(f"找不到 UBIFS 数据节点 inode={inode} block={block}")


def write_node(ubi, pos, nlen, new_raw, orig_clen):
    comp = None
    for lv in (9, 8, 7, 6, 5):
        c = lzo.compress(new_raw, lv, False)
        if len(c) == orig_clen:
            comp = c
            break
    if comp is None:
        raise RuntimeError("LZO 重压缩长度不匹配")
    if lzodec(comp, len(new_raw)) != new_raw:
        raise RuntimeError("LZO 解压自校验失败")
    ubi[pos + 0x30:pos + 0x30 + orig_clen] = comp
    ncrc = (zlib.crc32(bytes(ubi[pos + 8:pos + nlen])) & 0xffffffff) ^ 0xFFFFFFFF
    struct.pack_into("<I", ubi, pos + 4, ncrc)


def patch_telnetd_on_ubi(ubi):
    pos, nlen, raw = find_node(ubi, 905, 0, b"/usr/sbin/telnetd")
    assert TELNETD_OLD in raw, "telnetd 原始条件行不匹配"
    new_raw = raw.replace(TELNETD_OLD, TELNETD_NEW)
    write_node(ubi, pos, nlen, new_raw, nlen - 0x30)


def patch_upnp_port_on_ubi(ubi):
    blk = PORT_LITERAL_FILE_OFF // 4096
    off_in_blk = PORT_LITERAL_FILE_OFF % 4096
    pos, nlen, raw = find_node(ubi, 291, blk)
    if raw[off_in_blk:off_in_blk + 4] != bytes.fromhex("9b1f0000"):
        raise RuntimeError("UpnpSource 端口字面量校验失败")
    new_raw = raw[:off_in_blk] + struct.pack("<I", 45678) + raw[off_in_blk + 4:]
    write_node(ubi, pos, nlen, new_raw, nlen - 0x30)


def patch_select_on_ubi(ubi):
    blk = SELECT_CODE_FILE_OFF // 4096
    off_in_blk = SELECT_CODE_FILE_OFF % 4096
    pos, nlen, raw = find_node(ubi, 291, blk)
    orig16 = bytes.fromhex("0400a0e158108de20020a0e31f3f03eb")
    if raw[off_in_blk:off_in_blk + 16] != orig16:
        raise RuntimeError("UpnpSource Select 原指令校验失败")
    new_raw = raw[:off_in_blk] + SELECT_PATCH + raw[off_in_blk + 16:]
    write_node(ubi, pos, nlen, new_raw, nlen - 0x30)


def build_stage1_stu(stu_bytes, version="7.2.38.19576.1125107"):
    data = bytearray(stu_bytes)
    ubi = extract_ubi(bytes(stu_bytes))
    patch_telnetd_on_ubi(ubi)
    # 定位 ubi.img 块头以替换 payload 并重算 CRC
    off = 0x14
    while True:
        h = data[off:off + 0x124]
        name = h[4:36].split(b"\x00")[0].decode("latin1")
        sz = struct.unpack_from(">I", h, 0x84)[0]
        if name == "ubi.img":
            ubi_off, ubi_sz = off, sz
            break
        off += 0x124 + sz
    assert len(ubi) == ubi_sz
    data[ubi_off + 0x124:ubi_off + 0x124 + ubi_sz] = ubi
    ver = version.encode("ascii")[:20].ljust(20, b"\x00")
    data[ubi_off + 0x94:ubi_off + 0x94 + 20] = ver
    payload = bytes(data[ubi_off + 0x124:ubi_off + 0x124 + ubi_sz])
    struct.pack_into(">I", data, ubi_off + 0x118, zlib.crc32(payload) & 0xffffffff)
    struct.pack_into(">I", data, ubi_off + 0x120, zlib.crc32(bytes(data[ubi_off:ubi_off + 0x120])) & 0xffffffff)
    struct.pack_into(">I", data, 0x10, zlib.crc32(bytes(data[0:0x10])) & 0xffffffff)
    return bytes(data)


def build_stage2_ubi(stu_bytes):
    ubi = extract_ubi(stu_bytes)
    patch_telnetd_on_ubi(ubi)
    patch_upnp_port_on_ubi(ubi)
    patch_select_on_ubi(ubi)
    raw = bytes(ubi)
    expected_md5 = "cd570769c852150e4ff05c69eb86c3fe"
    actual_md5 = hashlib.md5(raw).hexdigest()
    if actual_md5 != expected_md5:
        raise RuntimeError(f"三合一镜像自检 MD5 不匹配: {actual_md5} != {expected_md5}")
    return raw


# ================= 网络工具 =================

def http_get_info(host, port, path, timeout=3):
    c = http.client.HTTPConnection(host, port, timeout=timeout)
    try:
        c.request("GET", path)
        r = c.getresponse()
        d = r.read().decode("utf-8", "replace")
        return r.status, d
    finally:
        c.close()


def http_post_key(host, key):
    body = f'<key state="press" sender="Gabbo">{key}</key>'
    c = http.client.HTTPConnection(host, 8090, timeout=4)
    try:
        c.request("POST", "/key", body=body, headers={"Content-Type": "application/xml"})
        return c.getresponse().status
    except Exception:
        return 0
    finally:
        c.close()


def tcp_open(host, port, timeout=1.2):
    s = socket.socket()
    s.settimeout(timeout)
    try:
        s.connect((host, port))
        return True
    except Exception:
        return False
    finally:
        s.close()


def telnet_run(host, cmds, timeout=12):
    s = socket.socket()
    s.settimeout(5)
    s.connect((host, 23))

    def recv_until(marker, t=4.0):
        s.settimeout(0.3)
        buf = b""
        end = time.time() + t
        while time.time() < end:
            try:
                d = s.recv(8192)
                if not d:
                    break
                buf += d
                if marker in buf:
                    break
            except socket.timeout:
                continue
        return buf.decode("utf-8", "replace")

    recv_until("login: ")
    s.sendall(b"root\n")
    recv_until("# ")
    out = []
    for c in cmds:
        s.sendall(c.encode("utf-8") + b"\n")
        time.sleep(0.4)
        s.sendall(b"echo __DONE__\n")
        txt = recv_until("__DONE__", timeout)
        out.append(txt)
    s.close()
    return "\n".join(out)


def local_ip_for(target):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect((target, 80))
        return s.getsockname()[0]
    finally:
        s.close()


def upload_stu(host, stu_path, log, progress):
    boundary = "----BoseTool" + uuid.uuid4().hex[:10]
    payload = open(stu_path, "rb").read()
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="filename"; filename="Update_7.2.38.19576.1125107.stu"\r\n'
        "Content-Type: application/octet-stream\r\n\r\n"
    ).encode()
    tail = f"\r\n--{boundary}--\r\n".encode()
    body = head + payload + tail

    # 先尝试未占用 Update 状态
    try:
        s = socket.create_connection((host, 17000), timeout=3)
        s.sendall(b"swupdate abort\n")
        time.sleep(0.5)
        s.close()
    except Exception:
        pass

    c = http.client.HTTPConnection(host, 17008, timeout=300)
    c.putrequest("POST", "/update.html")
    c.putheader("Content-Type", f"multipart/form-data; boundary={boundary}")
    c.putheader("Content-Length", str(len(body)))
    c.endheaders()
    sent = 0
    for i in range(0, len(body), 262144):
        c.send(body[i:i + 262144])
        sent += len(body[i:i + 262144])
        progress(sent / len(body) * 98)
    r = c.getresponse()
    r.read()
    c.close()
    log(f"上传完成，HTTP 状态 {r.status}。音箱即将自动重启并安装，请耐心等待（约 3 分钟）。")
    progress(100)


class DownloadServer:
    """给音箱用的本地 HTTP 静态文件服务器（stdlib ThreadingHTTPServer）"""
    def __init__(self, directory, port=0):
        import http.server
        import functools
        handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=directory)

        class Quiet(handler.func):
            def log_message(self, *a):
                pass
        self.httpd = http.server.ThreadingHTTPServer(("0.0.0.0", port), Quiet)
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def close(self):
        try:
            self.httpd.shutdown()
            self.httpd.server_close()
        except Exception:
            pass


# ================= 固件准备 =================

def ensure_official_stu(workdir, stu_path, zip_path, proxy, log):
    if stu_path and os.path.isfile(stu_path):
        if os.path.getsize(stu_path) != OFFICIAL_STU_SIZE:
            raise RuntimeError("你选择的 Update.stu 大小不对，请选择官方 7.2.21 里的 Update.stu")
        return stu_path
    # 在缓存目录找 zip / 已解压 STU
    cache_stu = os.path.join(workdir, "official_7.2.21", "Update.stu")
    if os.path.isfile(cache_stu) and os.path.getsize(cache_stu) == OFFICIAL_STU_SIZE:
        log("使用已缓存的官方 7.2.21 Update.stu")
        return cache_stu

    os.makedirs(os.path.join(workdir, "official_7.2.21"), exist_ok=True)
    zp = zip_path if zip_path and os.path.isfile(zip_path) else os.path.join(workdir, STU_ZIP_NAME)

    def open_stream(url):
        handlers = []
        if proxy:
            handlers.append(urllib.request.ProxyHandler({"http": proxy, "https": proxy}))
        opener = urllib.request.build_opener(*handlers)
        req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
        return opener.open(req, timeout=60)

    if not (os.path.isfile(zp) and os.path.getsize(zp) == OFFICIAL_ZIP_SIZE):
        log("正在下载官方固件 7.2.21（优先 GitHub Release，约 64 MB）...")
        downloaded = False
        for url in (STU_URL, STU_URL_FALLBACK):
            try:
                with open_stream(url) as r, open(zp + ".part", "wb") as f:
                    got = 0
                    while True:
                        chunk = r.read(65536)
                        if not chunk:
                            break
                        f.write(chunk)
                        got += len(chunk)
                        log(f"\r下载进度 {got // 1024 // 1024} MB", end="")
                log("")
                if os.path.getsize(zp + ".part") < 66000000:
                    raise RuntimeError("下载不完整")
                os.replace(zp + ".part", zp)
                downloaded = True
                break
            except Exception as e:
                log(f"该源下载失败：{e}，尝试下一个源...")
        if not downloaded:
            raise RuntimeError("固件下载失败，可在界面手动选择本地 Update.stu")

    log("校验解压 Update.stu 的 SHA256...")
    log("解压 Update.stu...")
    with zipfile.ZipFile(zp) as zf:
        member = [n for n in zf.namelist() if n.endswith("Update.stu")][0]
        with zf.open(member) as src, open(cache_stu, "wb") as dst:
            dst.write(src.read())
    sha_stu = hashlib.sha256(open(cache_stu, "rb").read()).hexdigest()
    if sha_stu != OFFICIAL_STU_SHA256:
        raise RuntimeError("官方 Update.stu 的 SHA256 校验失败")
    return cache_stu


# ================= GUI =================

class App(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title("Bose Wave SoundTouch 一键解锁助手  v1.0  (shelby / lisa)")
        self.geometry("880x680")
        self.minsize(820, 620)
        self.host = tk.StringVar(value="192.168.10.5")
        self.proxy = tk.StringVar(value=os.environ.get("HTTPS_PROXY", ""))
        self.stu_path = tk.StringVar()
        self.zip_path = tk.StringVar()
        self.q = queue.Queue()
        self.busy = False

        nb = ttk.Notebook(self)
        nb.pack(fill="both", expand=True, padx=8, pady=8)
        self.tab_stage = ttk.Frame(nb)
        self.tab_homekit = ttk.Frame(nb)
        nb.add(self.tab_stage, text="  两阶段刷机解锁  ")
        nb.add(self.tab_homekit, text="  Apple HomeKit (后续)  ")

        self._build_stage_tab()
        self._build_homekit_tab()

        self.log_text = tk.Text(self, height=14, bg="#101418", fg="#d8f0d8", font=("Consolas", 9), wrap="word")
        self.log_text.pack(fill="both", expand=True, padx=8, pady=(0, 4))
        bottom = ttk.Frame(self)
        bottom.pack(fill="x", padx=8, pady=(0, 8))
        self.progress = ttk.Progressbar(bottom, length=400, mode="determinate")
        self.progress.pack(side="left", fill="x", expand=True, padx=(0, 8))
        ttk.Button(bottom, text="清空日志", command=lambda: self.log_text.delete("1.0", "end")).pack(side="right")

        self.after(200, self._drain_queue)
        self.log("请先让音箱开机（不要用遥控器关到深度待机）。确认音箱 IP 后点【开始阶段 1】。")

    def _build_stage_tab(self):
        f = self.tab_stage
        row = ttk.Frame(f)
        row.pack(fill="x", pady=4)
        ttk.Label(row, text="音箱 IP:").pack(side="left")
        ttk.Entry(row, textvariable=self.host, width=16).pack(side="left", padx=4)
        ttk.Button(row, text="扫描局域网音箱", command=self.scan_lan).pack(side="left", padx=4)
        ttk.Button(row, text="检查连接", command=lambda: self.run_bg(self.check_connection)).pack(side="left", padx=4)

        row2 = ttk.Frame(f)
        row2.pack(fill="x", pady=4)
        ttk.Label(row2, text="网络代理(可选):").pack(side="left")
        ttk.Entry(row2, textvariable=self.proxy, width=28).pack(side="left", padx=4)
        ttk.Label(row2, text="下载官网固件失败时填，如 http://127.0.0.1:7897").pack(side="left")

        lf = ttk.LabelFrame(f, text="官方固件 7.2.21 来源（会自动校验 SHA256）")
        lf.pack(fill="x", pady=4)
        ttk.Label(lf, text="Update.stu:").grid(row=0, column=0, sticky="w", padx=4, pady=2)
        ttk.Entry(lf, textvariable=self.stu_path, width=62).grid(row=0, column=1, padx=4)
        ttk.Button(lf, text="选择文件", command=lambda: self.pick_file(self.stu_path, "Update*.stu")).grid(row=0, column=2)
        ttk.Label(lf, text="官方 zip(可选):").grid(row=1, column=0, sticky="w", padx=4, pady=2)
        ttk.Entry(lf, textvariable=self.zip_path, width=62).grid(row=1, column=1, padx=4)
        ttk.Button(lf, text="选择文件", command=lambda: self.pick_file(self.zip_path, "*.zip")).grid(row=1, column=2)
        ttk.Label(lf, text="不选则自动下载并缓存官方 7.2.21（国内直连 archive.org 慢时请填上面的代理）", foreground="#666").grid(row=2, column=1, sticky="w")

        btnrow = ttk.Frame(f)
        btnrow.pack(fill="x", pady=10)
        self.b1 = tk.Button(btnrow, text="① 阶段 1：解锁 Root Telnet\n(刷入含 telnet 补丁的 STU，约 5~8 分钟)", bg="#2e7d32", fg="white",
                            font=("Microsoft YaHei", 10, "bold"), height=3, command=lambda: self.run_bg(self.stage1))
        self.b1.pack(side="left", fill="x", expand=True, padx=4)
        self.b2 = tk.Button(btnrow, text="② 阶段 2：开启 QQ 音乐 DLNA\n(自动写备用槽并切回，约 4~6 分钟)", bg="#1565c0", fg="white",
                            font=("Microsoft YaHei", 10, "bold"), height=3, command=lambda: self.run_bg(self.stage2))
        self.b2.pack(side="left", fill="x", expand=True, padx=4)

        tips = tk.Text(f, height=7, bg="#f6f8fa", fg="#333", font=("Microsoft YaHei", 9))
        tips.pack(fill="x", pady=4)
        tips.insert("end",
            "使用说明（小白照着点就行）：\n"
            "1. 如果还没改过机：点【① 阶段 1】，程序自动准备官方固件、打 telnet 补丁并从网页端口刷入，重启后获得 root。\n"
            "2. 如果已经是 root（能 telnet 登录）或已完成阶段 1：点【② 阶段 2】，程序自动打三合一补丁写入备用系统槽并切换启动。\n"
            "3. 全部完成后：打开手机 QQ 音乐 → 我的 → 设备投放（QPlay），等约 30 秒会出现 'LISA - <音箱名>'。\n"
            "4. 端口开放：23 (root telnet，空密码)、45678 (QQ 音乐 DLNA)、8090 (SoundTouch API)。A/B 双槽保留原系统可回退。")
        tips.config(state="disabled")

    def _build_homekit_tab(self):
        f = self.tab_homekit
        t = tk.Text(f, wrap="word", font=("Microsoft YaHei", 10), padx=12, pady=12)
        t.pack(fill="both", expand=True)
        t.insert("end",
            "关于你说的“苹果那个 ha 协议”——其实有两个容易混淆的东西：\n\n"
            "1. HomeKit（Apple HAP 协议）：苹果官方的智能家居配件协议（'添加到 Home'）。\n"
            "2. Home Assistant（简称 HA）：开源智能家居平台，可以桥接米家/QQ音乐/自定义设备到 HomeKit。\n\n"
            "这台 Bose Wave SoundTouch 以后怎么接入 HomeKit / HA：\n"
            "• 推荐方案（简单、不动音箱固件）：在你的电脑/NAS/树莓派上装 Home Assistant + HASS Bridge，\n"
            "  在 HA 里配置 Bose SoundTouch 集成（原生支持 SoundTouch 的 8090 HTTP API：开关、音量、音源、曲目、暂停）。\n"
            "  或者装 'Bose SoundTouch' HACS 集成 + HomeKit Bridge，直接映射成 HomeKit 扬声器。\n"
            "• 关于 QQ 音乐 AirPlay 到 HomeKit：音箱本身原生支持 AirPlay 1，iPhone 可以直接选它隔空播放（QQ音乐也可走系统 AirPlay）。\n"
            "  若想把 QQ音乐/其他流媒体通过 HomeKit 推送，可以在 HA 里加一个 Media Player 桥。\n\n"
            "后续我们会在这个页面加一个【一键生成 HA 接入配置 / 检测音箱是否已接入 HA】的按钮。")
        t.config(state="disabled")

    def log(self, msg, end="\n"):
        self.q.put(("log", str(msg) + end))

    def set_progress(self, p):
        self.q.put(("prog", float(p)))

    def _drain_queue(self):
        try:
            while True:
                kind, val = self.q.get_nowait()
                if kind == "log":
                    self.log_text.insert("end", val)
                    self.log_text.see("end")
                elif kind == "prog":
                    self.progress["value"] = val
                elif kind == "done":
                    self.busy = False
                    self.b1.config(state="normal")
                    self.b2.config(state="normal")
        except queue.Empty:
            pass
        self.after(100, self._drain_queue)

    def run_bg(self, fn):
        if self.busy:
            messagebox.showwarning("请稍候", "当前已有任务正在执行，请勿重复点击。")
            return
        self.busy = True
        self.b1.config(state="disabled")
        self.b2.config(state="disabled")
        self.set_progress(0)

        def wrap():
            try:
                fn()
                self.log("\n✔ 当前步骤执行完成。")
            except Exception as e:
                self.log(f"\n✘ 出错：{e}")
                try:
                    self.after(0, lambda msg=str(e): messagebox.showerror("操作未完成", msg))
                except Exception:
                    pass
            finally:
                self.q.put(("done", True))
        threading.Thread(target=wrap, daemon=True).start()

    # 重载 run_bg 的错误弹窗支持
    @staticmethod
    def _noop():
        pass

    def pick_file(self, var, pattern):
        p = filedialog.askopenfilename(title="选择文件", filetypes=[("固件文件", pattern), ("所有文件", "*.*")])
        if p:
            var.set(p)

    def scan_lan(self):
        self.run_bg(self._scan_lan)

    def _scan_lan(self):
        found = []
        subnet = self.host.get().rsplit(".", 1)[0]
        self.log(f"在 {subnet}.1~254 扫描 8090 端口...")
        import concurrent.futures
        def probe(i):
            ip = f"{subnet}.{i}"
            if tcp_open(ip, 8090, 0.35):
                try:
                    st, d = http_get_info(ip, 8090, "/info", 2)
                    if "SoundTouch" in d or "Wave" in d:
                        m = re.search(r"<name>(.*?)</name>", d)
                        return ip, m.group(1) if m else "?"
                except Exception:
                    pass
            return None
        with concurrent.futures.ThreadPoolExecutor(max_workers=64) as ex:
            for r in ex.map(probe, range(1, 255)):
                if r:
                    found.append(r)
        if found:
            ip, name = found[0]
            self.host.set(ip)
            self.log(f"发现音箱：{ip} ({name})")
            if len(found) > 1:
                self.log("多台设备：" + ", ".join(f"{i}({n})" for i, n in found))
        else:
            self.log("未找到 SoundTouch 音箱，请确认音箱已开机、和电脑在同一局域网。")

    def check_connection(self):
        h = self.host.get().strip()
        for p in (8090, 23, 45678, 17008):
            self.log(f"端口 {p}: {'OPEN' if tcp_open(h, p) else '关闭/未响应'}")

    def _wait_host_back(self, ports, timeout_s, label):
        h = self.host.get().strip()
        t0 = time.time()
        while time.time() - t0 < timeout_s:
            if all(tcp_open(h, p, 1.0) for p in ports):
                self.log(f"{label} 已上线（用时 {int(time.time()-t0)} 秒）")
                return True
            time.sleep(4)
        raise RuntimeError(f"等待 {timeout_s} 秒后 {label} 仍未上线，请手动确认音箱是否开机。")

    # ---------- 阶段 1 ----------
    def stage1(self):
        h = self.host.get().strip()
        self.log("=== 阶段 1：解锁 Root Telnet ===")
        if not tcp_open(h, 8090, 2):
            self.log("8090 无响应，尝试唤醒音箱...")
            http_post_key(h, "POWER")
            time.sleep(5)
        if not tcp_open(h, 23, 1.5):
            stu = ensure_official_stu(HERE, self.stu_path.get().strip(), self.zip_path.get().strip(),
                                      self.proxy.get().strip(), self.log)
            out_stu = os.path.join(HERE, "Update_telnet.stu")
            self.log("正在生成 telnet 补丁固件包 Update_telnet.stu...")
            patched = build_stage1_stu(open(stu, "rb").read())
            open(out_stu, "wb").write(patched)
            self.log(f"补丁包已生成：{out_stu}（MD5 {hashlib.md5(patched).hexdigest()}）")
            if not tcp_open(h, 17008, 2):
                raise RuntimeError("17008 升级端口不通，请确认音箱已开机且没有被别的升级任务占用。")
            self.log("开始上传到 17008/update.html（期间请保持音箱通电不要断电）...")
            upload_stu(h, out_stu, self.log, self.set_progress)
            self.log("等待音箱安装并重启（最长等待 8 分钟）...")
            time.sleep(15)
            self._wait_host_back([8090, 23], 480, "音箱 (telnet)")
        else:
            self.log("检测到 23 端口已开放，检查 telnet root 登录...")
        txt = telnet_run(h, ["id"])
        self.log(txt)
        if "uid=0" not in txt:
            raise RuntimeError("telnet 登录未获得 root，请查看日志")
        self.set_progress(100)
        self.log("✔ 阶段 1 成功！你现在可以 telnet 用 root 登录音箱。接下来点【② 阶段 2】。")

    # ---------- 阶段 2 ----------
    def stage2(self):
        h = self.host.get().strip()
        self.log("=== 阶段 2：开启 QQ 音乐 DLNA ===")
        # 检查是否已经阶段2就绪
        if tcp_open(h, 45678, 1.5) and not tcp_open(h, 23, 0.5):
            pass
        if not tcp_open(h, 23, 1.5):
            if tcp_open(h, 45678, 1.5):
                self.log("检测到 45678 已在监听，但仍需确认补丁，请确保已完成阶段 1。")
            raise RuntimeError("23 (telnet) 未开放，请先执行【① 阶段 1】。")
        cmdline = telnet_run(h, ["cat /proc/cmdline", "md5sum /opt/Bose/UpnpSource"])
        self.log(cmdline)
        m = re.search(r"ubi\.mtd=(\d+)", cmdline)
        if not m:
            raise RuntimeError("无法解析当前启动槽位 (ubi.mtd=?)")
        cur_mtd = int(m.group(1))
        target_mtd = 8 if cur_mtd == 9 else 9
        target_boot = "run nand_boot" if target_mtd == 8 else "run nand_boot2"
        self.log(f"当前运行槽位 mtd{cur_mtd}，目标写入备用槽 mtd{target_mtd}，切换 bootcmd={target_boot}")

        stu = ensure_official_stu(HERE, self.stu_path.get().strip(), self.zip_path.get().strip(),
                                  self.proxy.get().strip(), self.log)
        self.log("正在生成三合一补丁 UBI 镜像（telnet + 45678 + Select URL 修复）...")
        ubi_img = build_stage2_ubi(open(stu, "rb").read())
        img_dir = os.path.join(HERE, "_http")
        os.makedirs(img_dir, exist_ok=True)
        open(os.path.join(img_dir, "ubi_patched.img"), "wb").write(ubi_img)
        self.log("三合一镜像自检通过 (MD5 cd570769c852150e4ff05c69eb86c3fe)")

        srv = DownloadServer(img_dir)
        try:
            pc_ip = local_ip_for(h)
            self.log(f"本地镜像服务已启动：http://{pc_ip}:{srv.port}/ubi_patched.img")
            telnet_run(h, [
                "mkdir -p /mnt/nv/pong",
                "ln -sf /usr/bin/fw_printenv /mnt/nv/fw_setenv",
            ])
            self.log(f"正在向音箱 mtd{target_mtd} 写入三合一系统（约 2 分钟）...")
            self.set_progress(25)
            res = telnet_run(h, [
                f"(wget -O - http://{pc_ip}:{srv.port}/ubi_patched.img | ubiformat /dev/mtd{target_mtd} -f - -S 74973184 -y) >/mnt/nv/ubi_stage2.log 2>&1",
            ], timeout=360)
            self.log("ubiformat 写入结束，开始挂载校验...")
            self.set_progress(80)
            verify_cmds = [
                f"ubidetach -m {target_mtd} 2>/dev/null; ubiattach -m {target_mtd} -d 3",
                "mount -t ubifs -o ro ubi3:rootfs /mnt/nv/pong",
                "dd if=/mnt/nv/pong/opt/Bose/UpnpSource bs=1 skip=1213200 count=16 2>/dev/null | hexdump -C",
                "dd if=/mnt/nv/pong/opt/Bose/UpnpSource bs=1 skip=1284856 count=16 2>/dev/null | hexdump -C",
                "grep 'true #' /mnt/nv/pong/etc/init.d/telnetd",
                "umount /mnt/nv/pong; ubidetach -m 8 2>/dev/null; ubidetach -m 9 2>/dev/null; echo VERIFY_OK",
            ]
            vtxt = telnet_run(h, verify_cmds, timeout=60)
            self.log(vtxt)
            if "6e b2 00 00" not in vtxt or "78 40 9d e5" in vtxt or "78 50 9d e5" not in vtxt or "VERIFY_OK" not in vtxt:
                raise RuntimeError("镜像写入后校验未通过，为安全起见未切换启动（当前系统未受影响，可重试）")

            self.log("校验通过，切换启动槽并重启音箱...")
            telnet_run(h, [
                f'/mnt/nv/fw_setenv bootcmd "{target_boot}"',
                "sync",
            ])
            self.set_progress(95)
            try:
                telnet_run(h, ["busybox reboot -f"], timeout=5)
            except Exception:
                pass
        finally:
            srv.close()

        time.sleep(15)
        self._wait_host_back([8090, 23], 300, "音箱")
        self.log("等待 UpnpSource / APServer 完全启动...")
        for _ in range(20):
            if tcp_open(h, 45678, 1.5):
                break
            time.sleep(4)
        if not tcp_open(h, 45678, 1.5):
            raise RuntimeError("重启后 45678 未监听，请查看日志。")
        # 验证进程完好
        chk = telnet_run(h, ["netstat -lntp | grep -E '45678|40013'", "ps | grep APServer | grep -v grep"])
        self.log(chk)
        self.log("设备名称：")
        _, info = http_get_info(h, 8090, "/info")
        nm = re.search(r"<name>(.*?)</name>", info)
        self.log(f"音箱名称：{nm.group(1) if nm else 'LISA'}")
        self.log("✔ 阶段 2 成功！现在打开手机 QQ 音乐 → 我的 → 设备投放，约 30 秒内会出现 'LISA - 你的音箱名'。点连接即可播放。")
        self.set_progress(100)


# 弹窗错误提示挂到 queue 处理里
_orig_drain = App._drain_queue
def _drain(self):
    try:
        _orig_drain(self)
    except Exception:
        pass
    # 检查 err
    # 已在 _drain_queue 内处理 done，这里简单轮询弹窗由 messagebox 触发在 run_bg 中不弹，直接日志即可
App._drain_queue = _drain


def main():
    global lzo
    if lzo is None:
        base = os.path.dirname(sys.executable) if getattr(sys, "frozen", False) else HERE
        if base not in sys.path:
            sys.path.insert(0, base)
        try:
            import lzo as _l
            lzo = _l
        except Exception as e:
            root = tk.Tk()
            root.withdraw()
            messagebox.showerror("缺少 LZO 组件", f"未找到 lzo.pyd：\n{e}\n请把 lzo.pyd 放到程序同目录，或先执行 pip install python-lzo")
            return
    app = App()
    app.mainloop()


if __name__ == "__main__":
    main()
