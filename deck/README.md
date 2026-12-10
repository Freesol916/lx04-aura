# LX04 无线 StreamDeck 快捷控台 & 全家桶中枢 (`io.lx04.streamdeck`)

将小爱触屏音箱 LX04 改造为 **DIY 全家桶触屏中枢 + PC 无线宏键盘**。

## 双视图功能

1. **全家桶中枢（Page 0 · 可完全脱离电脑使用）**：
   - 2×4 超大磁贴一键直达 `AI 宠物`、`双平台额度`、`硬件监控`、`黑胶音乐`、`翻页时钟`、`番茄专注`、`天气日程`、`动态壁纸`。
2. **PC 无线宏键盘（Page 1）**：
   - 8 枚常用快捷键与系统宏：`静音切换`、`播放暂停`、`音量 -`、`音量 +`、`区域截屏 (Win+Shift+S)`、`显示桌面 (Win+D)`、`打开终端`、`锁屏(2.5秒内双击安全确认)`。
   - 安全机制：设备写出私有 `action.json`，PC 端通过 `ActionGate` 防重放与冷启动历史吸收，仅执行固定 Win32 动作白名单并向音箱回传 `✓` 确认角标。

## 快速使用

- **一键启动**：双击根目录 [`打开快捷控台.cmd`](../%E6%89%93%E5%BC%80%E5%BF%AB%E6%8D%B7%E6%8E%A7%E5%8F%B0.cmd)。
- **语音直达**：对音箱说“小爱同学”，然后说“**大肥鱼，打开控台**”或“**打开宏键盘**”。
- **停止桥接**：运行 `.\Stop-LX04Deck.ps1`。

## 开发与验证

```powershell
.\deck\Build-Deck.ps1
python .\deck\install_deck.py
python .\deck\bridge.py --dry-run
python -m unittest discover -s .\deck -p test_deck.py -v
```
