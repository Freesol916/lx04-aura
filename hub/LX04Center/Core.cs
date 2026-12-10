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
    }

    internal static class Core
    {
        public const string ADB = @"C:\Users\Gear Sun\DoubaoWork\chats\2026-12-08\new-chat-1\DroidDeck\tools\scrcpy\adb.exe";
        public const string SERIAL = "21065/A9SE60805";
        public const int ADB_PORT = 15037;
        public const int DD_PORT = 18191;
        public const int DD_DISC = 18192;
        public const int SSH_PORT = 2222;
        public const string SSH_KEY = @"C:\Users\Gear Sun\.ssh\id_ed25519_lx04";
        public const string DD_DIR = @"C:\Users\Gear Sun\DoubaoWork\chats\2026-12-08\new-chat-1\DroidDeck";
        public const string DD_EXE = DD_DIR + @"\DroidDeck.exe";
        public const string SUP_DIR = @"C:\lx04\supervisor";
        public const string DIY_DIR = @"C:\lx04\diy";
        public const string PAUSE_FILE = SUP_DIR + @"\paused.on";
        public const string VOICE_DIR = DIY_DIR + @"\voice";
        public static string VOICE_CONN = VOICE_DIR + @"\runtime\connection.json";
        public static string VOICE_CFG = VOICE_DIR + @"\config.json";
        public static string VOICE_START = DIY_DIR + @"\Start-LX04Voice.ps1";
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

        public static string Adb(string args) => Run(ADB, $"-P {ADB_PORT} -s {SERIAL} {args}").output;

        public static bool DeviceOnline()
        {
            foreach (var line in Run(ADB, $"-P {ADB_PORT} devices").output.Split('\n'))
                if (line.Contains(SERIAL) && line.Contains("device") && !line.Contains("offline")) return true;
            return false;
        }

        public static string ReverseList() => Adb("reverse --list").Replace("\r", "").Trim();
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
        public static bool HasSshForward => Run(ADB, $"-P {ADB_PORT} -s {SERIAL} forward --list").output.Contains("tcp:" + SSH_PORT);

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

        public static void OpenSsh()
        {
            Run(ADB, $"-P {ADB_PORT} -s {SERIAL} forward tcp:{SSH_PORT} tcp:2222", 8000);
            Process.Start(new ProcessStartInfo("cmd.exe",
                $"/c start \"LX04 SSH\" ssh -i \"{SSH_KEY}\" -p {SSH_PORT} -o StrictHostKeyChecking=no -o UserKnownHostsFile=NUL root@127.0.0.1")
            { UseShellExecute = true });
        }

        public static void OpenDeckOnDevice()
        {
            Run(ADB, $"-P {ADB_PORT} -s {SERIAL} shell am start -n io.lx04.streamdeck/.MainActivity --es page dock", 12000);
        }

        public static List<ModuleItem> Modules()
        {
            var defs = new List<ModuleItem>
            {
                new ModuleItem{ Key="deck", Name="快捷控台桥接", Kind="常驻", Pattern=@"deck\bridge.py", Starter=@"C:\lx04\diy\Start-LX04Deck.ps1" },
                new ModuleItem{ Key="board", Name="天气日程桥接", Kind="常驻", Pattern=@"board\bridge.py", Starter=@"C:\lx04\diy\Start-LX04Board.ps1" },
                new ModuleItem{ Key="monitor", Name="硬件监控桥接", Kind="常驻", Pattern=@"monitor\bridge.py", Starter=@"C:\lx04\diy\Start-LX04Monitor.ps1" },
                new ModuleItem{ Key="pet", Name="Codex 宠物桥接", Kind="常驻", Pattern=@"pet\bridge\bridge.py", Starter=@"C:\lx04\diy\Start-LX04CodexPet.ps1" },
                new ModuleItem{ Key="droid", Name="Freesol 仪表盘服务", Kind="服务", Pattern="DroidDeck.exe", Starter="exe" },
                new ModuleItem{ Key="music", Name="音乐副屏桥接", Kind="按需", Pattern=@"music\bridge.py", Starter=@"C:\lx04\diy\Start-LX04Music.ps1" },
                new ModuleItem{ Key="voice", Name="语音控制桥接", Kind="按需", Pattern=@"voice\bridge.py", Starter=@"C:\lx04\diy\Start-LX04Voice.ps1" },
            };

            try
            {
                using (var searcher = new ManagementObjectSearcher("SELECT ProcessId,CommandLine FROM Win32_Process"))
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

            bool paused = System.IO.File.Exists(PAUSE_FILE);
            foreach (var d in defs)
                d.State = d.Running ? "运行中" : "已停止";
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
        }

        public static void KillByPattern(string pattern)
        {
            try
            {
                using (var searcher = new ManagementObjectSearcher("SELECT ProcessId,CommandLine FROM Win32_Process"))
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
            string fwd = Run(ADB, $"-P {ADB_PORT} -s {SERIAL} forward --list").output.Replace("\r", "").Trim();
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
            s.Dev = DeviceOnline();
            s.RevText = ReverseList();
            s.Rev = s.RevText.Contains("tcp:" + DD_PORT);
            s.Conn = EstablishedTo(DD_PORT);
            var procs = Process.GetProcessesByName("DroidDeck");
            s.DdRun = procs.Length > 0;
            if (s.DdRun) { try { s.DdPid = procs[0].Id; } catch { } }
            s.DdListen = PortListening(DD_PORT);
            try { s.Ssh = Run(ADB, $"-P {ADB_PORT} -s {SERIAL} forward --list").output.Contains(":" + SSH_PORT); } catch { }
            s.Modules = Modules();
            s.Voice = VoiceStatus(s.Modules);
            s.Todos = LoadTodos();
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
    }
}
