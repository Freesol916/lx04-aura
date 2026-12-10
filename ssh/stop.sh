#!/system/bin/sh
set -eu
export PATH=/system/xbin:/system/bin:/vendor/bin
BASE=/data/local/lx04-ssh
if [ -f "$BASE/dropbear.pid" ]; then
    pid=$(cat "$BASE/dropbear.pid")
    if [ "$(readlink "/proc/$pid/exe" 2>/dev/null || true)" = "$BASE/dropbear" ]; then
        kill "$pid"
        echo "Stopped LX04 SSH (PID $pid)."
        exit 0
    fi
fi
echo 'LX04 SSH is not running.'
