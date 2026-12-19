"""Compare first post-turn and same-heading hold images. This measures differences, not truth."""
from pathlib import Path
import argparse
import json
import numpy as np
from PIL import Image


def read(path):
    with Image.open(path) as im:
        return np.array(im.convert("RGB"), dtype=np.int16)


p = argparse.ArgumentParser(description=__doc__)
p.add_argument("run", type=Path)
folder = p.parse_args().run
report = json.loads((folder / "summary.json").read_text(encoding="utf-8-sig"))
if not (report["status"] == "complete" and report.get("exclusiveFullscreen") and report.get("foregroundActive")
        and report.get("inGameInputFocus") and report.get("turnResidencyComplete")
        and report.get("resolution") and report["resolution"] == report.get("requestedResolution")
        and report["resolution"] == report.get("displayDimensions")
        and report.get("fullscreenFocusFrameChecks", 0) > 0 and report.get("fullscreenFocusFailures") == 0):
    raise SystemExit("Invalid focused residency capture")
for first, hold in [("snap-first", "snap-hold"), ("return-first", "return-hold"),
                    ("spin-first", "spin-hold"), ("origin", "return-hold")]:
    a, b = ("residency-" + s for s in (first, hold))
    x, y = (read(folder / "screenshots" / (s + ".png")) for s in (a, b))
    delta = abs(x - y)
    maxchan = delta.max(axis=2)
    metrics = {}
    for key in [a, b]:
        view = report[key]
        lod = view["terrainLod"]
        metrics[key] = {k: lod.get(k) for k in ("worldCoverageFraction", "visibleReadyTiles",
                         "visibleSelectedTiles", "drawnTriangles", "meshFailures")}
    print(json.dumps({"pair": [first, hold], "meanAbsRgb": float(delta.mean()),
                      "pixels": int(maxchan.size), "pixelsMaxChannelDiffGe24": int((maxchan >= 24).sum()),
                      "p99MaxChannelDiff": float(np.percentile(maxchan, 99)), "terrain": metrics}))
print(json.dumps({"frameLoopMsBeforeReadback": {n: report["residency-" + n + "-loopMs"] for n in
      ("snap-first", "return-first", "spin-90", "spin-180", "spin-270", "spin-first")}}))
