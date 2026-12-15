using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Text;
using System.Linq;
using System.Management;
using System.Net.NetworkInformation;
using System.Threading.Tasks;
using System.Windows.Forms;


namespace LX04Center
{
    internal class ModuleItem
    {
        public string Key, Name, Kind, Pattern, Starter, State;
        public bool Running;
        public int Pid;
        /// <summary>心跳文件里最后一次落盘距今的秒数；-1 表示这个模块没有心跳文件。</summary>
        public double HbAge = -1;

        /// <summary>true 表示进程在跑但整套安装里一个心跳都没有——多半是没重启过的旧版桥接，不该报警。</summary>
        public bool HbOld;
    }

    /// <summary>AI 桌宠桥接推给音箱的额度快照（pet/bridge/runtime/current.json 里的 quota.codex）。</summary>
    internal class PetQuota
    {
        /// <summary>读到过这个文件（哪怕里面还没有额度）。</summary>
        public bool Present;
        /// <summary>5 小时窗口剩余百分比，-1 表示没有这个值。</summary>
        public int Five = -1;
        /// <summary>7 天窗口剩余百分比，-1 表示没有这个值。</summary>
        public int Weekly = -1;
        /// <summary>数据本身的观测时刻（unix 秒）。</summary>
        public long Observed;
        /// <summary>这份快照是从一份完整可解析的 json 里读出来的（用于写盘撞车时决定要不要沿用上一份）。</summary>
        public bool Parsed;

        public bool HasValue { get { return Five >= 0 || Weekly >= 0; } }

        /// <summary>额度数据距今多少秒；没有观测时刻返回 -1。判断「停更」用它，而不是文件时间。</summary>
        public double AgeNow()
        {
            if (Observed <= 0) return -1;
            return DateTimeOffset.UtcNow.ToUnixTimeSeconds() - Observed;
        }

        public bool Stale { get { double a = AgeNow(); return Present && HasValue && (a < 0 || a > 300); } }

        /// <summary>「5H 79% · 7D 87%」，缺哪个就不写哪个。</summary>
        public string Text
        {
            get
            {
                if (!HasValue) return "";
                var bits = new List<string>();
                if (Five >= 0) bits.Add("5H " + Five + "%");
                if (Weekly >= 0) bits.Add("7D " + Weekly + "%");
                return string.Join(" · ", bits);
            }
        }
    }

    internal static class Core
    {
        // 路径全部交给 Paths 在运行期探测，项目目录搬到哪里都能自己认出来
        public static readonly string ADB = Paths.Adb;
        public static readonly string SERIAL = Paths.Serial;
        public const int ADB_PORT = 15037;
        public const int DD_PORT = 18191;
        public const int DD_DISC = 18192;
        public const int SSH_PORT = 2222;
        public static readonly string SSH_KEY = Paths.SshKey;
        public static readonly string DD_DIR = Paths.DroidDeckDir;
        public static readonly string DD_EXE = DD_DIR + @"\DroidDeck.exe";
        public static readonly string SUP_DIR = Paths.SupDir;
        public static readonly string DIY_DIR = Paths.DiyRoot;
        public static readonly string PAUSE_FILE = SUP_DIR + @"\paused.on";
        public static readonly string VOICE_DIR = DIY_DIR + @"\voice";
        public static readonly string VOICE_CONN = VOICE_DIR + @"\runtime\connection.json";
        public static readonly string VOICE_CFG = VOICE_DIR + @"\config.json";
        public static readonly string VOICE_START = DIY_DIR + @"\Start-LX04Voice.ps1";
        public static string TODOS_PATH = DIY_DIR + @"\board\todos.json";
        public const int TODO_MAX_SHOW = 6;

        public static (int code, string output) Run(string file, string args, int timeout = 25000, string workDir = null)
        {
            try
            {
                var psi = new ProcessStartInfo(file, args)
                {
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    WorkingDirectory = workDir ?? Environment.CurrentDirectory
                };
                using (var p = Process.Start(psi))
                {
                    var o = p.StandardOutput.ReadToEndAsync();
                    var er = p.StandardError.ReadToEndAsync();
                    if (!p.WaitForExit(timeout)) { try { p.Kill(); } catch { } return (-1, "timeout"); }
                    return (p.ExitCode, (o.Result + er.Result) ?? "");
                }
            }
            catch (Exception ex) { return (-2, ex.Message); }
        }

        /// <summary>序列号已知才拼 -s；未知时交给 adb 自己挑唯一在线设备，避免换机器后所有命令都指向一台不存在的设备。</summary>
        public static string SArgs => string.IsNullOrEmpty(SERIAL) ? "" : "-s " + SERIAL;

        public static string Adb(string args) => Run(ADB, $"-P {ADB_PORT} {SArgs} {args}").output;

        public static bool DeviceOnline()
        {
            // 先走 adb server socket（约 1 ms），拿不到再退回命令行
            var list = FastScan.AdbDevices(ADB_PORT);
            if (list != null)
            {
                if (string.IsNullOrEmpty(SERIAL)) return list.Count > 0;
                return list.Any(x => x != null && x.Contains(SERIAL));
            }
            foreach (var line in Run(ADB, $"-P {ADB_PORT} devices").output.Split('\n'))
            {
                if (line.Contains("offline")) continue;
                if (string.IsNullOrEmpty(SERIAL)) { if (System.Text.RegularExpressions.Regex.IsMatch(line, @"\tdevice\b")) return true; }
                else if (line.Contains(SERIAL) && line.Contains("device")) return true;
            }
            return false;
        }

        public static string ReverseList()
        {
            // reverse 列表要两步协议（先 transport 再 reverse:list-forward），拿不到再回退命令行
            var text = string.IsNullOrEmpty(SERIAL) ? null : FastScan.AdbReverseList(ADB_PORT, SERIAL);
            if (text != null) return text.Replace("\r", "").Replace("(reverse) ", "").Trim();
            return Adb("reverse --list").Replace("\r", "").Replace("(reverse) ", "").Trim();
        }
        public static bool HasReverse => ReverseList().Contains("tcp:" + DD_PORT);

        public static int EstablishedTo(int port)
        {
            try
            {
                return IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpConnections()
                    .Count(c => c.LocalEndPoint.Port == port && c.State == TcpState.Established);
            }
            catch { return 0; }
        }

        public static bool PortListening(int port)
        {
            try { return IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(c => c.Port == port); }
            catch { return false; }
        }

        public static List<string> EnsureReverse()
        {
            var log = new List<string>();
            if (!ReverseList().Contains("tcp:" + DD_PORT)) { Adb($"reverse tcp:{DD_PORT} tcp:{DD_PORT}"); log.Add($"已补建 reverse {DD_PORT}"); }
            if (!ReverseList().Contains("tcp:" + DD_DISC)) { Adb($"reverse tcp:{DD_DISC} tcp:{DD_DISC}"); log.Add($"已补建 reverse {DD_DISC}"); }
            log.AddRange(EnsureSshForward());
            return log;
        }

