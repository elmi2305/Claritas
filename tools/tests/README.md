# Renderer checks

For Zoom Priority, replay a fixed heading across the predictor cutoff and back.
Keep detail colors on for both runs. The pixel check maps the previous frame's
finest terrain into the new projection and reports the fraction that lost L0.
Expect small differences at silhouettes from pixel rounding.

```powershell
python tools/tests/zoom-wheel.py run/benchmarks/<control> run/benchmarks/<candidate>
```

Compile `LodOceanCapCheck` together with `LodMeshHeightSnapshotCheck` to check
floating roof and foundation materials, open air beneath the structure, and
the water below. `CacheRoundTripCheck` checks refresh of older sky samples.

For detail rings, compile `LodOverviewDetailCheck.java` and `LodCoverageSelectionCheck.java`
alongside `LodProjectionConeCheck.java`. They exercise radial splits at fixed positions,
the unzoomed seed bound, satellite preset migration and the HUD color lookup.
For an orbital replay, use the disposable Full World fixture at Y20,000,000 with
`-VisualOnly -VisualSingleView -VisualStartupCaptures -IndexSavedRegions -DirectIndexedSeeds`.
The `overview-before-L*` images show coverage as each new layer is admitted.
Use `-ValidationTurns` to compare `leavesPerLevel` and camera positions after rotation.
The subset of those leaves inside the viewport can change.

`WorldCurvatureCheck.java` verifies that terrain height follows the local sphere
normal at multiple strengths and altitudes, and that distant terrain does not
fold over the front of the globe. Run it against the current runtime classpath.
`SavedEntityRegionReaderCheck.java` verifies the two windmill variants and their
saved visual state against
`run/benchmark-fixtures/FW-SAVED-ENTITY-FAR-FLAT/region/r.0.5.mca`.

Pick the check that could catch a regression in the path you changed. For water, `LodOceanFixtureCheck` verifies the sampled surface height and water material against exposed columns in the saved Anvil fixture. After building with JDK 17 and generating the runtime classpath as shown below:

```powershell
$runtime=(Get-Content .local/check-classpath.txt -Raw).Trim()
$checks=(New-Item -ItemType Directory -Force .local/ocean-check).FullName
javac -proc:none -cp $runtime -d $checks tools/tests/LodMeshHeightSnapshotCheck.java tools/tests/LodOceanFixtureCheck.java
java -cp "$checks;$runtime" makamys.neodymium.lod.LodOceanFixtureCheck run/benchmark-fixture
```

`LodLoadingPriorityCheck` exercises actual low-altitude request admission beyond
the old near band, the reserved horizon share, projected world-height bounds and
zoom restoration in the real split predicate. `LodPartialCoverageCheck` samples
the spatial union of ready children and clipped fallback parents across negative
and positive roots, checking that every point is covered exactly once and that
yielded rollback removes failed child fragments. Live shader/GPU readback and
moving captures complement these headless checks.

`LodViewEdgePriorityCheck` uses independently projected viewport witnesses to
reject visible tiles with infinite work priority, including camera-plane-crossing
bounds whose centres lie behind the eye. The actual refill regression also checks
admission for such an edge tile. `FluidEdgeLodCheck` verifies the material policy
on water/lava faces, missing and populated chunks, disabled LOD and unknown cache
bounds; live merged-method probes verify fluid results and rendered-side flags.

Run with JDK17 from the repository root. Generated classes stay under ignored
`.local/`; these checks do not launch Minecraft or modify a world.

```powershell
javac -d .local/renderer-checks src/main/java/makamys/neodymium/lod/TerrainHorizon.java tools/tests/HorizonRayCheck.java
java -cp .local/renderer-checks makamys.neodymium.lod.HorizonRayCheck

# After ./dev.ps1 compile:
javac -cp build/classes/java/main -d .local/renderer-checks tools/tests/CacheRoundTripCheck.java
java -cp '.local/renderer-checks;build/classes/java/main' makamys.neodymium.lod.CacheRoundTripCheck
```

The skyline check independently intersects rays with solid boxes over the entire
camera tolerance. The cache check validates snapshot ownership, negative tile
coordinates, every serialized array, and concurrent readers/writers on a temporary
fixture. Runtime stress/rejoin tests are still required for cache scheduling.

`LodCommandRangeCheck.java` invokes only the pure indirect-range builder (no GL
calls), comparing ordered spans against an independent oracle. Run with the
compiled main runtime classpath. It covers 16-bit splitting, contiguous ranges,
empty ranges and boundaries between mesh origins. The test bypasses resource
construction; real GL and rebase screenshots remain required.

