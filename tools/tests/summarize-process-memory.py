"""Summarize process-specific Windows memory telemetry from a focused benchmark."""
import argparse
from datetime import datetime
import json
from pathlib import Path
from statistics import median


def instant(s):
    return datetime.fromisoformat(s.replace("Z", "+00:00"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("--trace", type=Path, help="Explicit launcher sidecar if packaging did not finish; check boundaries separately")
    args = parser.parse_args()
    summary = json.loads((args.run / "summary.json").read_text(encoding="utf-8-sig"))
    if (summary["status"] != "complete" or not summary.get("exclusiveFullscreen")
            or not summary.get("foregroundActive") or not summary.get("inGameInputFocus")
            or summary.get("fullscreenFocusFailures") != 0 or not summary.get("fullscreenFocusFrameChecks")
            or not summary.get("resolution") or summary["resolution"] != summary.get("requestedResolution")
            or summary["resolution"] != summary.get("displayDimensions")):
        raise SystemExit("Invalid or unverified focused run")
    path = args.trace or (args.run / "process-memory.jsonl")
    records = [json.loads(line) for line in path.read_text(encoding="utf-8-sig").splitlines() if line]
    if not records or any(r["pid"] != summary.get("gamePid") for r in records):
        raise SystemExit("Missing game PID or process samples from a different PID")
    start = instant(summary["sampleStartUtc"]) if summary.get("sampleStartUtc") else None
    end = instant(summary["sampleEndUtc"]) if summary.get("sampleEndUtc") else None
    def stats(rows):
        gpu = [r for r in rows if r["gpuRows"] and not r["counterError"]]
        if any(len({a["Name"] for a in r["gpuRows"]}) != len(r["gpuRows"]) for r in gpu):
            raise ValueError("Duplicate WDDM instances, refusing to sum")
        def bounds(xs):
            return {"peak": max(xs), "median": int(median(xs))} if xs else None
        return {
            "count": len(rows), "validGpuSamples": len(gpu),
            "workingSetBytes": bounds([r["workingSetBytes"] for r in rows]),
            "privateBytes": bounds([r["privateBytes"] for r in rows]),
            "dedicatedBytes": bounds([sum(a["dedicatedBytes"] for a in r["gpuRows"]) for r in gpu]),
            "sharedBytes": bounds([sum(a["sharedBytes"] for a in r["gpuRows"]) for r in gpu]),
            "physicalAdapters": sorted({a["Name"].split("_", 2)[-1] for r in gpu for a in r["gpuRows"]}),
        }
    print(json.dumps({"gamePid": summary["gamePid"], "gradleExitCode": summary.get("gradleExitCode"),
                      "traceFirstUtc": records[0]["startUtc"], "traceLastUtc": records[-1]["endUtc"],
                      "wholeSampledTrace": stats(records),
                      "settledTimingWindow": stats([r for r in records if start and end and
                                      start <= instant(r["startUtc"]) <= instant(r["endUtc"]) <= end])}, indent=2))


if __name__ == "__main__":
    main()
