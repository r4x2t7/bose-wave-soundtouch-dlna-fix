#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Mac 端局域网自动搜索 Bose SoundTouch 音箱（SSDP 组播 + 本机网段扫描 8090 /info）
纯标准库，直接 python3 mac-tools/discover_bose.py 运行。
"""
import socket
import concurrent.futures
import urllib.request
import re


def ssdp_discover(timeout=3.0):
    ips = set()
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.settimeout(0.5)
    q = (
        "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"
        "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
    ).encode()
    s.sendto(q, ("239.255.255.250", 1900))
    import time
    end = time.time() + timeout
    while time.time() < end:
        try:
            data, addr = s.recvfrom(4096)
            ips.add(addr[0])
        except socket.timeout:
            pass
    s.close()
    return ips


def local_prefixes():
    prefixes = set()
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        prefixes.add(ip[:ip.rfind('.') + 1])
    except Exception:
        pass
    for p in ("192.168.1.", "192.168.10.", "192.168.0."):
        prefixes.add(p)
    return prefixes


def verify(ip):
    try:
        with urllib.request.urlopen(f"http://{ip}:8090/info", timeout=1.5) as r:
            txt = r.read().decode("utf-8", "replace")
            name = re.search(r"<name>(.*?)</name>", txt)
            fw = re.search(r"<softwareVersion>(.*?)</softwareVersion>", txt)
            return ip, (name.group(1) if name else "Bose"), (fw.group(1)[:20] if fw else "?")
    except Exception:
        return None


def main():
    print(">>> 1. SSDP 组播搜索...")
    found = []
    for ip in ssdp_discover(2.5):
        r = verify(ip)
        if r: found.append(r)
    if not found:
        print(">>> 2. SSDP 未发现，扫描局域网常见网段 8090 端口...")
        targets = [pre + str(i) for pre in local_prefixes() for i in range(1, 255)]
        with concurrent.futures.ThreadPoolExecutor(max_workers=80) as ex:
            for r in ex.map(verify, targets):
                if r: found.append(r)
    if found:
        for ip, name, fw in found:
            print(f"✅ 找到音箱: {name}  IP={ip}  固件={fw}  管理页=http://{ip}:8090/info")
    else:
        print("❌ 未找到音箱（请确认 Mac 与音箱在同一个 Wi-Fi / 路由器下）")


if __name__ == "__main__":
    main()
