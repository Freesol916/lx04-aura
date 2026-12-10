#!/system/bin/sh
# Android's command paths differ from the Unix defaults built into Dropbear.
export PATH=/data/local/lx04-ssh:/system/xbin:/system/bin:/vendor/bin
export HOME=/data/local/lx04-ssh/home
export TMPDIR=/data/local/tmp
export ANDROID_DATA=/data
export ANDROID_ROOT=/system
export EXTERNAL_STORAGE=/sdcard
cd "$HOME" || exit 1

if [ -n "$SSH_ORIGINAL_COMMAND" ]; then
    exec /system/bin/sh -c "$SSH_ORIGINAL_COMMAND"
fi
exec /system/bin/sh -i
