#!/bin/bash
# macOS 一键阶段 1：向音箱 17008 上传补丁固件以解锁 Root Telnet
# 用法: ./mac_flash_stage1.sh <音箱IP> <Update_telnet.stu路径>
set -euo pipefail

IP="${1:-}"
STU="${2:-}"

if [ -z "$IP" ] || [ -z "$STU" ]; then
    echo "用法: $0 <音箱IP> <Update_telnet.stu路径>"
    echo "示例: $0 192.168.10.5 ../firmware-and-releases/Stage1_Root_Telnet_Update.zip 解压后的 Update_telnet.stu"
    exit 1
fi
if [ ! -f "$STU" ]; then
    echo "找不到文件: $STU"
    exit 1
fi

echo ">>> 目标音箱: http://$IP:17008/update.html"
echo ">>> 上传固件: $STU ($(stat -f%z "$STU") 字节)"
echo ">>> 正在上传，约需 1~2 分钟；上传后音箱会自动刷机并重启（约 5~8 分钟），请保持通电..."

curl -v --connect-timeout 15 --max-time 600 \
     -F "filename=@${STU}" \
     "http://${IP}:17008/update.html" || echo "[!] curl 返回非零（刷机完成后旧页面断开属正常现象）"

echo ">>> 等待 90 秒后检测 23 端口是否上线..."
sleep 90
for i in $(seq 1 40); do
    if nc -z -w 2 "$IP" 23 2>/dev/null; then
        echo "✅ Root Telnet 23 端口已上线！可直接连接：nc $IP 23 （输入 root 回车即可）"
        exit 0
    fi
    echo "   第 $i 次检测尚未就绪，5 秒后重试..."
    sleep 5
done
echo "[!] 等待超时，请稍后再试 nc $IP 23"
