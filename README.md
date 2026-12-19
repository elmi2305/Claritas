# Claritas

Claritas is a client-side terrain renderer for Minecraft 1.6.4 with Better
Than Wolves Community Edition 3.1.1. It combines a modern OpenGL chunk renderer
with blocky level-of-detail (LOD) terrain beyond the native view distance.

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
