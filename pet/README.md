# LX04 · Codex & Antigravity 搭子（实机版）

独立 Android 应用 `io.lx04.codexpet`，2.1 版（`versionCode=6`）。默认角色升级为来自 GitHub [`saya-ch/model-muses`](https://github.com/saya-ch/model-muses) 的 **GPT 白龙娘 / Claude 橘白礼服娘 / Gemini 星猫娘 / DeepSeek 鲸鱼女仆** 四款拟人半身立绘（6×10 网格形变动画 + 全息描边光 + 专属特效），同时保留 `openpet-ai-girls` 三款 9 动作精灵、蓝发女仆、**Codex 太空猫** 与 **Clawd 小蟹**（「更多▾」中切换，共 10 款角色）。后端同时采集 **Antigravity 与 Codex 双平台实时项目状态与双额度**。

## Model Muses 立绘角色

- **素材来源**：[`saya-ch/model-muses`](https://github.com/saya-ch/model-muses)（`原画/{gpt,claude,gemini,deepseek}-ref.jpg`），蓝色大肥鱼档案馆整理收录。
- **版权与使用限制**：GPT 白龙娘 / Claude 橘白礼服娘 / Gemini 星猫娘原画著作权归 **ZipZipPipe（B站 UID 4168597）** 所有，授权为 **署名 + 非商业再创作**；DeepSeek 鲸鱼女仆角色原型 **@上善无形**、二创 **ZipZipPipe**，采用 **CC BY-NC-SA 4.0** 协议共享。完整说明打包于 APK 内 [`android/assets/mascots/MUSES_CREDITS.txt`](android/assets/mascots/MUSES_CREDITS.txt)，本立绘衍生素材仅限个人非商业使用。
- **重新生成素材**：`python pet\prepare_muses.py`（自动抠去白底并做边缘反预乘、半身渐隐裁切、128×128 柔边圆形头像提取，生成 `*_body.webp`、`*_avatar.png` 与 `muses_meta.json`）。
- **动画原理**：[`MuseMotion.java`](android/src/io/lx04/codexpet/MuseMotion.java) 在零 GC 分配下逐帧计算 6×10 网格顶点，叠加身体摇摆、胸腔呼吸、颈部以上微点头及两侧发丝飘动，再配合 `extractAlpha` 离屏全息描边光与四角色专属特效（DeepSeek 上升气泡 / Gemini 四角星烁 / Claude 飘落花瓣 / GPT 指尖浮动蓝云团）。

## 日常使用

电脑与音箱连接同一局域网，音箱保持供电即可；状态与额度同步默认通过密钥认证的 SSH，不需要 USB 数据连接。双击根目录 **连接Codex宠物.cmd**，或在工作区根目录运行：

```powershell
# 启动音箱应用及电脑后台状态桥；重复运行会复用已有进程
.\Start-LX04CodexPet.ps1

# 如需改回 USB 同步
.\Start-LX04CodexPet.ps1 -Transport usb

# 仅停止电脑状态桥，音箱随后显示未连接
.\Stop-LX04CodexPet.ps1

# 停止状态桥，并从音箱返回小爱
.\Stop-LX04CodexPet.ps1 -ReturnToXiaoai
```

- **三宠实时切换**：顶栏可直接点击切换 **女仆 / 猫咪 / Clawd**，切换时播放对称同心脉冲光阵扩散淡出特效；重启后记住上次选择的角色。
- **三页自由切换**（顶栏胶囊或左右滑动）：
  - **工作总览页**：左侧宠物舞台 + 右上 Codex 工作状态（点卡切换关注会话）+ 右下 Codex & Antigravity 实时双额度概览（轻点直达额度全景页）。
  - **双额度全景页**：左侧 CODEX 量子额度舱（迷你 Codex 猫咪 + 5H/7D 大数字、能量条、配速游标、重置倒计时）；右侧 ANTIGRAVITY 星云额度舱（迷你 Clawd + Gemini 与 Claude/GPT 5H/7D 剩余额度与倒计时）；低额度（≤15%）自动转琥珀警示。
  - **陪伴时钟页**：大号时间日期 + 精简双额度条 + 当前宠物舞台。
- **点按与菜单互动**：点击宠物随机回应，双击触发特别互动（女仆挠痒痒 / 星舱宠物零重力空翻）；点击「动作 ▾」选择女仆 16 种动作或星舱双宠 8 种专属动作。
- **长按宠物（650ms）**：切换角色、选择动作、设置大小/亮度/主题模式（跟随角色 / 极光深空 / 清爽浅色）/气泡/自动小动作，或返回小爱。LX04 底部 30px 与最右 30px 为系统触控保留区，交互控件均避开该区域。
- **主动恢复页面**：明确等待处理或异常状态会自动切回工作总览页；新轮次开始会从时钟页切回总览页，不打断查看额度全景页。

电脑需要开机并运行后台桥接。状态发送复用一条 SSH 会话，每条消息通过接收确认核对 stream 与 sequence。连续失败后按约 1.5、3、6、12、15 秒退避重试，恢复后立即发送最新状态，不补发过期队列。

连续失败会在后台尝试找回音箱：优先使用设备 MAC 的局域网邻居记录，必要时只在当前物理网卡的本地 /24 范围探测已有的 ADB 端口。恢复前核对 LX04 型号、配对序号、Wi-Fi MAC 和固定的 SSH 主机公钥，恢复后仍通过严格主机公钥校验完成 SSH 登录。仅确认配对设备后才更新专用 SSH 配置的地址。

当前地址以根目录 `ssh/config` 为准（例如 `192.168.x.x:2222`，可能随路由器改变）。状态同步不会改用 USB；网络 ADB 仅用于恢复配对设备的 SSH 和无线更新 APK。

当前启动方式为手动脚本，未配置 Windows 登录启动或音箱开机启动。后台桥接存活时会自动尝试恢复音箱重启后停止的 SSH；重新双击连接入口也会执行找回流程。如果网络调试端口未开启或 Wi-Fi 开启设备隔离，需先恢复网络调试或临时接 USB。

Windows 休眠恢复后会丢弃旧 SSH 会话；系统文件锁避免重复进程同时发送。失败记录保留最后一次成功送达时间，连续断线日志限频。重连后只恢复同步，不会抢走用户手动打开的其他应用。

若路由器重新分配了 IP，可查看音箱的新地址后运行 `.\Start-LX04Ssh.ps1 -Transport wifi -Address 音箱新IP`，然后再启动宠物。SSH 恢复脚本会更新客户端地址并重新绑定服务。

通过局域网查看当前屏幕：

```powershell
.\Get-LX04Screen.ps1 -Transport ssh
```

## 真实状态与双额度接入

Windows 桥接只读本机 `.codex/sessions` 中的 Codex 生命周期与工具事件，并通过异步后台线程采集真实剩余额度（不消耗模型 token）：
- **Codex 剩余额度**：优先通过 `codex app-server --listen stdio://` 的 `account/rateLimits/read` 获取 5H 与 7D 窗口实时剩余百分比与重置时间，回退读取最新 session JSONL 中的 `rate_limits`。
- **Antigravity 剩余额度**：读取 `%LOCALAPPDATA%\CodexControl\antigravity-quota.json`（45 秒内直接复用），过期后自动通过本机 `agy.exe -p /usage --output-format json` 刷新 Gemini 与 Claude/GPT 的 5H / 7D 额度并写回缓存。
- 默认每 60 秒刷新一次（一轮任务刚完成时节流提前刷新；音箱持续离线时暂停主动探测），通过现有密钥 SSH 通道随状态快照一并下发至音箱；发送内容不含任何聊天正文、命令内容或密钥。

连接心跳每 3 秒发送；约 6.5 秒未更新时提示「正在重连」，15 秒未更新时显示未连接。

`bridge/config.json` 可设置当前优先会话、别名及 `quota` 采集参数（`enabled`、`refresh_seconds`、`cache_max_age`）。这个应用不连接 DSH，也不调用模型 API。

## 文件

- `build/lx04-codex-pet.apk`：可重复安装的签名 APK；启动脚本可无线流式安装，由 Android 校验签名，安装后经 SSH 核对 SHA-256，避免在小数据分区额外留一份大包。
- `android/src/`：Android Java 源码（`MainActivity.java`、`OrbitPetRenderer.java`、`QuotaModel.java`、`MotionController.java`、`StateReceiver.java`），最低 API 26，在 Android 8.1 / ARMv7 验证。
- `android/assets/mascots/`：`codex_cat.png` 与 `clawd.png`（去底边裁切）高清透明素材。
- `bridge/bridge.py`：电脑端状态桥；后台进程由根目录启停脚本管理。
- `bridge/quota.py`：Codex 与 Antigravity 只读异步额度采集器。
- `bridge/link.py`：SSH 常连接、接收确认、重试和局域网恢复。
- `android/src/io/lx04/codexpet/MotionController.java`：动作时序与优先级控制。
- `bridge/runtime/current.json`：最近发送的状态快照。
- `bridge/runtime/connection.json`：当前桥接进程、连接方式、最近送达时间与连接结果。
- `bridge/runtime/bridge.log` / `bridge-error.log`：运行日志。
- `prepare_assets.py`：原动画下载、透明通道校验与转换脚本。
- `android/assets/licenses/dsh-pet-MIT.txt`：上游完整 MIT 声明，已包含在 APK 内。

## 构建与验证

需要本机已配置的 Android SDK、JDK 和 Python/Pillow；素材准备还需要工作区内的 FFmpeg。

```powershell
.\pet\Build-Pet.ps1
python -m unittest discover -s .\pet\bridge -v
```

1.3 版已通过 26 项 `pet/bridge` Python 回归测试（含历史项目名与会话发现、6 项双额度解析与采集测试）、Java `MotionControllerTest`（10 项）与 `QuotaModelTest` 行为检查，以及实机上女仆 / Codex 猫咪 / Clawd 切换、同心脉冲光阵、双额度全景页、陪伴时钟页与语音切宠/切页/查额度联动验证，实机多视图切换后 Native Heap 约 20.7 MiB、Dalvik Heap 约 1.1 MiB。
1.1 版基础功能已通过实机上的多种点击回应、双击挠痒、菜单选动作、普通阶段变化不中断互动、等待/完成接收、无效消息/过期序号/旧连接拒绝、电脑时钟调整和心跳超时检查。

局域网验证脚本 `verify_wifi.py` 在 ADB 路径与 USB 设备序号均不可用的配置下，经 SSH 发送真实 Codex 状态并读取音箱保存结果；还会临时改变测试专用 SSH 目的地址，验证连接失败检测与恢复。运行前停止桥接，结束后重新启动，验证记录为 `artifacts/codex-pet-wifi-check.json`。

`verify_recovery.py` 在后台桥接运行时停止 SSH、断开它的连接并把地址改回旧网段，验证相同进程自行找回设备、恢复服务和继续同步。本次实机恢复约 20.7 秒，未使用 USB 或重新启动桥接；记录为 `artifacts/codex-pet-v2-recovery.json`。

开发用实机显示验证脚本 `verify_device.py` 会短暂发送标为「显示验证」的测试状态，需先停桥接并在结束后恢复。验证记录在工作区 `artifacts/`。

## 原素材

[PC2005-cloud/dsh-pet](https://github.com/PC2005-cloud/dsh-pet)，提交 `c696095c5786e0eeb25fec0f37a9cdcf30059151`，MIT License。使用原 WebM 的透明通道转换为 512×288、12fps 的无损 WebP 帧，共 2819 帧；沿用 8MiB 的按需帧缓存。
