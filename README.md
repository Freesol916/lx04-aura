# AURA · 小爱触屏音箱 LX04 桌面副屏中枢

<p align="center">
  <img src="docs/screenshots/aura-hub.jpg" alt="AURA 控制中心" />
</p>

<p align="center">
  <a href="LICENSE"><img alt="License" src="https://img.shields.io/badge/license-MIT-3b82f6"></a>
  <a href="https://github.com/Freesol916/lx04-aura/releases/latest"><img alt="Release" src="https://img.shields.io/badge/release-v2.3-22c55e"></a>
  <img alt="Android" src="https://img.shields.io/badge/Android-8.1%20%C2%B7%20ARMv7-3ddc84">
  <img alt="Device" src="https://img.shields.io/badge/LX04-800%C3%97480-22d3ee">
  <img alt="APK" src="https://img.shields.io/badge/APK-94%20KB-f59e0b">
  <img alt="RAM" src="https://img.shields.io/badge/RAM-~33%20MiB-a78bfa">
</p>

> 把一台 4 英寸、1 GB 内存的小爱触屏音箱（已刷 v5 官改包），改造成桌面上真正能用的一块「副屏」：
> 会跟着封面变色的黑胶歌词舞台、能看能点的硬件仪表、随手可唤的语音闸门，
> 以及一个在 PC 上统管所有链路的控制中心。**一个安装包，双端一键部署。**

---

## 它现在长什么样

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

## 这一版做了什么（重点）

### 1. 沉浸式歌词舞台：从「能显示歌词」到「愿意盯着看」

原来的歌词只是一行行白字贴着封面滚。这一版重写了整个渲染管线：

- **逐字扫光**，而不是整句一起亮。扫光前沿是一段连续的柔边渐隐，跟着人声一个字一个字推过去。
- **折行不再破坏语义**：超长句自动按词边界折成两行，第二行的扫光接着第一行继续，不会两行同时从左往右亮。
- **字距绝对稳定**：每句歌词的排版（字号自适应 31→26.5、折行位置、行宽）只在第一次出现时计算并缓存，之后所有放大/缩小动画只做画布等比缩放，**绝不逐帧 `measureText`**——所以当前句放大到 31px 的过程中，字间距一丝都不会变，歌词不会左右跳。
- **明暗阶梯**：以当前句为圆心，按 `alpha = 255 × 0.55^距离` 严格单调衰减，越远越淡，没有「最亮→最暗→又变亮」的亮度反转。已唱段擦成纯白，未唱段保留半透明白，两者之间有柔和的过渡带。

### 2. 封面取色流光：让背景跟着专辑呼吸

背景不是一张模糊封面，而是**由封面重新「长」出来的一层色彩流场**：

1. 封面先缩到 96×96，逐像素求亮度，得到一张「明暗结构图」；
2. 结构图做四遍可分离盒式模糊（半径 3/3/3/4），色块之间只剩柔和过渡，不会出现折线或棱角；
3. 上色时按亮度分层：暗部偏主色，亮部逐步让给副色，副色权重 46%→66%，形成连续的双色渐变；
4. 主色/副色来自桥接侧的 MMCQ 调色板（按 `饱和度^1.15 × 明度适配 × 面积^0.5` 打分，副色与主色色相差 ≥30°）；两者色相过近时（比如砖红 + 橄榄），自动把副色推到 +68°，避免混成一坨泥色；
5. 亮度映射抬底到 0.40、上限放到 1.24，暗部不出黑块，亮部能真正提起来；
6. 再叠四层不同角度、不同尺度、不同周期的柔光（主色大光斑横穿画面、副色光斑绕行、双层纹理反向旋转、纹理层透明度缓慢呼吸），整块背景以肉眼可见的速度在流动，而不是一张静止的渐变图。

### 3. AURA 控制中心：把「一堆脚本」收进一个窗口

<p align="center">
  <img src="docs/screenshots/aura-hub.jpg" width="86%" alt="控制中心总览页" />
</p>

- 一块 1100×680 的暗色仪表盘，左栏六个页面：总览 / 连接 / 后台组件 / 运行日志 / 语音控制 / 日程编辑。
- 四张状态卡实时显示：设备链路、桥接隧道、仪表盘服务、SSH 通道；异常项直接标红并给出原因（例如「设备与电脑不同网段，只能靠 adb reverse」）。
- 一键重连 / SSH 终端 / 打开网页 / 一键收尾，常用操作不用再记脚本名。
- 完整 PerMonitorV2 DPI 适配，2K/4K 高分屏下文字与卡片不会被拉糊。

### 4. 一键部署：音箱端 + PC 端，一条命令

```powershell
# 全部搞定：装 8 个 APK、写设备序列号、拉起桥接、建桌面快捷方式、开控制中心
.\AURA-Install.cmd
```

- `deploy/Install-AURA.ps1` 自动找 adb、自动识别唯一在线设备、逐个 `install -r`；
- 首次运行自动把 `*.example.json` 复制成可用配置；
- 桌面生成「AURA 控制中心 / 一键启动 / 一键停止」三个快捷方式，可选 `-Autostart` 加入开机自启；
- 设备没插也能跑：`-SkipApps` 只做 PC 端。

