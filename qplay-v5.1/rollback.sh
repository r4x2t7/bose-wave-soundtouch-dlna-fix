#!/bin/sh
# Restores the pre-existing v4 launcher. Leaves all backups in place.
set -eu
PATH=/usr/bin:/bin:/sbin:/usr/sbin
export PATH
T=/tmp/qplay_fix
START=/mnt/nv/qplay_fix_daemon.sh
SAVE=/mnt/nv/qplay_fix_daemon.v4.saved
check() { [ "$(busybox sha256sum "$1" |cut -d' ' -f1)" = "$2" ]; }
test "$(cat /sys/class/net/eth0/address)" = "00:0c:8a:db:e1:b2"
check "$START" "$(cat /tmp/qplay51-in/start.sha256)"
check "$SAVE" 8336cfc4cc22e700d004e446cd7a5eadc5b9ad79199961762f19d5bbf2f54a66
check /opt/Bose/UpnpSource a73d2acfe627734e61b41deabfaf0af22080ec715101a502e60e7e2542fd9747
if [ -s "$T/daemon.pid" ]; then
 read -r p <"$T/daemon.pid"
 case "$p" in ''|*[!0-9]*) exit 1;; esac
 if [ -e "/proc/$p/cmdline" ] && grep -q "$START" "/proc/$p/cmdline"; then
  kill -TERM "$p"
  sleep 4
 fi
fi
! iptables -t nat -nL PREROUTING |grep -q 'dpt:45678 to:.*:18093' || exit 1
cp -p "$SAVE" "$START.restore"
mv -f "$START.restore" "$START"
sync
if check "/proc/$(pidof UpnpSource)/exe" e02ff5ac9ded9ffe9f675c8c93b278448463288e885aeb134928f88cdded9c07; then
 (echo "scm restart UpnpSource"; sleep 1) |busybox nc -w 2 127.0.0.1 17000 >/dev/null
fi
rm -f "$T/load.attempt"
setsid "$START" </dev/null >/dev/null 2>&1 &
echo V4_RESTORED
