# AURA · 小爱触屏音箱 LX04 桌面副屏

<p>
  <img alt="version" src="https://img.shields.io/badge/version-v2.3-2563eb?style=flat-square">
  <img alt="android" src="https://img.shields.io/badge/Android-8.1_·_ARMv7-374151?style=flat-square">
  <img alt="device" src="https://img.shields.io/badge/LX04-800×480-0891b2?style=flat-square">
  <img alt="apk" src="https://img.shields.io/badge/APK-94_KB-7c3aed?style=flat-square">
  <img alt="ram" src="https://img.shields.io/badge/RAM-~33_MiB-7c3aed?style=flat-square">
  <img alt="license" src="https://img.shields.io/badge/license-MIT-16a34a?style=flat-square">
</p>

<p align="center">
  <img src="docs/screenshots/aura-hub.jpg" alt="AURA 控制中心" />
</p>

一台 4 英寸、1 GB 内存的小爱触屏音箱（LX04，已刷 v5 官改包），做成桌面上能用的一块副屏：跟封面变色的黑胶歌词舞台、能看能点的硬件仪表、随手可唤的语音闸门，再配一个在 PC 上统管所有链路的控制中心。

一个安装包，双端一键部署。

---

## 长这样

<p align="center">
  <img src="docs/screenshots/aura-music-stage.jpg" width="49%" alt="沉浸歌词舞台" />
  <img src="docs/screenshots/lx04-music-wall-2d.jpg" width="49%" alt="2D 无限拖拽唱片墙" />
</p>
<p align="center">
  <img src="docs/screenshots/lx04-deck-controls.jpg" width="32%" alt="无线控台" />
  <img src="docs/screenshots/lx04-monitor-live.jpg" width="32%" alt="硬件监控" />
  <img src="docs/screenshots/lx04-focus-pomodoro.jpg" width="32%" alt="专注时钟" />
</p>
<p align="center">
  <img src="docs/screenshots/lx04-pet-muse-gpt.jpg" width="32%" alt="桌面伴侣" />
  <img src="docs/screenshots/lx04-pet-muse-quota.jpg" width="32%" alt="双平台额度" />
  <img src="docs/screenshots/lx04-deck-apps.jpg" width="32%" alt="应用启动器" />
</p>

---

## 这次改了什么

### 1. 歌词页重写

以前的歌词就是一行行白字贴在封面下面滚。这一版把渲染管线整个重写了，前后对比看 [compare.png](docs/screenshots/compare.png)。

- **逐字扫光**。整句一起亮改成前沿推着走，前沿是一段连续的柔边渐隐，跟着人声一个字一个字往前。
- **折行不丢语义**。超长句按词边界折两行，第二行的扫光接着第一行继续，不会两行同时从左往右亮。
- **字距固定**。每句的排版（字号 31→26.5、折行位置、行宽）只在第一次出现时算一次并缓存，之后所有放大缩小只做画布等比缩放，不逐帧 `measureText`。当前句放大到 31px 的过程中字间距不变，歌词不会左右跳。
- **明暗单调衰减**。以当前句为中心，`alpha = 255 × 0.55^距离`，越远越淡，不会出现「最亮 → 最暗 → 又变亮」的亮度反转。已唱段擦成纯白，未唱段半透明白，中间留一段柔和过渡。

### 2. 封面取色流光

背景不是把封面模糊一下贴上去，是用封面重新算出来的一片流动色场：

1. 封面缩到 96×96，逐像素求亮度，得到一张明暗结构图；
2. 结构图做四遗可分离盒式模糊（半径 3/3/3/4），色块之间只留柔和过渡，不出折线或棱角；
3. 上色按亮度分层：暗部偏主色，亮部逐步让给副色，副色权重 46%→66%，形成连续双色渐变；
4. 主色/副色来自桥接侧的 MMCQ 调色板，按 `饱和度^1.15 × 明度适配 × 面积^0.5` 打分，副色与主色色相差 ≥30°；两者色相太近时（比如砖红配橄榄）自动把副色推到 +68°，避开泥色；
5. 亮度映射抬底到 0.40、上限放到 1.24，暗部不出黑块，亮部能真提起来；
6. 再叠四层角度、尺度、周期都不同的柔光（主色大光斑横穿画面、副色光斑绕行、双层纹理反向旋转、纹理层透明度缓慢呼吸），整块背景会以肉眼可见的速度在流动。

### 3. AURA 控制中心

<p align="center">
  <img src="docs/screenshots/aura-hub.jpg" width="86%" alt="控制中心总览页" />
