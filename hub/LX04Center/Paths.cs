using System;
using System.Collections.Generic;
using System.IO;
using System.Text.Json.Nodes;

namespace LX04Center
{
    /// <summary>
    /// 运行期路径解析。
    /// 老版本把位置写死成固定盘符和固定用户目录，项目一搬家就整片失效  // path-ok
    /// （启动 powershell 时报「目录名称无效」）。这里改成按优先级探测：
    /// 环境变量 → %APPDATA%\LX04Center\config.json → 从 exe 位置向上推 → 各盘常见位置。
    /// 探测到的结果会写回 config.json，下次直接复用；界面里也能重新指定。
    /// </summary>
    internal static class Paths
    {
        static readonly string DefaultConfigFile = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "LX04Center", "config.json");

        /// <summary>
        /// 路径配置的位置。默认在 %APPDATA%\LX04Center\config.json；
        /// 设了环境变量 LX04_CONFIG 就用它 —— 便携安装、部署自检都靠这个隔离，不碰真实配置。
        /// </summary>
        public static string ConfigFile
        {
            get
            {
                var custom = Environment.GetEnvironmentVariable("LX04_CONFIG");
                return string.IsNullOrWhiteSpace(custom) ? DefaultConfigFile : custom.Trim();
            }
        }

        public static readonly string UserProfile =
            Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);

        static string _diy, _adb, _dd, _sup, _serial;

        static readonly object CfgLock = new object();
        static readonly object ResolveLock = new object();

        /// <summary>同一条说明只记一次（后台线程和 UI 线程可能同时触发解析）</summary>
        static void AddNote(string text)
        {
            lock (ResolveLock)
            {
                if (!Notes.Contains(text)) Notes.Add(text);
            }
        }
        static Dictionary<string, string> _kv;

        /// <summary>配置一律用「键→字符串」字典读写，避免 JsonObject 在多线程写入时出现重复键</summary>
        static Dictionary<string, string> Cfg()
        {
            lock (CfgLock)
            {
                if (_kv != null) return _kv;
                var d = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                try
                {
                    if (File.Exists(ConfigFile))
                    {
                        var node = JsonNode.Parse(File.ReadAllText(ConfigFile)) as JsonObject;
                        if (node != null)
                            foreach (var kv in node)
                            {
                                try { if (kv.Value != null) d[kv.Key] = kv.Value.GetValue<string>(); }
                                catch { }
                            }
                    }
                }
                catch { }
                _kv = d;
                return _kv;
            }
        }

        public static string CfgGet(string key)
        {
            lock (CfgLock)
            {
                string v;
                return Cfg().TryGetValue(key, out v) ? v : null;
            }
        }

        public static void CfgSet(string key, string value)
        {
            lock (CfgLock)
            {
                try
                {
                    Cfg()[key] = value;
                    var obj = new JsonObject();
                    foreach (var kv in Cfg()) obj[kv.Key] = kv.Value;
                    var dir = Path.GetDirectoryName(ConfigFile);
                    if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
                    File.WriteAllText(ConfigFile,
                        obj.ToJsonString(new System.Text.Json.JsonSerializerOptions { WriteIndented = true }));
                }
                catch { }
            }
        }

        /// <summary>解析过程的说明，启动时打到运行日志里</summary>
        public static readonly List<string> Notes = new List<string>();

        // ---------------- 公共工具 ----------------

        public static string ExeDir
        {
            get
            {
                // 单文件发布时 Assembly.Location 是空串，统一用 AppContext.BaseDirectory
                try
                {
                    var baseDir = AppContext.BaseDirectory;
                    if (!string.IsNullOrWhiteSpace(baseDir)) return baseDir.TrimEnd('\\');
                }
                catch { }
                return Environment.CurrentDirectory;
            }
        }

        static IEnumerable<string> FixedDrives()
        {
            DriveInfo[] all;
            try { all = DriveInfo.GetDrives(); }
            catch { yield break; }
            foreach (var d in all)
            {
                bool ok;
                try { ok = d.IsReady && d.DriveType == DriveType.Fixed; } catch { ok = false; }
                if (ok) yield return d.RootDirectory.FullName;
            }
        }

        /// <summary>
        /// 像不像本项目的根：认出启动脚本或部署入口。
        /// 注意别认 <c>deploy</c> 子目录本身当根 —— 那里只有 Install-AURA.ps1，
        /// 真根是它的上一级（带 Start-LX04All.ps1 和 AURA-Install.cmd）。
        /// </summary>
        static bool IsDiyRoot(string dir)
        {
            try
            {
                if (string.IsNullOrWhiteSpace(dir) || !Directory.Exists(dir)) return false;
                if (File.Exists(Path.Combine(dir, "Start-LX04All.ps1"))) return true;
                if (File.Exists(Path.Combine(dir, "AURA-Install.cmd"))) return true;
                return Directory.Exists(Path.Combine(dir, "deploy"))
                    && File.Exists(Path.Combine(dir, "deploy", "Install-AURA.ps1"));
            }
            catch { return false; }
        }

        // ---------------- 项目根目录 ----------------

        public static string DiyRoot
        {
            get
            {
                if (_diy != null) return _diy;
                lock (ResolveLock)
                {
                if (_diy != null) return _diy;

                var tries = new List<KeyValuePair<string, string>>(); // 说明 -> 路径
                void Add(string path, string why)
                {
                    if (string.IsNullOrWhiteSpace(path)) return;
                    foreach (var t in tries)
                        if (string.Equals(t.Value, path, StringComparison.OrdinalIgnoreCase)) return;
                    tries.Add(new KeyValuePair<string, string>(why, path));
                }

                Add(Environment.GetEnvironmentVariable("LX04_DIY"), "环境变量 LX04_DIY");
                Add(CfgGet("diyDir"), "配置文件");

                // exe 逐级向上：<根>\hub\LX04Center\LX04Center.exe → <根>
                try
                {
                    var d = new DirectoryInfo(ExeDir);
                    for (int i = 0; i < 5 && d != null; i++, d = d.Parent)
                    {
                        Add(d.FullName, "exe 上级目录");
                        Add(Path.Combine(d.FullName, "diy"), "exe 同级的 diy");
                    }
                }
                catch { }

                foreach (var root in FixedDrives())
                {
                    Add(Path.Combine(root, @"lx04\diy"), "磁盘扫描");
                    Add(Path.Combine(root, "diy"), "磁盘扫描");
                }

                foreach (var kv in tries)
                {
                    if (!IsDiyRoot(kv.Value)) continue;
                    _diy = Path.GetFullPath(kv.Value);
                    AddNote("项目目录（来自" + kv.Key + "）：" + _diy);
                    if (!string.Equals(CfgGet("diyDir"), _diy, StringComparison.OrdinalIgnoreCase))
                        CfgSet("diyDir", _diy);
                    return _diy;
                }

                _diy = tries.Count > 0 ? tries[0].Value : ExeDir;
                AddNote("没找到项目目录（缺 Start-LX04All.ps1），暂用：" + _diy);
                return _diy;
                }
            }
        }

        /// <summary>项目根是否真的可用；false 时界面提示重新指定</summary>
        public static bool DiyReady => IsDiyRoot(DiyRoot);

        public static string InDiy(string relative)
        {
            return string.IsNullOrEmpty(relative) ? DiyRoot : Path.Combine(DiyRoot, relative);
        }

        /// <summary>项目根的上层目录</summary>
        public static string ProjectDir
        {
            get
            {
                try { return Directory.GetParent(DiyRoot)?.FullName ?? DiyRoot; }
                catch { return DiyRoot; }
            }
        }

        // ---------------- adb ----------------

        public static string Adb
        {
            get
            {
                if (_adb != null) return _adb;

                var cands = Candidates(
                    Environment.GetEnvironmentVariable("LX04_ADB"),
                    CfgGet("adbExe"),
                    Path.Combine(ProjectDir, @"android-sdk\platform-tools\adb.exe"),
                    Path.Combine(DiyRoot, @"toolchain\android-sdk\platform-tools\adb.exe"),
                    Path.Combine(DiyRoot, @"tools\adb.exe"),
                    Path.Combine(DiyRoot, @"tools\scrcpy\scrcpy-win64-v5.0.1\adb.exe"),
                    Path.Combine(UserProfile, @"AppData\Local\Android\Sdk\platform-tools\adb.exe"),
                    @"C:\Android\adb.exe");

                foreach (var root in FixedDrives())
                    cands.Add(Path.Combine(root, @"lx04\sdk\platform-tools\adb.exe"));

                foreach (var f in cands)
                {
                    try { if (File.Exists(f)) { _adb = f; CfgSet("adbExe", f); return _adb; } }
                    catch { }
                }

                _adb = "adb.exe"; // 最后交给 PATH
                Notes.Add("adb 走 PATH 解析");
                return _adb;
            }
        }

        // ---------------- DroidDeck（可选组件） ----------------

        public static string DroidDeckDir
        {
            get
            {
                if (_dd != null) return _dd;

                var cands = Candidates(
                    Environment.GetEnvironmentVariable("LX04_DROIDDECK"),
                    CfgGet("droidDeckDir"),
                    Path.Combine(ProjectDir, "DroidDeck"),
                    Path.Combine(DiyRoot, "DroidDeck"),
                    Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DroidDeck"));

                foreach (var root in FixedDrives())
                {
                    cands.Add(Path.Combine(root, @"lx04\DroidDeck"));
                    cands.Add(Path.Combine(root, "DroidDeck"));
                    try
                    {
                        // 一层深：X:\*\DroidDeck
                        foreach (var sub in Directory.GetDirectories(root))
                            cands.Add(Path.Combine(sub, "DroidDeck"));
                    }
                    catch { }
                }

                // 历史位置：%USERPROFILE%\DoubaoWork\chats\<日期>\<会话>\DroidDeck
                try
                {
                    var chats = Path.Combine(UserProfile, @"DoubaoWork\chats");
                    if (Directory.Exists(chats))
                        foreach (var day in Directory.GetDirectories(chats))
                            foreach (var session in Directory.GetDirectories(day))
                                cands.Add(Path.Combine(session, "DroidDeck"));
                }
                catch { }

                foreach (var d in cands)
                {
                    try
                    {
                        if (Directory.Exists(d) && File.Exists(Path.Combine(d, "DroidDeck.exe")))
                        { _dd = d; CfgSet("droidDeckDir", d); return _dd; }
                    }
                    catch { }
                }

                _dd = Path.Combine(ProjectDir, "DroidDeck");
                Notes.Add("没找到 DroidDeck.exe，仪表盘服务不可用（不影响桥接）");
                return _dd;
            }
        }

        // ---------------- supervisor ----------------

        public static string SupDir
        {
            get
            {
                if (_sup != null) return _sup;

                var cands = Candidates(
                    CfgGet("supervisorDir"),
                    Path.Combine(ProjectDir, "supervisor"));

                foreach (var d in cands)
                {
                    try { if (Directory.Exists(d)) { _sup = d; return _sup; } }
                    catch { }
                }

                // 没有就建在项目根里，不再绑定固定盘符
                _sup = Path.Combine(DiyRoot, ".runtime", "supervisor");
                try { Directory.CreateDirectory(_sup); } catch { }
                return _sup;
            }
        }

        // ---------------- 设备序列号 ----------------

        /// <summary>
        /// 序列号顺序：环境变量 → 配置 → 安装器写的 LX04.Local.ps1 → 现查 adb 第一台在线设备。
        /// 最后一级是关键：换一台电脑、换一根线时序列号本来就不同，不能再写死。
        /// </summary>
        public static string Serial
        {
            get
            {
                if (_serial != null) return _serial;
                var env = Environment.GetEnvironmentVariable("LX04_SERIAL");
                if (!string.IsNullOrWhiteSpace(env)) { _serial = env.Trim(); return _serial; }

                var cfg = CfgGet("serial");
                if (!string.IsNullOrWhiteSpace(cfg)) { _serial = cfg.Trim(); return _serial; }

                var local = ReadLocalPSCache();
                if (!string.IsNullOrWhiteSpace(local))
                {
                    _serial = local;
                    CfgSet("serial", local);
                    AddNote("设备序列号（来自 LX04.Local.ps1）：" + local);
                    return _serial;
                }

                var online = DetectOnlineSerial();
                if (!string.IsNullOrWhiteSpace(online))
                {
                    _serial = online;
                    CfgSet("serial", online);
                    AddNote("设备序列号（自动识别的在线设备）：" + online);
                }
                else
                {
                    _serial = "";
                    AddNote("没识别到设备序列号：USB 连好音箱后重启控制中心即可自动识别");
                }
                return _serial;
            }
        }

        /// <summary>安装器会把序列号写进项目根的 LX04.Local.ps1，这里直接读一行文本，不执行脚本。</summary>
        static string ReadLocalPSCache()
        {
            try
            {
                var f = Path.Combine(DiyRoot, "LX04.Local.ps1");
                if (!File.Exists(f)) return null;
                foreach (var line in File.ReadAllLines(f))
                {
                    var m = System.Text.RegularExpressions.Regex.Match(line, @"LX04Serial\s*=\s*'([^']+)'");
                    if (m.Success) return m.Groups[1].Value.Trim();
                }
            }
            catch { }
            return null;
        }

        /// <summary>问一次 adb 谁在线，取第一台；失败返回 null（不影响界面启动，只是提示离线）。</summary>
        static string DetectOnlineSerial()
        {
            try
            {
                var psi = new System.Diagnostics.ProcessStartInfo
                {
                    FileName = Adb,
                    Arguments = "-P 15037 devices",
                    UseShellExecute = false,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    CreateNoWindow = true
                };
                using (var p = System.Diagnostics.Process.Start(psi))
                {
                    var text = p.StandardOutput.ReadToEnd();
                    if (!p.WaitForExit(2500)) { try { p.Kill(); } catch { } }
                    foreach (var raw in text.Split('\n'))
                    {
                        var line = raw.Trim();
                        if (line.Length == 0 || line.StartsWith("List of")) continue;
                        var parts = line.Split('\t');
                        if (parts.Length >= 2 && parts[1].Trim() == "device") return parts[0].Trim();
                    }
                }
            }
            catch { }
            return null;
        }

        // ---------------- SSH 私钥 ----------------

        public static string SshKey
        {
            get
            {
                var fromCfg = CfgGet("sshKey");
                if (!string.IsNullOrWhiteSpace(fromCfg) && File.Exists(fromCfg)) return fromCfg;
                return Path.Combine(UserProfile, @".ssh\id_ed25519_lx04");
            }
        }

        // ---------------- 小工具 ----------------

        static List<string> Candidates(params string[] items)
        {
            var list = new List<string>();
            foreach (var s in items)
            {
                if (string.IsNullOrWhiteSpace(s)) continue;
                bool dup = false;
                foreach (var x in list)
                    if (string.Equals(x, s, StringComparison.OrdinalIgnoreCase)) { dup = true; break; }
                if (!dup) list.Add(s);
            }
            return list;
        }
    }
}