```powershell
./gradlew.bat -I tools/tests/runtime-classpath.gradle writeRendererCheckClasspath
$taskCheckClasspath=(Get-Content .local/check-classpath.txt -Raw).Trim()
java -cp $taskCheckClasspath tools/tests/LodCommandRangeCheck.java

javac -cp $taskCheckClasspath -d .local/renderer-checks tools/tests/LodKeyHashCheck.java
java -cp ".local/renderer-checks;$taskCheckClasspath" makamys.neodymium.lod.LodKeyHashCheck
```

The key check validates bijective mixing, raw-coordinate map/set behavior and
iterator removal against independent JDK collections, including aligned and
negative coordinates. It also measures folded-hash diversity on a fixed grid.

`HorizonCacheCheck.java` compares cached tile queries against uncached geometry,
including changes to the horizon owner/proof, GPU layout and mesh origin. Compile
it against the current worktree's compiled classes and use a separate output
directory, so an older standalone `TerrainHorizon.class` cannot shadow the build.
The independent ray test remains required; cache equivalence alone does not prove
the geometric occlusion test conservative.

`LodDrawSelectionCheck.java` compares the resumable draw-tree selector with an
independent recursive implementation, including missing tiles, native coverage,
provisional meshes, parent fallback/rollback, negative roots, requested radius
and exact output order. It needs only `LodMath.java` and `LodDrawSelection.java`.
Its operation limit forces yields inside traversal and fallback rollback.

`LodSolidPatchesCheck.java` checks the native 4×4 opaque-volume proofs against
an independent voxel oracle, with tunnels/overhangs and a bounded worst-case
scan. The ray check also validates horizons composed of many separate patches
against segment intersections with the union of their actual solid boxes.

`LodFaceRegionCheck.java` validates command reuse across mixed origins and camera
motion. It compares every accepted camera against the original float-rounded
face-mask formula, including fractional mesh bounds and negative coordinates.
GPU uploads/releases/compaction invalidate the shared command key; visibility
changes still require exact ordered tile identities. Full GL travel/zoom stress
remains required after command-cache changes.

`LodReadinessCheck.java` invokes the real readiness predicate with synthetic tile
and publication state, bypassing world/GL construction. It verifies complete
published geometry during maintenance and rejects partial GPU meshes, missing
radius, changed pose/lens, lost occluders, changed native ownership, water
coverage and fine meshes that have not reached the published drawable set.
This complements runtime zoom/rejoin qualification; it does not simulate world
generation or render an image.

`LodMeshScanCheck.java` exercises the real mesh scheduler over a large ineligible
list without GL calls. It checks deadline yields, continued cursor progress,
input changes during a partial pass and retention of mesh rebuild retry times.
`LodRefinementFrontierCheck.java` checks coarse-data gating against the actual
split method; provisional samples cannot advance the frontier, native handoff
and already refined branches remain usable, and camera altitude participates.

`LodUploadPressureCheck.java` invokes the actual GPU upload path without GL by
forcing an impossible allocation at the arena ceiling. Rejection must preserve
the old mesh, bounds, origin, layout revision and allocator state. A subsequent
empty replacement must retire its old range exactly once. Compile this check
against the updated `LodGpu` class; runtime memory/travel stress is still required.

`LodNativeColumnProofCheck.java` exercises the actual render-global column gate.
Dirty off-screen sections still block their own proof; unrelated columns and
clean entries do not. Negative chunk boundaries and the unchanged global native
coverage gate are checked separately. Runtime edit/temporal checks remain required.

`GpuBudgetCheck.java`, launched with `-Dneodymium.gpuBudgetMiB=64`, checks 50000
admission/retirement operations against an independent byte-count oracle. Retired
storage stays charged until completion; rejection does not mutate reservations.
The GL wrapper polls zero-timeout fences in normal frames. Actual fence lifetime,
low-budget deferral, world retirement and OS residency require runtime checks.

`NativeGpuProofCheck.java` invokes the actual section coverage predicate with
published mesh references. CPU-complete sections with unsent or retired passes
must not mask LOD or supply native horizon proofs. Uploaded, empty and foreign
chunk cases are covered. Memory-pressure and retry behavior require client runs.
Empty mesh placeholders with no polygons also count as empty. Boundary proofs
require the adjacent ring to be rebuilt/uploaded; far unrelated work may continue.

`HorizonEditInvalidationCheck.java` exercises the actual volume-membership
invalidation predicate without initializing the game's block registry. It keeps
10000 opacity-preserving changes and removals outside the proof, rejects a hole
inside it, and separately checks conservative unknown-packet invalidation. The
disposable-client edit probe remains required to verify the live block hooks.

