#!/system/bin/sh
# inotifyd 回调：设置文件被写时把主循环叫醒，主循环自己判断要不要动手。
# inotifyd 会把 (event, file, name) 三个参数传进来，这里不用，直接发信号。

PIDF=/data/local/tmp/lx04_bt_keep.pid

pid=$(cat "$PIDF" 2>/dev/null)
[ -n "$pid" ] && kill -USR1 "$pid" 2>/dev/null
exit 0