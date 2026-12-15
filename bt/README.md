# LX04 蓝牙常开（Magisk 模块）

音箱上的蓝牙开关点掉之后不会自己回来，而 AURA 的无线链路（DroidDeck、音乐副屏的推流、蓝牙音频）都吃这一口。这个模块负责三件事：开机把蓝牙开起来、被关掉之后几秒内拉回来、App 被卸载或被禁用自己修好。

## 怎么用

```powershell
.\Install-LX04BtKeep.ps1          # 推送模块 + 启动巡检 + 自检
.\Install-LX04BtKeep.ps1 -Status  # 看巡检进程、最近状态、日志尾
.\Install-LX04BtKeep.ps1 -Stop    # 停巡检（不卸模块）
.\Install-LX04BtKeep.ps1 -Remove  # 连模块和 BtKeeper.apk 一起清掉
```

手机上想看状态，一条命令：

```
adb shell cat /data/local/tmp/lx04_bt_keep.status
```

## 为什么不是「写个 Xposed 模块」

保蓝牙常开只需要在**系统外部**做两件事：定时读一次适配器状态、需要时请求打开。Magisk 模块用一个 shell 循环加一个 8 KB 的 App 就能做到，不碰任何系统进程。

换成 LSPosed 就得 hook `BluetoothManagerService` 或 `com.android.bluetooth`：注入 system_server 一旦出问题就是开机循环，协议栈重启后 hook 关系还要重建，风险收益完全不成比例。

## 为什么不能只靠 App 自己监听

`BtKeeper.apk` 的 manifest 里注册了 `STATE_CHANGED`，看上去蓝牙一变 OFF 它就能自己开回来。实际 logcat：

```
W BroadcastQueue: Background execution not allowed: receiving Intent
  { act=android.bluetooth.adapter.action.STATE_CHANGED } to com.doubao.btkeeper/.Keeper
```

Android 8.1 会拦掉发给后台应用静态接收器的隐式广播，这个监听器一次都没被触发过。能通的是**显式广播**（`-n com.doubao.btkeeper/.Keeper`），所以状态必须由脚本盯着，脚本发指令。

## 另一个坑：别在过渡态发指令

第一次实测，脚本发现蓝牙关了立刻请求打开，App 那边回来 `enable requested, ok=false`——因为适配器还在 `BLE_TURNING_OFF`，`enable()` 直接拒绝。

现在的做法是读完整状态机再动作：

| 适配器 state | 脚本行为 |
| --- | --- |
| `ON` | 记状态，2 秒后继续 |
| `OFF` | 发显式广播请求打开，1 秒一次复查，最多 10 秒 |
| `TURNING_ON` / `TURNING_OFF` | 不动手，1 秒后重新读 |

## 实测数据

在界面上手动点关闭（23:42:08），采样间隔 0.5 秒：

```
23:42:09  enabled: false  state: BLE_TURNING_OFF
23:42:09  enabled: false  state: OFF
23:42:10  enabled: false  state: OFF        ← 脚本此刻发请求
23:42:11  enabled: false  state: TURNING_ON
23:42:12  enabled: true   state: ON         ← 3 秒后回来
```

模块日志：

```
12-15 23:42:07 开机巡检：蓝牙已经是开的
12-15 23:42:09 蓝牙是关的（state=OFF），第 1 次请求打开
12-15 23:42:12 已恢复，用时约 2 秒
```

## 文件

| 路径 | 作用 |
| --- | --- |
| `module.prop` | 模块信息（v1.3 / versionCode 4） |
| `service.sh` | 巡检脚本，Magisk 开机自动执行 |
| `BtKeeper.apk` | 8.5 KB，持 `BLUETOOTH_ADMIN`，收到显式广播后调 `BluetoothAdapter.enable()` |

设备侧运行文件：

| 路径 | 作用 |
| --- | --- |
| `/data/local/tmp/lx04_bt_keep.status` | 每轮刷新：`ok/off/wait/stopped` + state + 次数 |
| `/data/local/tmp/lx04_bt_keep.log` | 日志，超 64 KB 截一半 |
| `/data/local/tmp/lx04_bt_keep.pid` | 单实例锁，防止重启留下两条巡检 |
| `/data/local/tmp/lx04_bt_keep.off` | 建这个文件，下一轮自己退出 |

## 开销

单次 `dumpsys bluetooth_manager` 实测 90–130 ms，2 秒一轮约等于单核 5% 的瞬时占用，稳定态不做任何写操作。蓝牙本来就是开的时候，这个模块除了读状态什么都不干。