"""monitor/bridge.py 单元测试（纯离线仿真硬件采样与协议校验）。"""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import bridge  # noqa: E402


class MonitorBridgeTests(unittest.TestCase):
    def test_shorten_names(self):
        self.assertEqual(
            bridge.shorten_cpu_name("AMD Ryzen 9 7940H w/ Radeon 780M Graphics"),
            "AMD Ryzen 9 7940H",
        )
        self.assertEqual(
            bridge.shorten_gpu_name("NVIDIA GeForce RTX 4060 Laptop GPU"),
            "RTX 4060 Laptop",
        )

    def test_cpu_sampler_delta(self):
        # 模拟两个时间片：total 增加 1000，idle 增加 250 -> 忙占比 75%
        samples = iter([(1000, 2000, 1000), (1250, 2600, 1400)])
        sampler = bridge.CpuSampler(times_reader=lambda: next(samples))
        first = sampler.sample_percent(warmup_sec=0.0)
        self.assertEqual(first, 0.0)
        second = sampler.sample_percent(warmup_sec=0.0)
        self.assertEqual(second, 75.0)

    def test_parse_nvidia_smi_line(self):
        parsed = bridge.parse_nvidia_smi_line(
            "NVIDIA GeForce RTX 4060 Laptop GPU, 42, 58, 2048, 8188, 34.6"
        )
        self.assertIsNotNone(parsed)
        assert parsed is not None
        self.assertTrue(parsed["gpu_available"])
        self.assertEqual(parsed["gpu_name"], "RTX 4060 Laptop")
        self.assertEqual(parsed["gpu_pct"], 42.0)
        self.assertEqual(parsed["gpu_temp_c"], 58.0)
        self.assertEqual(parsed["gpu_vram_used_gb"], 2.0)
        self.assertAlmostEqual(parsed["gpu_vram_total_gb"], 8.0, places=2)
        self.assertEqual(parsed["gpu_power_w"], 34.6)

    def test_network_sampler_delta(self):
        reads = iter([(1024 * 100, 1024 * 50), (1024 * 612, 1024 * 178)])
        net = bridge.NetworkSampler(reader=lambda: next(reads))
        rx0, tx0 = net.sample_kbps(now=10.0)
        self.assertEqual((rx0, tx0), (0.0, 0.0))
        rx1, tx1 = net.sample_kbps(now=12.0)
        self.assertEqual(rx1, 256.0)
        self.assertEqual(tx1, 64.0)

    def test_parse_thermal_and_ack(self):
        raw = 'LX04_THERMAL=57300\nBroadcasting: Intent\nBroadcast completed: result=0, data="accepted:lx04-pcmonitor-v1:42"\n'
        self.assertEqual(bridge.parse_thermal_millic(raw), 57.3)
        self.assertTrue(bridge.parse_broadcast_ack(raw, "lx04-pcmonitor-v1", 42))
        self.assertFalse(bridge.parse_broadcast_ack(raw, "lx04-pcmonitor-v1", 41))


if __name__ == "__main__":
    unittest.main()
