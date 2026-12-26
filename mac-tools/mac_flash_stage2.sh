#!/bin/bash
# macOS 一键阶段 2：通过 Root Telnet 把三合一 UBI 写入备用 A/B 分区并切换启动
# 用法: ./mac_flash_stage2.sh <音箱IP> <ubi_patched.img路径>
set -euo pipefail

IP="${1:-}"
UBI="${2:-}"

if [ -z "$IP" ] || [ -z "$UBI" ]; then
    echo "用法: $0 <音箱IP> <ubi_patched.img路径>"
    echo "前置条件：已解锁 Root Telnet（nc <IP> 23 输入 root 可进 root shell）"
    exit 1
fi

# 检查 md5 是否为三合一标准镜像
EXPECTED="cd570769c852150e4ff05c69eb86c3fe"
ACTUAL=$(md5 -q "$UBI")
if [ "$ACTUAL" != "$EXPECTED" ]; then
    echo "❌ UBI 镜像 MD5 不匹配: $ACTUAL (预期 $EXPECTED)，已阻止刷入！"
    exit 1
fi

PY=`command -v python3 || command -v python`

"$PY" - "$IP" "$UBI" <<'PYEOF'
import http.server, threading, socket, time, sys, functools

ip, ubi = sys.argv[1], sys.argv[2]

def run_session(cmds, read_wait=1.0):
    s = socket.create_connection((ip, 23), timeout=15)
    s.settimeout(0.5)
    def rd(t):
        b = b""; end = time.time() + t
        while time.time() < end:
            try:
                x = s.recv(8192)
                if not x: break
                b += x
            except Exception:
                pass
        return b.decode("utf-8", "replace")
    rd(0.4); s.sendall(b"root\n"); rd(0.5)
    out = []
    for c in cmds:
        s.sendall(c.encode() + b"\n")
        out.append(rd(read_wait))
    s.close()
    return out

# 1. 确定当前槽位和备用槽
cmdline = run_session(["cat /proc/cmdline"], 2)[0]
print("当前内核参数:", cmdline.strip())
if "ubi.mtd=8" in cmdline:
    target_mtd = 9
    boot_script = "run nand_boot2"
elif "ubi.mtd=9" in cmdline:
    target_mtd = 8
    boot_script = "run nand_boot"
else:
    sys.exit("无法判断当前 rootfs MTD 槽位，已中止。")
target_kernel_mtd = target_mtd - 2
print(f"当前运行在 mtd{8 if target_mtd==9 else 9}，将写入备用槽 mtd{target_mtd}（内核 mtd{target_kernel_mtd}），启动脚本 {boot_script}")

# 2. 起本机临时 HTTP 服务提供 UBI 文件
import os
d = os.path.dirname(os.path.abspath(ubi))
name = os.path.basename(ubi)
class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a): pass
srv = http.server.ThreadingHTTPServer(("0.0.0.0", 0), functools.partial(QuietHandler, directory=d))
port = srv.server_address[1]
threading.Thread(target=srv.serve_forever, daemon=True).start()

# 获取本机局域网 IP（让音箱能访问到）
sk = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
sk.connect((ip, 80))
mac_ip = sk.getsockname()[0]
sk.close()
print(f"本机临时 HTTP 服务: http://{mac_ip}:{port}/{name}")

try:
    # 下载 UBI 到 /mnt/nv 临时文件再写闪存（避免管道流中断）
    print("正在下载 UBI 到音箱 /mnt/nv ...")
    run_session([f"rm -f /mnt/nv/ubi_stage2.img; setsid sh -c 'wget -q -O /mnt/nv/ubi_stage2.img http://{mac_ip}:{port}/{name}' >/dev/null 2>&1 &"], 2)
    for i in range(40):
        time.sleep(4)
        out = run_session(["ls -l /mnt/nv/ubi_stage2.img; ps | grep wget | grep -v grep | wc -l"], 2)[0]
        lines = [l.strip() for l in out.splitlines() if l.strip()]
        procs = 0
        size = 0
        for l in lines:
            if l.isdigit(): procs = int(l)
            elif "ubi_stage2.img" in l:
                parts = l.split()
                for idx, p in enumerate(parts):
                    if p.isdigit() and int(p) > 1000000:
                        size = int(p); break
        print(f"  进度: size={size} bytes, wget进程={procs}", flush=True)
        if procs == 0 and size == 74973184 and i >= 2:
            print("UBI 文件下载完成")
            break
    else:
        raise RuntimeError("UBI 下载超时")

    # 3. 写入闪存
    print(f"正在用 ubiformat 写入 mtd{target_mtd}（约 2 分钟）...")
    wcmd = f"flash_erase /dev/mtd{target_mtd} 0 0 >/dev/null 2>&1; ubiformat /dev/mtd{target_mtd} -f /mnt/nv/ubi_stage2.img -y; rm -f /mnt/nv/ubi_stage2.img; echo __FLASH_DONE__"
    out = run_session([wcmd], 180)[0]
    if "__FLASH_DONE__" not in out:
        raise RuntimeError("ubiformat 未确认完成: " + out[-300:])
    print("写入完成")

    # 4. 切换 bootcmd 并重启
    run_session(["ln -sf /usr/bin/fw_printenv /mnt/nv/fw_setenv"], 2)
    out = run_session([f"/mnt/nv/fw_setenv bootcmd '{boot_script}'; fw_printenv bootcmd; sync; echo __BOOT_OK__"], 5)[0]
    if "__BOOT_OK__" in out:
        print(f"启动参数已设为: {boot_script}，正在重启音箱...")
        try:
            run_session(["busybox reboot -f"], 2)
        except Exception:
            pass
finally:
    srv.shutdown()
PYEOF

echo ">>> 音箱重启中（约 2 分钟），稍后检测 45678 端口..."
sleep 110
for i in $(seq 1 24); do
    if nc -z -w 2 "$IP" 45678 2>/dev/null; then
        echo "🎉 阶段 2 成功！DLNA QPlay 端口 45678 已上线，Root Telnet 与 QQ 音乐投放可用！"
        exit 0
    fi
    echo "   等待 45678 上线 ($i/24)..."
    sleep 5
done
echo "[!] 45678 端口暂未就绪，请稍后手动检查：nc -z $IP 45678"
