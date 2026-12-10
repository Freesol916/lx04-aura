#!/system/bin/sh
set -eu
export PATH=/system/xbin:/system/bin:/vendor/bin
BASE=/data/local/lx04-ssh

# 校验 2222 端口（十六进制 08AE）是否处于 LISTEN 状态（0A）
is_listening_2222() {
    grep -qi ':08AE [0-9A-F:]* 0A ' /proc/net/tcp /proc/net/tcp6 2>/dev/null
}

if [ -f "$BASE/dropbear.pid" ]; then
    oldpid=$(cat "$BASE/dropbear.pid" 2>/dev/null || true)
    if [ -n "$oldpid" ] && [ "$(readlink "/proc/$oldpid/exe" 2>/dev/null || true)" = "$BASE/dropbear" ]; then
        if is_listening_2222; then
            echo "LX04 SSH is already running (PID $oldpid)."
            exit 0
        fi
        kill -9 "$oldpid" 2>/dev/null || true
        sleep 1
    fi
fi

# 清理残留僵死 dropbear 进程，避免占用或 100% CPU 空转
for pid_dir in /proc/[0-9]*; do
    pid="${pid_dir#/proc/}"
    if [ "$(readlink "$pid_dir/exe" 2>/dev/null || true)" = "$BASE/dropbear" ]; then
        kill -9 "$pid" 2>/dev/null || true
    fi
done

# /data is group writable on Android. Keep the runtime public-key directory
# under /dev so Dropbear can validate every parent directory's permissions.
mkdir -p /dev/lx04-ssh "$BASE/home"
chmod 700 /dev/lx04-ssh "$BASE" "$BASE/home"
cp "$BASE/authorized_keys" /dev/lx04-ssh/authorized_keys
chmod 600 /dev/lx04-ssh/authorized_keys "$BASE/host_ed25519_key"

nohup "$BASE/dropbear" -F -E \
    -r "$BASE/host_ed25519_key" \
    -D /dev/lx04-ssh \
    -p 2222 \
    -P "$BASE/dropbear.pid" \
    -c "/system/bin/sh $BASE/session.sh" \
    -j -k -T 3 -K 30 -I 1800 \
    >> "$BASE/dropbear.log" 2>&1 < /dev/null &
sleep 1
pid=$(cat "$BASE/dropbear.pid")
if [ "$(readlink "/proc/$pid/exe" 2>/dev/null || true)" != "$BASE/dropbear" ]; then
    echo 'SSH failed to start. Check /data/local/lx04-ssh/dropbear.log.' >&2
    exit 1
fi
echo "LX04 SSH is listening on 0.0.0.0:2222 (PID $pid)."
