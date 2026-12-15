# AURA · 小爱触屏音箱 LX04 桌面副屏

<p>
  <img alt="version" src="https://img.shields.io/badge/version-v3.9-2563eb?style=flat-square">
  <img alt="android" src="https://img.shields.io/badge/Android-8.1_·_ARMv7-374151?style=flat-square">
  <img alt="device" src="https://img.shields.io/badge/LX04-800×480-0891b2?style=flat-square">
  <img alt="apk" src="https://img.shields.io/badge/APK-94_KB-7c3aed?style=flat-square">
  <img alt="ram" src="https://img.shields.io/badge/RAM-~33_MiB-7c3aed?style=flat-square">
  <img alt="license" src="https://img.shields.io/badge/license-MIT-16a34a?style=flat-square">
</p>

<p align="center">
  <img src="docs/screenshots/hub-overview.jpg" alt="AURA 控制中心" />
</p>

一台 4 英寸、1 GB 内存的小爱触屏音箱（LX04，已刷 v5 官改包），做成桌面上能用的一块副屏：跟封面变色的黑胶歌词舞台、能看能点的硬件仪表、随手可唤的语音闸门，再配一个在 PC 上统管所有链路的控制中心。

一个安装包，双端一键部署。

---

## 控制中心：七页看完全部状态

1100×680 的暗色仪表盘，切页 180 ms 缓出滑入，版式共用一套网格（左右 20 / 区块 18 / 行内 16 / 按钮行 40 / 状态卡 104），按系统 DPI 自适应，拖到另一块不同缩放的屏会按新比例重建。

<p align="center">
  <img src="docs/screenshots/hub-overview.jpg" width="49%" alt="总览" />
  <img src="docs/screenshots/hub-connect.jpg" width="49%" alt="连接" />
</p>
<p align="center">
  <img src="docs/screenshots/hub-modules.jpg" width="49%" alt="后台组件" />
  <img src="docs/screenshots/hub-log.jpg" width="49%" alt="运行日志" />
</p>
<p align="center">
  <img src="docs/screenshots/hub-voice.jpg" width="49%" alt="语音控制" />
  <img src="docs/screenshots/hub-agenda.jpg" width="49%" alt="日程编辑" />
</p>
<p align="center">
  <img src="docs/screenshots/hub-about.jpg" width="86%" alt="关于" />
</p>

- **总览**：四张状态卡（设备链路 / 桥接隧道 / 仪表盘服务 / SSH 通道）＋一键重连、SSH 终端、打开网页、一键收尾；下面直接给出 reverse、forward、连接数、PID 的实测值。
- **连接**：链路诊断在上、主操作居中（重建隧道 / 断开桥接）、服务维护在下（重启 ADB / DroidDeck / 设备端 App）；连不上时按页面提示的顺序试即可。
- **后台组件**：七个桥接的脸色一眼看完（运行中 / 启动中 / 无响应 / 已停止），启动全部、停止全部、重启选中、打开控台，列表高度按实际组件数算；列表下面一行直接给出「3/3 桥接正常」或点名哪个卡死了，再下面就是「开机自启」开关。
- **运行日志**：全量日志成卡片，清空只清屏不删文件；「导出诊断包」把日志、路径、链路探测、环境、配置打成一个 zip；「打开日志目录」直达 `%LOCALAPPDATA%\LX04Center\logs`（按天分文件，单文件超 4 MB 自动换卷）。
- **语音控制**：三张语音卡＋启停按钮＋口令速查表，勾选式开关（任务播报）。
- **日程编辑**：左列日程、右列编辑，增删改都走确认，改完立刻同步到音箱立牌。
- **关于**：一屏四张卡——版式 / 链路 / 路径自检结果 + 更新状态，配上「跑一轮自检」「检查更新」「导出诊断包」和 GitHub 主页、项目仓库、下载部署包、复制版本信息。

