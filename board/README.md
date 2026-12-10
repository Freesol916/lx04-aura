# LX04 桌面实时天气、日历与可勾选待办立牌 (`io.lx04.deskboard`)

将小爱触屏音箱 LX04 改造为 **桌面常驻信息立牌**：左侧展示中文城市实时天气与未来 3 日温度预报，右侧展示个人待办清单并支持 **音箱触屏打勾即时同步回电脑 `todos.json`**。

## 核心特点

1. **实时天气与矢量手绘图标**：由 PC 端经 Open-Meteo 中文地理编码拉取目标城市（[config.json](config.json) 可配，默认 `北京`）实时气温、体感温度、湿度、风速与未来 3 日预报，音箱端纯 Canvas 原生绘制太阳、多云、雨雪、雷暴等矢量天气图标。
2. **离线秒开缓存**：`BoardReceiver` 自动在音箱端保存最近一帧天气与待办 JSON；即使电脑未开机，打开立牌依然立即展示上次同步数据。
3. **双向可勾选待办**：任意修改电脑端 [todos.json](todos.json) 即可在 1.5 秒内同步到音箱；直接在音箱触屏轻点待办行即可完成打勾，带有乐观防闪烁保护并通过白名单 `action.json` 安全回写 PC 文件。

## 快速使用

- **一键启动**：双击根目录 [`打开天气日程.cmd`](../%E6%89%93%E5%BC%80%E5%A4%A9%E6%B0%94%E6%97%A5%E7%A8%8B.cmd)。
- **语音直达**：对音箱说“小爱同学”，然后说“**大肥鱼，打开天气**”或“**打开待办**”。
- **停止桥接**：运行 `.\Stop-LX04Board.ps1`。

## 开发与验证

```powershell
.\board\Build-Board.ps1
python .\board\install_board.py
python .\board\bridge.py --dry-run
python -m unittest discover -s .\board -p test_board.py -v
```