</p>

- 1100×680 的暗色仪表盘，左栏七个页面：总览 / 连接 / 后台组件 / 运行日志 / 语音控制 / 日程编辑 / 关于。
- 「关于」页列出运行环境（exe 路径、配置文件、adb、设备序列号）和作者主页、仓库、Releases 三个入口，另有「复制版本信息」方便贴到 Issue 里。
- 切页带 180 ms 缓出滑入动画，只移动整块面板，不掉帧。
- 版式走统一网格：左右 20、区块 18、行内 16、按钮行 40、状态卡 104，卡片等分后右边缘正好贴住内容右边线；`LX04Center.exe --layout out.txt` 会把每页每个控件的坐标和越界情况列出来自检。
- 四张状态卡实时显示设备链路、桥接隧道、仪表盘服务、SSH 通道；异常项标红并写原因（比如「设备与电脑不同网段，只能靠 adb reverse」）。
- 一键重连 / SSH 终端 / 打开网页 / 一键收尾，常用的操作不用背脚本名。
- PerMonitorV2 DPI 适配，2K/4K 屏上文字和卡片不糊。
- 缩放在 90%–200% 都能自洽：窗口尺寸按系统 DPI 定尺，拖到另一块不同缩放的屏会按新 DPI 重建界面；滚动条宽度取系统实际值而不是写死。`--layout out.txt 1.75` 可按指定缩放跑一遍版式自检，`--netcheck out.txt` 则把 device / reverse / forward / 端口监听四项探测结果打出来，便于和 `adb reverse --list` 对照。
- 后台轮询走 PEB 直读与 adb server socket，不 fork 进程：整轮刷新约 12 ms（旧版 390 ms 量级），`--bench` 可复测。

### 4. 一键部署

```powershell
# 全部搞定：装 8 个 APK、写设备序列号、拉起桥接、建桌面快捷方式、开控制中心
.\AURA-Install.cmd
```

- `deploy/Install-AURA.ps1` 自己找 adb、识别唯一在线设备、逐个 `install -r`；
- 首次运行把 `*.example.json` 复制成可用配置；
- 桌面生成「AURA 控制中心 / 一键启动 / 一键停止」三个快捷方式，加 `-Autostart` 进开机自启；
- 设备没插也能跑，`-SkipApps` 只做 PC 端。

### 5. 性能（1 GB 内存设备的红线）

| 指标 | 数值 |
| --- | --- |
| 音乐副屏 APK | 94 KB |
| 音乐副屏常驻内存 | ≈ 33 MiB |
| 界面刷新 | 27–28 fps（36 ms 定帧循环） |
| 桥接单帧延迟 | 1.0 s（`interval_sec`；SMTC 常驻进程把 2067 ms 压到 1–2 ms） |
| 项目自身的刷机动作 | 无（不刷机、不动系统分区） |

---

## 它站在什么之上

这套东西不是从零写的。往下数有三层。

### ① 设备层：一台已经刷了第三方官改包的 LX04

所有模块都假设设备跑的是社区官改包 **patch mod v5**。这个包提供 root、可写的系统挂载、开机自启脚本目录，以及无线 adb / SSH——没有它，无线控台、语音闸门、开机自启都跑不起来，原厂固件下最多 USB adb 临时试一下。

- 本仓库不含固件，也不分发官改包。刷机自行准备、自行承担风险。
- 刷机前备份原厂分区，确认机型与包版本匹配（LX04 和其它小爱音箱的包不通用）。
- 下面所有内容都是「已经刷好 patch mod v5 之后」的上层改造，跟刷机本身无关。

### ② 项目层：两个开源基础项目

