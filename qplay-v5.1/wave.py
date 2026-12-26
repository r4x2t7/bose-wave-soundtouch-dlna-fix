#!/usr/bin/env python3
"""电竞房 Bose Wave 的本地维护工具。仅适用于已经安装 v4 的这一台。"""

import argparse
import hashlib
import http.client
import http.server
import ipaddress
import secrets
import shlex
import socket
import threading
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ip = "192.168.10.5"


def cmd(command, timeout=20):
    with socket.create_connection((ip, 23), timeout=6) as s:

        def rd(m):
            b = b""
            until = time.monotonic() + timeout
            while m not in b:
                s.settimeout(max(0.01, until - time.monotonic()))
                part = s.recv(8192)
                if not part:
                    raise EOFError("设备已断开")
                b += part
            return b

        rd(b"login:")
        s.sendall(b"root\n")
        rd(b"# ")
        s.sendall(b"stty -echo; echo 'ready''here'\n")
        rd(b"readyhere")
        rdm = secrets.token_hex(6)
        s.sendall(
            (
                "echo 'start" + rdm + "'; " + command + "; echo 'end" + rdm + "'\n"
            ).encode()
        )
        r = (
            rd(("end" + rdm).encode())
            .split(("start" + rdm).encode())[-1]
            .split(("end" + rdm).encode())[0]
        )
        s.sendall(b"exit\n")
        return r.decode(errors="replace").replace("\r", "").strip()


def upload(src, target):
    data = Path(src).read_bytes()
    h = hashlib.sha256(data).hexdigest()
    token = "/" + secrets.token_hex(16)

    class Server(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            if self.client_address[0] != ip or self.path != token:
                return self.send_error(404)
            self.send_response(200)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, *a):
            pass

    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sk:
        sk.connect((ip, 23))
        addr = sk.getsockname()[0]
    with http.server.ThreadingHTTPServer((addr, 0), Server) as srv:
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        try:
            to = shlex.quote(target)
            result = cmd(
                f"wget -q -O {to} http://{addr}:{srv.server_port}{token} && busybox sha256sum {to}",
                90,
            )
            if h not in result:
                raise RuntimeError("传输校验失败")
            print("已核对", Path(src).name)
        finally:
            srv.shutdown()


ROOT = Path(__file__).resolve().parent
STAGE = "/tmp/qplay51-in"
V4 = "a73d2acfe627734e61b41deabfaf0af22080ec715101a502e60e7e2542fd9747"
V5 = "e02ff5ac9ded9ffe9f675c8c93b278448463288e885aeb134928f88cdded9c07"


def identify():
    if not ipaddress.IPv4Address(ip).is_private:
        raise ValueError("只接受局域网地址")
    conn = http.client.HTTPConnection(ip, 8090, timeout=5)
    try:
        conn.request("GET", "/info")
        r = conn.getresponse()
        doc = ET.fromstring(r.read(65536))
    finally:
        conn.close()
    if (
        doc.get("deviceID") != "000C8ADBE1B2"
        or doc.findtext("type") != "Wave SoundTouch"
        or not doc.findtext(".//softwareVersion", "").startswith("7.2.21.")
    ):
        raise RuntimeError("音箱身份或固件与本修复包不匹配，已停止。")
    print(doc.findtext("name"), ip, "Wave SoundTouch 7.2.21")


def player_state():
    """Only read the transport state. Do not request title, metadata or URI."""
    ns = "urn:schemas-upnp-org:service:AVTransport:1"
    body = (
        '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">'
        f'<s:Body><u:GetTransportInfo xmlns:u="{ns}">'
        "<InstanceID>0</InstanceID></u:GetTransportInfo></s:Body></s:Envelope>"
    )
    conn = http.client.HTTPConnection(ip, 45678, timeout=6)
    try:
        conn.request(
            "POST",
            "/UD/BO5EBO5E-F00D-F00D-FEED-000C8ADBE1B2?2",
            body,
            {
                "Content-Type": "text/xml; charset=utf-8",
                "SOAPACTION": f'"{ns}#GetTransportInfo"',
            },
        )
        r = conn.getresponse()
        if r.status != 200:
            return ""
        return ET.fromstring(r.read(65536)).findtext(".//CurrentTransportState", "")
    except (OSError, ET.ParseError, http.client.HTTPException):
        return ""
    finally:
        conn.close()


