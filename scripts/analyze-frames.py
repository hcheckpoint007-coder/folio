"""Inspect Folio gfxinfo framestats and optionally correlate with Perfetto FrameTimeline.

Use on the paired files produced by check-frames.sh --presentation. Does not change
device settings. Missing or ambiguous tokens are explicitly left unmatched.
"""
import argparse
import csv
from collections import Counter, defaultdict
import io
from pathlib import Path
import re
import subprocess


def frames(log):
    header = None
    for line in log.splitlines():
        if line.startswith("Flags,FrameTimelineVsyncId,"):
            header = line.rstrip(",").split(",")
        elif header and line.startswith("0,"):
            values = line.rstrip(",").split(",")
            if len(values) != len(header):
                raise ValueError("Incomplete frame row")
            yield dict(zip(header, map(int, values)))


def scheduler(trace, processor, package, row):
    """Inspect guest scheduling inside one exact window interval.

    Running is time scheduled by the guest, not proof of physical CPU service.
    Fence signals in this interval are system-wide, not attributable to a window.
    """
    start, end = row["IntendedVsync"], row["FrameCompleted"]
    query = f"""
        with clipped as (
          select case when t.tid=p.pid then 'UI' else t.name end as actor,
                 s.state state,
                 min(s.ts+s.dur,{end})-max(s.ts,{start}) as duration
          from thread_state s join thread t using(utid) join process p using(upid)
          where p.name='{package}' and (t.tid=p.pid or t.name='RenderThread' or t.name like 'CanvasInProgres%')
            and s.ts < {end} and s.dur>0 and s.ts+s.dur>{start}
        ), events as (
          select ts, name, lead(ts) over (order by ts) as next_ts
          from ftrace_event where ts between {start} and {end}
        )
        select actor as metric, state as detail, round(sum(duration)/1e6,3) as value
          from clipped group by actor,state
        union all
        select 'guest events', 'longest internal gap ms', round(max(next_ts-ts)/1e6,3)
          from events having count(*)>1
        union all
        select 'guest events', name, count(*) from events
          where name like 'dma_fence_%' group by name"""
    out = subprocess.check_output([processor, "--no-agent", "query", str(trace), query], text=True)
    items = list(csv.DictReader(io.StringIO(out)))
    if not items:
        print("No guest scheduling data for the longest window frame.")
        return
    print("Longest frame", row["FrameTimelineVsyncId"], "guest thread states in ms and system events")
    for item in items:
        print(item["metric"], item["detail"], item["value"])