| 基础项目 | 本项目沿用了什么 |
| --- | --- |
| [**LX04 开源 DIY 全家桶**](https://github.com/sssssjw11/xiaoai-lx04-diy) | 设备侧模块化 APK 的组织方式、ADB/SSH/局域网链路与自愈脚本、各模块的桥接骨架与配置约定 |
| [**DroidDeck 多屏控制台**](https://github.com/sssssjw11/codex-control) | PC 侧「一个窗口统管多屏」的交互形态与状态机思路，AURA 控制中心在这上面重写为面向本项目的仪表盘 |

### ③ 本项目新增 / 重写的

歌词舞台的全部渲染管线、封面双色流光算法、统一控制中心（WinForms + PerMonitorV2）、`deploy/` 一整套双端部署脚本。

---

## 开始用

### 环境

- 小爱触屏音箱 LX04，已刷官改包 patch mod v5（提供 root / 无线 adb / SSH），开好 USB 调试
- Windows 10/11 + PowerShell 5.1 以上
- Python 3.10+（桥接服务）
- Android platform-tools（`adb`）

没刷官改包也能体验一部分（USB adb + 手动启动），但无线控台、语音闸门、开机自启用不了。

### 部署

```powershell
git clone https://github.com/Freesol916/lx04-aura.git
cd lx04-aura
.\AURA-Install.cmd
```

装完对音箱说「小爱同学 → 大肥鱼，打开音乐副屏」进歌词舞台；PC 端双击桌面「AURA 控制中心」看链路。

### 常用命令

```powershell
.\Start-LX04All.ps1      # 拉起全部桥接
.\Stop-LX04All.ps1       # 全部停止
.\Get-LX04Status.ps1     # 文本版状态总览
.\Test-LX04All.ps1       # 跑全仓单测
```

### 换盘、换目录、换机器

控制中心不再假设自己装在哪个盘。启动时按这个顺序找项目根：

1. 环境变量 `LX04_DIY`
2. `%APPDATA%\LX04Center\config.json` 的 `diyDir`
3. 从 exe 所在位置逐级向上，找带 `Start-LX04All.ps1` 或 `deploy` 的目录
4. 各固定盘下的 `X:\lx04\diy`、`X:\diy`

命中后写回 `config.json`，下次直接复用；全都找不到会弹窗让你指一次（也可以点「更多 ▾ → 定位项目目录」）。`adb`、`DroidDeck`、`supervisor` 走同样的逻辑，`LX04_ADB`、`LX04_DROIDDECK` 可临时覆盖。

认错路径时先看它到底在找什么：

```powershell
.\hub\LX04Center\LX04Center.exe --paths paths.txt
```

会输出每一项的解析结果和来源。改完路径代码顺手跑一遍守卫：

```powershell
pwsh tools\Test-RepoPaths.ps1
```

它扫全仓源码，发现写死的盘符或用户目录就报错退出（确实必要的行加 `# path-ok`），CI 同样会跑。

---

## 仓库结构

```
.
├─ AURA-Install.cmd          # 一键部署入口（双击即可）
├─ deploy/
│  ├─ Install-AURA.ps1       # 双端部署脚本（adb 安装 + 桥接 + 快捷方式）
│  └─ payload/
│     ├─ apk/                # 8 个音箱端 APK
│     └─ hub/LX04Center.exe  # 控制中心可执行文件
├─ hub/LX04Center/           # 控制中心源码（WinForms / .NET 7）
├─ music/                    # 原生黑胶音乐副屏 + QQ 音乐桥接
├─ deck/                     # 无线 StreamDeck 控台
├─ monitor/                  # PC 硬件实时监控
├─ focus/                    # 离线翻页时钟与番茄钟
├─ board/                    # 天气·日程·双向待办
├─ pet/                      # AI 桌面伴侣（Model Muses 立绘 + 双平台额度）
├─ voice/                    # 大肥鱼语音闸门
├─ wallpaper/                # 壁纸工坊
└─ docs/screenshots/         # 效果图
```

各模块的说明在各自目录下的 `README.md`。

---

## 路线图

- [ ] 歌词页双语对照（原文 + 翻译行）
- [ ] 控制中心跟随当前专辑色温整体换肤
- [ ] 壁纸工坊支持视频壁纸的硬件解码回退
- [ ] 一键部署支持 macOS / Linux 主机侧（bridge 已跳平台，差脚本）

---

## 授权与致谢

- 原创代码与脚本：**MIT License**，见 [LICENSE](LICENSE)。
- Android 端 Dropbear / scrcpy 等二进制来自其官方发布，详见各模块 README 的「工具来源」。
- 桌面伴侣立绘来自 [saya-ch/model-muses](https://github.com/saya-ch/model-muses)，作者授权**署名 + 非商业**，DeepSeek 鲸鱼女僕为 **CC BY-NC-SA 4.0**；像素精灵衍生自 [AwesomeHou/openpet-ai-girls](https://github.com/AwesomeHou/openpet-ai-girls)；动画兼容脚本上游为 [PC2005-cloud/dsh-pet](https://github.com/PC2005-cloud/dsh-pet)（MIT）。完整署名见 [`pet/android/assets/mascots/MUSES_CREDITS.txt`](pet/android/assets/mascots/MUSES_CREDITS.txt)。

本项目仅用于个人设备的本地改造，不含固件、不分发官改包，不绕过任何付费能力，与小米官方无关。
