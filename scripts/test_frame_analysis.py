"""Small fixtures for the distinction between HWUI deadlines and presentation."""
import contextlib
import io
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch

report = runpy.run_path(str(Path(__file__).with_name("analyze-frames.py")))["report"]


def window(token, elapsed):
    header = ("Flags,FrameTimelineVsyncId,IntendedVsync,HandleInputStart,SyncQueued,SyncStart,"
              "IssueDrawCommandsStart,CommandSubmissionCompleted,SwapBuffersCompleted,"
              "GpuCompleted,FrameCompleted,FrameDeadline,")
    times = [1, 2, 4, 6, 7, 8, elapsed, elapsed, elapsed, 17]
    row = ",".join(map(str, [0, token] + [t * 1_000_000 for t in times]))
    return f"Total frames rendered: 1\nJanky frames: {int(elapsed >= 17)}\n{header}\n{row},\n"


class FrameAnalysis(unittest.TestCase):
    def analyze(self, logs, timeline=None, switches=()):
        out = io.StringIO()
        trace = None if timeline is None else Path(__file__)
        csv = "surface_frame_token,present_type,jank_type,category,duration_ns,start_ns\n" + (timeline or "")
        with contextlib.redirect_stdout(out), patch("subprocess.check_output", return_value=csv):
            report(logs[0], trace, "unused", "studio.folio.tablet", logs[1:], switches=switches)
        return out.getvalue()

    def test_shortcut_interval_excludes_ink_and_the_following_stroke(self):
        timeline = ("1,Late Present,App,Window,22000000,1000000000\n"
                    "1,Early Present,None,Ink,45000000,1000000000\n"
                    "2,Late Present,App,Window,89000000,1700000000\n")
        with patch.object(Path, "read_text", return_value="1.00 0.01\n1.70 0.02\n"):
            out = self.analyze([window(1, 22)], timeline, [Path("switch-1.txt")])
        self.assertIn("switch-1 window events 1 late 1 dropped 0 max ms 22.0 token 1", out)

    def test_outlier_survives_aggregation(self):
        out = self.analyze([window(t, 10) for t in range(100)] + [window(105,421)])
        self.assertIn("gfxinfo 1 of 101 flagged", out)
        self.assertIn("p50 / p95 / p99 / max 9.0 9.0 9.0 420.0", out)
        self.assertIn("Frame 105 1.0 3.0 5.0 6.0 7.0 420.0 420.0 420.0", out)
        self.assertIn("No presentation trace", out)

    def test_unmatched_and_dropped_are_distinct(self):
        out = self.analyze([window(t,19) for t in (1,2,3,4,4,5)],
                           "1,Early Present,Unknown Jank\n2,Dropped Frame,Dropped Frame\n"
                           "3,Late Present,Prediction Error\n4,Late Present,Unknown Jank\n")
        self.assertIn("Matched 3 of 6 records. Late 1 Dropped 1", out)
        self.assertIn("3 late GPU completion | Unmatched", out)

    def test_between_windows_and_multilayer_events_remain_visible(self):
        out = self.analyze([window(1,10)], "1,Early Present,None\n"
                           "7,Late Present,Prediction Error\n7,Late Present,Prediction Error\n"
                           "8,Dropped Frame,Dropped Frame\n")
        self.assertIn("Matched 1 of 1 records. Late 0 Dropped 0", out)
        self.assertIn("Late Present events 2 tokens 1 outside sampled windows 1", out)
        self.assertIn("Dropped Frame events 1 tokens 1 outside sampled windows 1", out)

    def test_same_token_on_three_layers_does_not_hide_late_ink(self):
        out = self.analyze([window(9,10)], "9,Early Present,None,Window,10000000\n"
                           "9,Late Present,App Deadline Missed,Ink,26999000\n"
                           "9,Late Present,Buffer Stuffing,SurfaceView,20000000\n")
        self.assertIn("Matched 1 of 1 records. Late 0 Dropped 0", out)
        self.assertIn("Ink Late Present events 1 tokens 1 outside sampled windows 0 max ms 26.999 token 9", out)
        self.assertIn("SurfaceView Late Present events 1", out)
        with self.assertRaisesRegex(ValueError, "No timeline"):
            self.analyze([window(9,10)], "9,Early Present,None,Ink,10000000\n")

    def test_unrelated_recording_fails(self):
        with self.assertRaisesRegex(ValueError, "No matching"):
            self.analyze([window(9,10)], "10,Early Present,Unknown Jank\n")


if __name__ == "__main__":
    unittest.main()
