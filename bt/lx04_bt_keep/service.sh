#!/system/bin/sh
# LX04 蓝牙常开（Magisk 模块）v1.4
#
# 设计目标是「平时完全不动」：不轮询、不常驻唤醒。
# 靠 inotifyd 盯 /data/system/users/0 目录，蓝牙开关一落盘就收到事件，
# 60 秒才做一次兜底扫描（inotifyd 万一起不来或路径变了）。
#
# 为什么必须脚本盯状态：Android 8.1 会拦后台应用静态接收器的隐式广播
#   W BroadcastQueue: Background execution not allowed: receiving Intent
#     { act=android.bluetooth.adapter.action.STATE_CHANGED } to com.doubao.btkeeper/.Keeper
# BtKeeper.apk 那个 STATE_CHANGED 监听器从没被触发过，能通的只有带 -n 的显式广播。
#
# 为什么不能一收到事件就发指令：适配器在 BLE_TURNING_OFF 时调 enable() 返回 false，
# 必须先等它落到 OFF。
#
# 文件：
#   状态  /data/local/tmp/lx04_bt_keep.status
#   日志  /data/local/tmp/lx04_bt_keep.log      超 64 KB 截一半
#   开关  /data/local/tmp/lx04_bt_keep.off      建这个文件，下一轮退出
#   锁    /data/local/tmp/lx04_bt_keep.pid

MODDIR=${0%/*}
PKG=com.doubao.btkeeper
STATUS=/data/local/tmp/lx04_bt_keep.status
LOG=/data/local/tmp/lx04_bt_keep.log
OFFSW=/data/local/tmp/lx04_bt_keep.off
LOCK=/data/local/tmp/lx04_bt_keep.pid
WATCHDIR=/data/system/users/0
SWEEP=60

log() {
    echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"
    sz=$(wc -c < "$LOG" 2>/dev/null || echo 0)
    if [ "$sz" -gt 65536 ]; then
        tail -c 32768 "$LOG" > "$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG"
    fi
}

EN=0
ST=unknown
read_state() {
    dump=$(dumpsys bluetooth_manager 2>/dev/null | head -8)
    case "$dump" in
        *"enabled: true"*) EN=1 ;;
        *) EN=0 ;;
    esac
    ST=$(printf '%s\n' "$dump" | sed -n 's/^ *state: *//p' | head -1)
    [ -z "$ST" ] && ST=unknown
}

bt_on() { [ "$EN" = "1" ]; }

ensure_app() {
    if ! pm path $PKG >/dev/null 2>&1; then
        log "APP 不在，重新安装"
        pm install -r "$MODDIR/BtKeeper.apk" >/dev/null 2>&1
        sleep 3
    fi
    if pm list packages -d 2>/dev/null | grep -q $PKG; then
        log "APP 被禁用，重新启用"
        pm enable $PKG >/dev/null 2>&1
    fi
    cmd deviceidle whitelist +$PKG >/dev/null 2>&1
}

force_on() {
    settings put global bluetooth_on 1
    am broadcast -a $PKG.ENABLE -n $PKG/.Keeper --include-stopped-packages >/dev/null 2>&1
}

# 等适配器离开过渡态（TURNING_OFF 期间 enable() 会返回 false）
wait_settled() {
    n=0
    while [ $n -lt 15 ]; do
        read_state
        case "$ST" in
            TURNING_OFF|BLE_TURNING_OFF|TURNING_ON|BLE_TURNING_ON) sleep 1; n=$((n+1)) ;;
            *) return 0 ;;
        esac
    done
}

recover() {
    tries=$((tries + 1))
    log "蓝牙是关的（state=$ST），第 $tries 次请求打开"
    force_on
    i=0
    while [ $i -lt 6 ]; do
        sleep 1
        read_state
        if [ "$ST" = "ON" ]; then
            log "已恢复，用时约 $((i + 1)) 秒"
            return 0
        fi
        [ "$ST" = "OFF" ] && force_on
        i=$((i + 1))
    done

    log "6 秒没开起来，重装 App 再试"
    pm install -r "$MODDIR/BtKeeper.apk" >/dev/null 2>&1
    sleep 3
    ensure_app
    force_on
    i=0
    while [ $i -lt 6 ]; do
        sleep 1
        read_state
        if [ "$ST" = "ON" ]; then
            log "重装后已恢复"
            return 0
        fi
        [ "$ST" = "OFF" ] && force_on
        i=$((i + 1))
    done
    log "仍未恢复，等下个事件"
    return 1
}

# inotifyd 回调发 SIGUSR1，把主循环从 sleep 里直接叫醒
WPID=''
start_watch() {
    if [ ! -d "$WATCHDIR" ]; then
        log "没有 $WATCHDIR，退回 15 秒轮询"
        WPID=''
        return 1
    fi
    inotifyd "$MODDIR/notify.sh" "$WATCHDIR:mw" >/dev/null 2>&1 &
    WPID=$!
    sleep 1
    if [ -d "/proc/$WPID" ]; then
        log "事件监听已起（pid=$WPID，watch=$WATCHDIR）"
        return 0
    fi
    log "事件监听没起来，退回 15 秒轮询"
    WPID=''
    return 1
}

# ---------- 单实例保护 ----------
if [ -f "$LOCK" ]; then
    old=$(cat "$LOCK" 2>/dev/null)
    if [ -n "$old" ] && [ -d "/proc/$old" ] && tr -d '\0' < "/proc/$old/cmdline" 2>/dev/null | grep -q bt_keep; then
        log "已有实例在跑（pid=$old），本进程退出"
        exit 0
    fi
fi
echo $$ > "$LOCK"

kick=0
trap 'kick=1' USR1

# ---------- 开机阶段 ----------
while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 3; done
sleep 5
ensure_app
read_state

if bt_on; then
    log "开机巡检：蓝牙已经是开的"
else
    log "开机巡检：蓝牙是关的（state=$ST）"
    wait_settled
    read_state
    tries=0
    recover
fi
echo "boot $(date '+%F %T') state=$ST tries=${tries:-0}" > "$STATUS"

start_watch

# ---------- 常驻：等事件，不轮询 ----------
tries=${tries:-0}
while true; do
    if [ -f "$OFFSW" ]; then
        log "发现停止开关，巡检退出"
        echo "stopped $(date '+%F %T')" > "$STATUS"
        [ -n "$WPID" ] && kill "$WPID" 2>/dev/null
        rm -f "$LOCK"
        exit 0
    fi

    # 监听进程挂了就重起，别静默失效
    if [ -n "$WPID" ] && [ ! -d "/proc/$WPID" ]; then
        log "事件监听掉线，重启"
        start_watch
    fi

    read_state

    if bt_on; then
        echo "ok $(date '+%F %T') state=$ST tries=$tries" > "$STATUS"
        kick=0
        if [ -n "$WPID" ]; then
            sleep $SWEEP &
            wp=$!
            wait $wp 2>/dev/null
            kill $wp 2>/dev/null
            [ "$kick" = "1" ] && echo "wake $(date '+%F %T') reason=event" > "$STATUS"
        else
            sleep 15
        fi
        continue
    fi

    case "$ST" in
        TURNING_OFF|BLE_TURNING_OFF|TURNING_ON|BLE_TURNING_ON|unknown)
            echo "wait $(date '+%F %T') state=$ST tries=$tries" > "$STATUS"
            sleep 1
            continue
            ;;
    esac

    recover
    echo "off $(date '+%F %T') state=$ST tries=$tries" > "$STATUS"
    sleep 1
done