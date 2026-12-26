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

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
NODES_BIN = os.path.join(ROOT_DIR, "android", "app", "src", "main", "assets", "nodes.bin")


def load_nodes_blob():
    with open(NODES_BIN, "rb") as f:
        blob = f.read()
    if len(blob) != 5484:
        raise RuntimeError(f"nodes.bin 长度异常：{len(blob)} != 5484")
    return blob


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
