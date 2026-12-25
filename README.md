# Claritas

Claritas is a client-side terrain renderer for Minecraft 1.6.4 with Better
Than Wolves Community Edition 3.1.1. It combines a modern OpenGL chunk renderer
with blocky level-of-detail (LOD) terrain beyond the native view distance.

See [what changed since 0.4.3](CHANGELOG.md).

## Use

Place the built Claritas JAR in the instance's `mods` directory in place of
Neodymium. Set the vanilla render distance to **Far**, then open **Options →
Video Settings → LOD Settings**. The default LOD distance is 512 blocks.
Overworld LOD supports singleplayer default, large-biome and superflat worlds.
Distances of 4096 blocks and above are experimental.

Under **Loading**, choose **Zoom burst** to sharpen the first layer of distant
terrain sooner or **Zoom priority** to accelerate later layers too. Both use
Balanced frame budgets. In singleplayer, hold a 16× or stronger zoom still for
half a second near the ground to activate the boost. Moving, turning or releasing
zoom stops it. Faster loading can lower FPS and use more terrain memory, especially
with Zoom priority. **Balanced** remains the default.

## Terrain detail

Press **F3 + ↑** in a world to switch between solid LOD colors and normal rendering.
Normal rendering is the default. Use `-Dneodymium.lod.detailColors=true` to start with colors on.
Native chunks keep their textures. Each fallback keeps its own color until finer tiles replace it.
The top-left key samples the visible world ten times a second. A 1x cell spans one
block per side, a 4x cell spans four, and each step doubles that width.

Detail follows distance from the camera and altitude. Turning can change which
jobs run first, while the target rings stay in place. **Satellite detail** blends
in between 8,192 and 32,768 blocks above the terrain envelope. **Auto** follows
the LOD detail preset. Low, Medium, High, Ultra and Extreme set a separate
satellite target. The old Full setting maps to Extreme.

At satellite height the quick preview fills in one layer at a time. Each pass
halves the cell width where more detail is needed. Extreme can take substantially
longer to finish than the first view takes to appear.

![LOD colors from L0 to L22 with cell widths in blocks](tools/lod-detail-colors.svg)

## Build

Follow the [Windows development setup](DEV-SETUP.md) to prepare the local BTW
development inputs and build the addon. The remapped runtime JAR and the source
JAR appear under `build/libs/`.

## Credits and license

Makamys created Neodymium. Arminias and BTW-Community contributors ported it
to Better Than Wolves and developed the initial LOD renderer. elmi2305
maintains Claritas and contributes to its renderer. See
[upstream revisions](third_party/NEODYMIUM.md).

Claritas is licensed under **LGPL-3.0-only**. See [LICENSE](LICENSE),
[COPYING.LGPL](COPYING.LGPL) and [COPYING.GPL](COPYING.GPL).
[GNU Trove](third_party/TROVE.md) is bundled under its own license.
