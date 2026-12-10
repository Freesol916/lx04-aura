"""Bounded SSH delivery, acknowledgements and recovery of the paired LX04 only."""
from __future__ import annotations

import base64
import concurrent.futures
import ipaddress
import json
import os
import pathlib
import queue
import random
import re
import shlex
import socket
import subprocess
import threading
import time

NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)
END = b"LX04-END"
STREAM_COMMAND = r'''while IFS= read -r p; do
case "$p" in ''|*[!A-Za-z0-9_=\-]*) exit 64;; esac
[ "${#p}" -le 24000 ] || exit 64
am broadcast --include-stopped-packages -n io.lx04.codexpet/.StateReceiver -a io.lx04.codexpet.UPDATE --es payload_b64 "$p"
printf '\nLX04-END\n'
done'''


def run(args, timeout=8):
    return subprocess.run(args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          timeout=timeout, creationflags=NO_WINDOW)


class DeliveryError(RuntimeError):
    pass


class RetryPolicy:
    def __init__(self, rng=None):
        self.failures = 0
        self.next_attempt = 0.0
        self.rng = rng or random.Random()

    def failed(self, now):
        self.failures += 1
        delay = min(15.0, 1.5 * 2 ** min(4, self.failures - 1))
        self.next_attempt = now + delay * self.rng.uniform(.9, 1.1)

    def succeeded(self):
        self.failures = 0
        self.next_attempt = 0.0


class DeviceTransport:
    def __init__(self, config):
        self.config = config
        self.kind = config.get("transport", "usb")
        if self.kind not in {"ssh", "usb"}:
            raise ValueError("transport must be ssh or usb")
        self.persistent = self.kind == "ssh" and config.get("ssh", {}).get("persistent", True)
        self.process = None
        self.lines = None
        self.connections = 0
        if self.kind == "ssh":
            ssh = config["ssh"]
            self.prefix = [ssh.get("executable", "ssh"), "-F", str(pathlib.Path(ssh["config"]).resolve()),
                           "-T", "-o", "BatchMode=yes", "-o", "ConnectionAttempts=1",
                           "-o", "ConnectTimeout=4", "-o", "ServerAliveInterval=3",
                           "-o", "ServerAliveCountMax=2", "-o", "LogLevel=ERROR", ssh.get("host", "lx04")]
        else:
            self.prefix = [str(pathlib.Path(config["adb"]).resolve()), "-s", config["serial"], "shell"]

    def command(self, encoded):
        broadcast = ["am", "broadcast", "--include-stopped-packages", "-n", "io.lx04.codexpet/.StateReceiver",
                     "-a", "io.lx04.codexpet.UPDATE", "--es", "payload_b64", encoded]
        return self.prefix + ([shlex.join(broadcast)] if self.kind == "ssh" else broadcast)

    def _start(self):
        self.close()
        self.process = subprocess.Popen(self.prefix + [STREAM_COMMAND], stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, creationflags=NO_WINDOW, bufsize=0)
        self.connections += 1
        self.lines = queue.Queue(maxsize=128)
        process, lines = self.process, self.lines

        def stdout_reader():
            try:
                for line in iter(lambda: process.stdout.readline(65537), b""):
                    if len(line) > 65536:
                        break
                    lines.put(line, timeout=1)
            except (OSError, ValueError, queue.Full):
                pass
            finally:
                try:
                    lines.put(None, timeout=1)
                except queue.Full:
                    pass

        def stderr_reader():
            # Drain stderr without logging remote output or retaining it in memory.
            try:
                while process.stderr.read(4096):
                    pass
            except (OSError, ValueError):
                pass

        threading.Thread(target=stdout_reader, daemon=True).start()
        threading.Thread(target=stderr_reader, daemon=True).start()

    def close(self):
        process, self.process = self.process, None
        if process is None:
            return
        if process.poll() is None:
            process.kill()
        try:
            process.wait(timeout=2)
        except subprocess.TimeoutExpired:
            pass
        for pipe in (process.stdin, process.stdout, process.stderr):
            if pipe is not None:
                pipe.close()

    def send(self, snapshot):
        encoded = base64.urlsafe_b64encode(json.dumps(snapshot, ensure_ascii=False, separators=(",", ":")).encode()).decode()
        if len(encoded) > 24000:
            raise DeliveryError("payload_too_large")
        expected = ("accepted:" + snapshot["stream"] + ":" + str(snapshot["sequence"])).encode("ascii")
        try:
            if self.persistent:
                if self.process is None or self.process.poll() is not None:
                    self._start()
                self.process.stdin.write(encoded.encode("ascii") + b"\n")
                self.process.stdin.flush()
                deadline, chunks = time.monotonic() + 7, []
                while True:
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        raise DeliveryError("ack_timeout")
                    try:
                        line = self.lines.get(timeout=remaining)
                    except queue.Empty:
                        raise DeliveryError("ack_timeout") from None
                    if line is None:
                        raise DeliveryError("ssh_closed")
                    if line.strip() == END:
                        break
                    chunks.append(line)
                    if sum(map(len, chunks)) > 65536:
                        raise DeliveryError("invalid_ack")
                output = b"".join(chunks)
            else:
                result = run(self.command(encoded))
                if result.returncode:
                    raise DeliveryError(self.kind + "_unreachable")
                output = result.stdout + result.stderr
            match = re.search(rb'\bdata="?(accepted:[a-zA-Z0-9-]+:[0-9]+)', output)
            if b"SecurityException" in output or match is None or match.group(1) != expected:
                raise DeliveryError("receiver_did_not_accept")
        except (OSError, subprocess.TimeoutExpired, RuntimeError):
            self.close()
            raise


