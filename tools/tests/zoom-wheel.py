"""Compare detail at the same view rays before and after each wheel step."""
import json
from pathlib import Path
import sys

import numpy as np
from PIL import Image


def levels(path):
    with Image.open(path) as image:
        rgb = np.asarray(image.convert("RGB"), dtype=np.int32)
    packed = (rgb[:, :, 0] << 16) | (rgb[:, :, 1] << 8) | rgb[:, :, 2]
    result = np.full(packed.shape, -1, dtype=np.int8)
    for level, color in enumerate((0xff2020, 0x23ff38, 0x2040ff, 0xff42bd, 0xfff000,
                                   0x00ffff, 0x9d24ff, 0xff8100, 0x006357, 0xf9fbff)):
        result[packed == color] = level
    return result


def measure(root):
    report = json.loads((root / "summary.json").read_text(encoding="utf-8-sig"))
    for start, end in (("hold16", "down8"), ("up32", "down16")):
        key = f"continuity-{start}-3s"
        before = levels(root / "screenshots" / (key + ".png"))
        h, w = before.shape
        y, x = np.indices(before.shape)
        # Keep away from the legend, HUD and window edges.
        central = (x > w/12) & (x < 11*w/12) & (y > h*5/108) & (y < h*103/108)
        raw = (before == 0) & central
        if not raw.any():
            raise ValueError("No L0 witness. Check that LOD colors were enabled.")
        for time in ("150ms", "1s", "3s"):
            name = f"continuity-{end}-{time}"
            if report[key]["camera"] != report[name]["camera"]:
                raise ValueError("Camera moved between wheel stops")
            scale = report[name]["terrainLod"]["zoom"] / report[key]["terrainLod"]["zoom"]
            after = levels(root / "screenshots" / (name + ".png"))
            # Zoom scales the perspective projection around the screen center.
            # Subpixel rounding along silhouettes can cause small differences.
            rows = ((y + .5 - h/2) * scale + h/2).astype(int)
            cols = ((x + .5 - w/2) * scale + w/2).astype(int)
            lost = (after[rows, cols][raw] != 0).sum()
            print(root.name, end, time, f"L0 lost {lost}/{raw.sum()} ({lost/raw.sum():.2%})")


if __name__ == "__main__":
    for argument in sys.argv[1:]:
        measure(Path(argument))
