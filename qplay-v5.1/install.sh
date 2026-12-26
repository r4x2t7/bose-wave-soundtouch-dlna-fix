#!/bin/sh
# Run only on this Wave with v4 already installed. No root remount or reboot.
set -eu
PATH=/usr/bin:/bin:/sbin:/usr/sbin
export PATH
umask 077
cd /tmp/qplay51-in
BASE=/mnt/nv
D=$BASE/qplay51
T=/tmp/qplay_fix
APP=/opt/Bose/UpnpSource
START=$BASE/qplay_fix_daemon.sh
SAVE=$BASE/qplay_fix_daemon.v4.saved
OLD=8336cfc4cc22e700d004e446cd7a5eadc5b9ad79199961762f19d5bbf2f54a66
ORIG=a73d2acfe627734e61b41deabfaf0af22080ec715101a502e60e7e2542fd9747
RENDERER=e02ff5ac9ded9ffe9f675c8c93b278448463288e885aeb134928f88cdded9c07
check() {
 [ "$(busybox sha256sum "$1"|cut -d' ' -f1)" = "$2" ] || { echo "File mismatch: $1"; exit 1; }
}
read -r HELPER <bridge.sha256
read -r SCRIPT <start.sha256
check "$APP" "$ORIG"
check qplay_fix_daemon.sh "$SCRIPT"
grep -q '^[[:space:]]*/mnt/nv/qplay_fix_daemon.sh ' /etc/init.d/shelby_local
grep -q ' /mnt/nv ubifs rw' /proc/mounts
test "$(cat /sys/class/net/eth0/address)" = "00:0c:8a:db:e1:b2"
test ! -L "$D"
if [ -e "$D" ]; then
 check "$D/wave-bridge" "$HELPER"
 check "$D/UpnpSource.seek" "$RENDERER"
else
 [ ! -e "$D.new" ]
 mkdir "$D.new"
 trap 'rm -f "$D.new/wave-bridge" "$D.new/UpnpSource.seek" "$D.new/bridge.sha256"; rmdir "$D.new" 2>/dev/null || :' EXIT
 busybox gzip -dc wave-bridge.gz >"$D.new/wave-bridge"
 check "$D.new/wave-bridge" "$HELPER"
 cp "$APP" "$D.new/UpnpSource.seek"
 dd if=seek.bin of="$D.new/UpnpSource.seek" bs=1 seek=$((0x132104-0x8000)) conv=notrunc 2>/dev/null
 dd if=select.bin of="$D.new/UpnpSource.seek" bs=1 seek=$((0x141b30-0x8000)) conv=notrunc 2>/dev/null
 check "$D.new/UpnpSource.seek" "$RENDERER"
 cp bridge.sha256 "$D.new/"
 chmod 755 "$D.new/wave-bridge" "$D.new/UpnpSource.seek"
 mv "$D.new" "$D"
 trap - EXIT
fi
if [ ! -e "$SAVE" ]; then check "$START" "$OLD"; cp -p "$START" "$SAVE"; fi
check "$SAVE" "$OLD"
if [ "$(busybox sha256sum "$START"|cut -d' ' -f1)" != "$SCRIPT" ]; then
 check "$START" "$OLD"
 cp qplay_fix_daemon.sh "$START.qp51"
 chmod 755 "$START.qp51"
 check "$START.qp51" "$SCRIPT"
 sh -n "$START.qp51"
 if [ -s "$T/daemon.pid" ]; then
  read -r p <"$T/daemon.pid"
  case "$p" in ''|*[!0-9]*) exit 1;; esac
  if [ -e "/proc/$p/cmdline" ] && grep -q "$START" "/proc/$p/cmdline"; then
   kill -TERM "$p"
   sleep 2
  fi
 fi
 mv -f "$START.qp51" "$START"
 sync
fi
check "$START" "$SCRIPT"
setsid "$START" </dev/null >/dev/null 2>&1 &
echo LAUNCHER_INSTALLED
