#!/system/bin/sh
# LX04 蓝牙常开（Magisk 模块）v1.3
#
# 为什么不用 App 自己监听状态：Android 8.1 会拦后台静态接收器的隐式广播
#   W BroadcastQueue: Background execution not allowed: receiving Intent
#     { act=android.bluetooth.adapter.action.STATE_CHANGED } to com.doubao.btkeeper/.Keeper
# 所以 BtKeeper.apk 只听得到显式广播（-n 指定组件的那种），状态得由脚本盯。
#
# 这台 MIUI 上 `svc bluetooth enable` / `cmd bluetooth_manager` 是空实现，
# 必须让持有 BLUETOOTH_ADMIN 的 App 调 BluetoothAdapter.enable() 才真的能开。
#
# 文件：
#   状态  /data/local/tmp/lx04_bt_keep.status   每轮刷新，含 state 与动作次数
#   日志  /data/local/tmp/lx04_bt_keep.log      超 64 KB 截一半
#   开关  /data/local/tmp/lx04_bt_keep.off      建这个文件，下一轮退出
#   锁    /data/local/tmp/lx04_bt_keep.pid      防止重复实例（踩过双实例的坑）

MODDIR=${0%/*}
PKG=com.doubao.btkeeper
STATUS=/data/local/tmp/lx04_bt_keep.status
LOG=/data/local/tmp/lx04_bt_keep.log
OFFSW=/data/local/tmp/lx04_bt_keep.off
LOCK=/data/local/tmp/lx04_bt_keep.pid

log() {
    echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"
    sz=$(wc -c < "$LOG" 2>/dev/null || echo 0)
    if [ "$sz" -gt 65536 ]; then
        tail -c 32768 "$LOG" > "$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG"
    fi
}

# 一次性读出 enabled 与 state，省一半 IPC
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

# 只发显式广播（带 -n），隐式广播会被后台限制吃掉
force_on() {
    settings put global bluetooth_on 1
    am broadcast -a $PKG.ENABLE -n $PKG/.Keeper --include-stopped-packages >/dev/null 2>&1
}

# 等适配器离开 ON 的过渡态（TURNING_OFF 期间调 enable 会返回 false，踩过）
wait_settled() {
    n=0
    while [ $n -lt 12 ]; do
        read_state
        case "$ST" in
            TURNING_OFF|BLE_TURNING_OFF|TURNING_ON|BLE_TURNING_ON) sleep 1; n=$((n+1)) ;;
            *) return 0 ;;
        esac
    done
    return 0
}

# 从 OFF 拉到 ON，最多 10 秒；失败则重装 App 再来一轮
recover() {
    tries=$((tries + 1))
    log "蓝牙是关的（state=$ST），第 $tries 次请求打开"
    force_on
    i=0
    while [ $i -lt 10 ]; do
        sleep 1
        read_state
        if [ "$ST" = "ON" ]; then
            log "已恢复，用时约 $((i + 1)) 秒"
            return 0
        fi
        [ "$ST" = "OFF" ] && force_on
        i=$((i + 1))
    done

    log "10 秒没开起来，重装 App 再试"
    pm install -r "$MODDIR/BtKeeper.apk" >/dev/null 2>&1
    sleep 3
    ensure_app
    force_on
    i=0
    while [ $i -lt 10 ]; do
        sleep 1
        read_state
        if [ "$ST" = "ON" ]; then
            log "重装后已恢复"
            return 0
        fi
        [ "$ST" = "OFF" ] && force_on
        i=$((i + 1))
    done
    log "仍未恢复，保持巡检"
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

# ---------- 常驻巡检 ----------
tries=${tries:-0}
while true; do
    if [ -f "$OFFSW" ]; then
        log "发现停止开关，巡检退出"
        echo "stopped $(date '+%F %T')" > "$STATUS"
        rm -f "$LOCK"
        exit 0
    fi

    read_state

    if bt_on; then
        echo "ok $(date '+%F %T') state=$ST tries=$tries" > "$STATUS"
        sleep 2
        continue
    fi

    # 过渡态：先让它自己走完，别在 TURNING_OFF 里瞎发指令
    case "$ST" in
        TURNING_OFF|BLE_TURNING_OFF|TURNING_ON|BLE_TURNING_ON|unknown)
            echo "wait $(date '+%F %T') state=$ST tries=$tries" > "$STATUS"
            sleep 1
            continue
            ;;
    esac

    recover
    echo "off $(date '+%F %T') state=$ST tries=$tries" > "$STATUS"
    sleep 2
done