`LodClipRangeCheck.java` checks conservative far-plane recovery against both the
requested GLU planes and exact clipping of the encoded float coefficients. It
covers 1000006 projections, including the largest LOD radii and projections
rounded to an infinite far plane. Compile it with `LodClipRange.java` alone.

`LodSelectionProofProgressCheck.java` exercises the real private selection step.
Native epoch changes retain completed private work; an opened proof policy still
cancels it immediately. The actual publication gate rejects missing native
ownership and unready occluder columns, ignoring unrelated native work. Runtime
movement/edit checks and refinement convergence remain necessary.

`LodUploadRetryCheck.java` drives the real result drain with rejected admission.
It checks retained result identity, old GPU geometry, pending flags, retry delay,
discard after origin changes, and backpressure when 48 results await upload.
The readiness check also rejects deferred native GPU geometry near the surface.
Required fallback parents remain eligible through their complete split ancestry;
stale descendant split bits cannot retain a result after an ancestor collapses.
The frontier check requires a complete GPU parent or complete native coverage,
so CPU samples alone cannot retire the only coarse coverage.

`LodDataRefillCheck.java` invokes the real refill entry point at ground and sky
heights. Both honor the 8 ms cooldown and stop when the sample-application queue
exceeds its cap; draining it permits requests again. The rendering path uses
remaining frame-work budget to refill at either height. Runtime convergence and
frame times must be measured separately.

`LodCoarseRequestFairnessCheck.java` invokes the real refill with a busy near
leaf and a distant coarse leaf containing the observed 64 exact centers. It
checks that the far leaf receives 16 requests and the near leaf 240 within the
unchanged 256-request limit. This distinguishes the starvation fix from merely
loading an untouched coarse leaf. `LodDataRefillCheck` also checks primitive-map
request expiry and negative retry/backoff timestamps at their strict boundaries.
The selection proof check also invokes actual draw admission across an unrelated
native epoch. Matching epochs cannot bypass an unready occluder; lost ownership,
a contracted far plane or a moved camera disable culling. The edit check rejects
cached scanned volumes after chunk identity, received revision or scan-height
changes, while retaining the existing precise mutation/packet invalidation tests.
`LodNativeCoverageStampCheck.java` invokes the actual private coverage cache,
checking 10000 repeated queries, explicit pass resets, 500 independent ownership/
level/water cases and preservation of public coverage until publication.
`LodUniformCoarseSampleCheck.java` rejects a difference in any of 14 raw arrays,
then compares 2000 fast coarse applications with full pyramid reduction across
levels 4–8, negative coordinates, changed materials and unknown surfaces.
`LodNestedSamplingCheck.java` fills parent grids from levels 6–14 and checks
that each child inherits 64 exact cells at the correct coordinates. It also
loads a version 17 cache, refreshes the old midpoint and verifies that adopting
a new representative preserves the correct ownership through cache writes.
`LodDensityNoiseCheck.java` uses the game runtime classpath and checks all three
prepared 5×17×5 noise groups against the legacy octave generator. It compares
4,800 fields across 20 seeds, signed world-edge coordinates and reused buffers.
`NativeFrustumCacheCheck.java` calls the actual section cache with a counting
camera-test stub. It checks 10000 unchanged queries, camera/projection revisions,
every mutable bounding coordinate, replacement boxes and newly nonempty sections.
Runtime turns and movement still verify integration with real camera snapshots.
`LodDiagnosticProofTargetCheck.java` checks actual diagnostic target eligibility.
Inactive cached proofs, replaced chunk objects and unloaded chunks cannot serve
as the live edit target after travel; the active current chunk is accepted.
`LodPageRangesCheck.java` compares 100000 page allocation/release operations with
an independent bitmap oracle, including largest free ranges, coalescing and
packed layout. `LodPageGroupingCheck.java` checks 94000 tiles across 1000 page/
origin layouts against independent groups, including identical local offsets on
different pages. Upload pressure checks now reject impossible mesh sizes, shared
budget growth and page compaction while preserving old page/address/layout;
empty replacements release the page exactly once. Live GL copy and draw checks
remain necessary.`LodClientSampleRecoveryCheck.java` invokes actual sample admission after removing
its fine CPU region. Older disk data must restore the retained newer client
snapshot, including its coarse pyramid. It also tests replay with a queued disk
request, capture quota exhaustion, packet invalidation, newer replacement data,
bounded LRU eviction and spatial pruning. It fails against the pre-fix manager
at authoritative fine-data recovery. The color fixture uses resolved water data
to avoid initializing Minecraft/Fabric or requiring a GL context.