def report(log, trace, processor, package, additional=(), diagnose=False, switches=()):
    logs = [log, *additional]
    rows = [row for data in logs for row in frames(data)]
    if not rows:
        raise ValueError("No usable frames.")
    total = sum(int(re.search(r"Total frames rendered: *(\d+)", data)[1]) for data in logs)
    flagged = sum(int(re.search(r"Janky frames: *(\d+)", data)[1]) for data in logs)
    print("gfxinfo", flagged, "of", total, "flagged")
    if total != len(rows):
        print("Only raw records with Flags=0 are eligible for matching",
              f"({len(rows)} rows vs {total} aggregate frames).")
    # A stall can extend the following deadlines. Also inspect the raw clock.
    completed = sorted((r for r in rows if r["FrameCompleted"] >= r["IntendedVsync"] > 0),
                       key=lambda r: r["FrameCompleted"] - r["IntendedVsync"])
    if completed:
        durations = [(r["FrameCompleted"] - r["IntendedVsync"]) / 1e6 for r in completed]
        print("Raw elapsed ms p50 / p95 / p99 / max",
              *[round(durations[(len(durations) * p - 1) // 100], 3) for p in (50, 95, 99, 100)])
        print("Over 50 ms", sum(d > 50 for d in durations), "over 100 ms", sum(d > 100 for d in durations))
        print("From intended vsync (ms): input / sync queued / sync start / issue / submit / swap end / GPU / complete")
        for row in reversed(completed):
            if row is not completed[-1] and row["FrameCompleted"] - row["IntendedVsync"] <= 50_000_000:
                break
            print("Frame", row["FrameTimelineVsyncId"],
                  *[round((row[k] - row["IntendedVsync"]) / 1e6, 3) if row[k] > 0 else "unknown"
                    for k in ("HandleInputStart", "SyncQueued", "SyncStart", "IssueDrawCommandsStart",
                              "CommandSubmissionCompleted", "SwapBuffersCompleted", "GpuCompleted", "FrameCompleted")])
    if trace is None:
        print("No presentation trace supplied.")
        return
    ids = Counter(row["FrameTimelineVsyncId"] for row in rows)
    if not trace.stat().st_size:
        raise ValueError("Empty trace. Wait for Perfetto to finish writing.")
    query = f"""select surface_frame_token, present_type, jank_type,
        case when layer_name like '%CanvasInProgressStrokesRenderHelper%' then 'Ink'
             when layer_name like '%SurfaceView%' then 'SurfaceView'
             when layer_name like '%{package}/%' then 'Window'
             else 'Other' end as category, a.dur as duration_ns, a.ts as start_ns
        from actual_frame_timeline_slice a join process p using(upid)
        where p.name='{package}' and surface_frame_token is not null"""
    output = subprocess.check_output([processor, "--no-agent", "query", str(trace), query], text=True)
    # A single vsync token may appear on both the window and the Ink
    # helper. The latter has no package in its layer name. Report both,
    # but never substitute its timestamps for an app-window frame.
    by_id = defaultdict(list)
    groups = defaultdict(list)
    for item in csv.DictReader(io.StringIO(output)):
        token = int(item["surface_frame_token"])
        category = item.get("category") or "Window"
        groups[category, item["present_type"]].append((token, int(item.get("duration_ns") or -1)))
        if category == "Window":
            by_id[token].append(item)
    if not by_id:
        raise ValueError("No timeline records for this package.")
    for path in switches:
        start, end = [round(float(line.split()[0]) * 1e9) for line in path.read_text().splitlines()]
        if end <= start:
            raise ValueError(f"Invalid guest time interval in {path.name}")
        subset = [row for group in by_id.values() for row in group
                  if start <= int(row["start_ns"]) < end]
        if not subset or any(int(row["duration_ns"]) < 0 for row in subset):
            raise ValueError(f"No complete window coverage for {path.name}")
        peak = max(subset, key=lambda row: int(row["duration_ns"]))
        print(path.stem, "window events", len(subset),
              "late", sum(row["present_type"] == "Late Present" for row in subset),
              "dropped", sum(row["present_type"] == "Dropped Frame" for row in subset),
              "max ms", round(int(peak["duration_ns"]) / 1e6, 3), "token", peak["surface_frame_token"])
    counts = Counter()
    timing = Counter()
    for row in rows:
        token = row["FrameTimelineVsyncId"]
        matches = by_id.get(token, [])
        present = matches[0]["present_type"] if len(matches) == ids[token] == 1 else "Unmatched"
        if present != "Unmatched":
            timing[present, matches[0]["jank_type"]] += 1
        deadline = row["FrameDeadline"]
        if row["GpuCompleted"] <= 0 or row["CommandSubmissionCompleted"] <= 0:
            phase = "timestamp unavailable"
        elif row["CommandSubmissionCompleted"] >= deadline:
            phase = "late submission"
        elif row["GpuCompleted"] >= deadline:
            phase = "late GPU completion"
        else:
            phase = "inside HWUI budget"
        counts[phase, present] += 1
        if present not in ("Early Present", "On-time Present", "Unmatched"):
            print(token, present, matches[0]["jank_type"],
                  "submit / GPU / budget (ms)",
                  *[round((row[key]-row["IntendedVsync"])/1e6,3) for key in
                    ("CommandSubmissionCompleted","GpuCompleted","FrameDeadline")])
    for (phase, present), number in sorted(counts.items()):
        print(number, phase, "|", present)
    # Early presentation can still upset pacing. Keep all scheduler diagnoses.
    for (present, reason), number in sorted(timing.items()):
        print(number, present, "|", reason)
    coverage = Counter()
    for (_, present), n in counts.items():
        coverage[present] += n
    matched = len(rows) - coverage["Unmatched"]
    print("Matched", matched, "of", len(rows), "records.",
          "Late", coverage["Late Present"], "Dropped", coverage["Dropped Frame"])
    # A reset between bursts omits navigation and handoff transactions.
    # Show these too, without counting multiple layers as distinct frames.
    print("Entire recording including gaps between gfxinfo windows. Layer durations are not ink latency.")
    for (category, present), events in sorted(groups.items()):
        unique = {token for token, _ in events}
        slow_token, longest = max(events, key=lambda item: item[1])
        print(category, present, "events", len(events), "tokens", len(unique),
              "outside sampled windows", len(unique - ids.keys()), "max ms",
              round(longest / 1e6, 3) if longest >= 0 else "unknown", "token", slow_token)
    if not matched:
        raise ValueError("No matching frame tokens. Check trace and log are from the same run.")
    if diagnose and completed:
        token = completed[-1]["FrameTimelineVsyncId"]
        if ids[token] == 1 and len(by_id.get(token, ())) == 1:
            scheduler(trace, processor, package, completed[-1])
        else:
            print("Longest frame was unmatched. Skipping scheduler attribution.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("framestats", type=Path)
    parser.add_argument("trace", type=Path, nargs="?")
    parser.add_argument("--also", type=Path, nargs="+", default=[],
                        help="Other non-overlapping gfxinfo windows from the same recording")
    parser.add_argument("--switches", type=Path, nargs="+", default=[],
                        help="Paired guest uptime readings around each Quick Note command")
    parser.add_argument("--processor", default="trace_processor")
    parser.add_argument("--control", action="store_true")
    parser.add_argument("--scheduler", action="store_true", help="Summarize guest thread states for the longest matched frame")
    args = parser.parse_args()
    if args.scheduler and not args.trace:
        parser.error("--scheduler requires a Perfetto trace")
    report(args.framestats.read_text(), args.trace, args.processor,
           "studio.folio.control" if args.control else "studio.folio.tablet",
           [path.read_text() for path in args.also], args.scheduler, args.switches)
