#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Bose Wave SoundTouch (7.2.21) 跨平台固件补丁生成器 —— Mac / Linux / Windows 通用
纯 Python 标准库实现（无需安装 python-lzo！使用预压缩 UBIFS 节点直接原位替换 + CRC32 重算）。

用法（在 Mac 终端）：
  python3 mac-tools/mac_patch_firmware.py stage1 --stu /path/to/Update.stu -o Update_telnet.stu
  python3 mac-tools/mac_patch_firmware.py stage2-ubi --stu /path/to/Update.stu -o ubi_patched.img
"""
import argparse
import hashlib
import os
import struct
import sys
import zlib

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

UBI_IN_STU_OFF = 0xb0ea04
UBI_SIZE = 74973184
STU_SIZE = 95118823

# 官方原版 7.2.21 STU 中各 UBIFS 节点的精确位置与长度
STAGE1_NODES = [
    # (在 ubi.img 内的偏移, 长度, assets/nodes.bin 中的偏移, 文件说明)
    (55687136, 328, 0, "/etc/init.d/telnetd"),
]

STAGE2_NODES = [
    (55687136, 328, 0, "/etc/init.d/telnetd"),
    (24881064, 2368, 328, "UpnpSource 端口 8091->45678"),
    (24931456, 2788, 328 + 2368, "UpnpSource Select 空 URL 修复"),
]

_EMBEDDED_NODES_B64 = """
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
yn3ZBE0ecEweEQAA
"""

def load_nodes_blob():
    import base64
    return base64.b64decode(_EMBEDDED_NODES_B64)

def extract_ubi(data):
    if len(data) != STU_SIZE:
        print(f"[!] 警告：STU 大小 {len(data)} 与官方 7.2.21 ({STU_SIZE}) 不一致", file=sys.stderr)
    off = 0x14
    while off + 0x124 <= len(data):
        h = bytes(data[off:off + 0x124])
        name = h[4:36].split(b"\x00")[0].decode("latin1")
        sz = struct.unpack_from(">I", h, 0x84)[0]
        if name == "ubi.img":
            return off, bytearray(data[off + 0x124:off + 0x124 + sz])
        off += 0x124 + sz
    raise RuntimeError("STU 中找不到 ubi.img 块")


def apply_node(ubi, rel_off, expected_len, node_bytes, label):
    if len(node_bytes) != expected_len:
        raise RuntimeError(f"{label} 节点长度不符: {len(node_bytes)} != {expected_len}")
    magic = struct.unpack_from("<I", ubi, rel_off)[0]
    if magic != 0x06101831:
        raise RuntimeError(f"{label} 在原 STU 对应偏移 {rel_off:#x} 处不是 UBIFS 节点魔数 ({magic:#x})，请确认使用官方 7.2.21 原版 STU")
    orig_nlen = struct.unpack_from("<I", ubi, rel_off + 16)[0]
    if orig_nlen != expected_len:
        raise RuntimeError(f"{label} 原节点长度 {orig_nlen} != 预编译节点长度 {expected_len}")
    ubi[rel_off:rel_off + expected_len] = node_bytes
    # 重算 UBIFS 节点 CRC32（含头部字节 8..nlen）
    crc = (zlib.crc32(bytes(ubi[rel_off + 8:rel_off + expected_len])) & 0xffffffff) ^ 0xffffffff
    struct.pack_into("<I", ubi, rel_off + 4, crc)


def cmd_stage1(args):
    blob = load_nodes_blob()
    data = bytearray(open(args.stu, "rb").read())
    ubi_off, ubi = extract_ubi(data)

    for rel_off, ln, blob_off, label in STAGE1_NODES:
        apply_node(ubi, rel_off, ln, blob[blob_off:blob_off + ln], label)

    # 写回 ubi.img
    data[ubi_off + 0x124:ubi_off + 0x124 + len(ubi)] = ubi

    # 修改 ubi.img 块头的版本号（伪装升级，20 字节字段补 \x00）
    ver = args.version.encode("ascii")[:20]
    data[ubi_off + 0x94:ubi_off + 0x94 + 20] = ver.ljust(20, b"\x00")

    # 重算块 payload CRC、块头 CRC、前导 CRC
    ubi_sz = struct.unpack_from(">I", data, ubi_off + 0x84)[0]
    struct.pack_into(">I", data, ubi_off + 0x118, zlib.crc32(bytes(data[ubi_off + 0x124:ubi_off + 0x124 + ubi_sz])) & 0xffffffff)
    struct.pack_into(">I", data, ubi_off + 0x120, zlib.crc32(bytes(data[ubi_off:ubi_off + 0x120])) & 0xffffffff)
    struct.pack_into(">I", data, 0x10, zlib.crc32(bytes(data[0:0x10])) & 0xffffffff)

    with open(args.out, "wb") as f:
        f.write(data)
    md5 = hashlib.md5(bytes(data)).hexdigest()
    print(f"✅ 阶段 1 固件已生成: {args.out} ({len(data)} 字节, MD5={md5})")
    print(f"   预期官方原版基准 MD5 应为 148efb445f22289b374a7f510e602203（版本号一致时）")
    print(f"   下一步：浏览器打开 http://{args.host or '<音箱IP>'}:17008/update.html 上传此文件（或运行 mac_flash_stage1.sh）")


def cmd_stage2_ubi(args):
    blob = load_nodes_blob()
    raw = open(args.stu, "rb").read()
    ubi_off, ubi = extract_ubi(raw)
    for rel_off, ln, blob_off, label in STAGE2_NODES:
        apply_node(ubi, rel_off, ln, blob[blob_off:blob_off + ln], label)
    with open(args.out, "wb") as f:
        f.write(ubi)
    md5 = hashlib.md5(bytes(ubi)).hexdigest()
    print(f"✅ 阶段 2 三合一 UBI 已生成: {args.out} ({len(ubi)} 字节, MD5={md5})")
    print(f"   预期 MD5: cd570769c852150e4ff05c69eb86c3fe")
    if md5 != "cd570769c852150e4ff05c69eb86c3fe":
        raise SystemExit("❌ UBI MD5 与标准三合一补丁镜像不一致，请勿刷入！")


def main():
    ap = argparse.ArgumentParser(description="Bose SoundTouch 跨平台纯 Python 固件补丁工具（Mac 免 lzo）")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p1 = sub.add_parser("stage1", help="生成仅开启 Root Telnet 的 Update_telnet.stu")
    p1.add_argument("--stu", required=True, help="官方原版 7.2.21 Update.stu 路径")
    p1.add_argument("-o", "--out", default="Update_telnet.stu")
    p1.add_argument("--version", default="7.2.38.19576.1125107")
    p1.add_argument("--host", default="")
    p1.set_defaults(func=cmd_stage1)

    p2 = sub.add_parser("stage2-ubi", help="生成三合一 rootfs UBI 镜像")
    p2.add_argument("--stu", required=True, help="官方原版 7.2.21 Update.stu 路径")
    p2.add_argument("-o", "--out", default="ubi_patched.img")
    p2.set_defaults(func=cmd_stage2_ubi)

    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
