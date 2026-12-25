# -*- coding: utf-8 -*-
"""
Bose Wave SoundTouch (shelby / lisa) 固件 7.2.21 STU 三合一补丁构建脚本

从官方原版 `Update.stu`（Bose SoundTouch Wave 7.2.21.18505.1022282）中提取 `ubi.img`，
在 UBIFS 里原地修改三处，重算 UBIFS 节点 CRC 并输出可直接写入 NAND 的 UBI 镜像。

三处修改：
  1. /etc/init.d/telnetd      -> 绕过 remote_services 检查，开机自启 telnetd（root 空密码）
  2. /opt/Bose/UpnpSource     -> 把 DLNA/UPnP MediaRenderer 端口从 8091 改为 45678
                                （BCO/SMSC 模块只转发 >=32768 端口 + 少量白名单，8091 被拦）
  3. /opt/Bose/UpnpSource     -> 修复 DLNA 播放空 URL bug：
                                HandleAvtSetURI_ 把裸 URL 传给 CExtAudioInterface::Select，
                                而 Select 内部用 ProtoToMarkup::FromXML 解析 TrackInfo XML，
                                导致解析失败给 APServer 发送空 URL。补丁改为直接把 URL 字符串
                                赋给 TrackInfo.url_，再交给原生流程。

依赖：python -m pip install python-lzo
（脚本内自带极简 UBIFS 解析器，不需要 ubi_reader）
"""
import argparse
import os
import struct
import sys
import zlib

import lzo  # python-lzo

# ---- 常量（从官方 7.2.21 Update.stu 校验得出）----
EXPECTED_STU_SIZE = 95118823
PEB_SIZE = 131072          # 128 KiB NAND 擦除块
LEB_DATA_OFFSET = 0x1000   # UBI EC/VID 头后数据偏移（Bose 固定 4096）
UBI_DATA_OFFSET = 0x1000
UBIFS_NODE_MAGIC = 0x06101831

# UpnpSource 文件内偏移（对应官方 7.2.21 二进制）
PORT_LITERAL_FILE_OFF = 0x128314    # VA 0x130314: 9b 1f 00 00 (8091)
SELECT_CODE_FILE_OFF = 0x139AF8     # VA 0x141AF8: mov r0,r4; add r1,sp,#0x58; mov r2,#0; bl FromXML

# Select 补丁（16 字节）：
#   ldr r5, [sp, #0x78]      ; r5 = TrackInfo.url_ (std::string*)
#   mov r1, r4               ; r1 = URL 参数 std::string
#   mov r0, r5
#   bl  std::string::assign  ; TrackInfo.url_.assign(url)
# 之后跳回原流程 0x141b08，原代码会把 TrackInfo.url_ 再赋给 SetURL.url_ 并发送。
SELECT_PATCH = bytes.fromhex("78509de50410a0e10500a0e16adcfeeb")
assert len(SELECT_PATCH) == 16

# telnetd 补丁：把条件行等长替换为合法的 shell 空操作+注释行（74 字节含换行），
# 整段脚本用 LZO9 压缩后须与原压缩块等长（原地写回，不动 UBIFS 索引）
TELNETD_OLD_LINE = b"test -e /etc/remote_services || test -e /mnt/nv/remote_services || exit 0\n"
assert len(TELNETD_OLD_LINE) == 74


def extract_ubi_from_stu(stu_path):
    data = open(stu_path, "rb").read()
    if len(data) != EXPECTED_STU_SIZE:
        print(f"[!] 警告：STU 大小 {len(data)} 与预期 {EXPECTED_STU_SIZE} 不同，仍会尝试解析")
    off = 0x14
    while off + 0x124 <= len(data):
        h = data[off:off + 0x124]
        name = h[4:36].split(b"\x00")[0].decode("latin1")
        sz = struct.unpack_from(">I", h, 0x84)[0]
        if name == "ubi.img":
            ubi = bytearray(data[off + 0x124: off + 0x124 + sz])
            # 校验 ubi.img 块 payload CRC
            pcrc = struct.unpack_from(">I", h, 0x118)[0]
            calc = zlib.crc32(bytes(ubi)) & 0xffffffff
            if pcrc != calc:
                raise RuntimeError(f"ubi.img 原始 CRC 不匹配 {pcrc:#x} != {calc:#x}")
            return ubi
        off += 0x124 + sz
    raise RuntimeError("STU 中找不到 ubi.img 块")


def decompress_lzo(buf, usize):
    # UBIFS ctype=1 是 LZO 裸流（不带 lzop 文件头），需传 header=False 和缓冲区长度 usize
    return lzo.decompress(bytes(buf), False, usize)