自检就是把 `--layout`、`--netcheck`、`--paths` 三件事一次跑完，结果并排落在卡片里：版式看有没有控件压边（正常 / 越界 N 处），链路看设备在不在、reverse 18191 与 SSH 通道齐不齐，路径看项目根和 adb 各自是怎么找到的。不用开终端，也不用去翻日志。

「检查更新」的结论同样在卡片里（已是最新 / 有新版本 vX.Y / 检查失败）。真有新版本时才出现「忽略此版本 vX.Y」，点过之后写进 `config.json`，重启也不再提示；想恢复点「取消忽略」。

**进程在 ≠ 活着。** 看进程列表只能知道 python 起没起来，看不出它是不是卡在某次 SSH 阻塞里。所以每个桥接在主循环里调一次 `beat()`，往 `%LOCALAPPDATA%\LX04Center\hb\<模块>.json` 写一个原子替换的时间戳（最多每秒一次，异常吞掉，不影响桥接本体）；控制中心只读这个目录，据此分四态：

| 状态 | 判定 | 含义 |
|---|---|---|
| 运行中 | 心跳 ≤ 15 秒 | 真活着 |
| 启动中 | 进程在、刚起来还没落第一拍 | 正常过渡，别慌 |
| 无响应 | 进程在、心跳超 15 秒没动 | 卡死，点「重启选中」 |
| 已停止 | 进程不在（正常退出会自己删心跳） | 没跑 |

顶部胶囊也会跟着变「● N 个桥接无响应」。这一栏的判定有 `--hb hb.txt` 可以离线验证，不用开界面猜。

**Codex 额度直接挂在组件行上。** 额度属于 ChatGPT 订阅（`planType=plus`、`authMode=chatgpt`），取数走 `codex app-server` 的 `account/rateLimits/read`，目录还是 `~/.codex`——所以界面上仍叫 Codex，不做改名。桌宠桥接每 3 秒往 `pet/bridge/runtime/current.json` 写一份快照，控制中心顺手把里面的 `quota.codex` 读出来，显示在「Codex 宠物桥接」那行状态右侧：`5H 93% · 7D 86%`。超过 5 分钟没刷新，同一位置变黄写「停更 Nm」；任一窗口掉到 15% 以下变红。判定用的是数据自带的 `observed_at` 而不是文件时间——桥接死了文件还躺在那里，照样会被点出来。`--diag` 打的包里 `netcheck.txt` 也带一行 `pet_quota=`，不开界面就能核对真伪。

**开机自启只起桥接，不起控制中心。** 登录后要多跑的是那几个 python（设备不连电脑时它们也该在），而控制中心只是个看板，多开一个窗口纯属打扰。开关就在后台组件页，读写的是安装器铺下的同一个 `启动文件夹\AURA 自启.lnk`（`-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File Start-LX04All.ps1`），不额外写注册表，卸载脚本第 3 步照样能收回。

三种状态都会照实显示：

| 状态 | 界面 | 说明 |
|---|---|---|
| 已开启 | 勾选 + 绿字 | 指向当前项目目录 |
| 未开启 | 空 + 灰字 | 默认状态，不偷偷加自启 |
| 指向旧目录 | 空 + 黄字点名旧路径 | 项目搬过位置（比如 `C:\lx04` → `E:\lx04`），勾一下即修复 |

这条「指向旧目录」是踩过的坑：lnk 里存的是绝对路径，搬家后开机静默失败，还一个字都不提示。命令行也能查：`--autostart status|on|off`。

日志从第一次点击起就同时写内存列表和磁盘文件 `hub-yyyyMMdd.log`，崩了、关了窗口，事后还能把文件捞出来看。排查问题不用截图，点一下「导出诊断包」，把 zip 发出来就能定位。

每个按钮都有真实动作与失败提示：SSH 终端先校验私钥与设备在线，打开网页先校验 18191 在监听，打开控台会回执行结果；同一个动作全应用只保留一处，不做「点了没反应」的装饰按钮。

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

