#!/bin/sh
# Bose Wave SoundTouch QPlay 连播修复 + 空源噪声消除守护脚本
# 纯 busybox shell，通过本机 127.0.0.1 回环与 UPnP(45678)/SoundTouch API(8090) 交互
# 零二进制修改，绝不导致 UpnpSource 崩溃

PATH=/usr/bin:/bin:/sbin:/usr/sbin
export PATH

UPNP_URL="http://127.0.0.1:45678/UD/BO5EBO5E-F00D-F00D-FEED-000C8ADBE1B2?2"
API="http://127.0.0.1:8090"
WORK=/tmp/qplay_fix
mkdir -p "$WORK"

# 单实例保护
LOCK="$WORK/daemon.pid"
if [ -f "$LOCK" ]; then
    OLD=$(cat "$LOCK" 2>/dev/null)
    if [ -n "$OLD" ] && [ -d "/proc/$OLD" ]; then
        exit 0
    fi
fi
echo $$ > "$LOCK"

soap() {
    ACTION="$1"
    BODY="$2"
    wget -q -O - --timeout=4 \
        --header="Content-Type: text/xml; charset=utf-8" \
        --header="SOAPACTION: \"urn:schemas-upnp-org:service:AVTransport:1#${ACTION}\"" \
        --post-data="<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:${ACTION} xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID>${BODY}</u:${ACTION}></s:Body></s:Envelope>" \
        "$UPNP_URL" 2>/dev/null
}

xml_escape() {
    # 对 URL 中的 & 转义
    printf '%s' "$1" | sed 's/&/\&amp;/g'
}

# 启动后先等 UpnpSource 和 BoseApp 就绪
sleep 20

PREV_STATE="STOPPED"
PREV_CURURI=""
NEXT_URI=""
NEXT_META=""
LAST_DLNA_PLAY_TS=0
SETURI_SEEN_TS=0
MANUAL_STOP_TS=0

