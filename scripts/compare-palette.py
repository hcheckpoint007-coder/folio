"""Compare the three landscape attention-note fixtures. Requires Python 3 and ffmpeg.

The references show the 8.1 palette, which 8.2 keeps as Comfortable tool sizes.
Capture with Pen & hand > Comfortable tool sizes turned on. The compact default
(68dp shelf and rail, 52dp minimized button) is smaller by design and is measured
in dp by CompactControlsTest, not against these windows.
"""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import subprocess


REFERENCES = {"A": "A-bottom.png", "B": "B-edge.png", "C": "C-minimized.png"}
PALETTES = {"A": (145, 735, 1440, 970), "B": (0, 100, 158, 980), "C": (15, 760, 188, 966)}
# Windows in the supplied reference coordinate space. Anchors are detected in
# both inputs independently. A missing color is a miss, never a zero error.
COMMON = {
    "library": ((39, 24, 104, 78), "dark"),
    "timestamp": ((580, 20, 1010, 80), "text"),
    "markup": ((1240, 10, 1340, 90), "yellow"),
    "compose": ((1482, 20, 1565, 82), "dark"),
    "heading": ((150, 145, 590, 248), "navy"),
    "body": ((160, 250, 690, 370), "navy"),
    "graph_axes": ((240, 375, 705, 568), "navy"),
    "review_question": ((800, 428, 1120, 495), "navy"),
}
TOOLS = {
    "A": {
        "grip": ((730, 752, 860, 806), "text"),
        "undo": ((215, 815, 299, 900), "text"),
        "pen_tip": ((414, 766, 462, 835), "dark"),
        "monoline_tip": ((506, 790, 541, 844), "text"),
        "marker": ((565, 785, 638, 915), "yellow"),
        "eraser": ((648, 795, 724, 876), "pink"),
        "lasso": ((737, 806, 813, 880), "dark"),
        "ruler_ticks": ((847, 804, 900, 947), "ticks"),
        "pencil_tip": ((908, 791, 970, 862), "dark"),
        "black": ((1020, 784, 1086, 854), "black"),
        "blue": ((1086, 782, 1149, 853), "blue"),
        "green": ((1149, 782, 1211, 853), "green"),
        "yellow": ((1020, 854, 1086, 925), "yellow"),
        "red": ((1086, 854, 1149, 926), "red"),
        "spectrum": ((1149, 854, 1211, 925), "spectrum"),
        "insert": ((1235, 810, 1293, 898), "dark"),
        "more": ((1300, 810, 1370, 898), "dark"),
    },
    "B": {
        "undo": ((30, 126, 116, 180), "text"),
        "pen_tip": ((73, 240, 142, 308), "dark"),
        "monoline_tip": ((81, 310, 130, 368), "text"),
        "marker": ((12, 367, 125, 441), "yellow"),
        "eraser": ((40, 442, 122, 503), "pink"),
        "lasso": ((63, 492, 128, 563), "dark"),
        "ruler_ticks": ((6, 585, 132, 629), "ticks"),
        "pencil_tip": ((83, 623, 130, 687), "dark"),
        "black": ((10, 690, 71, 758), "black"),
        "blue": ((61, 690, 140, 758), "blue"),
        "green": ((5, 748, 76, 810), "green"),
        "yellow": ((73, 748, 139, 806), "yellow"),
        "red": ((5, 803, 76, 871), "red"),
        "spectrum": ((73, 806, 139, 871), "spectrum"),
        "insert": ((10, 864, 69, 932), "dark"),
        "more": ((71, 864, 139, 932), "dark"),
    },
    "C": {"mini_pen": ((24, 745, 186, 966), "dark")},
}
MASKS = {
    "dark": lambda r, g, b: max(r, g, b) < 128,
    "black": lambda r, g, b: max(r, g, b) < 72,
    "spectrum": lambda r, g, b: max(r, g, b) - min(r, g, b) > 78,
    "text": lambda r, g, b: max(r, g, b) < 216,
    "ticks": lambda r, g, b: max(r, g, b) < 196,
    "navy": lambda r, g, b: g < 128 and b - r > 25,
    "yellow": lambda r, g, b: r > 205 and g > 150 and b < 135,
    "pink": lambda r, g, b: r > 178 and r - g > 19 and b > 138,
    "blue": lambda r, g, b: b > 165 and r < 100 and g < 175,
    "green": lambda r, g, b: g > 145 and r < 110 and b < 145,
    "red": lambda r, g, b: r > 183 and g < 106 and b < 110,
}


def dimensions(path):
    with path.open("rb") as stream:
        header = stream.read(24)
    if header[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"Expected PNG: {path}")
    return struct.unpack(">II", header[16:])


def ffmpeg(*args):
    return subprocess.check_output(["ffmpeg", "-nostdin", "-v", "error", "-y", *args])


