# -*- coding: utf-8 -*-
"""
第一阶段：生成只改 telnetd 的 Update_patched.stu（用于通过 17008 页面获取 root shell）

原理：
  - Update.stu 容器只有 CRC32，无数字签名（SoftwareUpdate / SoftwareUpdateInstaller 未链接 OpenSSL）。
  - 容器结构：0x14 字节前导（"BOSE" + 总大小 BE + 0x124 + 前 0x10 字节 CRC32 BE）
    + 重复 [0x124 字节块头 + payload]。
  - 块头布局：
      +0x04  名称 (ASCII, NUL 结尾)
      +0x84  payload 大小 (BE u32)
      +0x94  版本字符串 (如 ubi.img 的 7.2.21.18505.1022282)
      +0x118 payload CRC32 (BE u32)
      +0x120 块头前 0x120 字节 CRC32 (BE u32)
  - 版本号提升：避免设备（原 7.2.37）以"降级"拒绝，把 ubi.img 版本改为 7.2.38.19576.1125107（20 字符等长）。

用法：python make_telnet_stu.py Update.stu -o Update_telnet.stu
"""
import argparse
import hashlib
import struct
import zlib

PEB_SIZE = 131072
DATA_OFF = 0x1000
TELNETD_OLD = b"test -e /etc/remote_services || test -e /mnt/nv/remote_services || exit 0\n"
TELNETD_NEW = b"true #4V2/t5Y7HYHxRr#uidjo" + b" " * (73 - 26) + b"\n"


def lzodec(buf, usize):
    import lzo
    return lzo.decompress(bytes(buf), False, usize)


def find_telnetd_node(ubi):
    for peb in range(2, len(ubi) // PEB_SIZE):
        base = peb * PEB_SIZE + DATA_OFF
        off = 0
        while off + 24 <= 126976:
            p = base + off
            if struct.unpack_from("<I", ubi, p)[0] != 0x06101831:
                break
            nlen = struct.unpack_from("<I", ubi, p + 16)[0]
            ntype = ubi[p + 20]
            if nlen < 24 or off + nlen > 126976:
                break
            if ntype == 1 and struct.unpack_from("<I", ubi, p + 24)[0] == 905:
                raw = lzodec(ubi[p + 0x30:p + nlen], 490)
                if b"/usr/sbin/telnetd" in raw:
                    return p, nlen, raw
            off += (nlen + 7) & ~7
    raise RuntimeError("telnetd node not found")


def main():
    import lzo
    ap = argparse.ArgumentParser()
    ap.add_argument("stu", help="官方原版 Update.stu (7.2.21)")
    ap.add_argument("-o", "--out", default="Update_telnet.stu")
    ap.add_argument("--version", default="7.2.38.19576.1125107", help="伪装的新版本号（20 字符内）")
    args = ap.parse_args()

    data = bytearray(open(args.stu, "rb").read())
    off = 0x14
    while True:
        h = data[off:off + 0x124]
        name = h[4:36].split(b"\x00")[0].decode("latin1")
        sz = struct.unpack_from(">I", h, 0x84)[0]
        if name == "ubi.img":
            ubi_off, ubi_sz = off, sz
            break
        off += 0x124 + sz

    pos, nlen, raw = find_telnetd_node(data[ubi_off + 0x124:])
    raw = raw.replace(TELNETD_OLD, TELNETD_NEW)
    comp = lzo.compress(raw, 9, False)
    assert len(comp) == nlen - 0x30, (len(comp), nlen - 0x30)
    start = ubi_off + 0x124 + (pos - 0x1000 - 2 * PEB_SIZE)  # 注意 pos 是相对 ubi 起点偏移
    # 更稳妥：直接按 find_telnetd_node 的局部坐标重算
    # 上面 pos 已经是相对 ubi 切片起点的字节位置，因此直接用 ubi_off + 0x124 + pos
    start = ubi_off + 0x124 + pos
    data[start + 0x30:start + 0x30 + len(comp)] = comp
    ncrc = (zlib.crc32(bytes(data[start + 8:start + nlen])) & 0xffffffff) ^ 0xFFFFFFFF
    struct.pack_into("<I", data, start + 4, ncrc)

    ver = args.version.encode("ascii")
    assert len(ver) <= 20
    data[ubi_off + 0x94:ubi_off + 0x94 + 20] = ver.ljust(20, b"\x00")

    payload = bytes(data[ubi_off + 0x124:ubi_off + 0x124 + ubi_sz])
    struct.pack_into(">I", data, ubi_off + 0x118, zlib.crc32(payload) & 0xffffffff)
    struct.pack_into(">I", data, ubi_off + 0x120, zlib.crc32(bytes(data[ubi_off:ubi_off + 0x120])) & 0xffffffff)
    struct.pack_into(">I", data, 0x10, zlib.crc32(bytes(data[0:0x10])) & 0xffffffff)
    open(args.out, "wb").write(data)
    print("OK ->", args.out, len(data), hashlib.md5(bytes(data)).hexdigest())


if __name__ == "__main__":
    main()
