# LX04 PC 硬件实时监控副屏 (`io.lx04.pcmonitor`)

将小米小爱触屏音箱 LX04 改造为 **零线缆 Wi-Fi 主机性能副屏**。由 PC 端轻量 Python 守护进程每秒采集一次 CPU、RTX 4060 显卡（占用率/温度/显存/功耗）、内存、去重物理网卡吞吐与电池状态，通过持久化 Dropbear SSH 广播推送给音箱，并同时读取音箱本机 `thermal_zone0` 温度回显。

## 核心特性

1. **双视图自由切换**：
   - **赛博仪表盘（默认）**：CPU / GPU 双霓虹环形仪表 + 40 帧双色平滑曲线走势图 + 内存/网速/供电/音箱温度四格状态卡。
   - **远距大字总览**：5 行超大加粗进度条与特大百分比数字，1~2 米外一眼看清关键负载。
2. **极轻零联网权限**：音箱端 APK 仅约 35 KB，不申请 `INTERNET` 权限，仅由受 `android.permission.DUMP` 保护的 `MonitorReceiver` 接收带序号校验的本地广播。
3. **断线防闪烁保护**：当 PC 桥接关闭或网络断开超过 10 秒时，顶部状态栏转为琥珀色提示“桥接断开”，画面柔和保留最后一帧数据而非突然归零。
4. **便捷触控**：
   - 点击右上角【仪表盘】/【大字览】或左右滑动切页。
   - 长按屏幕中央呼出亮度三档调节（低/中/高）与返回小爱桌面入口。

## 快速使用

- **一键启动**：双击根目录 [`打开硬件监控.cmd`](../%E6%89%93%E5%BC%80%E7%A1%AC%E4%BB%B6%E7%9B%91%E6%8E%A7.cmd)。
- **语音直达**：对音箱说“小爱同学”，然后说“**大肥鱼，打开硬件监控**”。
- **停止桥接**：运行 `.\Stop-LX04Monitor.ps1` 或在工作区手动结束守护进程。

## 开发与验证

```powershell
# 编译并签名 APK
.\monitor\Build-Monitor.ps1

# 安装到已配对的 LX04
python .\monitor\install_monitor.py

# 本地干跑与单元测试
python .\monitor\bridge.py --dry-run
python -m unittest discover -s .\monitor -p test_monitor.py -v
```
