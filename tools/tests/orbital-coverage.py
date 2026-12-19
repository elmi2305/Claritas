"""Compare one physical centre sample with 16 rendered positions inside the pixel.

Optional --candidate is a matched runtime screenshot, not a resized reference.
Reports absolute RGB-channel error (0..255) separately for pixels that change
between subpixel positions and those that do not. These metrics describe one pose.
"""
import argparse
from pathlib import Path
import numpy as np
from PIL import Image


def arr(path, box=None):
    with Image.open(path) as image:
        if box is not None:
            image=image.crop(box)
        return np.asarray(image.convert("RGB"), dtype=np.float32)


def mean_error(a,b,mask):
    return float(np.abs(a-b).mean(axis=2)[mask].mean()) if np.any(mask) else 0.0


def analyze(folder,box,candidate):
    folder=folder / "screenshots"
    base=arr(folder/"scene.png")
    repeat=arr(folder/"coverage-centre-repeat.png")
    x0,y0,x1,y1=box
    assert 2<=x0<x1<=base.shape[1]-2 and 2<=y0<y1<=base.shape[0]-2
    cut=np.s_[y0:y1,x0:x1]
    buf=np.stack([arr(folder/f"coverage-{i:02}.png",box) for i in range(16)])
    reference=buf.mean(axis=0)
    centre=base[cut]
    stable=np.abs(centre-repeat[cut]).max(axis=2)<=2
    mixed=(buf.max(axis=0)-buf.min(axis=0)).max(axis=2)>=20
    var=mixed & stable
    print("ROI",box,"stable",int(stable.sum()),"/",stable.size,
          "changing with sample position",int(var.sum()))
    print("single centre mean abs channel error",round(mean_error(centre,reference,stable),3),
          "mixed pixels",round(mean_error(centre,reference,var),3))
    rotated=[1,7,8,14]
    four=buf[rotated].mean(axis=0)
    holdout=np.delete(buf,rotated,axis=0).mean(axis=0)
    print("4-position independent held-out error base/4",round(mean_error(centre,holdout,stable),3),
          round(mean_error(four,holdout,stable),3))
    thumb=Image.fromarray(np.uint8(reference.clip(0,255).round()))
    thumb.save(folder/"coverage-4x4-ROI.png")
    Image.fromarray(np.uint8(centre)).save(folder/"coverage-centre-ROI.png")
    if candidate is not None:
        alternative=arr(candidate)[cut]
        print("candidate mean abs channel error",round(mean_error(alternative,reference,stable),3),
              "mixed pixels",round(mean_error(alternative,reference,var),3))
        solid=(~mixed)&stable
        print("solid reference pixels",int(solid.sum()),"base/candidate error",
              round(mean_error(centre,reference,solid),3),round(mean_error(alternative,reference,solid),3))
    # Width of a real feature from stable area coverage, not a choice of blur strength.
    print("repeat control mean abs channel error",round(mean_error(centre,repeat[cut],stable),3))


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report",type=Path)
    parser.add_argument("--roi",type=int,nargs=4,default=[720,560,1200,875])
    parser.add_argument("--candidate",type=Path)
    args=parser.parse_args()
    analyze(args.report,args.roi,args.candidate)
