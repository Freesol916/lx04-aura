"""Geometry tests render actual pixels through FFmpeg, independent of UI formulas."""
import math
from pathlib import Path
import tempfile
import unittest
from unittest import mock
from contextlib import ExitStack
import server


class CropTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix="lx04-crop-")
        cls.folder = Path(cls.temp.name)
        # Two exact color halves make wrong alignment and padding observable.
        cls.wide = cls.folder / "wide.ppm"
        cls.wide.write_bytes(b"P6\n1600 480\n255\n" + (b"\xff\x00\x00" * 800 + b"\x00\x00\xff" * 800) * 480)
        cls.tall = cls.folder / "tall.ppm"
        cls.tall.write_bytes(b"P6\n480 960\n255\n" + b"\xff\x00\x00" * (480 * 480) + b"\x00\x00\xff" * (480 * 480))

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def render(self, path, width, height, **changes):
        info = {"width": width, "height": height, "duration": 0}
        options = server.validated_options(changes, info)
        result = server.run([server.find_tool("ffmpeg"), "-v", "error", "-i", path,
                             "-vf", server.crop_filter(info, options), "-frames:v", "1", "-f", "rawvideo",
                             "-pix_fmt", "rgb24", "pipe:1"], text=False)
        self.assertEqual(len(result.stdout), 800 * 480 * 3)
        return lambda x, y: tuple(result.stdout[(y * 800 + x) * 3:(y * 800 + x) * 3 + 3])

    def assertColor(self, pixel, expected):
        self.assertTrue(all(abs(a - b) < 5 for a, b in zip(pixel, expected)), (pixel, expected))

    def test_wide_left_and_right_edges(self):
        for x, expected in [(0, (255, 0, 0)), (1, (0, 0, 255))]:
            with self.subTest(x=x):
                pixel = self.render(self.wide, 1600, 480, x=x)
                self.assertColor(pixel(400, 240), expected)

    def test_portrait_top_and_bottom_edges(self):
        for y, expected in [(0, (255, 0, 0)), (1, (0, 0, 255))]:
            with self.subTest(y=y):
                pixel = self.render(self.tall, 480, 960, y=y)
                self.assertColor(pixel(400, 240), expected)

    def test_contain_preserves_both_halves_with_black_bars(self):
        pixel = self.render(self.wide, 1600, 480, fit="contain")
        self.assertColor(pixel(400, 30), (0, 0, 0))
        self.assertColor(pixel(100, 240), (255, 0, 0))
        self.assertColor(pixel(700, 240), (0, 0, 255))
        self.assertColor(pixel(400, 450), (0, 0, 0))

    def test_stretch_has_no_padding(self):
        pixel = self.render(self.wide, 1600, 480, fit="stretch")
        self.assertColor(pixel(100, 20), (255, 0, 0))
        self.assertColor(pixel(700, 450), (0, 0, 255))

    def test_zoom_keeps_center_alignment(self):
        pixel = self.render(self.wide, 1600, 480, zoom=2)
        self.assertColor(pixel(20, 240), (255, 0, 0))
        self.assertColor(pixel(780, 240), (0, 0, 255))

    def test_invalid_numbers_and_options_are_rejected(self):
        for body in [{"x": math.nan}, {"zoom": math.inf}, {"y": -1}, {"fps": 60}, {"fit": "unknown"}]:
            with self.subTest(body=body), self.assertRaises(ValueError):
                server.validated_options(body, {"duration": 2})

    def test_audio_requires_explicit_boolean_true(self):
        for value, expected in [(False, False), ("false", False), ("true", False), (True, True)]:
            with self.subTest(value=value):
                self.assertEqual(server.validated_options({"audio": value}, {"duration": 2})["audio"], expected)


class ExportTests(unittest.TestCase):
    """Run the real encoder; only replace device delivery, which is checked on hardware separately."""
    def test_optional_audio_tracks_and_output_format(self):
        with tempfile.TemporaryDirectory(prefix="lx04-export-") as folder, ExitStack() as stack:
            data = Path(folder)
            source = data / "audio.mp4"
            server.run([server.find_tool("ffmpeg"), "-v", "error", "-y", "-f", "lavfi", "-i",
                        "testsrc2=size=320x240:rate=15:duration=2", "-f", "lavfi", "-i",
                        "sine=frequency=440:sample_rate=44100:duration=2", "-c:v", "libx264",
                        "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", source])
            stack.enter_context(mock.patch.object(server, "DATA", data))
            stack.enter_context(mock.patch.object(server, "get_source", return_value={"path": str(source), "title": "test"}))
            stack.enter_context(mock.patch.object(server, "device_status", return_value={"connected": True, "available": 1 << 30}))
            for method in ("ensure_installed", "sync_manifest", "player_command"):
                stack.enter_context(mock.patch.object(server, method))
            stack.enter_context(mock.patch.object(server, "adb", return_value=mock.Mock(stdout="")))
            for keep_audio in (False, True):
                with self.subTest(audio=keep_audio):
                    jid = "test-audio-" + str(keep_audio)
                    server.JOBS[jid] = {}
                    try:
                        item = server.import_wallpaper(jid, "test", {"duration": 1, "fps": 15, "audio": keep_audio})
                        info = server.probe(data / "exports" / item["file"])
                        self.assertEqual((info["width"], info["height"], info["codec"]), (800, 480, "h264"))
                        self.assertAlmostEqual(info["duration"], 1, delta=.1)
                        self.assertEqual(info["audio"], keep_audio)
                    finally:
                        del server.JOBS[jid]


if __name__ == "__main__":
    unittest.main(verbosity=2)