        /// 音乐副屏 / 天气 / 硬件监控等所有 SSH 桥接都依赖这条 USB 前向隧道：127.0.0.1:2222 -> 设备 2222
        public static bool HasSshForward
        {
            get
            {
                // host:list-forward 是全局表，按序列号过滤；旧写法 host:list-forward:<serial> 会被 adb 判成 unknown service
                var text = string.IsNullOrEmpty(SERIAL) ? null : FastScan.AdbForwardList(ADB_PORT, SERIAL);
                if (text != null) return text.Contains(":" + SSH_PORT);
                return Run(ADB, $"-P {ADB_PORT} {SArgs} forward --list").output.Contains(":" + SSH_PORT);
            }
        }

        public static List<string> EnsureSshForward()
        {
            var log = new List<string>();
            if (!HasSshForward)
            {
                Adb($"forward tcp:{SSH_PORT} tcp:2222");
                log.Add(HasSshForward ? $"已补建 SSH 隧道 tcp:{SSH_PORT} → 设备 2222" : "✘ SSH 隧道补建失败");
            }
            else log.Add("SSH 隧道已存在");
            return log;
        }

        public static List<string> Reconnect()
        {
            var log = new List<string>();
            if (!DeviceOnline())
            {
                log.Add("设备不在线，重启 adb…");
                Run(ADB, $"-P {ADB_PORT} kill-server", 8000);
                System.Threading.Thread.Sleep(600);
                Run(ADB, $"-P {ADB_PORT} start-server", 15000);
                for (int i = 0; i < 12 && !DeviceOnline(); i++) System.Threading.Thread.Sleep(600);
            }
            if (!DeviceOnline()) { log.Add("✘ 仍连不上：检查 USB 线 / DroidDeck 是否独占 / 15037 是否被抢"); return log; }
            log.Add("设备在线");
            log.AddRange(EnsureReverse());
            int conn = EstablishedTo(DD_PORT);
            log.Add($"桥接连接数 {conn}");
            if (conn == 0)
            {
                log.Add("客户端未连上，重启设备端 Deck App…");
                Adb("shell am force-stop com.lx04deck.app");
                System.Threading.Thread.Sleep(600);
                Adb("shell am start -n com.lx04deck.app/.MainActivity");
                System.Threading.Thread.Sleep(3000);
                conn = EstablishedTo(DD_PORT);
                log.Add($"重启 App 后连接数 {conn}");
            }
            if (conn == 0)
            {
                if (Process.GetProcessesByName("DroidDeck").Length == 0)
                {
                    log.Add("DroidDeck 未运行，启动…");
                    Process.Start(new ProcessStartInfo(DD_EXE, "--no-browser") { WorkingDirectory = DD_DIR });
                    System.Threading.Thread.Sleep(4000);
                    conn = EstablishedTo(DD_PORT);
                    log.Add($"启动后连接数 {conn}");
                }
                else log.Add("DroidDeck 在跑但无连接，建议点【重启 DroidDeck】");
            }
            log.Add(conn > 0 ? "✔ 桥接已恢复" : "✘ 仍未恢复");
            return log;
        }

        public static List<string> DisconnectBridge()
        {
            var log = new List<string>();
            Adb($"reverse --remove tcp:{DD_PORT}");
            Adb($"reverse --remove tcp:{DD_DISC}");
            System.Threading.Thread.Sleep(700);
            string rest = ReverseList();
            log.Add("reverse 已移除，剩余: " + (rest.Length == 0 ? "无" : rest.Replace("\n", " ; ")));
            log.Add($"桥接连接数 {EstablishedTo(DD_PORT)}");
            return log;
        }

        public static List<string> RestartAdb()
        {
            var log = new List<string>();
            Run(ADB, $"-P {ADB_PORT} kill-server", 8000);
            System.Threading.Thread.Sleep(700);
            Run(ADB, $"-P {ADB_PORT} start-server", 15000);
            System.Threading.Thread.Sleep(800);
            log.Add("adb 已重启，设备: " + (DeviceOnline() ? "在线" : "离线"));
            log.AddRange(EnsureReverse());
            log.Add($"桥接连接数 {EstablishedTo(DD_PORT)}");
            return log;
        }

        public static List<string> RestartDeck()
        {
            var log = new List<string>();
            foreach (var p in Process.GetProcessesByName("DroidDeck")) { try { p.Kill(); } catch { } }
            System.Threading.Thread.Sleep(1000);
            Process.Start(new ProcessStartInfo(DD_EXE, "--no-browser") { WorkingDirectory = DD_DIR });
            System.Threading.Thread.Sleep(4000);
            log.Add("DroidDeck 已重启，端口 " + DD_PORT + (PortListening(DD_PORT) ? " 监听中" : " 未监听"));
            log.AddRange(EnsureReverse());
            System.Threading.Thread.Sleep(1500);
            log.Add($"桥接连接数 {EstablishedTo(DD_PORT)}");
            return log;
        }

        public static List<string> RestartDeckApp()
        {
            var log = new List<string>();
            Adb("shell am force-stop com.lx04deck.app");
            System.Threading.Thread.Sleep(600);
            Adb("shell am start -n com.lx04deck.app/.MainActivity");
            System.Threading.Thread.Sleep(3000);
            log.Add("设备端 Deck App 已重启");
            log.Add($"桥接连接数 {EstablishedTo(DD_PORT)}");
            return log;
        }

        /// <summary>建好 SSH 前向隧道并弹出 SSH 窗口；返回 null 表示成功，否则返回失败原因。</summary>
        public static string OpenSsh()
        {
            if (!System.IO.File.Exists(SSH_KEY)) return "✘ 找不到私钥 " + SSH_KEY;
            if (!DeviceOnline()) return "✘ 设备不在线，先在总览点「一键重连」";
            var r = Run(ADB, $"-P {ADB_PORT} {SArgs} forward tcp:{SSH_PORT} tcp:2222", 8000);
            if (r.code != 0) return "✘ SSH 隧道建立失败：" + r.output.Trim();
            Process.Start(new ProcessStartInfo("cmd.exe",
                $"/c start \"LX04 SSH\" ssh -i \"{SSH_KEY}\" -p {SSH_PORT} -o StrictHostKeyChecking=no -o UserKnownHostsFile=NUL root@127.0.0.1")
            { UseShellExecute = true });
            return null;
        }

        /// <summary>在音箱上拉起快捷控台；返回执行结果给界面显示。</summary>
        public static List<string> OpenDeckOnDevice()
        {
            var log = new List<string>();
            if (!DeviceOnline()) { log.Add("✘ 设备不在线，先在总览点「一键重连」"); return log; }
            var r = Run(ADB, $"-P {ADB_PORT} {SArgs} shell am start -n io.lx04.streamdeck/.MainActivity --es page dock", 12000);
            bool ok = r.code == 0 && !r.output.Contains("Error") && !r.output.Contains("does not exist");
            log.Add(ok ? "✔ 已在音箱上打开快捷控台" : "✘ 打不开控台：" + r.output.Trim());
            return log;
        }

        public static List<ModuleItem> Modules()
        {
            // 一次刷新里会被调用多次（Capture、VoiceStatus、启动/停止），加 400 ms 缓存避免重复扫描
            return ModuleCache.Get(400, () => ScanModules());
        }

        static readonly Ttl ModuleCache = new Ttl();

