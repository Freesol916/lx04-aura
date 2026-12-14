using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;

namespace LX04Center
{
    /// <summary>
    /// 原实现有两条很贵的路径，刷新一次要 300~400 ms：
    ///   1) WMI 扫全部进程的 CommandLine（约 240 ms）
    ///   2) 每次查 adb 状态都新开一个 adb.exe 进程（每次 65~80 ms）
    /// 这里改成：读目标进程 PEB 拿命令行（微秒级）、直接跟 adb server 走 socket 协议（毫秒级）。
    /// 都带失败回退，拿不到就退回原方案，不影响功能。
    /// </summary>
    internal static class FastScan
    {
        // ---------------- 进程命令行 ----------------

        const int PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;
        const int PROCESS_VM_READ = 0x0010;

        [DllImport("kernel32.dll", SetLastError = true)]
        static extern IntPtr OpenProcess(int access, bool inherit, int pid);

        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool CloseHandle(IntPtr handle);

        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool ReadProcessMemory(IntPtr handle, IntPtr address, byte[] buffer, int size, out IntPtr read);

        [DllImport("ntdll.dll")]
        static extern int NtQueryInformationProcess(IntPtr handle, int infoClass, byte[] info, int infoLength, out int returnLength);

        /// <summary>读某个进程的命令行；失败返回 null（调用方自行回退）。</summary>
        public static string CommandLine(int pid)
        {
            IntPtr h = IntPtr.Zero;
            try
            {
                h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_VM_READ, false, pid);
                if (h == IntPtr.Zero) return null;

                // PROCESS_BASIC_INFORMATION（x64）：ExitStatus 占 4 字节 + 4 字节对齐，PebBaseAddress 在偏移 8
                var pbi = new byte[48];
                int ret;
                int status = NtQueryInformationProcess(h, 0, pbi, pbi.Length, out ret);
                if (status != 0) return null;
                long peb = BitConverter.ToInt64(pbi, 8);
                if (peb == 0) return null;

                // PEB -> ProcessParameters（x64 偏移 0x20）
                long parameters;
                if (!ReadQword(h, (IntPtr)(peb + 0x20), out parameters) || parameters == 0) return null;

                // RTL_USER_PROCESS_PARAMETERS -> CommandLine UNICODE_STRING（偏移 0x70）
                var us = new byte[16];
                IntPtr read;
                if (!ReadProcessMemory(h, (IntPtr)(parameters + 0x70), us, us.Length, out read)) return null;
                int len = BitConverter.ToUInt16(us, 0);
                long buffer = BitConverter.ToInt64(us, 8);
                if (len <= 0 || len > 0x8000 || buffer == 0) return null;

                var text = new byte[len];
                if (!ReadProcessMemory(h, (IntPtr)buffer, text, len, out read)) return null;
                return Encoding.Unicode.GetString(text);
            }
            catch { return null; }
            finally { if (h != IntPtr.Zero) try { CloseHandle(h); } catch { } }
        }

        static bool ReadQword(IntPtr handle, IntPtr address, out long value)
        {
            value = 0;
            var buf = new byte[8];
            IntPtr read;
            if (!ReadProcessMemory(handle, address, buf, buf.Length, out read)) return false;
            value = BitConverter.ToInt64(buf, 0);
            return true;
        }

        // ---------------- adb server 直连 ----------------

        /// <summary>
        /// 直接跟 adb server 讲话，省掉每次 fork adb.exe 的开销。
        /// 协议：4 位十六进制长度 + 服务名，回 "OKAY" 或 "FAIL" 再跟长度 + 内容。
        /// 任何异常都返回 null，调用方回退到命令行。
        /// </summary>
        public static string AdbHost(string service, int port, out bool spoke)
        {
            spoke = false;
            try
            {
                using (var client = new TcpClient())
                {
                    var task = client.ConnectAsync("127.0.0.1", port);
                    if (!task.Wait(400)) return null;
                    if (!client.Connected) return null;

                    using (var stream = client.GetStream())
                    {
                        stream.ReadTimeout = 800;
                        var payload = Encoding.ASCII.GetBytes(service);
                        var header = Encoding.ASCII.GetBytes(payload.Length.ToString("x4"));
                        stream.Write(header, 0, header.Length);
                        stream.Write(payload, 0, payload.Length);
                        stream.Flush();

                        var status = ReadExact(stream, 4);
                        if (status == null) return null;
                        string st = Encoding.ASCII.GetString(status);
                        if (st == "OKAY")
                        {
                            spoke = true;   // 服务被受理，返回的内容即使是空串也算"问到了"
                            var lenBuf = ReadExact(stream, 4);
                            if (lenBuf == null) return null;
                            int len = Convert.ToInt32(Encoding.ASCII.GetString(lenBuf), 16);
                            var body = len > 0 ? ReadExact(stream, len) : new byte[0];
                            return body == null ? null : Encoding.UTF8.GetString(body);
                        }
                        if (st == "FAIL")
                        {
                            // 服务名不被接受：不能把"失败"当成"空结果"，交给调用方回退命令行
                            var lenBuf = ReadExact(stream, 4);
                            if (lenBuf == null) return null;
                            int len = Convert.ToInt32(Encoding.ASCII.GetString(lenBuf), 16);
                            if (len > 0) ReadExact(stream, len);
                            return null;
                        }
                        return null;
                    }
                }
            }
            catch { return null; }
        }

