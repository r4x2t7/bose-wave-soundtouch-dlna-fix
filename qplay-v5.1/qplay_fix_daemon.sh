#!/bin/sh
# Wave QPlay v5.1. The existing shelby_local start branch invokes this file.
# Keep the factory root filesystem read-only. Leave no mount over the native app.
PATH=/usr/bin:/bin:/sbin:/usr/sbin
export PATH
umask 077
D=/mnt/nv/qplay51
T=/tmp/qplay_fix
APP=/opt/Bose/UpnpSource
ORIG=a73d2acfe627734e61b41deabfaf0af22080ec715101a502e60e7e2542fd9747
NEW=e02ff5ac9ded9ffe9f675c8c93b278448463288e885aeb134928f88cdded9c07
mkdir -p "$T" || exit 1
chmod 700 "$T"
exec 9>"$T/v51.lock"
flock -n 9 || exit 0
echo $$ >"$T/daemon.pid"
rm -f "$T/offset" "$T/offset.new" "$T/native.ok"
pid= bound= current= mounted=
digest() { busybox sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
address() { ip -4 addr show dev eth0 | awk '/inet /{print $2; exit}' | cut -d/ -f1; }
rule() {
 iptables -t nat "$1" PREROUTING -i eth0 -d "$2/32" -p tcp --dport 45678 -j DNAT --to-destination "$2:18093"
}
drop() {
 if [ -n "$bound" ]; then
  rule -D "$bound" 2>/dev/null || :
  bound=
 fi
 rm -f "$T/address"
}
unmount_app(){
 if [ -n "$mounted" ]; then
  umount -l "$APP" && mounted=
 fi
}
stop_bridge(){
 drop
 if [ -n "$pid" ]; then
  kill -TERM "$pid" 2>/dev/null
  wait "$pid" 2>/dev/null
  pid=
 fi
 rm -f "$T/bridge.pid" "$T/offset" "$T/offset.new"
}
finish(){
 trap - TERM INT EXIT
 unmount_app
 stop_bridge
 rm -f "$T/daemon.pid" "$T/native.ok"
 exit 0
}
trap finish TERM INT EXIT
# Only remove a rule left by our own launcher if a previous run was killed.
if [ -s "$T/address" ]; then
 read -r bound <"$T/address"
 case "$bound" in *[!0-9.]*|'') bound=;; *) drop;; esac
fi
native(){
 current=$(pidof UpnpSource)
 [ -n "$current" ] && [ "$(digest /proc/$current/exe)" = "$NEW" ] && {
  echo "$current" >"$T/native.ok"
  return 0
 }
 [ ! -e "$T/load.attempt" ] || return 1
 [ "$(digest "$APP")" = "$ORIG" ] || return 1
 [ "$(digest "$D/UpnpSource.seek")" = "$NEW" ] || return 1
 grep -q " $APP " /proc/mounts && return 1
 touch "$T/load.attempt"
 echo checking >"$T/native.state"
 current=$(pidof UpnpSource)
 if [ -n "$current" ]; then
  # For a late start, refresh ONLY UpnpSource, and only while idle.
  mac=$(tr -d ':\n' </sys/class/net/eth0/address |tr 'a-f' 'A-F')
  url="http://127.0.0.1:45678/UD/BO5EBO5E-F00D-F00D-FEED-$mac?2"
  ns=urn:schemas-upnp-org:service:AVTransport:1
  # On a cold boot TCP can be up 20 seconds before BoseApp creates the
  # MediaRenderer device. 500/empty is not a transport state.
  i=0
  while [ $i -lt 60 ]; do
   state=$(wget -q -O - --timeout=4 --header="Content-Type: text/xml; charset=utf-8" --header="SOAPACTION: \"$ns#GetTransportInfo\"" --post-data="<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:GetTransportInfo xmlns:u=\"$ns\"><InstanceID>0</InstanceID></u:GetTransportInfo></s:Body></s:Envelope>" "$url" 2>/dev/null | sed -n 's|.*<CurrentTransportState>\([^<]*\)</CurrentTransportState>.*|\1|p')
   case "$state" in
    STOPPED|NO_MEDIA_PRESENT) break ;;
    '') sleep 2 ;;
    *) return 1 ;;
   esac
   i=$((i+1))
  done
  [ $i -lt 60 ] || return 1
 fi
 mount --bind "$D/UpnpSource.seek" "$APP" || return 1
 mounted=yes
 if [ -n "$current" ] && [ "$current" = "$(pidof UpnpSource)" ]; then
  (echo "scm restart UpnpSource"; sleep 1) | busybox nc -w 2 127.0.0.1 17000 >/dev/null
 fi
 i=0
 while [ $i -lt 25 ]; do
  p=$(pidof UpnpSource)
  if [ -n "$p" ] && [ "$p" != "$current" ]; then
   if [ "$(digest /proc/$p/exe)" = "$NEW" ]; then
    current=$p
    echo "$p" >"$T/native.ok"
   fi
   break
  fi
  sleep 1
  i=$((i+1))
 done
 unmount_app
 [ -s "$T/native.ok" ]
}
if native; then echo active >"$T/native.state"; else echo fallback >"$T/native.state"; fi
# Do not start an unverified helper. Native DLNA remains available on failure.
[ "$(digest "$D/wave-bridge")" = "$(cat "$D/bridge.sha256")" ] || exit 1
while :; do
 current=$(pidof UpnpSource)
 if [ -f "$T/native.ok" ] && [ "$current" != "$(cat "$T/native.ok")" ]; then
  rm -f "$T/native.ok" "$T/offset"
 fi
 addr=$(address)
 if [ -n "$addr" ] && [ -n "$current" ]; then
  rm -f "$T/ready"
  GOMAXPROCS=1 GOMEMLIMIT=7MiB "$D/wave-bridge" "$addr" 9>&- </dev/null >"$T/ready" 2>/dev/null &
  pid=$!
  echo "$pid" >"$T/bridge.pid"
  i=0
  while [ $i -lt 40 ] && ! grep -q '^ready' "$T/ready"; do
   kill -0 "$pid" 2>/dev/null || break
   usleep 100000
   i=$((i+1))
  done
  if grep -q '^ready' "$T/ready" && kill -0 "$pid" 2>/dev/null && rule -I "$addr"; then
   bound=$addr
   echo "$addr" >"$T/address"
   n=0
   while kill -0 "$pid" 2>/dev/null; do
    sleep 2
    n=$((n+1))
    if [ $n -ge 3 ]; then
     [ "$current" = "$(pidof UpnpSource)" ] && [ "$addr" = "$(address)" ] || break
     n=0
    fi
   done
  fi
  stop_bridge
 fi
 sleep 3
done
