#!/usr/bin/env python3
"""Read a trace made by MotionTraceTest and say where the pen toolbar jumps, stops dead, stands still or is there twice.

    python3 scripts/motion-report.py trace.csv [another.csv ...]

Speeds are in dp per millisecond between frames that were really drawn, so a slow computer shows as fewer frames and not as a false jump.
"""
import sys
from collections import defaultdict


def read(path):
    panel, tools, turns, metrics, info = defaultdict(list), defaultdict(lambda: defaultdict(list)), {}, defaultdict(list), {}
    for line in open(path):
        c = line.rstrip("\n").split(",")
        if c[0] == "panel": panel[c[1]].append((int(c[2]) / 1000, *map(float, c[4:8]), int(c[8])))
        elif c[0] == "tool": tools[c[1]][int(c[2]) / 1000].append((c[3], *map(float, c[4:9])))
        elif c[0] == "turn": turns[c[1]] = int(c[2]) / 1000
        elif c[0] == "metric": metrics[c[1]].append([int(x) / 1000 for x in c[2:8]])
        elif c[0] == "screen": info = dict(size=c[1], density=float(c[2]), hz=float(c[3]), label=c[4])
    return panel, tools, turns, metrics, info


def edges(f): return (f[1], f[2], f[1] + f[3], f[2] + f[4])


def pick(v, q): v = sorted(v); return v[min(len(v) - 1, int(q * len(v)))] if v else 0.0


def scene(frames, turn, d):
    """The speed of the fastest edge, frame by frame, and what happens to it where the direction is changed."""
    move = [f for i, f in enumerate(frames) if i == 0 or edges(f) != edges(frames[i - 1])]
    if len(move) < 3: return None
    v = []
    for a, b in zip(move, move[1:]):
        dt = max(b[0] - a[0], .5); v.append((b[0], [(q - p) / d / dt for p, q in zip(edges(a), edges(b))], dt))
    worst = max(max(abs(q - p) / d for p, q in zip(edges(a), edges(b))) for a, b in zip(move, move[1:]))
    out = dict(ms=move[-1][0] - move[0][0], frames=len(move), gap=max(b[0] - a[0] for a, b in zip(move, move[1:])), step=worst, layouts=frames[-1][5] - frames[0][5])
    # How the speed changes from one frame to the next, at its worst. A body with mass has no sudden changes.
    kick = [(max(abs(q - p) for p, q in zip(a[1], b[1])), b[0]) for a, b in zip(v, v[1:])]; out["kick"] = max(k for k, _ in kick)
    if turn:
        before = [x for x in v if x[0] <= turn + 1]; after = [x for x in v if x[0] > turn + 1]
        if before and after: out["before"] = max(map(abs, before[-1][1])); i = max(range(4), key=lambda k: abs(before[-1][1][k])); out["kept"] = before[-1][1][i] and after[0][1][i] / before[-1][1][i]; out["pause"] = after[0][0] - turn
    return out


def twice(frames):
    n = 0
    for tools in frames.values():
        seen = defaultdict(float)
        for name, *_, alpha in tools: seen[name] += alpha > .5
        n += any(v > 1 for v in seen.values())
    return n


def blink(frames):
    """Frames in which a tool that is there before and after is suddenly much fainter or stronger."""
    worst, name = 0.0, ""; last = {}
    for t in sorted(frames):
        now = {}
        for k, *_, a in frames[t]: now[k] = max(a, now.get(k, 0))
        for k in now.keys() & last.keys():
            if abs(now[k] - last[k]) > worst: worst, name = abs(now[k] - last[k]), k
        last = now
    return worst, name


for path in sys.argv[1:]:
    panel, tools, turns, metrics, info = read(path); d = info.get("density", 1); print(f"\n{path}\n{info.get('label')}: {info.get('size')} px, density {d}, {info.get('hz')} Hz")
    print(f"{'scene':9}{'ms':>6}{'frames':>7}{'longest gap':>12}{'largest step dp':>16}{'worst kick':>11}{'speed kept':>11}{'twice':>6}{'alpha jump':>11}{'layouts':>8}")
    for s in [k for k in panel if k not in ("start", "quiet")]:
        r = scene(panel[s], turns.get(s), d)
        if not r: print(f"{s:9}  too little movement"); continue
        b, who = blink(tools[s]); print(f"{s:9}{r['ms']:6.0f}{r['frames']:7d}{r['gap']:12.1f}{r['step']:16.1f}{r['kick']:11.2f}" + (f"{r['kept']:11.2f}" if "kept" in r else f"{'':11}") + f"{twice(tools[s]):6d}{b:8.2f} {who[:8]:9}{r['layouts']:3d}")
    m = [x for k, v in metrics.items() if k not in ("start", "quiet") for x in v]
    if m: total = [x[1] for x in m]; limit = 1000 / info.get("hz", 60); print(f"frames timed {len(total)}: median {pick(total, .5):.1f} ms, P95 {pick(total, .95):.1f}, P99 {pick(total, .99):.1f}, over {limit:.1f} ms: {sum(x > limit for x in total)}, over 700 ms: {sum(x > 700 for x in total)}; layout median {pick([x[3] for x in m], .5):.2f} ms, P95 {pick([x[3] for x in m], .95):.2f}; drawing P95 {pick([x[4] for x in m], .95):.2f}")
