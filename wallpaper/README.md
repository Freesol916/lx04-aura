# LX04 壁纸工作室

把电脑里已有的 Wallpaper Engine 壁纸裁切后导入 LX04，本地离线播放。实机：Android 8.1 / MT8167 / ARMv7 / 800×480。普通独立应用，不接管默认桌面。

## 使用

双击项目根目录的 **打开壁纸管理.cmd**，或运行：

```powershell
.\Start-LX04Wallpaper.ps1
```

浏览器打开 <http://127.0.0.1:18704/>。连接音箱 USB，选择壁纸；在预览里拖动取景，滚轮或滑块缩放，再点击「导入音箱并播放」。

导入后可以关闭网页、停止电脑管理服务或拔掉电脑 USB 数据连接。音箱仍需持续供电。壁纸和设置都保存在音箱本地。

音箱上点一下屏幕出现控制栏：上一张、播放/暂停、下一张、壁纸库、设置、返回小爱。控制栏 4 秒后隐藏。设置里有单张/顺序/随机轮播、间隔、静音、时钟、速度、当前应用亮度。返回小爱或应用进入后台时释放视频解码器，重新打开后恢复。

```powershell
# 只关闭电脑管理服务，音箱继续播放
.\Stop-LX04Wallpaper.ps1

# 打开实时音箱画面
.\Start-LX04Mirror.ps1
```

## 支持范围

| 类型 | 导入方式 | 结果 |
|---|---|---|
| Wallpaper Engine 视频 | 自动扫描 Steam 的多个库，选择后转码 | H.264 MP4，800×480 |
| 本地视频、GIF | 「添加视频 / 图片」选择文件 | H.264 MP4，GIF 保留动画 |
| JPG / PNG / 静态 WebP / BMP | 选择文件后裁切 | 静态 JPG，不占用视频解码器 |
| Wallpaper Engine 场景 / 网页 | 点击「录制场景」，再裁切导入 | 6/12/24/60 秒画面片段，可循环 |
| scene.pkg / scene.json / .mpkg | 不在音箱上直接解析 | 使用电脑上的原引擎录制场景 |

场景录制仅采集临时打开的专用壁纸窗口区域，期间将该窗口置顶并保持可见。录制结束后只关闭该临时窗口。录制前约等待 4 秒加载；如果几乎全黑会报错。录制会保留画面动画，但不保留实时鼠标互动、触摸特效、脚本、音乐频谱、实时信息和实时音频响应。循环接缝由原动画决定，不承诺无缝。网页壁纸也按录制处理。

Wallpaper Engine 官方当前安卓版要求 Android 10，LX04 的 Android 8.1 不符合要求，因此使用自建原生播放器。官方说明：<https://wallpaperengine.io/android/en>。场景录制采用官方提供的 `playInWindow` 和指定窗口关闭接口：<https://help.wallpaperengine.io/en/functionality/cli.html>。场景本质与视频的区别见 <https://help.wallpaperengine.io/en/functionality/export.html>。

## 裁切和音频

- 填满屏幕：保持比例，拖动选择裁切位置，支持 1～4 倍缩放。
- 完整显示：保持全部内容，多余区域留黑。
- 拉伸铺满：填满 800×480，可能改变原比例。
- 可设置视频起点和时长；时长 0 表示保留剩余完整视频。
- 默认移除音轨，场景录制固定无声。视频检测到原音轨时可以勾选「保留原声」。音箱默认静音，想听原声还需关闭「音箱静音」。

预览与实际转换的取景位置一致，转码会因 YUV420 格式进行约 1～2 像素取整。浏览器不支持的原始视频编码仍可尝试转码导入。

## 轻量化

音箱端仅使用 Android 自带 View、SurfaceView、MediaPlayer 和图片解码，无 WebView、网络权限、常驻服务或自带 FFmpeg。转码、裁切和场景渲染在电脑端完成。单视频硬件解码；退出后台即释放；图片按 800×480 和 RGB565 解码；不一次加载整个壁纸库。

默认 24 FPS、无音轨、H.264 Baseline / YUV420，提供 15 FPS 和省空间画质。传入前检查可用空间，至少保留 40MB。只在完成媒体传输后原子更新播放清单，断线不会把半文件加入壁纸库。

实机验收数字和限制见 `VALIDATION.md`。

## 文件和维护

- `android/`：Android 原生播放器源码。
- `Build-Player.ps1`：无需 Gradle 和第三方依赖的编译脚本。需要 JDK、Android SDK platform 和 build-tools。默认自动检测环境或本机 Codex 工具链，也可传 `-SdkRoot`。
- `build/lx04-wallpaper.apk`：构建的播放器安装包。保留 `build/lx04-player.keystore` 才能以相同签名覆盖升级。
- `server.py`、`web/`：Python 标准库本地服务和无前端依赖的管理界面。
- `data/`：电脑上的导入记录、转码文件、场景录制缓存和运行日志。不写入原 Wallpaper Engine 项目目录。
- 音箱端 `/sdcard/Android/data/io.lx04.wallpaper/files/`：播放媒体、`library.json`、只读状态快照。

程序只监听 127.0.0.1，拒绝跨站来源请求，媒体仅通过已登记的编号访问。不会上传壁纸，也不会向音箱发送脚本、系统配置或任意命令。

默认设备序列号复用本项目已确认的 LX04。可以通过环境变量 `LX04_SERIAL`、`LX04_ADB`、`LX04_FFMPEG`、`LX04_FFPROBE`、`LX04_STEAM_PATH` 指定其他本地工具和设备。

如果删除了电脑的 `data/`，再次导入时会合并音箱原有清单以保留既有媒体；仅保存在音箱的旧条目不会自动生成电脑端缩略图。卸载播放器会删除其音箱本地壁纸与设置；普通覆盖安装会保留。

开发验证：

```powershell
python -m unittest discover -s wallpaper -p test_wallpaper.py -v
```

电脑 FFmpeg 来自 Gyan 的 FFmpeg 9.0.2 essentials Windows 构建，压缩包 SHA256 为 `60f467265b1e312373dbcd92200c2618a74850f98d3d078e94296bb3fa2047ba`，已与发布站 `.sha256` 比对。其许可证和说明保留在 `tools/ffmpeg/ffmpeg-9.0.2-essentials_build/` 中。FFmpeg 不随 APK 进入音箱。