### 5. 性能与稳定性（1 GB 内存设备的红线）

| 指标 | 数值 |
| --- | --- |
| 音乐副屏 APK | 94 KB |
| 音乐副屏常驻内存 | ≈ 33 MiB |
| 界面刷新 | 27–28 fps（36 ms 定帧循环） |
| 桥接单帧延迟 | 1.0 s（配置项 `interval_sec`，SMTC 常驻进程把 2067 ms 压到 1–2 ms） |
| 本项目自身的刷机动作 | 无（不刷机、不改系统分区；建立在设备既有的 v5 官改包之上） |

---

## 它站在什么之上

这套东西不是从零写的。往下数有三层：

### ① 设备层：一台已经刷了第三方官改包的 LX04

所有模块都假设设备跑的是社区第三方官改包 **patch mod v5**。这个包提供了 root、可写的系统挂载、开机自启脚本目录以及无线 adb / SSH 能力——**没有它，无线控台、语音闸门、开机自启这些模块根本跑不起来**，原厂固件下最多只能用 USB adb 临时试一下。

需要把话说清楚：

- **本仓库不含固件，也不分发官改包**，刷机请自行准备、自行承担风险；
- 刷机前先备份原厂分区，确认机型与包版本匹配（LX04 与其它小爱音箱的包不通用）；
- 下面所有内容都是「已经刷好 patch mod v5 之后」的上层改造，跟刷机本身无关。

### ② 项目层：两个开源基础项目

在这一层之上，才是本项目真正继承的两个项目：

| 基础项目 | 本项目沿用了什么 |
| --- | --- |
| [**LX04 开源 DIY 全家桶**](https://github.com/sssssjw11/xiaoai-lx04-diy) | 设备侧模块化 APK 的组织方式、ADB/SSH/局域网链路与自愈脚本、各模块的桥接骨架与配置约定 |
| [**DroidDeck 多屏控制台**](https://github.com/sssssjw11/codex-control) | PC 侧「一个窗口统管多屏」的交互形态与状态机思路，AURA 控制中心在此基础上重写为面向本项目的仪表盘 |

### ③ 本项目新增/重写的部分

沉浸歌词舞台的全部渲染管线、封面双色流光算法、统一控制中心（WinForms + PerMonitorV2）、以及 `deploy/` 一整套双端部署脚本。

---

## 快速开始

### 环境

- 小爱触屏音箱 LX04，**已刷第三方官改包 patch mod v5**（提供 root / 无线 adb / SSH），并开启 USB 调试
- Windows 10/11 + PowerShell 5.1 以上
- Python 3.10+（桥接服务）
- Android platform-tools（`adb`）

> 没刷官改包也能体验一部分（USB adb + 手动启动），但无线控台、语音闸门、开机自启会不可用。

### 部署

```powershell
git clone https://github.com/Freesol916/lx04-aura.git
cd lx04-aura
.\AURA-Install.cmd
```

部署完成后，对音箱说「小爱同学 → 大肥鱼，打开音乐副屏」即可进入歌词舞台；
PC 端双击桌面「AURA 控制中心」查看链路状态。

### 常用命令

```powershell
.\Start-LX04All.ps1      # 拉起全部桥接
.\Stop-LX04All.ps1       # 全部停止
.\Get-LX04Status.ps1     # 文本版状态总览
.\Test-LX04All.ps1       # 跑全仓单测
```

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

各模块的详细说明见其目录下的 `README.md`。

---

## 路线图

- [ ] 歌词页支持双语对照（原文 + 翻译行）
- [ ] 控制中心增加「主题联动」：跟随当前专辑色温整体换肤
- [ ] 壁纸工坊支持视频壁纸的硬件解码回退
- [ ] 一键部署支持 macOS / Linux 主机侧（bridge 已跨平台，差脚本）

---

## 授权与致谢

- 原创代码与脚本：**MIT License**，见 [LICENSE](LICENSE)。
- Android 端 Dropbear / scrcpy 等二进制来自其官方发布，详见各模块 README 的「工具来源」。
- 桌面伴侣立绘来自 [saya-ch/model-muses](https://github.com/saya-ch/model-muses)，作者授权 **署名 + 非商业**，DeepSeek 鲸鱼女仆为 **CC BY-NC-SA 4.0**；像素精灵衍生自 [AwesomeHou/openpet-ai-girls](https://github.com/AwesomeHou/openpet-ai-girls)；动画兼容脚本上游为 [PC2005-cloud/dsh-pet](https://github.com/PC2005-cloud/dsh-pet)（MIT）。完整署名见 [`pet/android/assets/mascots/MUSES_CREDITS.txt`](pet/android/assets/mascots/MUSES_CREDITS.txt)。

> 本项目仅用于个人设备的本地改造，不含固件、不提供官改包分发，不绕过任何付费能力，与小米官方无关。
