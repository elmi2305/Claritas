# Claritas 0.5.2

## What’s new since 0.4.3

You can now see the whole Overworld from above, zoom in on a distant island and scroll back out without losing most of the detail you just loaded.

### Explore farther

- **Full World** takes you beyond the old 262,144-block view limit. Fly high enough and you can see the whole map. A rough view appears first, then sharpens in stages.
- **Curvature** lets you bend the horizon and adjust how pronounced the curve looks when using the shader renderer. Your builds and the way you move stay the same.
- **Satellite detail** lets you choose how sharp the view looks from high above without changing your ground-level settings. Auto follows your usual detail setting. Extreme takes longer to finish.
- **Teleport Wand** is in the Creative tools tab in locally hosted worlds. Left-click to jump to the spot you’re looking at. Right-click to return.

### Zoom in and keep the detail

- Choose **Zoom burst** to sharpen the first view sooner, or **Zoom priority** to keep filling in finer detail where you’re looking. Zoom priority remembers your zoom level and eases into the next one when you scroll.
- **Less blur when scrolling.** In a 32× to 16× test, about 90% of the sharpest terrain in the center used to lose detail. With the fix, only about 1% did. Scrolling from 16× to 8× brought that down from 96% to under 1%.
- **Steadier views when turning.** Nearby terrain stays detailed all around you, so looking back is less likely to leave you waiting for the same hillside to sharpen again.
- **Distant windmills** can now appear even beyond the area Minecraft has loaded. In singleplayer Full World, zoom in at least 8× to see saved windmills, including vertical ones.

### Terrain fixes and controls

- Reduced thin cracks across water and gaps where nearby ground meets distant terrain, especially when looking along a curved horizon.
- Distant islands and ridgelines are less likely to disappear into the ocean or look flattened while the view fills in.
- Floating buildings keep the open space underneath them. You can see the water below a sky base instead of a solid column of terrain.
- Roofs and foundations better match the blocks you built them from. Modded blocks with missing textures use their map colors when available.
- Press **F3 + ↑** to see which areas are still sharpening. Press it again to return to normal colors.

### How much faster?

In a Full World test, the initial view took **18 seconds instead of 46** to warm up, about **2.5× faster**. In a separate 16× test, **over 99%** of the nearby terrain sampled was at full block detail in under a second.

The warm-up test compared two development builds because 0.4.3 didn’t have Full World. The scrolling tests compared the same view before and after the 0.5.2 fix. Faster loading can cost FPS and use more memory.

### Where to start

Set Minecraft’s render distance to **Far**, then open **Options → Video Settings → LOD Settings**. **Balanced** is still the default. To try the faster zoom modes in singleplayer, stand still near the ground and hold a steady 16× or higher zoom for half a second. View distances of 4,096 blocks and above are experimental.