## 歌词与流光怎么做的

### 1. 歌词页重写

以前的歌词就是一行行白字贴在封面下面滚。这一版把渲染管线整个重写了。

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

---

## 一键部署

### 环境

- 小爱触屏音箱 LX04，已刷官改包 patch mod v5（提供 root / 无线 adb / SSH），开好 USB 调试
- Windows 10/11 + PowerShell 5.1 以上
- Python 3.10+（桥接服务，勾选 Add to PATH）
- Android platform-tools（`adb`，放进 PATH 或用 `-Adb` 指定）
- .NET 8 桌面运行时（只影响控制中心这一个 exe，缺了桥接照常跑；装：[dotnet.microsoft.com/download/dotnet/8.0](https://dotnet.microsoft.com/download/dotnet/8.0)）

没刷官改包也能体验一部分（USB adb + 手动启动），但无线控台、语音闸门、开机自启用不了。

### 装法 A：下载部署包（推荐）

到 [Releases](https://github.com/Freesol916/lx04-aura/releases/latest) 下最新的一键部署包（文件名形如 `AURA-LX04-v3.8.zip`，版本号以页面为准），**解压到哪都行**——E 盘、移动硬盘、带空格和中文的目录都试过，然后双击 `AURA-Install.cmd`。

### 装法 B：clone 源码

```powershell
git clone https://github.com/Freesol916/lx04-aura.git
cd lx04-aura
.\AURA-Install.cmd
```

装完对音箱说「小爱同学 → 大肥鱼，打开音乐副屏」进歌词舞台；PC 端双击桌面「AURA 控制中心」看链路。

### 安装器开关

| 开关 | 作用 |
| --- | --- |
| `-DryRun` | 干跑：打印每一步要做什么，不落盘、不起进程。装之前先看一遍，或者拿来验证包是否完好 |
| `-SkipApps` | 只做 PC 端，不动音箱（APK 已经装过、只想更新控制中心时用） |
| `-SkipPc` | 只推 APK，不碰 PC 端 |
| `-NoBridge` | 不拉起 Python 桥接（只装不跑） |
| `-NoHub` | 装完不自动打开控制中心 |
| `-NoShortcut` | 不创建桌面快捷方式 |
| `-Autostart` | 注册开机自启（登录时静默拉起桥接） |
| `-Serial <序列号>` | 指定设备；省略时自动取当前唯一在线设备 |
| `-Adb <路径>` | 指定 adb.exe |

安装器会先做一轮预检（PowerShell / adb / Python / .NET 运行时 / 部署包完整性），缺硬依赖直接停下来说清楚缺什么，不会装到一半才报错。

### 卸载

双击根目录的 `AURA-Uninstall.cmd`（或 `pwsh deploy\Uninstall-AURA.ps1`），五步逐项问你，每一步都能单独保留：

| 步骤 | 做什么 | 默认 |
| --- | --- | --- |
| 1 | 停掉本目录下的控制中心与桥接进程（只动 exe 路径落在项目里的，别人的不碰） | 停 |
| 2 | 收回 adb 隧道（reverse 18191/18192、forward 2222） | 收 |
| 3 | 删桌面 / 开始菜单里指向本项目的快捷方式（读 `.lnk` 的目标与参数，命中项目路径才删） | 删 |
| 4 | 删 `%APPDATA%\LX04Center` 配置与日志（仅当 `diyDir` 就是本项目时） | **问** |
| 5 | 卸 8 个 `io.lx04.*` 应用（`com.lx04deck.app` 等非本项目的不动） | **问** |

可选开关：`-KeepProject` 保留项目目录、`-KeepApks` 保留已装 APK、`-KeepConfig` 保留配置、`-KeepShortcuts` 保留快捷方式、`-KeepTunnel` 保留隧道、`-Yes` 全部按默认不问、`-DryRun` 只打印不执行。

**删除项目目录是最后一步且最保守**：路径短于 10 个字符、目录里没有 `deploy\Install-AURA.ps1`、或从 pod 目录往上找不到 `hub\LX04Center` 三者任一成立，就拒绝删除并告诉你为什么。

### 自定义路径与换机器

- **装在哪儿就是哪儿**：安装器以脚本所在目录为项目根，不解压到固定盘符，不往 C 盘写项目文件。
- **路径配置只有一份**：`%APPDATA%\LX04Center\config.json`（约 1 KB），安装时写入 `diyDir`、`adbExe`、`serial`；控制中心启动时按「环境变量 `LX04_DIY` → 这份配置 → 从 exe 位置逐级向上 → 各盘常见位置」找项目根，命中后写回配置。
- **序列号不再写死**：换一台 LX04、换一根线，序列号本来就不同。取值顺序是「环境变量 `LX04_SERIAL` → 配置 → 安装器写的 `LX04.Local.ps1` → 现问 adb 谁在线」，识别到会写回配置。
- **整目录搬走也能活**：搬完直接双击新位置的 `hub\LX04Center.exe`，它从 exe 位置反推项目根；实在认不出会弹窗让你指一次目录，或者点「连接 → 更多 ▾ → 定位项目目录…」。

### 部署包怎么切分（为什么只发一个包）

评估过按功能/设备拆包，结论是**不拆**：

- 设备只有 LX04 一种，8 个 APK 全部面向同一台机器，按「设备端」拆没有第二个设备可拆；
- 桥接的 Python 源码就是运行文件，拆成「精简包」并不能省掉它们，能省的只有 Android 源码与测试（约 1.5 MB），却会让「想改一行就重编译」的人找不到 `Build-*.ps1`；
- 真正的差异化需求是「只装 PC 端 / 只刷 APK / 只装不跑」，这用安装器开关表达比多发几个包更清楚，也不会出现「下错包」；
- 多包意味着多份 bug 修复要同步，8 MB 的包拆成 3 个各 3 MB，省下的流量抵不上维护成本。

所以：**一个包 + 一组开关**。功能模块本身也是可选启停的（控制中心「后台组件」页），装完不想要哪个桥接，停掉即可。

### 部署包自检

包里的 `deploy\payload\manifest.sha256` 记录了每个 APK 和控制中心 exe 的 SHA256，安装时逐个比对，被杀软改过、下载断流都能当场发现。

想验证整包能否正确部署（会解压到带空格和中文的路径、用隔离的 `%APPDATA%` 跑干跑和实装，不碰你现有的安装）：

```powershell
pwsh tools\Test-Deploy.ps1 -Keep
```

重新打包（版本号从仓库根的 `VERSION` 读，README 徽章会自动改成同一个值）：

```powershell
pwsh tools\Pack-Release.ps1
```

### 一条命令发版

以前是手敲五六条命令，漏一步就出事：v3.5 那次源码改了、exe 忘了同步到 `deploy\payload`，包发出去了才发现装出来还是旧界面。现在顺序固定在 `tools\Release.ps1` 里，任何一步失败就停：

```powershell
pwsh tools\Release.ps1 -Bump                      # 版本 +1，全流程发版
pwsh tools\Release.ps1                            # 按当前 VERSION 发版
pwsh tools\Release.ps1 -DryRun                    # 只打印要执行的命令
pwsh tools\Release.ps1 -NoGit -SkipUpload         # 只编译打包，本地验证
```

八步，每步都有断言：

1. **预检**：`VERSION`、tag 是否已存在、`dotnet8`、`gh` 登录；
2. **编译**：`publish -t:Rebuild`（增量编译不会重算程序集版本，这步偷不得）；
3. **同步**：产物 → 运行目录 → `deploy\payload\hub`，三份 **SHA256 必须一致**；exe 被占用（控制中心没关）直接报错，不给「跳过后发出旧 exe」的机会；
4. **自检**：跑 `--layout 1` / `--layout 1.5`（任一页溢出即失败）、`--hb`、`--update-selftest`，顺带核对 exe 里的版本号确实是新版本；
5. **提交**：README 徽章对齐 → `git add/commit` → 打 tag → `push --follow-tags`（失败重试 4 次）；
6. **打包**：调 `Pack-Release.ps1`，然后**打开 zip 校验**：里面那个 exe 的 SHA256 必须等于刚编译的、`VERSION` 必须是新版本；
7. **部署自检**：`Test-Deploy.ps1` 13 项全绿才继续；
8. **发布**：`gh release create`（已存在则 `upload --clobber` 覆盖），最后核对远端资产的字节数与本地一致。

### 版本号只有一处

`VERSION` 文件是唯一来源：`3.7.0`。

- 编译时 MSBuild 把它注入程序集（AssemblyVersion / FileVersion / InformationalVersion），控制中心侧栏与「关于」页显示的版本就是它；
- 打包脚本读它决定 zip 名与内部目录名，并同步改 README 徽章；
- 发行前只改一个文件、提一个 commit，不会出现「侧栏 3.4、README 3.5、包名 v3.3」这种三处不一致。

---

## 常用命令

```powershell
.\Start-LX04All.ps1      # 拉起全部桥接
.\Stop-LX04All.ps1       # 全部停止
.\Get-LX04Status.ps1     # 文本版状态总览
.\Test-LX04All.ps1       # 跑全仓单测（Python + Java）
```

控制中心自带的排障入口（都在 exe 上跑，改完代码先跑这几条）：

```powershell
.\hub\LX04Center\LX04Center.exe --paths paths.txt      # 路径解析结果与来源
.\hub\LX04Center\LX04Center.exe --netcheck net.txt     # device / reverse / forward / 端口
.\hub\LX04Center\LX04Center.exe --layout ui.txt 1.75   # 按 175% 缩放做版式自检，[!] 为越界
.\hub\LX04Center\LX04Center.exe --hb hb.txt           # 各桥接心跳年龄与四态判定
.\hub\LX04Center\LX04Center.exe --autostart status    # 开机自启项：on / off / stale（指向旧目录）
.\hub\LX04Center\LX04Center.exe --shot a.png 3         # 截第 4 页，用于文档
.\hub\LX04Center\LX04Center.exe --update up.txt        # 检查更新（比对 GitHub 最新 Release）
.\hub\LX04Center\LX04Center.exe --update-selftest t.txt # 忽略版本功能的离线自检（不联网）
.\hub\LX04Center\LX04Center.exe --diag diag.txt        # 生成诊断包并打印路径
```

改完路径相关代码顺手跑一遍守卫：

```powershell
pwsh tools\Test-RepoPaths.ps1
```

它扫全仓源码，发现写死的盘符或用户目录就报错退出（确实必要的行加 `# path-ok`）。

---

## 蓝牙常开（可选，Magisk 模块）

刷完第三方包之后，音箱上的蓝牙开关被点掉不会自己回来，而 DroidDeck、音乐副屏推流、蓝牙音频都靠它。`bt/lx04_bt_keep/` 是一个 Magisk 模块：开机把蓝牙开起来；平时靠 `inotifyd` 盯设置落盘，**零轮询**，开关一动几秒内拉回。

```powershell
.\Install-LX04BtKeep.ps1          # 部署 / 更新
.\Install-LX04BtKeep.ps1 -Status  # 状态、日志尾
.\Install-LX04BtKeep.ps1 -Stop    # 停巡检
.\Install-LX04BtKeep.ps1 -Remove  # 连模块一起清掉
```

实测（界面手动关闭，0.3 秒采样）：`23:52:04` 关闭 → `23:52:05` 脚本收到事件 → `23:52:07` 蓝牙恢复。空转 30 秒 CPU 增量 0 tick，不跟前台抢资源。

两个踩过的坑，写在这里省点后来人的时间：

- **不能靠 App 自己监听**。`BtKeeper.apk` 注册了 `STATE_CHANGED`，但 Android 8.1 会拦后台应用静态接收器的隐式广播（`BroadcastQueue: Background execution not allowed`），这个监听器从没触发过。能通的是带 `-n` 的显式广播，所以状态得脚本盯。
- **别在过渡态发指令**。适配器还在 `BLE_TURNING_OFF` 时调 `enable()` 会返回 `false`，必须等它落到 `OFF` 再动手。

细节和状态机说明见 `bt/README.md`。

---

## 仓库结构

```
.
├─ AURA-Install.cmd          # 一键部署入口（双击即可）
├─ AURA-Uninstall.cmd        # 卸载入口（逐项询问保留什么）
├─ Install-LX04BtKeep.ps1    # 蓝牙常开模块的部署 / 状态 / 停止 / 卸载
├─ VERSION                   # 版本号唯一来源（编译注入 + 打包命名 + README 徽章）
├─ deploy/
│  ├─ Install-AURA.ps1       # 双端部署脚本（预检 + adb 安装 + 配置 + 快捷方式）
│  ├─ Uninstall-AURA.ps1     # 卸载脚本（进程 / 隧道 / 快捷方式 / 配置 / APK）
│  └─ payload/
│     ├─ apk/                # 8 个音箱端 APK
│     ├─ hub/                # 控制中心 exe 与图标
│     └─ manifest.sha256     # 部署包完整性清单
├─ hub/LX04Center/           # 控制中心源码（WinForms / .NET 8）
├─ music/                    # 原生黑胶音乐副屏 + QQ 音乐桥接
├─ deck/                     # 无线 StreamDeck 控台
├─ monitor/                  # PC 硬件实时监控
├─ focus/                    # 离线翻页时钟与番茄钟
├─ board/                    # 天气·日程·双向待办
├─ pet/                      # AI 桌面伴侣（Model Muses 立绘 + 双平台额度）
├─ bt/                       # 蓝牙常开 Magisk 模块（service.sh + 8.5 KB BtKeeper.apk）
├─ voice/                    # 大肥鱼语音闸门
├─ wallpaper/                # 壁纸工坊
├─ tools/                    # 一条命令发版 / 打包 / 部署自检 / 路径守卫
├─ lx04_hb.py                # 桥接心跳模块（六个桥接共用）
└─ docs/                     # screenshots/ 效果图 · design/ 方案与架构图
```

各模块的说明在各自目录下的 `README.md`。

---

## 性能（1 GB 内存设备的红线）

| 指标 | 数值 |
| --- | --- |
| 音乐副屏 APK | 94 KB |
| 音乐副屏常驻内存 | ≈ 33 MiB |
| 界面刷新 | 27–28 fps（36 ms 定帧循环） |
| 桥接单帧延迟 | 1.0 s（`interval_sec`；SMTC 常驻进程把 2067 ms 压到 1–2 ms） |
| 控制中心整轮刷新 | ≈ 12 ms（旧版 390 ms 量级，`--bench` 可复测） |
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
| [**DroidDeck-LX04**](https://github.com/EtherealX2/DroidDeck-LX04) | LX04 专属的桌面副屏 / 宏控台 / 硬件监控 / AI 余额 / 无线投屏终端（76 KB 纯原生 APK + PC 控制台）。AURA 沿用它的设备端 APK 与 PC 侧「一个窗口统管多屏」的交互形态，控制中心重写为面向本项目的仪表盘 |

### ③ 本项目新增 / 重写的

歌词舞台的全部渲染管线、封面双色流光算法、统一控制中心（WinForms + PerMonitorV2）、`deploy/` 双端部署脚本与 `tools/` 打包自检链路。

---

## 版本说明

- **v3.8**：后台组件页加「开机自启（登录时静默拉起全部桥接）」开关——读写安装器铺下的同一个 `AURA 自启.lnk`，不新增注册表项；能识别「指向旧目录」并在界面上点名旧路径，勾一下即修复（项目搬家后的静默失败不再无感）。自启只起桥接、不起控制中心。新增 `--autostart status|on|off`，`--diag` 里也会带自启项目标。附带七页截图重截。
- **v3.7**：桥接加**心跳**——六个 Python 桥接主循环各写一个时间戳，控制中心据此把「进程在」细分成 运行中 / 启动中 / 无响应 / 已停止，顶部胶囊同步提示「N 个桥接无响应」，卡死不用再靠猜；新增 `tools\Release.ps1`，把编译 → 三份 exe 同源校验 → 自检 → 提交打 tag → 打包（含 zip 内 exe 校验）→ 部署自检 → 上传 Release 串成一条命令，失败即停。附带 `--hb` 命令行自检，关于页「关于」信息与版式微调（三档缩放下均为单屏、无滚动条）。
- **v3.6**：关于页做成「自检与更新」四卡：版式 / 链路 / 路径三项自检一次跑完并排显示，不用开终端；检查更新的结论也落到卡片里，真有新版本时才出现「忽略此版本 vX.Y」，点过写进 `config.json`、重启不再提，可随时取消忽略。
- **v3.5**：控制中心迁至 **.NET 8**（LTS 长支持版本，单文件 exe 671 KB；安装器预检同步改判 8+）；版本号收敛到 `VERSION` 一处（编译注入程序集、打包命名、README 徽章同源）；控制中心内置「检查更新」；日志落盘到 `%LOCALAPPDATA%\LX04Center\logs` 并可一键导出诊断包；新增 `AURA-Uninstall.cmd`（五步逐项询问，默认不动项目目录与已装 APK）。
- **v3.4**：控制中心与部署包版本号统一（旧包叫 v2.3，容易和控制中心的 3.x 对不上）。本版包含「关于」页、按钮去重与隧道状态误报修复、DPI 自适应、安装器重写（干跑 / 开关 / 清单校验 / 自定义路径）。
- 部署包从 v3.4 起带 `manifest.sha256`，旧包没有这个文件时安装器会跳过校验并提示。

---

## 路线图

- [x] 控制中心已迁到 .NET 8（LTS，单文件 exe 671 KB）
- [ ] 歌词页双语对照（原文 + 翻译行）
- [ ] 控制中心跟随当前专辑色温整体换肤
- [ ] 壁纸工坊支持视频壁纸的硬件解码回退
- [ ] 一键部署支持 macOS / Linux 主机侧（bridge 已跳平台，差脚本）

---

## 授权与致谢

- 原创代码与脚本：**MIT License**，见 [LICENSE](LICENSE)。
- 第三方与衍生美术素材的授权另行声明，不适用上面的 MIT 许可，见 [docs/THIRD-PARTY-NOTICES.md](docs/THIRD-PARTY-NOTICES.md)。
- Android 端 Dropbear / scrcpy 等二进制来自其官方发布，详见各模块 README 的「工具来源」。
- 桌面伴侣立绘来自 [saya-ch/model-muses](https://github.com/saya-ch/model-muses)，作者授权**署名 + 非商业**，DeepSeek 鲸鱼女僕为 **CC BY-NC-SA 4.0**；像素精灵衍生自 [AwesomeHou/openpet-ai-girls](https://github.com/AwesomeHou/openpet-ai-girls)；动画兼容脚本上游为 [PC2005-cloud/dsh-pet](https://github.com/PC2005-cloud/dsh-pet)（MIT）。完整署名见 [`pet/android/assets/mascots/MUSES_CREDITS.txt`](pet/android/assets/mascots/MUSES_CREDITS.txt)。

本项目仅用于个人设备的本地改造，不含固件、不分发官改包，不绕过任何付费能力，与小米官方无关。