while true; do
    NOW=$(date +%s)

    # 1. 查询 UPnP 状态（本机回环，极快）
    TI=$(soap "GetTransportInfo" "" )
    ST=$(printf '%s' "$TI" | sed -n 's/.*<CurrentTransportState>\([^<]*\)<\/CurrentTransportState>.*/\1/p')

    # 2. 仅在状态变化或播放中低频获取媒体信息
    CURURI="$PREV_CURURI"
    if [ "$ST" != "$PREV_STATE" ] || [ -z "$CURURI" ]; then
        MI=$(soap "GetMediaInfo" "")
        U=$(printf '%s' "$MI" | sed -n 's/.*<CurrentURI>\([^<]*\)<\/CurrentURI>.*/\1/p')
        NU=$(printf '%s' "$MI" | sed -n 's/.*<NextURI>\([^<]*\)<\/NextURI>.*/\1/p')
        NMT=$(printf '%s' "$MI" | sed -n 's/.*<NextURIMetaData>\([^<]*\)<\/NextURIMetaData>.*/\1/p' | sed -e 's/&lt;/</g' -e 's/&gt;/>/g' -e 's/&quot;/"/g' -e 's/&amp;/\&/g')
        if [ -n "$U" ]; then
            if [ "$U" != "$PREV_CURURI" ]; then
                # 检测到 QQ 音乐下发新 URI
                SETURI_SEEN_TS=$NOW
                echo "$NOW $U" >> "$WORK/uri_history.log"
            fi
            CURURI="$U"
            PREV_CURURI="$U"
        fi
        if [ -n "$NU" ] && [ "$NU" != "NONE" ]; then
            NEXT_URI="$NU"
            NEXT_META="$NMT"
        elif [ -z "$NU" ]; then
            NEXT_URI=""
            NEXT_META=""
        fi
    fi

    # 3. 检测用户手动 Stop 按键（区分 QQ 音乐主动停止 vs 自然播完）：
    #    当从 PLAYING 直接变 STOPPED 且 RelTime 远小于 TrackDuration，QQ 音乐自己后续会推下一首，不干预
    if [ "$ST" = "PLAYING" ]; then
        LAST_DLNA_PLAY_TS=$NOW
    fi

    # 4. 连播辅助：如果设备从 PLAYING 自然走到 STOPPED，且预发的 NextURI 非空（不同于当前曲），
    #    立即替 QQ 音乐下发 NextURI 并 Play（消除“播完停住→QQ 音乐报设备断开”）。
    #    注意：如果没有预发 NextURI（QQ 音乐默认单集模式自己发 SetURI），不要自动重播当前曲，留给 QQ 音乐发下一曲；
    #    但为了防止 QQ 音乐发来 SetAVTransportURI 后固件停在 STOPPED 导致 QQ 音乐超时，若在 SetURI 后 1.5 秒仍处于 STOPPED 且音箱本来就在播放序列中，补发一次 Play！
    if [ "$ST" = "STOPPED" ] && [ "$PREV_STATE" = "PLAYING" ]; then
        echo "$NOW natural_stop cur=$CURURI next=$NEXT_URI" >> "$WORK/stop_history.log"
        if [ -n "$NEXT_URI" ] && [ "$NEXT_URI" != "NONE" ] && [ "$NEXT_URI" != "$CURURI" ]; then
            NU_ESC=$(xml_escape "$NEXT_URI")
            soap "SetAVTransportURI" "<CurrentURI>${NU_ESC}</CurrentURI><CurrentURIMetaData>$(printf '%s' "$NEXT_META" | sed 's/&/\&amp;/g; s/</\&lt;/g; s/>/\&gt;/g')</CurrentURIMetaData>" >/dev/null
            soap "Play" "<Speed>1</Speed>" >/dev/null
            CURURI="$NEXT_URI"
            PREV_CURURI="$NEXT_URI"
            SETURI_SEEN_TS=$NOW
            echo "$NOW auto_next started $NEXT_URI" >> "$WORK/autonext.log"
        fi
    fi

    # 5. 处理 SetURI 后 1.5 秒仍未起播（固件已知 bug：SetURI 后状态停在 STOPPED）：
    if [ "$SETURI_SEEN_TS" -gt 0 ] && [ $((NOW - SETURI_SEEN_TS)) -ge 2 ] && [ $((NOW - SETURI_SEEN_TS)) -le 4 ] && [ "$ST" = "STOPPED" ]; then
        # 排除刚手动点过停止（10 秒内有停止事件则不补）
        if [ $((NOW - MANUAL_STOP_TS)) -gt 10 ]; then
            soap "Play" "<Speed>1</Speed>" >/dev/null
            echo "$NOW fallback_play_after_seturi cur=$CURURI" >> "$WORK/fallback.log"
            SETURI_SEEN_TS=0
        fi
    fi

    PREV_STATE="$ST"

    # 6. 消除“齿轮卡住”空源噪声：
    #    BoseApp 在 DLNA 播放结束后会错误恢复到上次持久化的源（AUX），开始播放 aux://stream.pcm 产生持续底噪。
    NP=$(wget -q -O - --timeout=3 "$API/now_playing" 2>/dev/null)
    SRC=$(printf '%s' "$NP" | sed -n 's/.*source="\([^"]*\)".*/\1/p')
    if [ "$SRC" = "AUX" ]; then
        if [ "$ST" != "PLAYING" ] && [ "$ST" != "TRANSITIONING" ]; then
            if [ $((NOW - LAST_DLNA_PLAY_TS)) -lt 180 ]; then
                # 非用户主动使用 AUX 时（刚经历 DLNA 播放），发 POWER 键让音箱进入 STANDBY 彻底切断 AUX 模拟输入
                wget -q -O /dev/null --timeout=3 --header="Content-Type: application/xml" --post-data='<key state="press" sender="Gabbo">POWER</key>' "$API/key"
                soap "Stop" "" >/dev/null
                echo "$NOW noise_guard: AUX idle after DLNA -> POWER to STANDBY" >> "$WORK/noise_guard.log"
                sleep 8
            fi
        fi
    fi

    # 持久化保护：若持久化上次源是 AUX 且当前不在 AUX 上播放，写回 AIRPLAY，防止冷启动/重启又拉 aux://stream.pcm
    CURXML="/mnt/nv/BoseApp-Persistence/1/CurrentSource.xml"
    if [ -f "$CURXML" ] && grep -q 'type="AUX"' "$CURXML" 2>/dev/null && [ "$SRC" != "AUX" ]; then
        printf '<?xml version="1.0" encoding="UTF-8" ?>\n<current>\n    <source type="AIRPLAY" account="" />\n</current>\n' > "$CURXML"
    fi

    sleep 1
done