def ssh_host(config):
    text = pathlib.Path(config["ssh"]["config"]).read_text(encoding="utf-8-sig")
    match = re.search(r"(?m)^\s*HostName\s+(\S+)", text)
    return match.group(1) if match else ""


def set_ssh_host(config, address):
    ipaddress.IPv4Address(address)
    path = pathlib.Path(config["ssh"]["config"])
    text = path.read_text(encoding="utf-8-sig")
    # This project's dedicated config contains only the lx04 host.
    text, count = re.subn(r"(?m)^[ \t]*HostName[ \t]+[^\r\n]+", "    HostName " + address, text, count=1)
    if count != 1:
        raise ValueError("dedicated SSH HostName missing")
    temporary = path.with_name(path.name + ".next-" + str(os.getpid()))
    temporary.write_text(text, encoding="utf-8")
    temporary.replace(path)


class NetworkRecovery:
    def __init__(self, config):
        self.config = config
        self.options = config.get("recovery", {})
        self.last_scan = -1000.0
        self.last_result = "not_attempted"

    def inventory(self):
        mac = self.options.get("mac", "").replace(":", "-").upper()
        # Only fixed, non-secret adapter metadata is requested from PowerShell.
        script = r'''$indices=@(Get-NetAdapter -Physical -ErrorAction SilentlyContinue | Where-Object Status -eq 'Up' | ForEach-Object ifIndex)
$ips=@(Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue | Where-Object {$_.InterfaceIndex -in $indices} | Select-Object IPAddress,PrefixLength)
$neighbors=@(Get-NetNeighbor -AddressFamily IPv4 -ErrorAction SilentlyContinue | Select-Object IPAddress,LinkLayerAddress)
@{addresses=$ips;neighbors=$neighbors}|ConvertTo-Json -Compress -Depth 4'''
        result = run(["powershell.exe", "-NoProfile", "-Command", script], timeout=10)
        data = json.loads(result.stdout.decode("utf-8-sig")) if result.returncode == 0 else {}
        neighbors = data.get("neighbors", [])
        if isinstance(neighbors, dict):
            neighbors = [neighbors]
        matched = [n["IPAddress"] for n in neighbors if mac and n.get("LinkLayerAddress", "").upper() == mac]
        networks = []
        addresses = data.get("addresses", [])
        if isinstance(addresses, dict):
            addresses = [addresses]
        for item in addresses:
            ip = ipaddress.IPv4Address(item["IPAddress"])
            if ip.is_private and not ip.is_link_local and not ip.is_loopback:
                prefix = max(24, int(item["PrefixLength"]))
                network = ipaddress.IPv4Network(str(ip) + "/" + str(prefix), strict=False)
                if network not in networks:
                    networks.append(network)
        return matched, networks[:3]

    def _paired_endpoint(self, address):
        try:
            ipaddress.IPv4Address(address)
            endpoint = address + ":5555"
            adb = self.config["adb"]
            run([adb, "connect", endpoint], timeout=4)
            identity = run([adb, "-s", endpoint, "shell",
                "getprop ro.product.model; getprop ro.serialno; cat /sys/class/net/wlan0/address; "
                "/data/local/lx04-ssh/dropbearkey -y -f /data/local/lx04-ssh/host_ed25519_key"], timeout=5)
            if identity.returncode:
                return False
            lines = identity.stdout.decode("utf-8", "replace").splitlines()
            if len(lines) < 3 or lines[0].strip() != "LX04" or lines[1].strip() != self.config["serial"]:
                return False
            mac = self.options.get("mac", "").lower().replace("-", ":")
            if mac and lines[2].strip().lower() != mac:
                return False
            ssh_text = pathlib.Path(self.config["ssh"]["config"]).read_text(encoding="utf-8-sig")
            path_match = re.search(r'(?m)^\s*UserKnownHostsFile\s+"([^"\r\n]+)"', ssh_text)
            if path_match is None:
                return False
            pinned = pathlib.Path(path_match.group(1)).read_text(encoding="utf-8-sig")
            expected = re.search(r"(?m)^lx04-speaker\s+ssh-ed25519\s+(\S+)", pinned)
            actual = re.search(r"(?m)^ssh-ed25519\s+(\S+)", "\n".join(lines))
            if expected is None or actual is None or expected.group(1) != actual.group(1):
                return False
            started = run([adb, "-s", endpoint, "shell", "/system/bin/sh /data/local/lx04-ssh/start.sh"], timeout=6)
            if started.returncode:
                return False
            ssh = self.config["ssh"]
            verified = run([ssh.get("executable", "ssh"), "-F", ssh["config"], "-T", "-o", "BatchMode=yes",
                "-o", "HostName=" + address, "-o", "ConnectTimeout=3", ssh.get("host", "lx04"), "true"], timeout=5)
            if verified.returncode:
                return False
            set_ssh_host(self.config, address)
            self.last_result = "paired_device_restored"
            return True
        except (OSError, ValueError, subprocess.TimeoutExpired):
            return False

    def recover(self):
        if not self.options.get("enabled", False):
            self.last_result = "disabled"
            return False
        try:
            matched, networks = self.inventory()
            old = ssh_host(self.config)
            candidates = list(dict.fromkeys(matched + ([old] if old else [])))
            for address in candidates:
                if any(ipaddress.IPv4Address(address) in network for network in networks) and self._paired_endpoint(address):
                    return True
            if self.options.get("scan", True) and time.monotonic() - self.last_scan >= 60:
                self.last_scan = time.monotonic()

                def probe(address):
                    try:
                        with socket.create_connection((address, 5555), timeout=.3):
                            return address
                    except OSError:
                        return None

                with concurrent.futures.ThreadPoolExecutor(max_workers=32) as pool:
                    found = [address for address in pool.map(probe, (str(ip) for n in networks for ip in n.hosts())) if address]
                # The probes populate ARP; give the known hardware address priority.
                refreshed, _ = self.inventory()
                for address in list(dict.fromkeys(refreshed + found))[:16]:
                    if address not in candidates and self._paired_endpoint(address):
                        return True
            self.last_result = "paired_device_unreachable"
            return False
        except (OSError, ValueError, subprocess.TimeoutExpired):
            self.last_result = "network_inventory_unavailable"
            return False
