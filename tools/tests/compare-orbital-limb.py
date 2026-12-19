"""Compare matched RGB captures of a globe against a clear sky (Pillow).

Measures the silhouette, the first eight pixels inside it, and land/water
well inside it. Requires sky at the left and right edges: this isn't
a general screenshot comparison or a benchmark for frame time.
"""
import argparse
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageOps, ImageStat


def globe(image):
    # A tangent view has a vertical sky gradient, unlike a nadir capture.
    left = image.crop((0, 0, 1, image.height))
    right = image.crop((image.width-1, 0, image.width, image.height))
    if max(m for _, m in ImageChops.difference(left, right).getextrema()) > 4:
        raise ValueError("expected matching clear sky at the left and right edges")
    channels = ImageChops.difference(image, left.resize(image.size, Image.Resampling.NEAREST)).split()
    strength = ImageChops.lighter(ImageChops.lighter(*channels[:2]), channels[2])
    result = strength.point(lambda value: 255 if value > 4 else 0)
    if not result.getbbox() or result.histogram()[0] < image.width:
        raise ValueError("no isolated globe and sky found")
    # At satellite scale some material samples are almost exactly sky-coloured.
    # A projected globe is convex, so use the row envelope, not those interior
    # pixels, to identify its actual outer silhouette.
    envelope = Image.new("L", image.size)
    draw = ImageDraw.Draw(envelope)
    for y in range(image.height):
        span = result.crop((0, y, image.width, y+1)).getbbox()
        if span:
            draw.line((span[0], y, span[2]-1, y), fill=255)
    return envelope


def erode(mask, steps):
    for _ in range(steps):
        mask = mask.filter(ImageFilter.MinFilter(3))
    return mask


def metrics(before, after):
    if before.size != after.size:
        raise ValueError("capture sizes do not match")
    a, b = globe(before), globe(after)
    print("silhouette mismatch pixels:", ImageChops.difference(a, b).histogram()[255])
    shared = ImageChops.darker(a, b)
    inner = erode(shared, 8)
    delta = ImageChops.difference(before, after)
    max_delta = ImageChops.lighter(ImageChops.lighter(*delta.split()[:2]), delta.split()[2])
    for label, mask in (("sky", ImageOps.invert(ImageChops.lighter(a, b))),
                        ("rim 0-8 px", ImageChops.subtract(shared, inner)),
                        ("interior >64 px", erode(inner, 56))):
        count = mask.histogram()[255]
        if not count:
            print(label + ": no samples")
            continue
        hist = max_delta.histogram(mask)
        print(f"{label}: {count} pixels; {count-hist[0]} changed; "
              f"mean max-channel difference {ImageStat.Stat(max_delta, mask).mean[0]:.2f}/255")
        if label.startswith("rim"):
            # Compare neighbouring terrain samples, never the sky boundary.
            pairs = ImageChops.darker(mask, ImageChops.offset(mask, 1, 0))
            ImageDraw.Draw(pairs).line((0, 0, 0, pairs.height-1), fill=0)
            contrast = []
            for frame in (before, after):
                luma = frame.convert("L")
                gradient = ImageChops.difference(luma, ImageChops.offset(luma, 1, 0))
                contrast.append(ImageStat.Stat(gradient, pairs).mean[0])
            print(f"  horizontal neighbour luma contrast: {contrast[0]:.2f} -> {contrast[1]:.2f}/255")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before")
    parser.add_argument("after")
    args = parser.parse_args()
    with Image.open(args.before) as before, Image.open(args.after) as after:
        metrics(before.convert("RGB"), after.convert("RGB"))