def info():
    checks = [
        "cd /tmp/qplay_fix 2>/dev/null || cd /tmp",
        "echo DAEMON=$(cat daemon.pid 2>/dev/null)",
        "echo OWNER=$(cat /proc/$(cat daemon.pid 2>/dev/null)/comm 2>/dev/null)",
        "echo RENDER=$(pidof UpnpSource)",
        "echo BRIDGE=$(pidof wave-bridge)",
        "echo SEEK=$(cat native.ok 2>/dev/null)",
        'echo ROUTES=$(iptables -t nat -nL PREROUTING|grep -c "dpt:45678 to:.*:18093")',
        "echo ADDR=$(cat address 2>/dev/null)",
        'echo BASE=$(busybox sha256sum /opt/Bose/UpnpSource|cut -d" " -f1)',
        'echo RUN=$(busybox sha256sum /proc/$(pidof UpnpSource)/exe|cut -d" " -f1)',
        'echo START=$(busybox sha256sum /mnt/nv/qplay_fix_daemon.sh|cut -d" " -f1)',
        'echo BIN=$(busybox sha256sum /proc/$(pidof wave-bridge)/exe 2>/dev/null|cut -d" " -f1)',
    ]
    s = cmd("; ".join(checks), 30)
    out = dict(x.split("=", 1) for x in s.splitlines() if "=" in x)
    base = out.get("BASE") == V4
    bridge = (
        out.get("BRIDGE", "").isdigit()
        and out.get("DAEMON", "").isdigit()
        and out.get("OWNER") == "qplay_fix_daemo"
        and out.get("BIN") == digest("bridge")
        and out.get("ADDR") == ip
        and out.get("ROUTES") == "1"
        and out.get("START") == digest("start")
    )
    seek = (
        out.get("RENDER", "").isdigit()
        and out.get("SEEK") == out.get("RENDER")
        and out.get("RUN") == V5
    )
    print("原 v4 文件完整" if base else "请检查原程序版本")
    print("连播修复在线" if bridge else "连播修复尚未就绪")
    print("MP3 跳转已加载" if seek else "跳转尚未加载")
    state = player_state()
    label = {
        "PLAYING": "播放中",
        "PAUSED_PLAYBACK": "暂停中",
        "STOPPED": "已停止",
        "TRANSITIONING": "切换中",
        "NO_MEDIA_PRESENT": "空闲",
    }
    if state:
        print("投播接口正常", label.get(state, state))
    else:
        print("投播接口尚未就绪")
    return base and bridge and seek and bool(state)


def digest(kind):
    return (ROOT / (kind + ".sha256")).read_text().strip()


def verify():
    for line in (ROOT / "SHA256SUMS").read_text().splitlines():
        h, rel = line.split("  ", 1)
        if hashlib.sha256((ROOT / rel).read_bytes()).hexdigest() != h:
            raise RuntimeError("文件校验失败 " + rel)


def main():
    global ip
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument(
        "action",
        nargs="?",
        choices=["status", "install", "restore", "check-files"],
        default="status",
    )
    p.add_argument("--ip", default=ip, help="音箱当前局域网 IPv4 地址")
    args = p.parse_args()
    ip = args.ip
    if args.action == "check-files":
        verify()
        print("所有交付文件一致")
        return
    identify()
    if args.action == "status":
        if not info():
            raise SystemExit(1)
        return
    verify()
    if args.action == "install" and info():
        print("现有版本正常，无需重复安装。")
        return
    files = (
        ["start.sha256", "rollback.sh"]
        if args.action == "restore"
        else [
            "install.sh",
            "native/seek.bin",
            "native/select.bin",
            "wave-bridge.gz",
            "bridge.sha256",
            "start.sha256",
            "qplay_fix_daemon.sh",
        ]
    )
    if (
        cmd(
            "umask 077; mkdir -p "
            + STAGE
            + " && test ! -L "
            + STAGE
            + " && chmod 700 "
            + STAGE
            + " && echo STAGE_OK"
        )
        != "STAGE_OK"
    ):
        raise RuntimeError("无法建立临时安装目录")
    try:
        for f in files:
            upload(ROOT / f, STAGE + "/" + Path(f).name)
        script = "install.sh" if args.action == "install" else "rollback.sh"
        res = cmd("sh " + STAGE + "/" + script + " && echo OP_OK", 90)
        if "OP_OK" not in res:
            raise RuntimeError("未完成，请检查版本、备份和空间。" + res[-200:])
    finally:
        cmd(
            "rm -f "
            + " ".join(STAGE + "/" + Path(f).name for f in files)
            + "; rmdir "
            + STAGE
            + " 2>/dev/null || :"
        )
    if args.action == "restore":
        print("已切回旧守护脚本，正在核对投播服务。")
        for _ in range(20):
            time.sleep(2)
            check = cmd(
                "busybox sha256sum /proc/$(pidof UpnpSource)/exe /mnt/nv/qplay_fix_daemon.sh 2>/dev/null"
            )
            old = hashlib.sha256(
                (ROOT / "backup/qplay_fix_daemon.v4.sh").read_bytes()
            ).hexdigest()
            if V4 in check and old in check and player_state():
                print("已还原 v4")
                return
        raise RuntimeError("请检查投播服务状态")
    for _ in range(25):
        time.sleep(2)
        if "ready" in cmd("test -s /tmp/qplay_fix/address && cat /tmp/qplay_fix/ready"):
            if info():
                return
            break
    raise RuntimeError("请待音箱空闲后重启，等待约 3 分钟再运行 status。")


if __name__ == "__main__":
    try:
        main()
    except (
        OSError,
        EOFError,
        RuntimeError,
        ValueError,
        ET.ParseError,
        http.client.HTTPException,
    ) as e:
        raise SystemExit(f"操作未完成。{e}") from None
