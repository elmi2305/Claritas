"""Compare matched full-world control/candidate frames and exact resident layer payloads."""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image


def load(folder, file):
    return json.loads((folder / file).read_text(encoding="utf-8-sig"))


def settings(manifest):
    pairs = dict(line.split("=", 1) for line in manifest["settings"].splitlines() if "=" in line)
    pairs.pop("maxWarmupSeconds", None)  # A timeout ceiling is not a readiness/camera change.
    return pairs


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("control", type=Path)
    p.add_argument("candidate", type=Path)
    args = p.parse_args()
    dirs = (args.control, args.candidate)
    a, b = [load(d, "summary.json") for d in dirs]
    manifests = [load(d, "invocation.json") for d in dirs]
    for s in (a, b):
        if not (s["status"] == "complete" and s["gradleExitCode"] == s["clientExitCode"] == 0
                and s["exclusiveFullscreen"] and s["foregroundActive"] and s["inGameInputFocus"]
                and s["fullscreenFocusFrameChecks"] > 0 and s["fullscreenFocusFailures"] == 0
                and s["resolution"] == s["requestedResolution"] == s["displayDimensions"]):
            raise SystemExit("Invalid focus, dimensions, process exit or run status")
    if (a["camera"] != b["camera"] or a["resolution"] != b["resolution"] or a["gpu"] != b["gpu"]
            or a["driver"] != b["driver"] or a["visualOnly"] != b["visualOnly"]
            or manifests[0]["fixtureHashes"] != manifests[1]["fixtureHashes"]
            or settings(manifests[0]) != settings(manifests[1])):
        raise SystemExit("Unmatched fixture, GPU, resolution, camera or renderer settings")
    key = "postTurnDetachedCensus" if a["visualOnly"] else "postSampleDetachedCensus"
    for role, s in zip(("control", "candidate"), (a, b)):
        census = s[key]
        tiles, allocated, nonzero = map(sum, zip(*census["byLevel"]))
        if not (tiles >= allocated >= nonzero and census["allocatedPayloadBytes"] == allocated * 2048):
            raise SystemExit("Inconsistent resident layer census")
        print(json.dumps({"role": role, "tiles": tiles, "allocated": allocated, "nonzero": nonzero,
                          "payloadBytes": allocated * 2048, "bytesAvoidedVsDenseSameTiles": (tiles-allocated)*2048,
                          "frameMs": {k: s[k] for k in ("medianFrameMs", "p95FrameMs", "p99FrameMs") if k in s}}))
    names = ["scene"]
    if a["visualOnly"]:
        if not a.get("turnResidencyComplete") or not b.get("turnResidencyComplete"):
            raise SystemExit("Missing actual first-turn witnesses")
        names += ["residency-" + stage for stage in ("origin", "snap-first", "snap-hold", "return-first",
                                                      "return-hold", "spin-first", "spin-hold")]
    for name in names:
        arr = []
        for d in dirs:
            with Image.open(d / "screenshots" / (name + ".png")) as im:
                arr.append(np.array(im.convert("RGB"), dtype=np.int16))
        delta = np.abs(arr[0] - arr[1])
        lod = [(s if name == "scene" else s[name])["terrainLod"] for s in (a, b)]
        print(json.dumps({"image": name, "differentPixels": int((delta.max(axis=2) != 0).sum()),
                          "pixelsWithChannelChangeGe24": int((delta.max(axis=2) >= 24).sum()),
                          "meanAbsRgb": float(delta.mean()), "coverage": [l["worldCoverageFraction"] for l in lod],
                          "submittedTriangles": [l["drawnTriangles"] for l in lod]}))


if __name__ == "__main__":
    main()