        // ---------------- 桥接心跳 ----------------

        /// <summary>心跳目录：桥接侧的 lx04_hb.py 写这里，控制中心只读。</summary>
        public static readonly string HB_DIR = System.IO.Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "LX04Center", "hb");

        /// <summary>超过这么久没心跳就算卡死；桥接最长间隔约 1.5 秒，留 10 倍余量。</summary>
        public const int HB_FRESH_SEC = 15;

        /// <summary>刚拉起的桥接要留出初始化时间，这段时间没心跳算「启动中」而不是「卡死」。</summary>
        public const int HB_START_GRACE_SEC = 20;

        /// <summary>进程已经活了多久（秒）；取不到返回 -1。</summary>
        public static double ProcAgeSec(int pid)
        {
            if (pid <= 0) return -1;
            try { using (var p = System.Diagnostics.Process.GetProcessById(pid)) return Math.Max(0, (DateTime.Now - p.StartTime).TotalSeconds); }
            catch { return -1; }
        }

        /// <summary>心跳距今秒数；没有文件返回 -1（刚启动或该模块没接心跳）。</summary>
        public static double HbAgeSec(string key)
        {
            try
            {
                var fi = new System.IO.FileInfo(System.IO.Path.Combine(HB_DIR, key + ".json"));
                if (!fi.Exists) return -1;
                return Math.Max(0, (DateTime.Now - fi.LastWriteTime).TotalSeconds);
            }
            catch { return -1; }
        }

        /// <summary>心跳目录里是否已经有过任意一个心跳文件。</summary>
        public static bool HbAnyFile()
        {
            try { return System.IO.Directory.Exists(HB_DIR) && System.IO.Directory.EnumerateFiles(HB_DIR, "*.json").Any(); }
            catch { return false; }
        }

        /// <summary>心跳明细（心跳文件里的 extra 字段），排障时看一口气写没写。</summary>
        public static string HbText(ModuleItem m)
        {
            if (m == null || m.Kind == "服务") return "";
            if (!m.Running) return "";
            if (m.HbOld) return "旧版桥接，还没接入心跳（重启一次即可）";
            if (m.HbAge < 0) return "进程在跑但没有心跳（可能已卡死）";
            string s = m.HbAge < 1 ? "刚刚" : ((int)m.HbAge) + " 秒前";
            try
            {
                var txt = System.IO.File.ReadAllText(System.IO.Path.Combine(HB_DIR, m.Key + ".json"));
                var node = System.Text.Json.Nodes.JsonNode.Parse(txt) as System.Text.Json.Nodes.JsonObject;
                var bits = new List<string>();
                foreach (var k in new[] { "seq", "link_ok", "connected", "commands" })
                {
                    if (node != null && node.TryGetPropertyValue(k, out var v) && v != null)
                        bits.Add(k + "=" + v.ToJsonString().Trim('"'));
                }
                if (bits.Count > 0) s += "（" + string.Join(" · ", bits) + "）";
            }
            catch { }
            return s;
        }

        // ---------------- AI 桌宠额度 ----------------

        static PetQuota _petQuota;
        static DateTime _petQuotaMtime = DateTime.MinValue;

        /// <summary>
        /// 读 AI 桌宠桥接推给音箱的那份快照，取里面的 Codex 剩余额度。
        /// 只在文件时间戳变化时重读，刷新每帧调用也不会反复读盘；「停更」按数据自身的 observed_at 判断，不看文件时间。
        /// </summary>
        public static PetQuota ReadPetQuota()
        {
            string path = Paths.InDiy(@"pet\bridge\runtime\current.json");
            DateTime mtime = DateTime.MinValue;
            try { var fi = new System.IO.FileInfo(path); if (fi.Exists) mtime = fi.LastWriteTimeUtc; }
            catch { }
            if (_petQuota != null && mtime == _petQuotaMtime) return _petQuota;

            var q = new PetQuota();
            if (mtime != DateTime.MinValue)
            {
                // 桥接是直接覆盖写这份 json，可能正好读到写了一半的内容：
                // 解析失败就小睡重试几次，仍不行就沿用上一次的好数据，避免界面闪一下「额度 —」。
                for (int attempt = 0; attempt < 3; attempt++)
                {
                    try
                    {
                        var txt = System.IO.File.ReadAllText(path);
                        var root = System.Text.Json.Nodes.JsonNode.Parse(txt) as System.Text.Json.Nodes.JsonObject;
                        var quota = root != null && root.TryGetPropertyValue("quota", out var qn) ? qn as System.Text.Json.Nodes.JsonObject : null;
                        var codex = quota != null && quota.TryGetPropertyValue("codex", out var cn) ? cn as System.Text.Json.Nodes.JsonObject : null;
                        if (codex != null)
                        {
                            q.Present = true;
                            q.Five = JsonInt(codex, "five_hour");
                            q.Weekly = JsonInt(codex, "weekly");
                            q.Observed = JsonLong(codex, "observed_at");
                            q.Parsed = true;
                        }
                        else q.Parsed = true;   // 文件完整，只是这一帧还没带上额度
                        break;
                    }
                    catch
                    {
                        if (attempt < 2) { System.Threading.Thread.Sleep(25); continue; }
                        if (_petQuota != null && _petQuota.Parsed) { _petQuotaMtime = mtime; return _petQuota; }
                    }
                }
            }
            _petQuota = q;
            _petQuotaMtime = mtime;
            return q;
        }

        static string JsonRaw(System.Text.Json.Nodes.JsonObject o, string key)
        {
            if (o == null || !o.TryGetPropertyValue(key, out var v) || v == null) return "";
            return v.ToJsonString().Trim('"');
        }

        static int JsonInt(System.Text.Json.Nodes.JsonObject o, string key)
        {
            int n; return int.TryParse(JsonRaw(o, key), out n) ? n : -1;
        }

        static long JsonLong(System.Text.Json.Nodes.JsonObject o, string key)
        {
            long n; return long.TryParse(JsonRaw(o, key), out n) ? n : 0;
        }

        /// <summary>让下一轮刷新重新扫描（启动、停止、重启之后调用）</summary>
        public static void InvalidateModules() { ModuleCache.Clear(); }

        // ---------------- 开机自启 ----------------

