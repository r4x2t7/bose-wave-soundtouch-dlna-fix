#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Bose Wave SoundTouch (shelby / lisa) 非交互命令行工具（供 Skill / Agent 调用）
子命令：
  scan                                扫描局域网 SoundTouch 音箱
  info --host IP                      查看 /info /now_playing 及关键端口
  telnet --host IP --cmd "命令"       以 root 在音箱 telnet 执行命令
  build-stage1-stu --stu FILE -o FILE 生成阶段 1 telnet 补丁 Update.stu
  build-stage2-ubi --stu FILE -o FILE 生成三合一补丁 UBI 镜像
  push-ubi --host IP --img FILE --target-mtd 8 --boot "run nand_boot"
                                      通过 root telnet + 本地 HTTP 把镜像刷入指定槽并切换重启
"""
import argparse
import concurrent.futures
import hashlib
import http.client
import os
import re
import socket
import struct
import sys
import time
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
if os.path.isdir(HERE):
    sys.path.insert(0, HERE)

try:
    import lzo
except ImportError:
    lzo = None

STU_SIZE = 95118823
STU_SHA256 = "2cfad67deb1c1d47b7001cd061c9bdc4c3425ca900a25916e7249594a336c221"
PEB_SIZE = 131072
DATA_OFF = 0x1000
UBIFS_MAGIC = 0x06101831
PORT_FILE_OFF = 0x128314
SEL_FILE_OFF = 0x139AF8
SEL_PATCH = bytes.fromhex("78509de50410a0e10500a0e16adcfeeb")
TELNETD_OLD = b"test -e /etc/remote_services || test -e /mnt/nv/remote_services || exit 0\n"
TELNETD_NEW = b"true #4V2/t5Y7HYHxRr#uidjo" + b" " * (73 - 26) + b"\n"
EXPECTED_UBI_MD5 = "cd570769c852150e4ff05c69eb86c3fe"


def lzodec(buf, usize):
    if lzo is None:
        raise SystemExit("缺少 lzo.pyd：请把同目录 lzo.pyd 放好，或设置 PYTHONPATH")
    return lzo.decompress(bytes(buf), False, usize)


def extract_ubi(data):
    if len(data) != STU_SIZE or hashlib.sha256(data).hexdigest() != STU_SHA256:
        raise SystemExit("Update.stu 不是官方 7.2.21 原版（SHA256/大小不符）")
    off = 0x14
    while off + 0x124 <= len(data):
        h = data[off:off + 0x124]
        name = h[4:36].split(b"\x00")[0].decode("latin1")
        sz = struct.unpack_from(">I", h, 0x84)[0]
        if name == "ubi.img":
            return bytearray(data[off + 0x124:off + 0x124 + sz])
        off += 0x124 + sz
    raise SystemExit("找不到 ubi.img 块")


def find_node(ubi, inode, blk=None, contain=None):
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
            if ntype == 1 and struct.unpack_from("<I", ubi, p + 24)[0] == inode:
                key = struct.unpack_from("<I", ubi, p + 28)[0] & 0x1FFFFFFF
                if blk is None or key == blk:
                    usize = struct.unpack_from("<I", ubi, p + 40)[0]
                    ctype = struct.unpack_from("<H", ubi, p + 44)[0]
                    if ctype == 1:
                        raw = lzodec(ubi[p + 0x30:p + nlen], usize)
                        if contain is None or contain in raw:
                            return p, nlen, raw
            off += (nlen + 7) & ~7
    raise RuntimeError(f"UBIFS node not found inode={inode} blk={blk}")


def write_node(ubi, pos, nlen, new_raw, clen):
    comp = None
    for lv in (9, 8, 7, 6, 5):
        c = lzo.compress(new_raw, lv, False)
        if len(c) == clen:
            comp = c
            break
    if comp is None or lzodec(comp, len(new_raw)) != new_raw:
        raise RuntimeError("LZO recompression mismatch")
    ubi[pos + 0x30:pos + 0x30 + clen] = comp
    struct.pack_into("<I", ubi, pos + 4, (zlib.crc32(bytes(ubi[pos + 8:pos + nlen])) & 0xffffffff) ^ 0xFFFFFFFF)


def do_patch_telnet(ubi):
    pos, nlen, raw = find_node(ubi, 905, 0, b"/usr/sbin/telnetd")
    write_node(ubi, pos, nlen, raw.replace(TELNETD_OLD, TELNETD_NEW), nlen - 0x30)


def build_stage1(stu):
    ubi = extract_ubi(stu)
    do_patch_telnet(ubi)
    data = bytearray(stu)
    off = 0x14
    while True:
        h = data[off:off + 0x124]
        name = h[4:36].split(b"\x00")[0].decode("latin1")
        sz = struct.unpack_from(">I", h, 0x84)[0]
        if name == "ubi.img":
            ubi_off, ubi_sz = off, sz
            break
        off += 0x124 + sz
    data[ubi_off + 0x124:ubi_off + 0x124 + ubi_sz] = ubi
    ver = b"7.2.38.19576.1125107"
    data[ubi_off + 0x94:ubi_off + 0x94 + 20] = ver
    payload = bytes(data[ubi_off + 0x124:ubi_off + 0x124 + ubi_sz])
    struct.pack_into(">I", data, ubi_off + 0x118, zlib.crc32(payload) & 0xffffffff)
    struct.pack_into(">I", data, ubi_off + 0x120, zlib.crc32(bytes(data[ubi_off:ubi_off + 0x120])) & 0xffffffff)
    struct.pack_into(">I", data, 0x10, zlib.crc32(bytes(data[0:0x10])) & 0xffffffff)
    return bytes(data)


def build_stage2(stu):
    ubi = extract_ubi(stu)
    do_patch_telnet(ubi)
    blk = PORT_FILE_OFF // 4096
    off_in = PORT_FILE_OFF % 4096
    pos, nlen, raw = find_node(ubi, 291, blk)
    assert raw[off_in:off_in + 4] == bytes.fromhex("9b1f0000")
    write_node(ubi, pos, nlen, raw[:off_in] + struct.pack("<I", 45678) + raw[off_in + 4:], nlen - 0x30)
    blk2 = SEL_FILE_OFF // 4096
    off2 = SEL_FILE_OFF % 4096
    pos2, nlen2, raw2 = find_node(ubi, 291, blk2)
    assert raw2[off2:off2 + 16] == bytes.fromhex("0400a0e158108de20020a0e31f3f03eb")
    write_node(ubi, pos2, nlen2, raw2[:off2] + SEL_PATCH + raw2[off2 + 16:], nlen2 - 0x30)
    raw_out = bytes(ubi)
    md5 = hashlib.md5(raw_out).hexdigest()
    if md5 != EXPECTED_UBI_MD5:
        raise RuntimeError(f"UBI md5 mismatch: {md5}")
    return raw_out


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


def http_get(host, port, path, timeout=4):
    c = http.client.HTTPConnection(host, port, timeout=timeout)
    try:
        c.request("GET", path)
        r = c.getresponse()
        return r.status, r.read().decode("utf-8", "replace")
    finally:
        c.close()


def telnet_run(host, cmds, timeout=15):
    s = socket.socket()
    s.settimeout(5)
    s.connect((host, 23))

    def ru(marker, t=4.0):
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

    ru("login: ")
    s.sendall(b"root\n")
    ru("# ")
    out = []
    for c in cmds:
        s.sendall(c.encode("utf-8") + b"\n")
        time.sleep(0.4)
        s.sendall(b"echo __D__\n")
        out.append(ru("__D__", timeout))
    s.close()
    return "\n".join(out)


def local_ip_for(target):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.connect((target, 80))
    ip = s.getsockname()[0]
    s.close()
    return ip


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="sub", required=True)
    sub.add_parser("scan")
    p = sub.add_parser("info")
    p.add_argument("--host", required=True)
    p = sub.add_parser("telnet")
    p.add_argument("--host", required=True)
    p.add_argument("--cmd", action="append", required=True)
    p = sub.add_parser("build-stage1-stu")
    p.add_argument("--stu", required=True)
    p.add_argument("-o", required=True)
    p = sub.add_parser("build-stage2-ubi")
    p.add_argument("--stu", required=True)
    p.add_argument("-o", required=True)
    p = sub.add_parser("push-ubi")
    p.add_argument("--host", required=True)
    p.add_argument("--img", required=True)
    p.add_argument("--target-mtd", type=int, required=True, choices=[8, 9])
    p.add_argument("--boot", required=True)
    p.add_argument("--no-reboot", action="store_true")
    args = ap.parse_args()

    if args.sub == "scan":
        found = []
        def probe(ip):
            if tcp_open(ip, 8090, 0.35):
                try:
                    st, d = http_get(ip, 8090, "/info", 2)
                    if "SoundTouch" in d or "Wave" in d:
                        m = re.search(r"<name>(.*?)</name>", d)
                        v = re.search(r"<softwareVersion>([^< ]+)", d)
                        return (ip, m.group(1) if m else "?", v.group(1) if v else "?")
                except Exception:
                    pass
            return None
        for cidr in ("192.168.1.", "192.168.10.", "192.168.31.", "192.168.50.", "10.0.0."):
            with concurrent.futures.ThreadPoolExecutor(max_workers=64) as ex:
                for r in ex.map(lambda i: probe(cidr + str(i)), range(1, 255)):
                    if r:
                        found.append(r)
        for f in found:
            print(f"IP={f[0]}  NAME={f[1]}  FW={f[2]}")
        if not found:
            print("未找到 SoundTouch 音箱（请确认已开机并与本机同一局域网）")
        return

    if args.sub == "info":
        h = args.host
        for p in (23, 80, 8090, 8091, 45678, 17000, 17008):
            print(f"port {p}: {'OPEN' if tcp_open(h, p, 0.8) else 'closed'}")
        if tcp_open(h, 8090, 1):
            _, d = http_get(h, 8090, "/info")
            print(d)
            _, d2 = http_get(h, 8090, "/now_playing")
            print(d2)
        return

    if args.sub == "telnet":
        print(telnet_run(args.host, args.cmd))
        return

    if args.sub == "build-stage1-stu":
        out = build_stage1(open(args.stu, "rb").read())
        open(args.o, "wb").write(out)
        print(f"OK {args.o} md5={hashlib.md5(out).hexdigest()}")
        return

    if args.sub == "build-stage2-ubi":
        out = build_stage2(open(args.stu, "rb").read())
        open(args.o, "wb").write(out)
        print(f"OK {args.o} md5={hashlib.md5(out).hexdigest()}")
        return

    if args.sub == "push-ubi":
        import http.server
        import threading
        import functools
        img_dir = os.path.dirname(os.path.abspath(args.img))
        fname = os.path.basename(args.img)
        handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=img_dir)
        srv = http.server.ThreadingHTTPServer(("0.0.0.0", 0), handler)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        port = srv.server_address[1]
        ip = local_ip_for(args.host)
        print(f"Serving {fname} on http://{ip}:{port}/{fname}")
        try:
            telnet_run(args.host, ["ln -sf /usr/bin/fw_printenv /mnt/nv/fw_setenv"])
            print(telnet_run(args.host, [
                f"(wget -O - http://{ip}:{port}/{fname} | ubiformat /dev/mtd{args.target_mtd} -f - -S 74973184 -y) >/mnt/nv/push_ubiformat.log 2>&1",
            ], timeout=360)[-500:])
            v = telnet_run(args.host, [
                f"ubidetach -m {args.target_mtd} 2>/dev/null; ubiattach -m {args.target_mtd} -d 3",
                "mkdir -p /mnt/nv/vchk && mount -t ubifs -o ro ubi3:rootfs /mnt/nv/vchk",
                "dd if=/mnt/nv/vchk/opt/Bose/UpnpSource bs=1 skip=1213200 count=8 2>/dev/null | hexdump -C",
                "dd if=/mnt/nv/vchk/opt/Bose/UpnpSource bs=1 skip=1284856 count=8 2>/dev/null | hexdump -C",
                "umount /mnt/nv/vchk; ubidetach -m 8 2>/dev/null; ubidetach -m 9 2>/dev/null; echo OK_V",
            ], timeout=60)
            print(v)
            if "6e b2 00 00" not in v or "78 50 9d e5" not in v or "OK_V" not in v:
                raise SystemExit("校验未通过，不切换启动槽（当前系统未受影响）")
            print(telnet_run(args.host, [f'/mnt/nv/fw_setenv bootcmd "{args.boot}"', "fw_printenv bootcmd", "sync"]))
            if not args.no_reboot:
                try:
                    telnet_run(args.host, ["busybox reboot -f"], timeout=5)
                except Exception:
                    pass
                print("Reboot command sent.")
        finally:
            srv.shutdown()
            srv.server_close()


if __name__ == "__main__":
    main()