        public static string AdbHost(string service, int port)
        {
            bool spoke;
            return AdbHost(service, port, out spoke);
        }

        static byte[] ReadExact(NetworkStream stream, int count)
        {
            var buf = new byte[count];
            int got = 0;
            while (got < count)
            {
                int n = stream.Read(buf, got, count - got);
                if (n <= 0) return null;
                got += n;
            }
            return buf;
        }

        /// <summary>adb devices 的直连版本，返回设备在线集合；失败返回 null。</summary>
        public static List<string> AdbDevices(int port)
        {
            var text = AdbHost("host:devices", port);
            if (text == null) return null;
            var list = new List<string>();
            foreach (var line in text.Split('\n'))
            {
                var t = line.Trim();
                if (t.Length == 0) continue;
                var parts = t.Split('\t');
                if (parts.Length >= 2 && parts[1] == "device") list.Add(parts[0]);
            }
            return list;
        }

        /// <summary>adb reverse --list 的直连版本：先 host:transport:&lt;serial&gt; 切到设备，再发 reverse:list-forward。</summary>
        public static string AdbReverseList(int port, string serial)
        {
            return AdbTransport(serial, "reverse:list-forward", port);
        }

        /// <summary>adb forward --list 的直连版本（host 侧服务，按序列号过滤）。</summary>
        public static string AdbForwardList(int port, string serial)
        {
            var all = AdbHost("host:list-forward", port);
            if (all == null) return null;
            var keep = new List<string>();
            foreach (var line in all.Split('\n'))
            {
                var t = line.Trim();
                if (t.Length == 0) continue;
                if (t.StartsWith(serial + " ")) keep.Add(t);
            }
            return string.Join("\n", keep.ToArray());
        }

        /// <summary>两步协议：先切 transport，再在同一连接上执行设备侧服务。</summary>
        public static string AdbTransport(string serial, string service, int port)
        {
            try
            {
                using (var client = new TcpClient())
                {
                    if (!client.ConnectAsync("127.0.0.1", port).Wait(400)) return null;
                    if (!client.Connected) return null;
                    using (var stream = client.GetStream())
                    {
                        stream.ReadTimeout = 800;
                        if (!Send(stream, "host:transport:" + serial)) return null;
                        var st = ReadExact(stream, 4);
                        if (st == null || Encoding.ASCII.GetString(st) != "OKAY") return null;
                        if (!Send(stream, service)) return null;
                        var st2 = ReadExact(stream, 4);
                        if (st2 == null || Encoding.ASCII.GetString(st2) != "OKAY") return null;
                        var lenBuf = ReadExact(stream, 4);
                        if (lenBuf == null) return null;
                        int len = Convert.ToInt32(Encoding.ASCII.GetString(lenBuf), 16);
                        var body = len > 0 ? ReadExact(stream, len) : new byte[0];
                        return body == null ? null : Encoding.UTF8.GetString(body);
                    }
                }
            }
            catch { return null; }
        }

        static bool Send(NetworkStream stream, string s)
        {
            var payload = Encoding.ASCII.GetBytes(s);
            var header = Encoding.ASCII.GetBytes(payload.Length.ToString("x4"));
            stream.Write(header, 0, header.Length);
            stream.Write(payload, 0, payload.Length);
            stream.Flush();
            return true;
        }
    }

    /// <summary>极简 TTL 缓存，避免一次刷新里重复做同一次探测</summary>
    internal sealed class Ttl
    {
        readonly object _lock = new object();
        DateTime _at = DateTime.MinValue;
        object _value;

        public T Get<T>(int ttlMs, Func<T> factory)
        {
            lock (_lock)
            {
                if (_value != null && (DateTime.UtcNow - _at).TotalMilliseconds < ttlMs) return (T)_value;
                var v = factory();
                _value = v;
                _at = DateTime.UtcNow;
                return v;
            }
        }

        public void Clear() { lock (_lock) { _value = null; _at = DateTime.MinValue; } }
    }
}