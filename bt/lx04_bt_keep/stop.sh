#!/system/bin/sh
# 停掉蓝牙常开巡检。
# 注意：不能用 `pkill -f bt_keep/service.sh`——这条 adb shell 自己的命令行里也含这个字符串，
# pkill 会连自己一起杀掉（表现为 exit 137）。所以这里按 pid 锁 + 精确比对 cmdline。

PIDF=/data/local/tmp/lx04_bt_keep.pid
SELF=$$

if [ -f "$PIDF" ]; then
    old=$(cat "$PIDF" 2>/dev/null)
    if [ -n "$old" ] && kill -9 "$old" 2>/dev/null; then
        echo "killed $old (from pid file)"
    fi
    rm -f "$PIDF"
fi

for d in /proc/[0-9]*; do
    p=${d#/proc/}
    [ "$p" = "$SELF" ] && continue
    c=$(tr '\0' ' ' < "$d/cmdline" 2>/dev/null | sed 's/ *$//') 2>/dev/null
    if [ "$c" = "sh /data/adb/modules/lx04_bt_keep/service.sh" ]; then
        kill -9 "$p" 2>/dev/null && echo "killed $p (by cmdline)"
    fi
    case "$c" in
        "inotifyd /data/adb/modules/lx04_bt_keep/notify.sh "*)
            kill -9 "$p" 2>/dev/null && echo "killed inotifyd $p" ;;
    esac
done

echo done