def images(ref, capture, out, state, w, h):
    scale = f"scale={w}:{h}:flags=lanczos,format=rgb24"
    frames = [ffmpeg("-i", path, "-vf", scale, "-frames:v", "1", "-f", "rawvideo", "-")
              for path in (ref, capture)]
    graph = (f"[0:v]{scale},format=gbrp,split=3[r1][r2][r3];"
             f"[1:v]{scale},format=gbrp,split=3[a1][a2][a3];"
             "[r1]pad=iw+4:ih:color=0x808080[p];[p][a1]hstack[s];"
             "[r2][a2]blend=all_expr='(A+B)/2'[o];"
             "[r3][a3]blend=all_expr='min(255,3*abs(A-B))'[d]")
    outputs = []
    for label, name in (("s", "side-by-side"), ("o", "overlay"), ("d", "diff")):
        outputs.extend(["-map", f"[{label}]", "-frames:v", "1", "-pix_fmt", "rgb24",
                        "-update", "1", out / f"{state}-{name}.png"])
    ffmpeg("-i", ref, "-i", capture, "-filter_complex", graph, *outputs)
    return frames


def rows(frame, width, box):
    x0, y0, x1, y1 = box
    for y in range(y0, y1):
        yield frame[3*(y*width+x0):3*(y*width+x1)]


def region(frames, width, box):
    diff = channels = 0
    dark = [0, 0]
    for pair in zip(*(rows(frame, width, box) for frame in frames)):
        diff += sum(abs(a-b) for a, b in zip(*pair))
        channels += len(pair[0])
        for i, row in enumerate(pair):
            dark[i] += sum(r < 128 and g < 128 and b < 128 for r, g, b in zip(*[iter(row)]*3))
    return dict(window=box, mean_absolute_rgb_error=round(diff/channels, 3),
                dark_pixels=dark, dark_change_pct=change(*dark))


def change(before, after):
    return round(100*(after-before)/before, 2) if before else None


def bounds(frame, width, box, mask):
    match = MASKS[mask]
    points = [(x, y) for y, row in enumerate(rows(frame, width, box), box[1])
              for x, rgb in enumerate(zip(*[iter(row)]*3), box[0]) if match(*rgb)]
    if not points:
        return None, 0
    xs, ys = zip(*points)
    return [min(xs), min(ys), max(xs), max(ys)], len(points)


def measure(frames, w, h, box, mask):
    (first, count), (second, found) = (bounds(frame, w, box, mask) for frame in frames)
    result = dict(mask=mask, window=box, bounds=[first, second], area_px=[count, found],
                  area_change_pct=change(count, found), within_one_percent=False)
    if first and second:
        offsets = [a-b for a, b in zip(second, first)]
        center = [(offsets[i]+offsets[i+2])/2 for i in (0, 1)]
        result.update(edge_delta_px=offsets, center_delta_px=center,
                      within_one_percent=all(abs(d) <= 0.01*size for d, size in zip(offsets, (w, h, w, h))))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("refdir", "actualdir", "outdir"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    args.outdir.mkdir(parents=True, exist_ok=True)
    report = {
        "method": [
            "Left or first is reference. Right or second is capture scaled to reference pixels using Lanczos.",
            "Overlay averages RGB. Diff is absolute channel error multiplied by three and clipped to 255.",
            "Windows exclude right and bottom. Detected bounds include both edges. Deltas are capture minus reference.",
            "The 1% check uses each detected edge against the corresponding frame dimension. Missing anchors fail.",
            "Regions are fixed crops, with dark defined as all RGB channels below 128. RGB error scale is 0 to 255.",
            "These masks measure visible marks only. View bounds and hit targets require separate checks.",
        ],
        "states": {},
    }
    for state, name in REFERENCES.items():
        ref, capture = args.refdir / name, args.actualdir / f"{state}.png"
        w, h = dimensions(ref)
        if (w, h) not in ((1586, 992), (1585, 992)):
            parser.error(f"Unexpected reference dimensions for {ref}")
        frames = images(ref, capture, args.outdir, state, w, h)
        boxes = {"header": (0, 0, w, 100), "palette": PALETTES[state], "content": (160, 120, 1450, 650)}
        regions = {k: region(frames, w, box) for k, box in boxes.items()}
        anchors = {k: measure(frames, w, h, *spec) for k, spec in {**COMMON, **TOOLS[state]}.items()}
        misses = [k for k, a in anchors.items() if not a["within_one_percent"]]
        report["states"][state] = dict(
            reference_size=[w, h], capture_size=dimensions(capture),
            sha256=[hashlib.sha256(p.read_bytes()).hexdigest() for p in (ref, capture)],
            regions=regions, anchors=anchors, misses=misses)
        print(state, "outside tolerance or missing", misses)
    (args.outdir / "metrics.json").write_text(json.dumps(report, indent=2)+"\n", encoding="utf-8")


if __name__ == "__main__":
    main()