def find_ubifs_data_node(ubi, inode, block):
    """在 rootfs UBI 卷（PEB 2..571，数据偏移 0x1000）里查找 (inode, block) 的数据节点"""
    for peb in range(2, len(ubi) // PEB_SIZE):
        base = peb * PEB_SIZE + UBI_DATA_OFFSET
        off = 0
        while off + 24 <= 126976:
            p = base + off
            if struct.unpack_from("<I", ubi, p)[0] != UBIFS_NODE_MAGIC:
                break
            nlen = struct.unpack_from("<I", ubi, p + 16)[0]
            ntype = ubi[p + 20]
            if nlen < 24 or off + nlen > 126976:
                break
            if ntype == 1:
                ino = struct.unpack_from("<I", ubi, p + 24)[0]
                key = struct.unpack_from("<I", ubi, p + 28)[0]
                if ino == inode and (key & 0x1FFFFFFF) == block:
                    usize = struct.unpack_from("<I", ubi, p + 40)[0]
                    ctype = struct.unpack_from("<H", ubi, p + 44)[0]
                    if ctype != 1:
                        raise RuntimeError(f"节点 inode={inode} block={block} 压缩类型 {ctype} 非 LZO")
                    raw = decompress_lzo(bytes(ubi[p + 0x30:p + nlen]), usize)
                    return p, nlen, usize, raw
            off += (nlen + 7) & ~7
    raise RuntimeError(f"找不到 inode={inode} block={block} 的 UBIFS 数据节点")


def write_node(ubi, pos, nlen, new_raw, orig_raw, orig_clen):
    """重压缩并校验解压一致、长度不变，最后重算 UBIFS 节点 CRC"""
    if new_raw == orig_raw:
        return False
    comp = None
    for lv in (9, 8, 7, 6, 5):
        c = lzo.compress(new_raw, lv, False)
        if len(c) == orig_clen:
            comp = c
            break
    if comp is None:
        raise RuntimeError(f"重压缩长度 {len(c)} != 原 {orig_clen}，需要增大 UBIFS 节点（本脚本未实现跨块迁移）")
    if decompress_lzo(comp, len(new_raw)) != new_raw:
        raise RuntimeError("解压校验失败")
    ubi[pos + 0x30:pos + 0x30 + orig_clen] = comp
    ncrc = (zlib.crc32(bytes(ubi[pos + 8:pos + nlen])) & 0xffffffff) ^ 0xFFFFFFFF
    struct.pack_into("<I", ubi, pos + 4, ncrc)
    return True


def patch_telnetd(ubi):
    # telnetd 脚本在 inode 905 block 0（原版 7.2.21），但用扫描更通用
    for inode_hint in (905,):
        pos, nlen, usize, raw = find_ubifs_data_node(ubi, inode_hint, 0)
        if b"/usr/sbin/telnetd" in raw:
            assert TELNETD_OLD_LINE in raw, "telnetd 条件行不匹配"
            target_clen = nlen - 0x30
            new_raw = None
            # 该固定替换行（27 字符前缀 + 46 空格 + 换行 = 74 字节）在整段脚本下 LZO9 恰好 280 字节
            _p = b"true #4V2/t5Y7HYHxRr#uidjo"
            cand_line = _p + b" " * (73 - len(_p)) + b"\n"
            assert len(cand_line) == 74
            cand_raw = raw.replace(TELNETD_OLD_LINE, cand_line)
            assert len(lzo.compress(cand_raw, 9, False)) == target_clen, "telnetd LZO 长度不匹配"
            new_raw = cand_raw
            ok = write_node(ubi, pos, nlen, new_raw, raw, target_clen)
            print(f"[1] telnetd: inode={inode_hint} node={pos:#x} 修改={ok} nlen={nlen}")
            return
    raise RuntimeError("未定位到 /etc/init.d/telnetd 数据节点")


def patch_upnp_port(ubi):
    blk = PORT_LITERAL_FILE_OFF // 4096
    off_in_blk = PORT_LITERAL_FILE_OFF % 4096
    pos, nlen, usize, raw = find_ubifs_data_node(ubi, 291, blk)
    assert raw[off_in_blk:off_in_blk + 4] == bytes.fromhex("9b1f0000"), "端口字面量不匹配（非 8091）"
    new_raw = raw[:off_in_blk] + struct.pack("<I", 45678) + raw[off_in_blk + 4:]
    ok = write_node(ubi, pos, nlen, new_raw, raw, nlen - 0x30)
    print(f"[2] 端口 8091->45678: inode=291 block={blk} 修改={ok} nlen={nlen}")


def patch_select(ubi):
    blk = SELECT_CODE_FILE_OFF // 4096
    off_in_blk = SELECT_CODE_FILE_OFF % 4096
    pos, nlen, usize, raw = find_ubifs_data_node(ubi, 291, blk)
    orig16 = bytes.fromhex("0400a0e158108de20020a0e31f3f03eb")
    assert raw[off_in_blk:off_in_blk + 16] == orig16, "Select 原指令不匹配"
    new_raw = raw[:off_in_blk] + SELECT_PATCH + raw[off_in_blk + 16:]
    ok = write_node(ubi, pos, nlen, new_raw, raw, nlen - 0x30)
    print(f"[3] Select URL 修复: inode=291 block={blk} 修改={ok} nlen={nlen}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("stu", help="官方原版 Update.stu (7.2.21.18505.1022282)")
    ap.add_argument("-o", "--out", default="ubi_patched.img", help="输出 UBI 镜像路径")
    args = ap.parse_args()
    ubi = extract_ubi_from_stu(args.stu)
    patch_telnetd(ubi)
    patch_upnp_port(ubi)
    patch_select(ubi)
    open(args.out, "wb").write(ubi)
    print(f"完成: {args.out} ({len(ubi)} 字节, md5 见下)")
    import hashlib
    print("md5:", hashlib.md5(bytes(ubi)).hexdigest())


if __name__ == "__main__":
    main()
