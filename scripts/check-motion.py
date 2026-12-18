#!/usr/bin/env python3
"""Compare a transition recording with the app's own frame log.

Reads DIR/motion-MODE.{mp4,csv,pts} from record-motion.sh. Reports each transition's
duration, drawn steps and recorded frames, and saves contact sheets of consecutive
recorded frames. Frames are copied out of the recording, never generated.
"""
import bisect, csv, json, pathlib, statistics, subprocess, sys

folder = pathlib.Path(sys.argv[1]); mode = sys.argv[2] if len(sys.argv) > 2 else "light"
rows = list(csv.DictReader(open(folder / f"motion-{mode}.csv")))
pts = [float(x) * 1000 for x in open(folder / f"motion-{mode}.pts") if x.strip()]
draws = [(int(r["uptime_ms"]), tuple(int(r[k]) for k in ("left", "top", "right", "bottom"))) for r in rows if r["kind"] == "frame"]
marks = [(int(r["uptime_ms"]), r["kind"], r["name"]) for r in rows if r["kind"] != "frame"]

# The recorder's clock starts at its first frame. One constant offset must explain the
# whole recording: choose the one that puts most drawn frames next to a recorded one.
def misses(offset):
    total = 0
    for t, _ in draws:
        x = t + offset; i = bisect.bisect(pts, x)
        total += min(min((abs(pts[j] - x) for j in (i - 1, i) if 0 <= j < len(pts)), default=99), 25)
    return total
low = int(pts[0] - draws[0][0]); high = int(pts[-1] - draws[-1][0])
offset = min(range(min(low, high) - 50, max(low, high) + 50), key=misses)
fit = misses(offset) / len(draws)

phases = [(t, n) for t, k, n in marks if k == "phase"]
report = []
for (start, name), (stop, _) in zip(phases, phases[1:]):
    inputs = [(t, n) for t, k, n in marks if k == "input" and start <= t < stop]
    # A drag moves the palette under the finger. The transition is what follows the release.
    release = [t for t, n in inputs if n.startswith("up")]
    begin = release[-1] if release and "pen stroke" not in inputs[-1][1] else start
    moves = [d for d in draws if begin <= d[0] < stop]
    groups = []
    for d in moves:
        if groups and d[0] - groups[-1][-1][0] < 150: groups[-1].append(d)
        else: groups.append([d])
    for g in groups:
        if len(g) < 3: continue
        a, b = g[0][0], g[-1][0]
        seen = [p for p in pts if a + offset - 12 <= p <= b + offset + 30]
        gaps = [q - p for (p, _), (q, _) in zip(g, g[1:])]
        report.append(dict(transition=name, start_ms=a, duration_ms=b - a, drawn_steps=len(g), recorded_frames=len(seen),
            median_step_ms=statistics.median(gaps), longest_step_ms=max(gaps), first=g[0][1], last=g[-1][1],
            video_seconds=[round(seen[0] / 1000, 3), round(seen[-1] / 1000, 3)] if seen else None))
json.dump(dict(mode=mode, clock_offset_ms=offset, mean_clock_error_ms=round(fit, 2), recorded_frames=len(pts), transitions=report),
          open(folder / f"motion-{mode}.json", "w"), indent=1)
print(f"clock fit {fit:.1f} ms; {len(pts)} recorded frames")
for i, r in enumerate(report):
    print(f"{i} {r['transition']:40} {r['duration_ms']:4} ms  {r['drawn_steps']:3} drawn  {r['recorded_frames']:3} recorded  median {r['median_step_ms']:.0f}  longest {r['longest_step_ms']}")
    if "--sheets" not in sys.argv or not r["video_seconds"]: continue
    a, b = r["video_seconds"]
    count = r["recorded_frames"]
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", folder / f"motion-{mode}.mp4", "-vf",
        f"select='between(t,{a-.001},{b+.001})',scale=480:-2,tile=6x{-(-count//6)}:padding=4:color=gray", "-fps_mode", "passthrough",
        "-frames:v", "1", folder / f"{mode}-{i:02}.png"], check=True)
