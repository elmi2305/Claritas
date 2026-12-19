"""Find repeatable pixel changes from the benchmark's client-only entity off/on/off captures."""
import argparse
from pathlib import Path
from PIL import Image, ImageChops


def difference(a, b):
    r, g, b = ImageChops.difference(a, b).split()
    return ImageChops.lighter(ImageChops.lighter(r, g), b)


def components(mask):
    points = set()
    for y in range(mask.height):
        row = mask.crop((0, y, mask.width, y+1))
        bounds = row.getbbox()
        if bounds:
            px = row.load()
            points.update((x, y) for x in range(bounds[0], bounds[2]) if px[x, 0])
    groups = []
    while points:
        todo = [points.pop()]
        left, top = right, bottom = todo[0]
        n = 0
        while todo:
            x, y = todo.pop()
            n += 1
            left, right, top, bottom = min(left,x), max(right,x), min(top,y), max(bottom,y)
            for dx, dy in ((-1,0),(1,0),(0,-1),(0,1),(-1,-1),(-1,1),(1,-1),(1,1)):
                p = x+dx, y+dy
                if p in points:
                    points.remove(p)
                    todo.append(p)
        groups.append((n, (left,top,right+1,bottom+1)))
    return sorted(groups, reverse=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    folder = args.report / "screenshots"
    off, on, repeat = [Image.open(folder / name).convert("RGB") for name in
                       ("scene.png", "entities-on.png", "entities-off-repeat.png")]
    if not off.size == on.size == repeat.size:
        raise ValueError("unmatched captures")
    # Both controls must agree to within 2 RGB levels. The ON frame must differ
    # from both by >=8 in at least one channel; report locations as well as counts.
    stable = difference(off, repeat).point(lambda n: 255 if n <= 2 else 0)
    witness = ImageChops.darker(difference(off,on), difference(repeat,on)).point(lambda n: 255 if n >= 8 else 0)
    groups = components(ImageChops.darker(stable,witness))
    print("resolution",off.size,"stable control pixels",stable.histogram()[255],"persistent changed pixels",sum(n for n,_ in groups))
    print("largest connected footprints (pixels, bounding box):",groups[:12])