        /// <summary>自启项与安装器/卸载脚本共用同一个约定：启动文件夹里的 AURA 自启.lnk。</summary>
        public static string AutoLnk
        {
            get
            {
                return System.IO.Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.Startup), "AURA 自启.lnk");
            }
        }

        /// <summary>自启项要跑的命令：和目标文件同一份，绝不写第二套。</summary>
        public static string AutoArgs
        {
            get { return "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"" + Paths.InDiy("Start-LX04All.ps1") + "\""; }
        }

        /// <summary>读自启项状态：on=指向当前目录，off=没注册，stale=指向别的目录（搬家后会静默失败）。</summary>
        public static string AutostartState(out string detail)
        {
            detail = "";
            string lnk = AutoLnk;
            try
            {
                if (!System.IO.File.Exists(lnk)) { detail = "未注册"; return "off"; }
                dynamic sh = Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell"));
                dynamic sc = sh.CreateShortcut(lnk);
                string args = (string)sc.Arguments ?? "";
                detail = args;
                string want = Paths.InDiy("Start-LX04All.ps1");
                bool ok = args.IndexOf(want, StringComparison.OrdinalIgnoreCase) >= 0;
                if (!ok)
                {
                    // 把旧路径单独拎出来，界面上一句话就能说清问题
                    var m = System.Text.RegularExpressions.Regex.Match(args, "-File\\s+\"?([^\"]+)");
                    detail = m.Success ? m.Groups[1].Value.Trim() : args;
                }
                return ok ? "on" : "stale";
            }
            catch (Exception ex) { detail = "读不出来：" + ex.Message; return "off"; }
        }

        /// <summary>写/删自启项。返回给用户看的一句话结果。</summary>
        public static string SetAutostart(bool on)
        {
            string lnk = AutoLnk;
            try
            {
                if (!on)
                {
                    if (System.IO.File.Exists(lnk)) System.IO.File.Delete(lnk);
                    return "已关闭开机自启";
                }
                var progId = Type.GetTypeFromProgID("WScript.Shell");
                if (progId == null) return "系统没有 WScript.Shell，无法注册自启";
                dynamic sh = Activator.CreateInstance(progId);
                dynamic sc = sh.CreateShortcut(lnk);
                sc.TargetPath = "powershell.exe";
                sc.Arguments = AutoArgs;
                sc.WorkingDirectory = Paths.DiyRoot;
                sc.Description = "AURA 登录自启：静默拉起全部桥接";
                sc.IconLocation = System.IO.Path.Combine(Application.ExecutablePath) + ",0";
                sc.Save();
                string detail;
                return AutostartState(out detail) == "on" ? "已开启开机自启" : "写入失败（状态仍不对）";
            }
            catch (Exception ex) { return "操作失败：" + ex.Message; }
        }

        static List<ModuleItem> ScanModules()
        {
            var defs = new List<ModuleItem>
            {
                new ModuleItem{ Key="deck", Name="快捷控台桥接", Kind="常驻", Pattern=@"deck\bridge.py", Starter=Paths.InDiy("Start-LX04Deck.ps1") },
                new ModuleItem{ Key="board", Name="天气日程桥接", Kind="常驻", Pattern=@"board\bridge.py", Starter=Paths.InDiy("Start-LX04Board.ps1") },
                new ModuleItem{ Key="monitor", Name="硬件监控桥接", Kind="常驻", Pattern=@"monitor\bridge.py", Starter=Paths.InDiy("Start-LX04Monitor.ps1") },
                new ModuleItem{ Key="pet", Name="Codex 宠物桥接", Kind="常驻", Pattern=@"pet\bridge\bridge.py", Starter=Paths.InDiy("Start-LX04CodexPet.ps1") },
                new ModuleItem{ Key="droid", Name="Freesol 仪表盘服务", Kind="服务", Pattern="DroidDeck.exe", Starter="exe" },
                new ModuleItem{ Key="music", Name="音乐副屏桥接", Kind="按需", Pattern=@"music\bridge.py", Starter=Paths.InDiy("Start-LX04Music.ps1") },
                new ModuleItem{ Key="voice", Name="语音控制桥接", Kind="按需", Pattern=@"voice\bridge.py", Starter=Paths.InDiy("Start-LX04Voice.ps1") },
            };

            // 只枚举可能相关的进程，命令行直接从 PEB 读，比 WMI 扫全表快两个数量级
            bool pebWorked = false;
            try
            {
                var targets = new List<Process>();
                foreach (var name in new[] { "python", "pythonw", "DroidDeck" })
                {
                    try { targets.AddRange(Process.GetProcessesByName(name)); } catch { }
                }

                // PEB 读取是纯内存操作，并行开几条线程能再压一半
                var found = new System.Collections.Concurrent.ConcurrentBag<(string cmd, int pid)>();
                try
                {
                    System.Threading.Tasks.Parallel.ForEach(targets, p =>
                    {
                        try
                        {
                            var cmd = FastScan.CommandLine(p.Id);
                            if (cmd != null) found.Add((cmd, p.Id));
                        }
                        catch { }
                    });
                }
                catch
                {
                    foreach (var p in targets)
                    {
                        try { var cmd = FastScan.CommandLine(p.Id); if (cmd != null) found.Add((cmd, p.Id)); } catch { }
                    }
                }

                foreach (var item in found)
                {
                    pebWorked = true;
                    if (item.cmd.Contains("LX04Center")) continue;
                    foreach (var d in defs)
                    {
                        if (d.Running) continue;
                        if (item.cmd.IndexOf(d.Pattern, StringComparison.OrdinalIgnoreCase) >= 0) { d.Running = true; d.Pid = item.pid; }
                    }
                }
                foreach (var p in targets) { try { p.Dispose(); } catch { } }
            }
            catch { }

            if (!pebWorked)
            {
                // 读不到 PEB（例如进程权限受限）才退回 WMI，并只查相关进程名
                try
                {
                    using (var searcher = new ManagementObjectSearcher(
                        "SELECT ProcessId,CommandLine FROM Win32_Process WHERE Name LIKE 'python%' OR Name = 'DroidDeck.exe'"))
                    foreach (ManagementObject mo in searcher.Get())
                    {
                        string cmd = mo["CommandLine"] as string;
                        if (string.IsNullOrEmpty(cmd) || cmd.Contains("__agent_infra") || cmd.Contains("LX04Center")) continue;
                        int pid = Convert.ToInt32(mo["ProcessId"]);
                        foreach (var d in defs)
                        {
                            if (d.Running) continue;
                            if (cmd.IndexOf(d.Pattern, StringComparison.OrdinalIgnoreCase) >= 0) { d.Running = true; d.Pid = pid; }
                        }
                    }
                }
                catch { }
            }

            bool paused = System.IO.File.Exists(PAUSE_FILE);
            bool hbSeen = HbAnyFile();     // 这套安装里有没有任何一个桥接在写心跳
            foreach (var d in defs)
            {
                // 进程在 ≠ 活着：桥接主循环每轮 beat() 写一次心跳，超过 15 秒没动静就是卡住了
                d.HbAge = d.Kind == "服务" ? -1 : HbAgeSec(d.Key);
                d.HbOld = false;
                if (!d.Running) d.State = "已停止";
                else if (d.Kind == "服务") d.State = "运行中";      // DroidDeck 是别人的进程，没有心跳
                else if (d.HbAge < 0)
                {
                    // 没有心跳文件：刚拉起来算「启动中」；跑过头还没心跳，要么是旧版桥接、要么真卡死了
                    double life = ProcAgeSec(d.Pid);
                    if (life >= 0 && life <= HB_START_GRACE_SEC) d.State = "启动中";
                    else if (!hbSeen) { d.State = "运行中"; d.HbOld = true; }   // 一个心跳都没有 → 旧版桥接，别误报
                    else d.State = "无响应";
                }
                else if (d.HbAge <= HB_FRESH_SEC) d.State = "运行中";
                else d.State = "无响应";
            }
            return defs;
        }

        public static List<string> StartAll()
        {
            var log = new List<string>();
            log.AddRange(EnsureSshForward());
            foreach (var m in Modules())
            {
                if (m.Running) { log.Add("· " + m.Name + " 已在运行"); continue; }
                Launch(m);
                log.Add("▶ " + m.Name);
                System.Threading.Thread.Sleep(m.Key == "music" ? 6000 : 1200);
            }
            log.Add("✔ 全部组件已拉起（按需组件也一并打开）");
            return log;
        }

        public static List<string> StopAll()
        {
            var log = new List<string>();
            foreach (var pat in new[] { @"deck\bridge.py", @"board\bridge.py", @"monitor\bridge.py", @"pet\bridge\bridge.py", @"music\bridge.py", @"voice\bridge.py" })
                KillByPattern(pat);
            foreach (var p in Process.GetProcessesByName("DroidDeck")) { try { p.Kill(); } catch { } }
            log.Add("已停止全部后台组件（纯手动模式，不会自动拉起）");
            return log;
        }

        public static void Launch(ModuleItem m)
        {
            if (m.Starter == "exe") Process.Start(new ProcessStartInfo(DD_EXE, "--no-browser") { WorkingDirectory = DD_DIR });
            else Process.Start(new ProcessStartInfo("powershell.exe", $"-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"{m.Starter}\"") { CreateNoWindow = true, UseShellExecute = false, WorkingDirectory = DIY_DIR });
            InvalidateModules(); // 刚拉起，下一轮必须重新扫
        }

        public static void KillByPattern(string pattern)
        {
            try
            {
                // 和扫描一致：只枚举候选进程，命令行从 PEB 读
                var targets = new List<Process>();
                foreach (var name in new[] { "python", "pythonw" })
                {
                    try { targets.AddRange(Process.GetProcessesByName(name)); } catch { }
                }
                bool matchedAny = false;
                foreach (var p in targets)
                {
                    string cmd;
                    int pid;
                    try { cmd = FastScan.CommandLine(p.Id); pid = p.Id; }
                    catch { continue; }
                    if (cmd == null) continue;
                    matchedAny = true;
                    if (cmd.IndexOf(pattern, StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        try { Process.GetProcessById(pid).Kill(); } catch { }
                    }
                }
                foreach (var p in targets) { try { p.Dispose(); } catch { } }

                if (matchedAny) return;
                using (var searcher = new ManagementObjectSearcher(
                    "SELECT ProcessId,CommandLine FROM Win32_Process WHERE Name LIKE 'python%'"))
                foreach (ManagementObject mo in searcher.Get())
                {
                    string cmd = mo["CommandLine"] as string;
                    if (string.IsNullOrEmpty(cmd) || cmd.Contains("__agent_infra")) continue;
                    if (cmd.IndexOf(pattern, StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        try { Process.GetProcessById(Convert.ToInt32(mo["ProcessId"])).Kill(); } catch { }
                    }
                }
            }
            catch { }
            finally { InvalidateModules(); }
        }

        public static List<string> Shutdown()
        {
            var log = new List<string>();
            foreach (var pat in new[] { @"deck\bridge.py", @"board\bridge.py", @"monitor\bridge.py", @"pet\bridge\bridge.py", @"music\bridge.py", @"voice\bridge.py" })
                KillByPattern(pat);
            foreach (var p in Process.GetProcessesByName("DroidDeck")) { try { p.Kill(); } catch { } }
            log.Add("① 已停止全部桥接与 DroidDeck");

            Adb($"reverse --remove tcp:{DD_PORT}");
            Adb($"reverse --remove tcp:{DD_DISC}");
            Adb($"forward --remove tcp:{SSH_PORT}");
            System.Threading.Thread.Sleep(500);
            string rev = ReverseList();
            string fwd = Run(ADB, $"-P {ADB_PORT} {SArgs} forward --list").output.Replace("\r", "").Trim();
            log.Add("② 隧道已清空：reverse " + (rev.Length == 0 ? "无" : rev.Replace("\n", " ; ")) + " / forward " + (fwd.Length == 0 ? "无" : fwd));

            Run(ADB, $"-P {ADB_PORT} kill-server", 8000);
            System.Threading.Thread.Sleep(600);
            log.Add("③ adb 服务已关闭（15037 端口释放）");
            log.Add("✔ 收尾完成，可以安全关机。下次点「启动全部」即可恢复");
            return log;
        }

        public static List<string> RestartModule(ModuleItem m)
        {
            var log = new List<string>();
            KillByPattern(m.Pattern);
            System.Threading.Thread.Sleep(900);
            if (m.Key == "music") log.AddRange(EnsureSshForward());
            Launch(m);
            log.Add("已重启：" + m.Name);
            return log;
        }

        // ---------------- 语音控制（大肥鱼） ----------------
        public class VoiceState
        {
            public bool Connected;
            public bool Gate;
            public int Pid;
            public int Commands;
            public int Pet;
            public bool Notify = true;
            public string Trigger = "大肥鱼";
        }

        public static VoiceState VoiceStatus() { return VoiceStatus(null); }

        public static VoiceState VoiceStatus(List<ModuleItem> mods)
        {
            var st = new VoiceState();
            try
            {
                if (System.IO.File.Exists(VOICE_CONN))
                {
                    var t = System.IO.File.ReadAllText(VOICE_CONN);
                    st.Connected = System.Text.RegularExpressions.Regex.IsMatch(t, "\"connected\"\\s*:\\s*true");
                    st.Gate = System.Text.RegularExpressions.Regex.IsMatch(t, "\"audio_gate_ready\"\\s*:\\s*true");
                    st.Pid = ReadInt(t, "pid");
                    st.Commands = ReadInt(t, "command_count");
                    var m = System.Text.RegularExpressions.Regex.Match(t, "\"trigger\"\\s*:\\s*\"([^\"]*)\"");
                    if (m.Success && m.Groups[1].Value.Length > 0) st.Trigger = m.Groups[1].Value;
                }
                if (System.IO.File.Exists(VOICE_CFG))
                {
                    var c = System.IO.File.ReadAllText(VOICE_CFG);
                    st.Notify = !System.Text.RegularExpressions.Regex.IsMatch(c, "\"completion_notifications\"\\s*:\\s*false");
                }
            }
            catch { }
            foreach (var m in (mods ?? Modules())) if (m.Key == "pet" && m.Running) st.Pet = m.Pid;
            return st;
        }

        /// <summary>一次性抓齐所有状态，供后台线程调用，UI 线程零阻塞。</summary>
        public class Snapshot
        {
            public bool Dev, Rev, Ssh, DdRun, DdListen;
            public int Conn, DdPid;
            public string RevText = "";
            public List<ModuleItem> Modules = new List<ModuleItem>();
            public List<TodoItem> Todos = new List<TodoItem>();
            public VoiceState Voice;
        }

        public static Snapshot Capture()
        {
            var s = new Snapshot();
            // 各项互不依赖，并行取；最慢的一项决定整轮耗时
            var tasks = new[]
            {
                Task.Run(() => { s.Dev = DeviceOnline(); }),
                Task.Run(() => { s.RevText = ReverseList(); s.Rev = s.RevText.Contains("tcp:" + DD_PORT); }),
                Task.Run(() => { s.Conn = EstablishedTo(DD_PORT); }),
                Task.Run(() => { s.Ssh = HasSshForward; }),
                Task.Run(() =>
                {
                    var procs = Process.GetProcessesByName("DroidDeck");
                    s.DdRun = procs.Length > 0;
                    if (s.DdRun) { try { s.DdPid = procs[0].Id; } catch { } }
                    s.DdListen = PortListening(DD_PORT);
                }),
                Task.Run(() => { s.Modules = Modules(); }),
                Task.Run(() => { s.Todos = LoadTodos(); })
            };
            try { Task.WaitAll(tasks, 3000); } catch { }
            s.Voice = VoiceStatus(s.Modules);
            return s;
        }

        private static int ReadInt(string text, string key)
        {
            var m = System.Text.RegularExpressions.Regex.Match(text, "\"" + key + "\"\\s*:\\s*(\\d+)");
            return m.Success ? int.Parse(m.Groups[1].Value) : 0;
        }

        public static bool SetVoiceNotify(bool on)
        {
            try
            {
                System.IO.Directory.CreateDirectory(VOICE_DIR);
                string text = System.IO.File.Exists(VOICE_CFG) ? System.IO.File.ReadAllText(VOICE_CFG) : "{}";
                var node = System.Text.Json.Nodes.JsonNode.Parse(text) as System.Text.Json.Nodes.JsonObject
                           ?? new System.Text.Json.Nodes.JsonObject();
                node["completion_notifications"] = on;
                System.IO.File.WriteAllText(VOICE_CFG,
                    node.ToJsonString(new System.Text.Json.JsonSerializerOptions { WriteIndented = true }));
                return true;
            }
            catch { return false; }
        }

        public static List<string> StartVoice()
        {
            var log = new List<string>();
            var st = VoiceStatus();
            if (st.Connected)
            {
                log.Add("语音桥已在运行（PID " + st.Pid + "）");
                return log;
            }
            if (!System.IO.File.Exists(VOICE_START)) { log.Add("✘ 缺少启动脚本：" + VOICE_START); return log; }
            Process.Start(new ProcessStartInfo("powershell.exe",
                "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"" + VOICE_START + "\"")
            { CreateNoWindow = true, UseShellExecute = false, WorkingDirectory = DIY_DIR });
            for (int i = 0; i < 45; i++)
            {
                System.Threading.Thread.Sleep(1000);
                var s2 = VoiceStatus();
                if (s2.Connected)
                {
                    log.Add("✔ 语音桥已连接（PID " + s2.Pid + "，播报门 " + (s2.Gate ? "就绪" : "未就绪") + "）");
                    return log;
                }
            }
            log.Add("✘ 45 秒内未连上：检查音箱是否在线、SSH 隧道 2222 是否在");
            return log;
        }

        public static List<string> StopVoice()
        {
            var log = new List<string>();
            KillByPattern(@"voice\bridge.py");
            System.Threading.Thread.Sleep(700);
            log.Add(VoiceStatus().Connected ? "✘ 语音桥仍在运行" : "已停止语音桥（宠物桥保持不动）");
            return log;
        }

        // ---------------- 日程 / 待办（与天气立牌 todos.json 同一份数据） ----------------
        public class TodoItem
        {
            public string Id = "", Text = "", Tag = "待办";
            public bool Done;
            public string Display => Done ? "【已完成】" + Text : Text;
        }

        public static List<TodoItem> LoadTodos()
        {
            var list = new List<TodoItem>();
            try
            {
                if (!System.IO.File.Exists(TODOS_PATH)) return list;
                var txt = System.IO.File.ReadAllText(TODOS_PATH);
                if (string.IsNullOrWhiteSpace(txt)) return list;
                var arr = System.Text.Json.Nodes.JsonNode.Parse(txt) as System.Text.Json.Nodes.JsonArray;
                if (arr == null) return list;
                foreach (var node in arr)
                {
                    if (!(node is System.Text.Json.Nodes.JsonObject o)) continue;
                    list.Add(new TodoItem
                    {
                        Id = (o["id"]?.ToString() ?? "").Trim(),
                        Text = (o["text"]?.ToString() ?? "").Trim(),
                        Tag = (o["tag"]?.ToString() ?? "待办").Trim(),
                        Done = string.Equals(o["done"]?.ToString(), "true", StringComparison.OrdinalIgnoreCase)
                    });
                }
            }
            catch { }
            return list;
        }

        private static string WriteTodos(List<TodoItem> items)
        {
            try
            {
                var arr = new System.Text.Json.Nodes.JsonArray();
                foreach (var t in items)
                    arr.Add(new System.Text.Json.Nodes.JsonObject
                    {
                        ["id"] = t.Id,
                        ["text"] = t.Text,
                        ["done"] = t.Done,
                        ["tag"] = t.Tag
                    });
                var opt = new System.Text.Json.JsonSerializerOptions
                {
                    WriteIndented = true,
                    Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping
                };
                var tmp = TODOS_PATH + ".tmp";
                System.IO.Directory.CreateDirectory(System.IO.Path.GetDirectoryName(TODOS_PATH));
                System.IO.File.WriteAllText(tmp, arr.ToJsonString(opt), new System.Text.UTF8Encoding(false));
                System.IO.File.Move(tmp, TODOS_PATH, true);
                return null;
            }
            catch (Exception ex) { return ex.Message; }
        }

        private static string NewTodoId()
        {
            var rnd = new Random();
            return "t" + DateTime.Now.ToString("yyyyMMddHHmmss") + rnd.Next(10, 99);
        }

        public static string AddTodo(string text, string tag)
        {
            text = (text ?? "").Trim();
            tag = (tag ?? "").Trim();
            if (text.Length == 0) return "内容不能为空";
            if (text.Length > 40) return "内容 " + text.Length + " 字，超过 40 字上限";
            if (tag.Length > 8) return "分类 " + tag.Length + " 字，超过 8 字上限";
            if (tag.Length == 0) tag = "待办";
            var items = LoadTodos();
            items.Add(new TodoItem { Id = NewTodoId(), Text = text, Tag = tag, Done = false });
            return WriteTodos(items);
        }

        public static string UpdateTodo(string id, string text, string tag) { return UpdateTodo(id, -1, text, tag); }

        public static string UpdateTodo(string id, int index, string text, string tag)
        {
            text = (text ?? "").Trim();
            tag = (tag ?? "").Trim();
            if (text.Length == 0) return "内容不能为空";
            if (text.Length > 40) return "内容 " + text.Length + " 字，超过 40 字上限";
            if (tag.Length > 8) return "分类 " + tag.Length + " 字，超过 8 字上限";
            if (tag.Length == 0) tag = "待办";
            var items = LoadTodos();
            int i = FindTarget(items, id, index);
            if (i < 0) return "这条日程已经不存在了";
            items[i].Text = text; items[i].Tag = tag;
            return WriteTodos(items);
        }

        public static string DeleteTodo(string id) { return DeleteTodo(id, -1); }

        public static string DeleteTodo(string id, int index)
        {
            var items = LoadTodos();
            int i = FindTarget(items, id, index);
            if (i < 0) return "这条日程已经不存在了";
            items.RemoveAt(i);
            return WriteTodos(items);
        }

        public static string ToggleTodo(string id, bool done) { return ToggleTodo(id, -1, done); }

        public static string ToggleTodo(string id, int index, bool done)
        {
            var items = LoadTodos();
            int i = FindTarget(items, id, index);
            if (i < 0) return "这条日程已经不存在了";
            items[i].Done = done;
            return WriteTodos(items);
        }

        /// <summary>优先按位置定位（老数据可能存在重复 id），位置对不上再退回 id 匹配。</summary>
        private static int FindTarget(List<TodoItem> items, string id, int index)
        {
            if (index >= 0 && index < items.Count && items[index].Id == id) return index;
            return items.FindIndex(x => x.Id == id);
        }

        public static string ClearDoneTodos()
        {
            var items = LoadTodos();
            items.RemoveAll(x => x.Done);
            return WriteTodos(items);
        }

        // ---------------- 版本 / 更新 ----------------

        /// <summary>版本号唯一来源是仓库根的 VERSION（编译时注入程序集），这里只读程序集。</summary>
        public static string AppVersion
        {
            get
            {
                try
                {
                    var v = typeof(Core).Assembly.GetName().Version;
                    return v == null ? "0.0.0" : $"{v.Major}.{v.Minor}.{v.Build}";
                }
                catch { return "0.0.0"; }
            }
        }

        const string REPO_API = "https://api.github.com/repos/Freesol916/lx04-aura/releases/latest";
        public const string RELEASES_PAGE = "https://github.com/Freesol916/lx04-aura/releases/latest";

        /// <summary>检查更新的结构化结果：界面要拿字段改按钮，命令行只要人话。</summary>
        public class UpdateResult
        {
            public string Current = "";
            public string Tag = "";
            public string Name = "";
            public string Url = RELEASES_PAGE;
            public bool HasNew;
            public bool Ignored;     // 这个版本被用户点过「忽略」
            public string Error;
            public bool Ok => Error == null;
        }

        /// <summary>被忽略的版本号（存在 config.json 的 ignoredUpdate 里，重启也记得）。</summary>
        public static string IgnoredVersion => (Paths.CfgGet("ignoredUpdate") ?? "").Trim();

        public static void IgnoreVersion(string tag)
        {
            Paths.CfgSet("ignoredUpdate", (tag ?? "").Trim().TrimStart('v', 'V'));
        }

        /// <summary>拉 GitHub 最新 Release 比对版本号；网络不通就说清楚，不假装成功。</summary>
        public static UpdateResult FetchUpdate()
        {
            var r = new UpdateResult { Current = AppVersion };
            try
            {
                using (var http = new System.Net.Http.HttpClient { Timeout = TimeSpan.FromSeconds(8) })
                {
                    http.DefaultRequestHeaders.UserAgent.ParseAdd("LX04Center/" + AppVersion);
                    http.DefaultRequestHeaders.Accept.ParseAdd("application/vnd.github+json");
                    var text = http.GetStringAsync(REPO_API).GetAwaiter().GetResult();
                    var node = System.Text.Json.Nodes.JsonNode.Parse(text) as System.Text.Json.Nodes.JsonObject;
                    r.Tag = node?["tag_name"]?.GetValue<string>() ?? "";
                    r.Url = node?["html_url"]?.GetValue<string>() ?? RELEASES_PAGE;
                    r.Name = (node?["name"]?.GetValue<string>() ?? r.Tag).Trim();
                    if (string.IsNullOrWhiteSpace(r.Tag)) { r.Error = "返回里没有 tag_name"; return r; }
                    r.HasNew = CompareVersion(r.Tag, AppVersion) > 0;
                    r.Ignored = r.HasNew && string.Equals(r.Tag.TrimStart('v', 'V'), IgnoredVersion, StringComparison.OrdinalIgnoreCase);
                }
            }
            catch (Exception ex) { r.Error = ex.Message; }
            return r;
        }

        /// <summary>命令行 / 日志用的人话版。</summary>
        public static List<string> CheckUpdate()
        {
            return CheckUpdateText(FetchUpdate());
        }

        /// <summary>把结构化结果翻成人话；界面与命令行共用，避免两套说法。</summary>
        public static List<string> CheckUpdateText(UpdateResult r)
        {
            var log = new List<string> { "当前版本：v" + r.Current };
            if (!r.Ok)
            {
                log.Add("✘ 检查更新失败：" + r.Error);
                log.Add("  网络或代理问题，也可以直接打开 " + RELEASES_PAGE);
                return log;
            }
            log.Add("远端最新：" + r.Name + "（" + r.Tag + "）");
            if (r.HasNew && r.Ignored)
            {
                log.Add("· 这个版本你选过「忽略」，不再提示；想恢复在关于页点「取消忽略」");
            }
            else if (r.HasNew)
            {
                log.Add("✔ 有新版本可用 → 点「下载部署包」打开 " + r.Url);
                log.Add("  升级方式：下载 zip 解压覆盖到项目目录，或直接跑新包里的 AURA-Install.cmd");
            }
            else
            {
                log.Add("✔ 已是最新，不用折腾");
            }
            return log;
        }

        /// <summary>比较 "v3.5.0" 与 "3.4" 这种版本串，远端更大返回正数。</summary>
        static int CompareVersion(string a, string b)
        {
            int[] Parse(string s)
            {
                s = (s ?? "").Trim().TrimStart('v', 'V');
                var parts = s.Split('-', '+')[0].Split('.');
                var nums = new int[3];
                for (int i = 0; i < 3 && i < parts.Length; i++) int.TryParse(parts[i], out nums[i]);
                return nums;
            }
            var x = Parse(a); var y = Parse(b);
            for (int i = 0; i < 3; i++) if (x[i] != y[i]) return x[i].CompareTo(y[i]);
            return 0;
        }

        /// <summary>「忽略此版本」的离线自检：不联网，只验配置读写与文案分支（--update-selftest 用）。</summary>
        public static List<string> UpdateSelftest()
        {
            var log = new List<string>();
            string before = IgnoredVersion;
            try
            {
                IgnoreVersion("v9.9.9");
                bool wrote = IgnoredVersion == "9.9.9";
                log.Add((wrote ? "✔" : "✘") + " 写入并读回 ignoredUpdate = " + IgnoredVersion);

                var newer = new UpdateResult { Current = AppVersion, Tag = "v9.9.9", Name = "fake", HasNew = true, Ignored = true };
                var t1 = CheckUpdateText(newer);
                bool t1ok = t1.Exists(x => x.Contains("忽略"));
                log.Add((t1ok ? "✔" : "✘") + " 忽略状态下文案：" + (t1.Count > 2 ? t1[2] : ""));

                newer.Ignored = false;
                var t2 = CheckUpdateText(newer);
                bool t2ok = t2.Exists(x => x.Contains("有新版本可用"));
                log.Add((t2ok ? "✔" : "✘") + " 未忽略文案：" + (t2.Count > 2 ? t2[2] : ""));

                IgnoreVersion("");
                bool cleared = IgnoredVersion == "";
                log.Add((cleared ? "✔" : "✘") + " 取消忽略后 ignoredUpdate = 「" + IgnoredVersion + "」");
                log.Add(wrote && t1ok && t2ok && cleared ? "PASS" : "FAIL");
            }
            catch (Exception ex)
            {
                log.Add("EX " + ex.Message);
                log.Add("FAIL");
            }
            finally
            {
                try { IgnoreVersion(before); } catch { }   // 测试前是什么就还原成什么
            }
            return log;
        }

        // ---------------- 自检（命令行与界面共用同一份口径） ----------------

        /// <summary>路径解析结果：界面自检卡与 --paths 走同一份，避免两边说法不一致。</summary>
        public static List<string> PathsReport()
        {
            var lines = new List<string>();
            try
            {
                lines.Add("ready=" + Paths.DiyReady);
                lines.Add("diyRoot=" + Paths.DiyRoot);
                lines.Add("projectDir=" + Paths.ProjectDir);
                lines.Add("adb=" + Paths.Adb);
                lines.Add("droidDeck=" + Paths.DroidDeckDir);
                lines.Add("supervisor=" + Paths.SupDir);
                lines.Add("serial=" + Paths.Serial);
                lines.Add("config=" + Paths.ConfigFile);
                lines.Add("--- 说明 ---");
                lines.AddRange(Paths.Notes);
            }
            catch (Exception ex) { lines.Add("EX " + ex); }
            return lines;
        }

        /// <summary>链路探测：socket 直读与命令行口径一致。</summary>
        public static List<string> NetCheckReport()
        {
            var o = new List<string>();
            try
            {
                o.Add("deviceOnline  = " + DeviceOnline());
                o.Add("reverseList   = " + ReverseList().Replace("\n", " | "));
                o.Add("hasReverse18191 = " + HasReverse);
                o.Add("hasSshForward = " + HasSshForward);
                o.Add("listen18191   = " + PortListening(DD_PORT));
                o.Add("established   = " + EstablishedTo(DD_PORT));
            }
            catch (Exception ex) { o.Add("EX " + ex.Message); }
            return o;
        }

        // ---------------- 诊断包 ----------------

        /// <summary>把日志、路径解析、链路探测、环境信息打成一个 zip，出问题直接发这个文件。</summary>
        public static List<string> Diagnose()
        {
            var log = new List<string>();
            string stamp = DateTime.Now.ToString("yyyyMMdd-HHmmss");
            string outDir = Paths.ProjectDir;
            string zip = Path.Combine(outDir, "LX04-diagnose-" + stamp + ".zip");
            string tmp = Path.Combine(Path.GetTempPath(), "LX04-diagnose-" + stamp);
            try
            {
                Directory.CreateDirectory(tmp);

                // 1) 日志
                try
                {
                    var logDir = Program.LogDir;
                    if (Directory.Exists(logDir))
                    {
                        int n = 0;
                        foreach (var f in Directory.GetFiles(logDir, "*.log").OrderByDescending(f => f).Take(5))
                        { File.Copy(f, Path.Combine(tmp, Path.GetFileName(f)), true); n++; }
                        log.Add("日志：" + n + " 个文件");
                    }
                    else log.Add("日志：目录还不存在（本次运行尚未写盘）");
                }
                catch (Exception ex) { log.Add("日志收集失败：" + ex.Message); }

                // 2) 路径解析
                File.WriteAllLines(Path.Combine(tmp, "paths.txt"), new[]
                {
                    "version=" + AppVersion,
                    "ready=" + Paths.DiyReady,
                    "diyRoot=" + Paths.DiyRoot,
                    "projectDir=" + Paths.ProjectDir,
                    "adb=" + Paths.Adb,
                    "droidDeck=" + Paths.DroidDeckDir,
                    "supervisor=" + Paths.SupDir,
                    "serial=" + Paths.Serial,
                    "config=" + Paths.ConfigFile,
                    "exe=" + Application.ExecutablePath,
                    "--- 说明 ---"
                }.Concat(Paths.Notes), new System.Text.UTF8Encoding(false));
                log.Add("路径解析：paths.txt");

                // 3) 链路探测（含 adb 命令行原始输出，便于和界面结果对照）
                var net = new List<string>();
                // 自启项：排障时不用再问「你到底开没开自启」
                string autoDetail;
                string autoState = AutostartState(out autoDetail);
                net.Add("autostart=" + autoState + "  " + autoDetail);
                net.Add("autostart_lnk=" + AutoLnk);
                // 桌宠额度：排障时能确认是没数据、停更，还是读到了旧值
                var pq = ReadPetQuota();
                net.Add("pet_quota=" + (!pq.Present ? "no-file" : !pq.HasValue ? "no-value"
                    : pq.Text + "  age=" + ((int)pq.AgeNow()) + "s" + (pq.Stale ? "  STALE" : ""))
                    + "  file=" + Paths.InDiy(@"pet\bridge\runtime\current.json"));
                net.Add("");
                net.Add("deviceOnline=" + DeviceOnline());
                net.Add("reverseList=" + ReverseList().Replace("\n", " | "));
                net.Add("hasReverse=" + HasReverse);
                net.Add("hasSshForward=" + HasSshForward);
                net.Add("listen" + DD_PORT + "=" + PortListening(DD_PORT));
                net.Add("established" + DD_PORT + "=" + EstablishedTo(DD_PORT));
                net.Add("");
                net.Add("--- adb reverse --list ---");
                net.Add(Adb("reverse --list").Trim());
                net.Add("--- adb forward --list ---");
                net.Add(Adb("forward --list").Trim());
                File.WriteAllLines(Path.Combine(tmp, "netcheck.txt"), net, new System.Text.UTF8Encoding(false));
                log.Add("链路探测：netcheck.txt");

                // 4) 环境
                var env = new List<string>
                {
                    "version=" + AppVersion,
                    "os=" + Environment.OSVersion,
                    "clr=" + Environment.Version,
                    "64bit=" + Environment.Is64BitProcess,
                    "dpi=" + (Application.ExecutablePath.Length > 0 ? "见界面" : "-"),
                    "configExists=" + File.Exists(Paths.ConfigFile)
                };
                try
                {
                    var rt = Run("dotnet", "--list-runtimes", 6000);
                    env.Add("--- dotnet --list-runtimes ---");
                    env.Add(rt.output.Trim());
                }
                catch { }
                File.WriteAllLines(Path.Combine(tmp, "env.txt"), env, new System.Text.UTF8Encoding(false));
                log.Add("环境：env.txt");

                // 5) 配置副本（含路径与序列号，不含任何密钥）
                try
                {
                    if (File.Exists(Paths.ConfigFile))
                        File.Copy(Paths.ConfigFile, Path.Combine(tmp, "config.json"), true);
                }
                catch { }

                if (File.Exists(zip)) File.Delete(zip);
                System.IO.Compression.ZipFile.CreateFromDirectory(tmp, zip);
                log.Add("✔ 已生成：" + zip);
                log.Add("  直接把这个 zip 发出去，里面没有密钥，只有路径与状态。");
            }
            catch (Exception ex)
            {
                log.Add("✘ 导出失败：" + ex.Message);
            }
            finally
            {
                try { Directory.Delete(tmp, true); } catch { }
            }
            return log;
        }
    }
}
