# Benchmarks

How Mobium is measured, and what it measured, on the development laptop, a desktop and players' machines (*Players'
results*). The release bar's benchmark part (`docs/releasing.md`) is decided with the numbers on this page. Raw data
(every run's CSV, the suite and comparison medians) is in
[btwonion/mobium-benchmarks](https://github.com/btwonion/mobium-benchmarks), one folder per round and players' files in
`players/`; it keeps only rounds that measure Mobium as it draws now. The laptop's rounds name the comparison files
`gatec-` (`compare-` now), their keys `gate_c_…` (`compare_…`), and vertex offload `+parts` in the setup names
(`+offload`).

## Tools

- **`benchmark/mobium-bench`** — a datapack that builds the scenes, also without Mobium. Regenerate it with
  `python3 benchmark/generate.py`; never edit the `.mcfunction` files by hand.
- **`/mobium bench <scene> <seconds> [setup]`** — hides the HUD, warms up for 5 s, records every frame, prints a summary
  and writes to `<game dir>/mobium-bench/`: `<scene>-<setup>-<yyyyMMdd-HHmmss>.csv` (one row per frame: frame time,
  every timer below, entity counts) and `summary.csv` (one row per run: averages, versions, `build` (the jar's commit,
  `git describe`), loader, backend, GPU, `driver`, `os`, monitor, video mode, window size, power, `gpu_mhz` and
  `gpu_throttle` (the GPU clock and the driver's throttle reasons, sampled each second, Linux sysfs only) and
  `throttled_frames`, the frames the game capped at 10 FPS because its window lost the focus; such a run warns in chat
  and does not count). A `summary.csv` with older columns is renamed to `summary-before-<timestamp>.csv`. `setup` is
  detected when omitted (`sodium` or `vanilla`, `+iris`, `+emf`, `+fa`); the run warns about anything that breaks the
  protocol (window size, battery, low-power profile, another setup than the instance's). `/mobium stop` aborts.
- **`/mobium suite [seconds] [runs] [scenes…]`** — a whole setup unattended (60 s, 3 runs, all seven scenes): builds
  each scene, waits until the world has settled, records, and rewrites `suite-<timestamp>.csv` with the medians after
  every run. Suite and comparison files end with `# throttled_runs,<n>` and `# build,<commit>`.
- **`/mobium compare <static_cache|vertex_offload> [seconds] [runs] [scene]`** — the module off and on in turn in one
  session (60 s, 3 runs each; `storage_room` for the static cache and `mob_pen_live` for vertex offload unless a scene
  is named), writing `compare-<timestamp>.csv` with medians, `# compare_module`, the frame with over without the
  module (`# compare_frame_with_over_without`, judged against the release bar's 1.03×) and the entity CPU work
  (`prepare` + `shadow_prepare`) without over with it (`# compare_cpu_without_over_with`; `bench/ModuleComparison.kt`).
- **`/mobium cachecost [seconds] [runs]`** — what the cached objects cost: `storage_room` with the cache, the same with
  the cache's draw calls skipped (setup `…+cache+nodraw`), and `control` with and without the cache, writing
  `cachecost-<timestamp>.csv` (`bench/CacheCost.kt`; *What each module achieved*). It and `/mobium compare` switch the
  module themselves, whatever the settings say.
- **`/mobium stages [seconds] [runs] [scene]`** — vertex offload's expand pass as a compute dispatch against the vertex
  stage,
  alternating; refused where vertex shaders cannot write storage buffers (and so on Vulkan).
- **`/mobium benchmark`** — the players' benchmark (README, *Benchmarks wanted*): the jar's built-in data pack "Mobium
  Benchmark" (`bench/BenchPack.kt`, never on by itself, `docs/vanilla-notes.md` §17), `storage_room` and
  `mob_pen_live` with Mobium off, on, on, off, 30 s per run, at fixed options (`bench/BenchOptions.kt`, put back at the
  end); writes `benchmark-<timestamp>.csv` with medians, `<scene>_speedup` and the machine (`# os`, `# driver`: §19).
  Refused outside a classic superflat overworld, without the pack, or when neither module can run. In dev
  environments `/mobium benchmark <seconds>` shortens the runs.
- **Setup names** get `+cache` and `+offload` (`+offload-vertex` in the vertex stage) while the modules run. Both are on
  by default; switch Mobium off in the settings or with the A/B key for vanilla numbers.
- **F3 entry `mobium:timings`** — the same timers averaged over 64 frames (they only run while shown or recording).
- **Prism instances** — `./gradlew :26.3-fabric:benchKit` (the setups' mods and the datapack), `./gradlew
  :26.3-fabric:runBenchWorld` (a ready world), then `python3 benchmark/prism_instances.py` creates or updates "Mobium
  Bench A–D" with mods, world, settings, the pinned shader pack and Fresh Animations (`--no-download` to skip), and
  `-Dmobium.bench.expect=<setup>`, so the suite and comparisons refuse the wrong packs. Re-run the first and last step
  after changing Mobium. The script refuses a kit not built from the checkout's current commit and a checkout behind its
  upstream (`--allow-behind`).

The game directory of the dev clients is `versions/26.3-fabric/run/` (Fabric) and `run/` (NeoForge); in a Prism
instance it is the instance's `minecraft/` folder.

### What the numbers mean

| Column | Meaning |
| --- | --- |
| `frame_ms` | Time between two game-loop iterations (`Minecraft.runTick`), i.e. the full frame including GPU waits |
| avg FPS | frames / total recorded time |
| 1% low | 1000 / mean frame time of the slowest 1% of frames (at least one frame) |
| p95 | 95th percentile frame time, nearest rank |
| `extract_entities` / `extract_block_entities` | `LevelExtractor.extractVisibleEntities` / `extractVisibleBlockEntities`: culling plus building render states (Sodium's block entity loop runs inside the latter) |
| `submit_entities` / `submit_block_entities` | `LevelRenderer.submitEntities` / `submitBlockEntities`: renderers turning states into submit records (includes the `setupAnim` that `LivingEntityRenderer` runs for its layers) |
| `pose_*` | `Model.setupAnim` inside `ModelFeatureRenderer.prepareModel` (EMF / Fresh Animations run here), split by who submitted the model |
| `tessellate_*` | `Model.renderToBuffer` inside `prepareModel`: walking the part tree and writing every vertex on the CPU |
| `prepare` | The level's whole prepare stage: pose + tessellate above, plus items, block models, text, sorting and the upload of all vertices |
| `draw` | CPU time issuing the level's feature draws (every phase, including the three OIT stages). GPU time is not measured; it shows up in `frame_ms` |
| `shadow` | Iris's whole shadow pass (`ShadowRenderer.renderShadows`): shadow terrain, entities, block entities and their draws, issued from inside the level render. 0 without a shader pack |
| `shadow_extract` / `shadow_submit` | Iris's own entity and block entity extraction and submit loops (`ShadowRenderer.extractVisibleEntities` / `extractVisibleBlockEntities`, `renderEntities` / `renderBlockEntities`) |
| `shadow_pose` / `shadow_tessellate_entities` / `shadow_tessellate_block_entities` | `setupAnim` and `renderToBuffer` as above, inside the shadow pass's prepare |
| `shadow_prepare` / `shadow_draw` | The shadow pass's prepare stage (pose and tessellate included) and its feature draws |

All timers are CPU wall-clock time on the render thread. The level timers count only the main level pass (not the hand,
the GUI or Iris's shadow pass); the `shadow_*` timers count Iris's shadow pass, and their stages are part of `shadow`.
See `docs/vanilla-notes.md` §0 for the stages.

What the shadow pass draws is up to the shader pack. Complementary Reimagined r5.9.3 at its defaults, as B and D run it
(`ENTITY_SHADOW` 1, also in its HIGH to ULTRA profiles), sets `shadowBlockEntities = false` in `shaders.properties`:
entities cast shadows, block entities do not, so `shadow_tessellate_block_entities` reads 0 there (0.000 ms in the
self-check's gallery, with the whole shadow pass at 2.0–2.8 ms). Its POTATO to MEDIUM profiles
(`ENTITY_SHADOW` -1) leave entities out as well; `ENTITY_SHADOW` 2 shadows both.

## Protocol

### World

The Prism instances already contain it as "Mobium Bench". To make it by hand:

1. Create a world: **Creative**, world type **Superflat** with the default *Classic* preset, seed **`mobium`**,
   commands on, structures on (the map wall needs villages to exist somewhere; the scene origin at x −3840, z −2816 is
   about 600 blocks from the nearest one).
2. Copy `benchmark/mobium-bench` into the world's `datapacks/` folder (or add it through *Data Packs* when creating
   the world) and run `/reload` if the world is already open.

### Settings (keep them identical for every run and write down anything that differs)

The Prism instances start with these settings (`options.txt` is only written when it does not exist yet).

| Setting | Value |
| --- | --- |
| Window | Fullscreen, 1920×1080 (on the development laptop: the external AOC monitor; the built-in panel is 1728×1080) |
| Render distance / simulation distance | 12 / 12 |
| FOV | 70 |
| VSync / max framerate | Off / unlimited |
| Entity distance | 100% |
| Improved transparency (OIT) | Off, unless a run says otherwise |
| Graphics preset | Note the preset in the results |
| F3 | Closed (the benchmark hides the HUD itself) |
| Inactivity FPS limit | Any; `/mobium bench` keeps vanilla's 60-second idle limit (30 FPS, later 10 FPS) from engaging while it records |
| Other programs | Closed; laptop on mains power |

### Setups

| Setup | Prism instance | Mods and resources | Detected as |
| --- | --- | --- | --- |
| A · Sodium | Mobium Bench A (Sodium) | Sodium, Mobium (Fabric API, Fabric Language Kotlin) | `sodium` |
| B · + Iris | Mobium Bench B (Sodium + Iris) | A + Iris with Complementary Reimagined r5.9.3 selected | `sodium+iris` |
| C · + EMF/ETF | Mobium Bench C (Sodium + EMF/ETF) | A + Entity Model Features, Entity Texture Features, Fresh Animations 1.11.1 enabled | `sodium+emf+fa` |
| D · All | Mobium Bench D (all) | A + B + C | `sodium+iris+emf+fa` |

`benchmark/prism_instances.py` installs and selects both packs. Complementary Reimagined is the heavy pack of the test
set. The light one is MakeUp - Ultra Fast 9.6 (Modrinth `makeup-ultra-fast-shaders`) at its defaults: shadows on,
and unlike Complementary its shadow pass draws block entities too, so it covers cached objects in Iris's shadow pass
(`docs/vanilla-notes.md` §24). It is in no setup and no self-check yet.

The mod versions are the ones in `versions/26.3-fabric/gradle.properties`. NeoForge is checked for parity, not
benchmarked.

### Scenes

| Scene | Contents | Function |
| --- | --- | --- |
| `mob_pen_static` | 500 mixed mobs (cows, villagers, zombies with helmets) with NoAI | `/function mobium-bench:mob_pen_static` |
| `mob_pen_live` | The same mobs with AI in 1×1 barrier pens, so walk animations run | `/function mobium-bench:mob_pen_live` |
| `storage_room` | 1,000 closed chests and 300 signs with text, every fourth with glowing coloured text | `/function mobium-bench:storage_room` |
| `map_wall` | 400 item frames with real filled maps (exploration maps), 120 shelves with three items each | `/function mobium-bench:map_wall` |
| `display_build` | 400 block displays (every other one turned 45°) and 100 item displays | `/function mobium-bench:display_build` |
| `item_drops` | About 1,070 dropped bamboo items covering the ground in view (an item every 0.6 blocks, within 22 blocks), stacks of 1, 4, 16 and 64 in turn, so each is drawn 1, 2, 2 or 5 times; they never merge, despawn or get picked up | `/function mobium-bench:item_drops` |
| `control` | Empty superflat, nothing to accelerate | `/function mobium-bench:control` |

Every function switches you to spectator mode, teleports you to the scene's camera position and rotation, and builds
the scene two seconds later in the same place (each scene replaces the previous one). Wait for "Scene … is ready".

### Running everything at once

`python3 benchmark/bench_full.py` does everything the release bar needs in one unattended run (about six and a half
hours; `--dry-run` for the checks and plans): it builds the bench kit (`benchKit`, plus `runBenchWorld` when the world
is missing), installs it with `prism_instances.py`, runs the smoke test on Vulkan (`bench_round.py --quick --api
vulkan`), then the round on Vulkan (A and C) unless the smoke test failed, then the round on OpenGL (A–D). Each round
pushes its data as it ends; a failed round does not stop the next. At the end it lists each step's outcome and the
release bar's benchmark numbers from both rounds: every `/mobium compare` of the plans, the frame with the module over
the frame without it, each at most 1.03×.

### Running a round unattended

`python3 benchmark/bench_round.py` runs setups A–D one after another without anyone at the keyboard (about four
hours; `A D` for some setups, `--dry-run` to see the plan, `--quick` for a smoke test: a short run of each kind
of command in the plans, which fails on a command that does not start or a run on the other API, not on throttled
runs). Before it
starts it checks mains power, an external monitor, that every instance has the bench kit's Mobium jar and that none of
them is running. For each setup it writes the plan (`PLANS` in the script: `/mobium suite`, `/mobium stages` and
`/mobium compare vertex_offload 60 3 item_drops` in A–D, `/mobium compare vertex_offload` in A, C and D,
`/mobium compare vertex_offload 60 3 control` in A and C, and in A also `/mobium stages 60 3 display_build` and
`/mobium compare static_cache 60 3 control`; on Vulkan below) to the instance's `mobium-bench/autorun` and starts the
instance with Prism's command line straight into the world. The game opens on the display the desktop chooses (the
laptop's own screen); as soon as it has started, before the world loads, Mobium (`bench/BenchAutorun.kt`) moves the
fullscreen window to the monitor whose name contains `--display` (default `AOC`) at 1920×1080. The first command waits
until the window is there (from the monitor the compositor shows it on, `docs/vanilla-notes.md` §29); the move is
repeated every 3 s, and after ten tries the setup stops without measuring and has to run again (`autorun-done`: "did
not reach the monitor"). On Vulkan under GNOME the window does not move off the laptop's screen: turn that screen off
for a Vulkan round.
Then it runs the commands in turn, writes `mobium-bench/autorun-done` (what it did, the window and display it measured
on, and when the window lost or regained focus) and closes the game. The script prints each focus change with the
keyboard or mouse input around it, from GNOME's idle monitor (`org.gnome.Mutter.IdleMonitor`, polled every 5 s): without
input a program took the focus, with input someone at the computer. Afterwards the script copies the round's files into
`<yyyy-mm-dd>-<machine>/<setup>/` of the data repository (`-<build>` appended when an earlier round of the day is
there), prints the medians, and commits and pushes the round. Runs with `throttled_frames` are named after each setup,
at the end and in the commit message; such a setup has to run again (`bench_round.py B`), as does a setup with a
command that did not start a run (`autorun-done`: "did not start a run"; the reason is in chat). Nobody may use the
computer while it runs: the game owns the monitor, anything else running costs frame time, and a click anywhere takes
the focus from the game, which then runs at 10 FPS.

`--api vulkan` runs the round on Minecraft's Vulkan renderer: setups A and C (about two hours), since B and D need
Iris, which draws no shader pack on Vulkan (`PLAN.md`, *Decisions*). Vulkan has no vertex-stage expand pass, so
`/mobium stages` is refused there; its plans are `/mobium suite`, `/mobium compare vertex_offload`,
`/mobium compare vertex_offload 60 3 item_drops` and `/mobium compare vertex_offload 60 3 control` in A and C, and in A
also `/mobium compare static_cache 60 3 control`. For each setup the script chooses the API in the instance's
`options.txt` as a player does in the video settings (`preferredGraphicsBackend`, with `startedCleanly`
set, since after an unclean start the game turns `vulkan` into `default`; `docs/vanilla-notes.md` §21) and puts the
old value back afterwards; without the option the round runs on OpenGL, set the same way. A game that fails to start
on the chosen API carries on with the other one without saying so: the script reads every run's `backend` from
`summary.csv`, names the runs on the other API like throttled ones, and such a setup has to run again. A Vulkan
round's folder is `<yyyy-mm-dd>-<machine>-vulkan`.

The data repository is [btwonion/mobium-benchmarks](https://github.com/btwonion/mobium-benchmarks); the raw-data
links below point into it. Its checkout sits next to this one (`../mobium-benchmarks`, or `--data`); the script
clones it when missing and pulls it before a round. If the commit fails at the end (for example
because the signing key is locked), the script prints the commands to finish by hand.

### Running a setup by hand

1. Start the setup's Prism instance on mains power, put the fullscreen window on a 1920×1080 monitor and open the
   "Mobium Bench" world.
2. `/mobium suite`. Check chat for warnings before you step away, then leave the computer alone until chat shows the
   medians (about 26 minutes). The HUD stays hidden until the very end: the last scene, `control`, is an empty field
   and looks finished, but it records for another three minutes. The result for a scene and setup is the median of
   the three runs.
3. Setup A only: `/mobium cachecost` for what the cached objects cost (about 16 minutes); `/mobium compare
   static_cache` gives the cache's speed-up in `storage_room` (about 7 minutes).
4. Do this for all four setups, then copy each instance's `minecraft/mobium-bench/` folder into
   `<yyyy-mm-dd>-<machine>/<setup>/` of the data repository (per-run CSVs gzipped), commit and push it there, and
   add the results to this page, or hand the folders to Claude Code.

By hand instead: `/function mobium-bench:<scene>`, wait for "Scene <scene> is ready" plus 10 seconds, then
`/mobium bench <scene> 60` three times without touching anything.

## Latest results

One round per machine, unattended (`bench_round.py`), fullscreen at the monitor's own resolution, uncapped, VSync off;
the static cache and vertex offload on, vertex offload's expand pass on OpenGL in the vertex stage in A and C and as a
compute dispatch in B and D (shader pack), as `ExpandPass.stage` chooses, and on Vulkan as a compute dispatch. The two
machines' frames do not compare with each other: CPU, GPU and resolution differ.

### Desktop: Ryzen 7 7800X3D, RTX 4070 Ti

Build **072b5d5-dirty**: 072b5d5 with changes to the bench commands only (Windows support), so it draws as 072b5d5.
`bench_full.py`: the round on Vulkan (A, C), then the round on OpenGL (A–D); no run lost the focus. Machine: AMD Ryzen 7
7800X3D, Nvidia GeForce RTX 4070 Ti (driver 566.14), 32 GB, Windows 11, fullscreen 2560×1440 at 240 Hz on the
VG27AQML1A; `summary.csv` records no GPU clock on Windows. Raw data:
[`2026-11-28-msi-desktop/`](https://github.com/btwonion/mobium-benchmarks/tree/main/2026-11-28-msi-desktop/) (OpenGL)
and
[`2026-11-28-msi-desktop-vulkan/`](https://github.com/btwonion/mobium-benchmarks/tree/main/2026-11-28-msi-desktop-vulkan/)
(Vulkan).

Every `/mobium compare` of both rounds (the module off and on in turn, medians of three 60-second runs; *CPU work* is
`prepare` + `shadow_prepare`); these are the release bar's numbers:

| Setup, API | Module | Scene | Frame without → with | With over without | CPU work without → with |
| --- | --- | --- | --- | --- | --- |
| A, OpenGL | vertex offload | `mob_pen_live` | 2.15 → 1.40 ms (466 → 715 FPS) | 0.652× | 1.33 → 0.58 ms, 2.31× lower |
| A, OpenGL | vertex offload | `item_drops` | 9.52 → 2.38 ms (105 → 421 FPS) | 0.250× | 7.29 → 0.33 ms, 22.1× lower |
| A, OpenGL | vertex offload | `control` | 0.47 → 0.47 ms (2,149 → 2,128 FPS) | 1.010× | – |
| A, OpenGL | static cache | `control` | 0.46 → 0.46 ms (2,168 → 2,167 FPS) | 1.000× | – |
| B, OpenGL | vertex offload | `item_drops` | 54.73 → 6.49 ms (18.3 → 154 FPS) | 0.119× | 47.89 → 0.70 ms, 68.5× lower |
| C, OpenGL | vertex offload | `mob_pen_live` | 7.23 → 6.26 ms (138 → 160 FPS) | 0.865× | 5.34 → 4.31 ms, 1.24× lower |
| C, OpenGL | vertex offload | `item_drops` | 11.53 → 2.32 ms (87 → 432 FPS) | 0.201× | 9.28 → 0.37 ms, 24.9× lower |
| C, OpenGL | vertex offload | `control` | 0.48 → 0.48 ms (2,092 → 2,066 FPS) | 1.012× | – |
| D, OpenGL | vertex offload | `mob_pen_live` | 14.38 → 8.20 ms (70 → 122 FPS) | 0.570× | 11.35 → 5.25 ms, 2.16× lower |
| D, OpenGL | vertex offload | `item_drops` | 53.48 → 6.51 ms (18.7 → 154 FPS) | 0.122× | 46.65 → 0.70 ms, 66.8× lower |
| A, Vulkan | vertex offload | `mob_pen_live` | 1.96 → 1.30 ms (511 → 769 FPS) | 0.664× | 1.29 → 0.57 ms, 2.25× lower |
| A, Vulkan | vertex offload | `item_drops` | 9.72 → 2.24 ms (103 → 446 FPS) | 0.231× | 7.58 → 0.31 ms, 24.1× lower |
| A, Vulkan | vertex offload | `control` | 0.34 → 0.34 ms (2,917 → 2,916 FPS) | 1.000× | – |
| A, Vulkan | static cache | `control` | 0.34 → 0.34 ms (2,951 → 2,963 FPS) | 0.996× | – |
| C, Vulkan | vertex offload | `mob_pen_live` | 7.28 → 5.76 ms (137 → 174 FPS) | 0.792× | 5.50 → 4.01 ms, 1.37× lower |
| C, Vulkan | vertex offload | `item_drops` | 10.92 → 2.29 ms (92 → 436 FPS) | 0.210× | 8.65 → 0.31 ms, 28.3× lower |
| C, Vulkan | vertex offload | `control` | 0.34 → 0.34 ms (2,922 → 2,931 FPS) | 0.997× | – |

- **The release bar's benchmark part holds on both APIs.** The highest ratio, 1.012× in C's `control` on OpenGL, is
  noise: its runs without vertex offload took 0.476–0.485 ms, those with it 0.476–0.489 ms (A's: 0.463–0.474 and
  0.465–0.470 ms).
- **The frame gains what the CPU saves**, in every setup, with the shader pack too: A's mob pen lost 0.76 ms of CPU work
  and 0.75 ms of frame, D's 6.10 and 6.18 ms, B's `item_drops` 47.2 and 48.2 ms. On the laptop the frame follows the GPU
  clock instead (*Frames between sessions follow the GPU clock*); the players' Nvidia GPUs behave like this desktop
  (*Players' results*).
- **With a shader pack the items are drawn twice:** Iris's shadow pass falls from 25.8 to 2.1 ms in B's `item_drops`
  and from 25.2 to 2.1 ms in D's, half of the CPU work vertex offload takes.
- **Extract and submit stay put with vertex offload on OpenGL:** in `item_drops` extract within ±0.01 ms and submit
  +0.00–0.04 ms (laptop: +0.5–1.6 ms together), Iris's `shadow_extract` 0.43 → 0.37–0.38 ms. So the laptop's rise is its
  shared power budget (*Extract and submit follow the CPU's clock*). On Vulkan `submit_entities` reads 0.06–0.08 ms
  higher with vertex offload in A's mob pen (0.17 → 0.23–0.25 ms in every run) and in A's and C's `item_drops`
  (1.12–1.14 → 1.22 ms, 1.19 → 1.25 ms), not in C's mob pen; Mobium runs the same code in submit either way.
- **Fresh Animations keeps C's gain small:** 3.3–3.7 ms of tessellation stay with vertex offload: EMF's animations
  inside `ModelPart.render`, the part walk and its pose math (*What vertex offload can take*). C's comparisons on
  OpenGL kept 3.6–3.7 ms, 0.35 ms more than its suite 20 minutes earlier and than on Vulkan (3.3–3.4 ms), hence the
  lower gain there (1.16× against 1.26×).

`/mobium stages` on OpenGL (compute and the vertex stage in turn, three 60-second runs each, medians in ms):

| Scene, setup | compute | vertex stage | vertex / compute |
| --- | --- | --- | --- |
| `mob_pen_live`, A | 1.389 | 1.411 | 1.015× |
| `display_build`, A | 0.800 | 0.796 | 0.995× |
| `mob_pen_live`, B (shader pack) | 4.023 | 4.015 | 0.998× |
| `mob_pen_live`, C | 6.260 | 6.247 | 0.998× |
| `mob_pen_live`, D (shader pack) | 8.222 | 8.246 | 1.003× |

On the Nvidia GPU the two stages cost the same, with and without a shader pack; in A's mob pen the vertex stage was
0.01–0.03 ms slower in each of the three pairs. The batch split that makes a dispatch expensive on Mesa's iris (*Vertex
offload's fixed cost*) has no counterpart here, so `ExpandPass.stage`'s choice does not matter on this GPU.

Suites: median of three 60-second runs per scene and setup, both modules on, ms per frame; extract, submit, pose and
tessellate add entities and block entities, *Shadow* is Iris's whole shadow pass.

| Scene | Setup | Avg FPS | 1% low | Avg ms | p95 ms | Extract | Submit | Pose | Tessellate | Prepare | Draw | Shadow | Shadow prepare |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| mob_pen_static | A | 722 | 466 | 1.38 | 1.61 | 0.24 | 0.20 | 0.06 | 0.35 | 0.56 | 0.02 | 0.00 | 0.00 |
| mob_pen_live | A | 706 | 412 | 1.42 | 1.66 | 0.25 | 0.20 | 0.06 | 0.36 | 0.58 | 0.02 | 0.00 | 0.00 |
| storage_room | A | 1,854 | 1,128 | 0.54 | 0.71 | 0.04 | 0.00 | 0.00 | 0.00 | 0.00 | 0.04 | 0.00 | 0.00 |
| map_wall | A | 292 | 172 | 3.42 | 3.78 | 0.70 | 0.30 | 0.00 | 0.00 | 1.53 | 0.50 | 0.00 | 0.00 |
| display_build | A | 1,269 | 631 | 0.79 | 0.98 | 0.30 | 0.05 | 0.00 | 0.00 | 0.06 | 0.02 | 0.00 | 0.00 |
| item_drops | A | 420 | 217 | 2.38 | 3.92 | 0.37 | 1.14 | 0.00 | 0.00 | 0.36 | 0.01 | 0.00 | 0.00 |
| control | A | 2,144 | 1,313 | 0.47 | 0.64 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 |
| mob_pen_static | B | 249 | 167 | 4.02 | 4.46 | 0.25 | 0.19 | 0.06 | 0.45 | 0.75 | 0.04 | 0.68 | 0.32 |
| mob_pen_live | B | 248 | 168 | 4.03 | 4.45 | 0.26 | 0.20 | 0.06 | 0.46 | 0.76 | 0.04 | 0.70 | 0.33 |
| storage_room | B | 333 | 179 | 3.00 | 4.14 | 0.03 | 0.00 | 0.00 | 0.00 | 0.00 | 0.11 | 0.11 | 0.00 |
| map_wall | B | 145 | 97 | 6.92 | 7.48 | 0.68 | 0.31 | 0.00 | 0.00 | 2.50 | 0.69 | 1.94 | 1.03 |
| display_build | B | 318 | 168 | 3.14 | 4.48 | 0.32 | 0.06 | 0.00 | 0.00 | 0.12 | 0.07 | 1.11 | 0.55 |
| item_drops | B | 154 | 124 | 6.49 | 7.00 | 0.42 | 1.18 | 0.00 | 0.00 | 0.36 | 0.02 | 2.06 | 0.35 |
| control | B | 365 | 202 | 2.74 | 3.99 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.11 | 0.00 |
| mob_pen_static | C | 173 | 129 | 5.77 | 6.50 | 0.25 | 1.19 | 0.15 | 3.30 | 3.89 | 0.02 | 0.00 | 0.00 |
| mob_pen_live | C | 173 | 122 | 5.79 | 6.49 | 0.25 | 1.21 | 0.15 | 3.31 | 3.90 | 0.02 | 0.00 | 0.00 |
| storage_room | C | 1,880 | 1,132 | 0.53 | 0.71 | 0.04 | 0.00 | 0.00 | 0.00 | 0.00 | 0.04 | 0.00 | 0.00 |
| map_wall | C | 284 | 166 | 3.52 | 3.89 | 0.71 | 0.30 | 0.00 | 0.00 | 1.60 | 0.51 | 0.00 | 0.00 |
| display_build | C | 1,150 | 586 | 0.87 | 1.04 | 0.35 | 0.07 | 0.00 | 0.00 | 0.07 | 0.02 | 0.00 | 0.00 |
| item_drops | C | 430 | 218 | 2.33 | 3.94 | 0.40 | 0.99 | 0.00 | 0.00 | 0.39 | 0.01 | 0.00 | 0.00 |
| control | C | 2,080 | 1,287 | 0.48 | 0.65 | 0.01 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 |
| mob_pen_static | D | 121 | 90 | 8.28 | 9.04 | 0.25 | 1.22 | 0.15 | 3.52 | 4.26 | 0.04 | 1.66 | 1.07 |
| mob_pen_live | D | 119 | 85 | 8.37 | 9.19 | 0.25 | 1.25 | 0.15 | 3.56 | 4.31 | 0.05 | 1.67 | 1.08 |
| storage_room | D | 335 | 179 | 2.99 | 3.90 | 0.04 | 0.00 | 0.00 | 0.00 | 0.00 | 0.11 | 0.11 | 0.00 |
| map_wall | D | 140 | 93 | 7.15 | 7.78 | 0.71 | 0.34 | 0.00 | 0.00 | 2.56 | 0.71 | 2.01 | 1.04 |
| display_build | D | 321 | 169 | 3.11 | 4.34 | 0.34 | 0.09 | 0.00 | 0.00 | 0.12 | 0.07 | 1.17 | 0.56 |
| item_drops | D | 154 | 118 | 6.49 | 7.11 | 0.45 | 1.24 | 0.00 | 0.00 | 0.36 | 0.02 | 2.14 | 0.35 |
| control | D | 368 | 203 | 2.72 | 3.97 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.11 | 0.00 |
| mob_pen_static | A, Vulkan | 801 | 452 | 1.25 | 1.40 | 0.23 | 0.21 | 0.06 | 0.37 | 0.56 | 0.01 | 0.00 | 0.00 |
| mob_pen_live | A, Vulkan | 781 | 426 | 1.28 | 1.45 | 0.24 | 0.23 | 0.06 | 0.37 | 0.56 | 0.01 | 0.00 | 0.00 |
| storage_room | A, Vulkan | 2,509 | 1,408 | 0.40 | 0.48 | 0.09 | 0.00 | 0.00 | 0.00 | 0.00 | 0.02 | 0.00 | 0.00 |
| map_wall | A, Vulkan | 328 | 178 | 3.04 | 3.32 | 0.67 | 0.33 | 0.00 | 0.00 | 1.58 | 0.22 | 0.00 | 0.00 |
| display_build | A, Vulkan | 1,390 | 661 | 0.72 | 0.85 | 0.38 | 0.05 | 0.00 | 0.00 | 0.06 | 0.01 | 0.00 | 0.00 |
| item_drops | A, Vulkan | 464 | 227 | 2.15 | 2.87 | 0.38 | 1.14 | 0.00 | 0.00 | 0.30 | 0.00 | 0.00 | 0.00 |
| control | A, Vulkan | 2,936 | 1,541 | 0.34 | 0.43 | 0.00 | 0.00 | 0.00 | 0.00 | 0.01 | 0.00 | 0.00 | 0.00 |
| mob_pen_static | C, Vulkan | 172 | 128 | 5.80 | 6.36 | 0.25 | 1.17 | 0.16 | 3.46 | 4.08 | 0.01 | 0.00 | 0.00 |
| mob_pen_live | C, Vulkan | 174 | 121 | 5.75 | 6.26 | 0.24 | 1.16 | 0.16 | 3.43 | 4.05 | 0.01 | 0.00 | 0.00 |
| storage_room | C, Vulkan | 2,507 | 1,372 | 0.40 | 0.49 | 0.11 | 0.00 | 0.00 | 0.00 | 0.00 | 0.02 | 0.00 | 0.00 |
| map_wall | C, Vulkan | 320 | 174 | 3.12 | 3.42 | 0.70 | 0.41 | 0.00 | 0.00 | 1.56 | 0.20 | 0.00 | 0.00 |
| display_build | C, Vulkan | 1,301 | 596 | 0.77 | 0.91 | 0.40 | 0.07 | 0.00 | 0.00 | 0.06 | 0.01 | 0.00 | 0.00 |
| item_drops | C, Vulkan | 429 | 216 | 2.33 | 3.83 | 0.41 | 1.25 | 0.00 | 0.00 | 0.33 | 0.00 | 0.00 | 0.00 |
| control | C, Vulkan | 2,907 | 1,542 | 0.34 | 0.43 | 0.00 | 0.00 | 0.00 | 0.00 | 0.01 | 0.00 | 0.00 | 0.00 |

- **Vulkan's frames are lower than OpenGL's in every scene but C's mob pens**, which are equal (5.75–5.80 against
  5.77–5.79 ms; separate sessions of one night): `control` 0.34 against 0.47 ms, A's mob pen 1.28 against 1.42 ms,
  `map_wall` 3.04 against 3.42 ms. Mobium's CPU stages are about the same on both (A's mob pen: `prepare` 0.56 against
  0.58 ms); the difference is in vanilla's backend.
- **`map_wall` is the slowest scene in A and B** (A 3.0–3.4 ms, B 6.9 ms): `prepare` 1.5–1.6 ms with the maps in
  frames, which stay vanilla (translucent; *Cost split per scene*), and with a shader pack the shadow pass prepares them
  again (`shadow_prepare` 1.0 ms).
- **With vertex offload, `item_drops`' largest CPU stage is submit** (1.0–1.25 ms against `prepare` 0.3–0.4 ms): one
  submit per drawn copy, which stays vanilla (*Dropped items*).
- **A's cached `storage_room` costs 1.16× `control`'s frame on OpenGL and 1.17× on Vulkan** (0.54 against 0.47 ms,
  0.40 against 0.34 ms), the GPU drawing the 1,300 objects included. No round on this machine measures `storage_room`
  without Mobium.

### Laptop: ThinkPad X9-14, Arc 140V

Build **a484d88**, fullscreen 1920×1080 on the AOC monitor, mains power. Setup B is from build b264421, which draws the
same and only adds `throttled_frames` to the bench; B's runs on a484d88 do not count, as its window lost focus halfway
(*Measurement pitfalls*). Machine: Lenovo ThinkPad X9-14 Gen 1, Intel Core Ultra 7 258V, Intel Arc 140V iGPU (`xe`, Mesa
26.2, OpenGL 4.6), 32 GB, Fedora 44. Raw data:
[`2026-11-12-thinkpad-x9/`](https://github.com/btwonion/mobium-benchmarks/tree/main/2026-11-12-thinkpad-x9/) (A, C, D)
and
[`2026-11-12-thinkpad-x9-b264421/`](https://github.com/btwonion/mobium-benchmarks/tree/main/2026-11-12-thinkpad-x9-b264421/)
(B).

#### Vertex offload off and on, same session

`/mobium compare vertex_offload` and `/mobium compare vertex_offload 60 3 item_drops` (vertex offload off and on in
turn, medians of three 60-second runs; *CPU work* is `prepare` + `shadow_prepare`):

| `mob_pen_live` | without vertex offload: frame / CPU work | with: frame / CPU work | frame | CPU work |
| --- | --- | --- | --- | --- |
| A (vertex stage) | 3.49 / 2.01 ms (287 FPS) | 3.26 / 1.10 ms (307 FPS) | 1.07× faster | 1.82× lower |
| C (vertex stage) | 9.93 / 5.97 ms (101 FPS) | 7.34 / 3.84 ms (136 FPS) | 1.35× faster | 1.55× lower |
| D (compute) | 73.35 / 17.80 ms (13.6 FPS) | 61.16 / 7.69 ms (16.4 FPS) | 1.20× faster | 2.31× lower |

| `item_drops` | without vertex offload: frame / CPU work | with: frame / CPU work | frame | CPU work |
| --- | --- | --- | --- | --- |
| A (vertex stage) | 12.02 / 8.77 ms (83 FPS) | 4.18 / 0.52 ms (239 FPS) | 2.88× faster | 16.9× lower |
| B (compute) | 85.82 / 46.38 ms (11.7 FPS) | 38.62 / 0.83 ms (25.9 FPS) | 2.22× faster | 55.6× lower |
| C (vertex stage) | 13.39 / 9.80 ms (75 FPS) | 4.19 / 0.48 ms (239 FPS) | 3.20× faster | 20.6× lower |
| D (compute) | 104.92 / 49.74 ms (9.5 FPS) | 61.13 / 0.98 ms (16.4 FPS) | 1.72× faster | 50.6× lower |

- **In A's mob pen the frame gains less than the CPU saves:** both sides ran at 700 MHz, the CPU work fell by 0.91 ms
  and the frame by 0.23 ms, so the frame with vertex offload waits for the GPU. The CPU saving is the same in every
  session, the frame follows the clock (*Frames between sessions follow the GPU clock*).
- **With a shader pack the items are drawn twice:** Iris's shadow pass falls from 25.8 to 4.0 ms in B and from 27.7 to
  4.4 ms in D, so most of the CPU work vertex offload takes is there.
- **Extract and submit read higher with vertex offload on in `item_drops`**, by 0.5–0.6 ms in A and C and by 1.2–1.6 ms
  in B and D (submit 1.5–1.8 → 2.1–2.4 ms, extract 0.4–0.5 → 0.6–1.2 ms), as in the dev client (*Dropped items*). The
  frames include it.

`/mobium stages` (compute and the vertex stage in turn, three 60-second runs each; ms per frame per run, the GPU clock
in MHz in brackets, and the ratio of the medians):

| Scene, setup | compute | vertex stage | vertex / compute |
| --- | --- | --- | --- |
| `mob_pen_live`, A | 3.37 (700), 3.39 (700), 3.03 (810) | 3.25 (700), 2.93 (845), 2.60 (1065) | 0.868× |
| `display_build`, A | 1.90 (775), 1.75 (953), 1.66 (1111) | 1.56 (1086), 1.62 (1021), 1.72 (895) | 0.927× |
| `mob_pen_live`, C | 7.69 (991), 7.64 (933), 7.62 (928) | 7.37 (847), 7.43 (900), 7.37 (843) | 0.965× |
| `mob_pen_live`, B (shader pack) | 29.76 (1394), 30.15 (1390), 28.78 (1472) | 29.99 (1445), 30.20 (1449), 31.94 (1364) | 1.015× |
| `mob_pen_live`, D (shader pack) | 56.60 (761), 62.35 (632), 53.49 (796) | 59.09 (707), 55.55 (817), 59.75 (722) | 1.044× |

- Without a shader pack the vertex stage is faster at the same or a lower GPU clock (A's mob pens by 0.12–0.14 ms at
  700 MHz, C's by 0.2–0.3 ms at 843–900 against 928–991 MHz, `display_build` by 0.03–0.10 ms): the 0.2 ms of GPU time
  per frame of *Vertex offload's fixed cost* below. The rest of A's ratio is the clock, which rose during the vertex
  stage's runs.
- With a shader pack the two are equal: the pairs disagree in sign and each run follows the GPU clock (D: compute
  53.5 ms at 796 MHz and 62.4 ms at 632 MHz, the vertex stage 55.6 ms at 817 MHz). So `ExpandPass.stage` keeps compute
  there.

#### Suites

Median of three 60-second runs per scene and setup, both modules on, ms per frame; extract, submit, pose and
tessellate add entities and block entities, *Shadow* is Iris's whole shadow pass.

| Scene | Setup | Avg FPS | 1% low | Avg ms | p95 ms | Extract | Submit | Pose | Tessellate | Prepare | Draw | Shadow | Shadow prepare | GPU MHz |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| mob_pen_static | A | 301 | 155 | 3.32 | 4.66 | 0.60 | 0.25 | 0.09 | 0.56 | 1.23 | 0.02 | 0.00 | 0.00 | 700–743 |
| mob_pen_live | A | 303 | 161 | 3.30 | 4.64 | 0.66 | 0.27 | 0.10 | 0.60 | 1.23 | 0.03 | 0.00 | 0.00 | 700–770 |
| storage_room | A | 573 | 270 | 1.74 | 2.51 | 0.13 | 0.00 | 0.00 | 0.00 | 0.01 | 0.05 | 0.00 | 0.00 | 868–911 |
| map_wall | A | 225 | 98 | 4.44 | 5.06 | 0.93 | 0.50 | 0.00 | 0.00 | 2.01 | 0.51 | 0.00 | 0.00 | 1515–1586 |
| display_build | A | 515 | 242 | 1.94 | 2.83 | 0.60 | 0.12 | 0.00 | 0.01 | 0.51 | 0.03 | 0.00 | 0.00 | 700 |
| item_drops | A | 226 | 104 | 4.43 | 6.88 | 0.61 | 2.05 | 0.00 | 0.00 | 0.50 | 0.01 | 0.00 | 0.00 | 700–750 |
| control | A | 767 | 325 | 1.30 | 1.88 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 894–952 |
| mob_pen_static | B | 36 | 24 | 28.02 | 37.28 | 1.02 | 0.41 | 0.11 | 0.59 | 1.01 | 0.06 | 1.69 | 0.39 | 1640–1745 |
| mob_pen_live | B | 34 | 23 | 29.20 | 38.30 | 0.97 | 0.45 | 0.12 | 0.64 | 1.09 | 0.05 | 1.73 | 0.38 | 1240–1519 |
| storage_room | B | 38 | 30 | 26.13 | 31.47 | 0.27 | 0.00 | 0.00 | 0.00 | 0.02 | 0.20 | 0.41 | 0.00 | 1355–1509 |
| map_wall | B | 27 | 15 | 37.46 | 51.09 | 1.87 | 0.85 | 0.00 | 0.00 | 3.32 | 0.92 | 2.87 | 0.98 | 838–1264 |
| display_build | B | 37 | 22 | 27.23 | 39.65 | 1.01 | 0.31 | 0.00 | 0.01 | 0.27 | 0.09 | 2.52 | 0.72 | 1006–1541 |
| item_drops | B | 25 | 16 | 39.48 | 58.77 | 0.83 | 2.15 | 0.00 | 0.00 | 0.42 | 0.03 | 3.78 | 0.38 | 1321–1597 |
| control | B | 46 | 33 | 21.98 | 28.00 | 0.01 | 0.00 | 0.00 | 0.00 | 0.01 | 0.00 | 0.39 | 0.00 | 1322–1550 |
| mob_pen_static | C | 143 | 76 | 6.98 | 11.10 | 0.83 | 1.20 | 0.17 | 3.19 | 3.67 | 0.02 | 0.00 | 0.00 | 1080–1235 |
| mob_pen_live | C | 138 | 75 | 7.26 | 11.42 | 0.84 | 1.26 | 0.18 | 3.39 | 3.89 | 0.02 | 0.00 | 0.00 | 891–1151 |
| storage_room | C | 711 | 308 | 1.41 | 1.95 | 0.11 | 0.00 | 0.00 | 0.00 | 0.01 | 0.05 | 0.00 | 0.00 | 992–1237 |
| map_wall | C | 246 | 112 | 4.06 | 4.58 | 0.85 | 0.46 | 0.00 | 0.00 | 1.83 | 0.50 | 0.00 | 0.00 | 1287–1361 |
| display_build | C | 631 | 261 | 1.58 | 2.20 | 0.63 | 0.12 | 0.00 | 0.01 | 0.31 | 0.03 | 0.00 | 0.00 | 881–1057 |
| item_drops | C | 239 | 34 | 4.18 | 6.81 | 0.62 | 1.41 | 0.00 | 0.00 | 0.58 | 0.01 | 0.00 | 0.00 | 625–990 |
| control | C | 817 | 339 | 1.22 | 1.58 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 0.00 | 934–982 |
| mob_pen_static | D | 16 | 14 | 63.19 | 69.53 | 1.46 | 3.64 | 0.24 | 5.19 | 6.25 | 0.05 | 3.15 | 1.09 | 625–722 |
| mob_pen_live | D | 17 | 14 | 58.83 | 68.30 | 1.21 | 3.46 | 0.23 | 5.14 | 6.15 | 0.05 | 3.07 | 1.08 | 664–679 |
| storage_room | D | 32 | 26 | 30.93 | 35.86 | 0.29 | 0.00 | 0.00 | 0.00 | 0.03 | 0.22 | 0.47 | 0.01 | 1051–1095 |
| map_wall | D | 19 | 14 | 52.63 | 57.07 | 2.51 | 1.23 | 0.00 | 0.00 | 4.16 | 0.83 | 3.52 | 1.19 | 600 |
| display_build | D | 34 | 21 | 29.05 | 43.95 | 1.10 | 0.41 | 0.00 | 0.01 | 0.31 | 0.10 | 2.75 | 0.86 | 1253–1395 |
| item_drops | D | 17 | 14 | 59.98 | 68.76 | 1.12 | 2.39 | 0.00 | 0.00 | 0.53 | 0.03 | 4.18 | 0.48 | 661–919 |
| control | D | 36 | 31 | 27.44 | 31.00 | 0.01 | 0.00 | 0.00 | 0.00 | 0.01 | 0.00 | 0.43 | 0.01 | 1025–1082 |

C's `item_drops` row: two of its three runs lost the window's focus for a moment (29 and 217 frames at 100 ms), so its
1% low does not count and its frame is about 0.2 ms high; the `item_drops` table above has clean runs of the scene.
One of B's `map_wall` runs has 27 such frames; it is not the median.
Without Mobium the mob pens and `item_drops` were as in the first columns of the tables above. Frames from different
sessions follow the GPU clock more than anything else (*Findings*), so a speed-up is only quoted from one session.

**The README's table** takes its laptop column from these numbers: `item_drops` from the table above (A, B) and the
three mob pens from the `mob_pen_live` table above (A, C, D), as average FPS. Its `storage_room` row (300 → 586 FPS,
setup A) comes from sessions on builds before the current one, which are in the data repository's history only; no
round on the current build measures `storage_room` without Mobium. The desktop column is the desktop's
`/mobium compare` on OpenGL (*Desktop* above), the same scenes and setups.

## Players' results

`/mobium benchmark` files players sent (issue form, label `benchmark`; Discord), newest first. Each is one session:
Mobium off, on, on and off, 30 s per run, the median of the two runs in each state; the gain is the frame time off
over on (`<scene>_speedup`). Raw files:
[`players/`](https://github.com/btwonion/mobium-benchmarks/tree/main/players/).

| File | Machine | `storage_room` off → on | `mob_pen_live` off → on |
| --- | --- | --- | --- |
| [#32](https://github.com/btwonion/mobium/issues/32) | AMD Ryzen 7 7800X3D, Nvidia GeForce RTX 4070 Ti; desktop, 2560×1384 window, Fancy, Mod Menu | 248 → 2,773 FPS (4.04 → 0.36 ms), **11.2×** | 236 → 713 FPS (4.24 → 1.40 ms), **3.02×** |
| [#31](https://github.com/btwonion/mobium/issues/31) | Intel Core i7-13700HX, Nvidia GeForce RTX 4070 Laptop GPU; Lenovo Legion Pro 5 16IRX8 on mains, `balanced` profile, 2560×1515 window, Custom, no other mods | 111 → 252 FPS (9.05 → 3.96 ms), **2.28×** | 99 → 240 FPS (10.07 → 4.16 ms), **2.42×** |

Both ran a release build on Fabric (`dd7253f`) without Sodium (setup `vanilla`), on OpenGL, without a shader pack or
resource packs, seed `mobium`, both modules active and vertex offload's expand pass in the vertex stage. 1% lows: #32
164 → 685 and 169 → 370 FPS, #31 63 → 145 and 51 → 112 FPS. Without Sodium these frames do not compare with *Latest
results*. Vertex offload's check found no difference on either GPU (`docs/compat.md`, *On players' GPUs*).

- **On these Nvidia GPUs the frame gains what the CPU saves.** In `mob_pen_live` `prepare` fell by 2.90 ms on #32 and
  the frame by 2.83 ms, on #31 by 5.77 and 5.91 ms, as on the desktop with Sodium (*Latest results*); on the Arc 140V
  the frame follows the clock that CPU and GPU share (*Frames between sessions follow the GPU clock*).
- **`storage_room`'s gain is the vanilla frame over what the cache leaves.** The cache takes almost all of the CPU
  work (`prepare` 2.97 → 0.003 ms on #32, 5.84 → 0.015 ms on #31), so the gain depends on the rest of the frame: 0.36
  ms on #32, 3.96 ms on #31. Neither file has a `control` run to split that rest.
- **These two files name neither the OS nor the driver:** they record the GPU's renderer string but not `GL_VERSION`,
  and the power state only from Linux sysfs (`bench/MachineState.kt`). So #31 ran Linux; #32's empty power fields mean
  Windows or a Linux desktop without a mains supply or platform profile. Current files have `# os` and `# driver`
  (*Tools*).

## What each module achieved

What each module changes, from the rounds and players' files above; gains are each module against vanilla in one
session. The release bar (`docs/releasing.md`) asks only that no comparison gets slower; these are the gains, measured
with zero screenshot differences (self-check and gametests, both loaders).

| Module | Measured | Number | Result |
| --- | --- | --- | --- |
| Static cache | `/mobium benchmark`, players' files #32 and #31 (*Players' results*), without Sodium | `storage_room`'s frame with Mobium off over on | **11.2×** (RTX 4070 Ti), **2.28×** (RTX 4070 Laptop GPU) |
| Static cache | Setup A's suites (*Latest results*) | What the cached objects cost: `storage_room`'s frame with the cache over `control`'s, the GPU drawing them included | **1.16×** (desktop, OpenGL), **1.17×** (desktop, Vulkan), **1.34×** (laptop: 1.74 / 1.30 ms) |
| Vertex offload | Setups C and D, `/mobium compare vertex_offload` (*Latest results*) | `mob_pen_live`'s frame with over without vertex offload; D's `prepare` + `shadow_prepare` without over with | Desktop: **D 0.570×**, CPU work 2.16× lower; **C 0.865×** (OpenGL), **0.792×** (Vulkan). Laptop: **D 0.834×**, CPU work 2.31× lower; **C 0.739×** |

**What the cached objects cost** includes the GPU drawing the 1,000 chests and 300 signs, which vanilla pays as well
(about 0.3 ms per frame on the laptop); `/mobium cachecost` splits it off with a run whose cache draw calls are
skipped, but no round's plan runs it, nor `/mobium compare static_cache` in `storage_room`. The players' files are the
only `storage_room` with Mobium off and on in one session on the current static cache.

**Vertex offload** is measured in C and D, where writing vertices costs the most. In C, Fresh Animations' animations
run inside `ModelPart.render`, so 3.2 of 5.3 ms of tessellation stay on the CPU without a single vertex written (*What
vertex offload can take* below). Mobium can only take CPU work away: on the desktop the frame gains all of it, on the
laptop as much as the GPU clock allows (*Frames between sessions follow the GPU clock*).

## Findings

### Cost split per scene

Vanilla (no Mobium), setups without Fresh Animations or shader packs. What each module can win is bounded by the stages
it removes:

| Scene | Frame | Where the time goes | Bound for Mobium |
| --- | --- | --- | --- |
| `mob_pen_static`, `mob_pen_live` | 2.9–4.2 ms | Tessellate 0.9–1.3 ms, extract 0.55 ms (1.0–1.2 ms with EMF/ETF), the rest of prepare 0.6–0.8 ms, submit 0.2–0.3 ms. Pose is only 0.08–0.09 ms | Vertex offload removes most of tessellate |
| `storage_room` | 3.3 ms (A, 1920×1080) | Prepare 1.7 ms: chest tessellation 0.34 ms and the 300 signs' text most of the rest; submit 0.26 ms, extract 0.16 ms, draw 0.22 ms | The static cache, chests and sign text |
| `map_wall` | 4.7 ms | Prepare 2.5 ms (items and maps in frames, shelf items), extract 0.75 ms, submit 0.5–0.6 ms, draw 0.45 ms | The static cache for the shelves; maps in frames stay vanilla (translucent) |
| `display_build` | 1.7 ms | Extract 0.4–0.5 ms, prepare 0.75 ms (block and item models), submit 0.12–0.15 ms | The static cache (display entities) |
| `control` | 1.1 ms | Nothing to accelerate | Must not get slower |

- **Writing vertices, not posing, is the cost of mobs** (tessellation 11–14× pose for vanilla models; with Fresh
  Animations tessellation grows from 1.0 to 4.3–4.6 ms, posing only to 0.17 ms).
- **EMF/ETF double the entity extraction** (0.55 → 1.0–1.2 ms) even with vanilla models; vertex offload does not touch
  it.
- **Display entities and item frames** are mostly extract, submit and prepare work, which the static cache skips for
  unchanged objects except their extraction (entities are extracted every frame; the cache's comparison costs about
  0.3 µs per display).

### What vertex offload can take

`self_check.py fabric --mode profile-mobs` in the dev client (854×480): `mob_pen_live` as drawn, and with
every model part's vertex writes skipped (`Sections.skipModelVertices`; the mobs vanish). The difference is the most
vertex offload can take off the CPU. Timer averages in ms:

| Setup | Frame | `tessellate_entities` | `prepare` | `shadow_prepare` | `prepare` + `shadow_prepare` |
| --- | --- | --- | --- | --- | --- |
| plain, drawn | 4.79 | 1.32 | 2.24 | – | 2.24 |
| plain, no vertices | 2.66 | 0.38 | 0.68 | – | 0.68 |
| C, drawn | 11.07 | 5.34 | 6.47 | – | 6.47 |
| C, no vertices | 6.48 | 3.16 | 3.62 | – | 3.62 |
| D, drawn | 36.58 | 11.14 | 12.85 | 3.61 | 16.45 |
| D, no vertices | 23.59 | 3.92 | 4.64 | 0.75 | 5.38 |

- In C, 3.2 of 5.3 ms of tessellation stay without a single vertex: EMF evaluates Fresh Animations inside
  `ModelPart.render`, and the part walk and its pose math stay on the CPU too. Vertex offload keeps all three.
- In D every vertex goes through Iris's per-quad extension (face normal, tangent, mid UV), so the vertex work is most
  of the entity CPU time: at most 3.1× lower.
- JFR could not split this: two recordings of the same scene charged the same third of `renderToBuffer` once to vertex
  writes and once to an EMF lambda (inlined frames). The skip switch measures it directly.

### Dropped items

`self_check.py <loader> --mode profile-mobs --scene item_drops` in the dev client (854×480; Sodium, Iris without a
shader pack, EMF and ETF): about 1,070 dropped bamboo items, about 2,700 drawn copies, with vertex offload off, on, and
with every item's vertex writes skipped (the items vanish; the bound for what the CPU can lose). Timer averages in ms:

| Loader | Vertex offload | Frame | `extract_entities` | `submit_entities` | `prepare` |
| --- | --- | --- | --- | --- | --- |
| Fabric | off | 16.40 | 0.63 | 1.05 | 12.95 |
| Fabric | on | 4.20 | 0.83 | 1.50 | 0.72 |
| Fabric | no vertices | 2.36 | 0.56 | 1.16 | 0.18 |
| NeoForge | off | 15.98 | 0.77 | 1.23 | 12.24 |
| NeoForge | on | 4.38 | 1.00 | 1.65 | 0.68 |
| NeoForge | no vertices | 2.76 | 0.73 | 1.34 | 0.18 |

- Frames 3.9× (Fabric) and 3.6× (NeoForge) faster; `prepare` 18× lower. In the benchmark rounds (*Latest results*) on
  the laptop at 1920×1080 2.9× (A), 2.2× (B), 3.2× (C) and 1.7× (D) faster, the entity CPU work 17–56× lower; on the
  desktop at 2560×1440 4.0× (A), 8.4× (B), 5.0× (C) and 8.2× (D) faster on OpenGL, the entity CPU work 22–68× lower.
  With a shader pack half or more of it is Iris's shadow pass, which draws the items again. Besides the vertex writes
  vertex offload also removes most of their upload and the per-quad builder lookups: vanilla asks for the builder once
  per quad, and Iris's and ETF's hooks on that call cost about as much as the vertices (`docs/vanilla-notes.md` §25).
- What stays on the CPU: the render states (rebuilt each frame, with each item model's bounding box), one submit per
  drawn copy, and the client's own tick of the items, which runs between frames and is outside Mobium's scope.
- Extract and submit read 0.2–0.45 ms higher with vertex offload on (each condition the average of two rounds; in the
  benchmark round 0.5–0.6 ms in A and C and 1.2–1.6 ms with a shader pack). Mobium adds no work there: the CPU runs
  slower while the GPU draws more frames (*Extract and submit follow the CPU's clock*). In this table one of the two
  rounds with vertex offload ran under Java Flight Recorder, which slows the render thread further; `profile-mobs` keeps
  that round out of its averages.

### Vertex offload's fixed cost: a compute batch of its own

In a full round `display_build`, where vertex offload expands only 17 shields, was 0.15–0.3 ms per frame slower with
vertex offload. Measured in the Fabric dev client (1423×800 window, mains power, Mesa
26.2.5, uncapped), with `python3 benchmark/self_check.py fabric --mode expand-cost` (`--scene mob_pen_live`, `--scene
"mob_pen_live stages"`): each condition 8 s, in 4 rounds whose order rotates, static cache on. A fixed order did not
work: the laptop's CPU clocks drift within a round, and even `extract_entities`, which vertex offload does not touch,
came out 10 % apart between conditions. *GPU* is the time from a frame's start to its submit in GL timestamps; *passes*
the GPU time of the expand passes themselves, from a timestamp before each pass to one after its barrier (for a dispatch
that includes the hand-over between batches below).

**What costs:** Mesa's iris records `glDispatchCompute` in a compute batch of its own, apart from the render batch
with vanilla's upload and the draws, so each expand pass flushes both batches in the middle of the frame and the GPU
waits for the hand-over: three submissions per frame instead of one (`INTEL_DEBUG=submit`; docs/vanilla-notes.md
§16). Vertex offload's own CPU time is 25–30 µs per pass (records 5–7 µs for the shields, the dispatch call 10–15 µs).
The same shader compiled as a vertex shader and drawn as points with rasterisation off (the *vertex stage*) stays in the
render batch: one submission per frame, as without vertex offload, and the same bytes (`--mode offload`).

| Scene, setup | Vertex offload off | compute | vertex stage | no vertices |
| --- | --- | --- | --- | --- |
| `display_build`, A: frame / GPU | 1.150 / 0.568 ms | 1.337 / 0.810 ms | 1.252 / 0.600 ms | 1.102 / 0.589 ms |
| `mob_pen_live`, A | 4.18 / 1.10 ms | 3.05 / 1.34 ms | 3.06 / 1.19 ms | 2.22 / 0.54 ms |
| `mob_pen_live`, C | 11.46 / 2.38 ms | 8.98 / 2.90 ms | 9.00 / 2.46 ms | 6.77 / 1.19 ms |
| `mob_pen_live`, D | 66.7 / 29.2 ms | 48.8 / 26.4 ms | 58.6 / 30.9 ms | 44.8 / 22.7 ms |

The passes alone, two runs of compute against the vertex stage in each setup (frames in brackets):

| `mob_pen_live` | compute: passes (frame) | vertex stage: passes (frame) |
| --- | --- | --- |
| A | 320, 320 µs (2.73, 2.68 ms) | 121, 118 µs (2.65, 2.49 ms) |
| B (shader pack, two passes: level and shadow) | 1,880, 1,892 µs (33.8, 37.6 ms) | 762, 688 µs (40.0, 40.4 ms) |
| C | 735, 850 µs (9.19, 9.58 ms) | 279, 300 µs (9.40, 9.16 ms) |
| D | 3,794, 3,410 µs (59.5, 50.1 ms) | 1,015, 942 µs (64.8, 63.7 ms) |

What it shows:

- **Without a shader pack the vertex stage removes most of the fixed cost.** In `display_build` vertex offload costs the
  GPU 0.03 ms per frame instead of 0.24, the frame 0.10 ms instead of 0.19; the passes cost the GPU 2.6–2.8× less in A
  and C. With the dev window CPU-bound, A's and C's frames are within noise of compute's; at 1920×1080, where A is
  closer to GPU-bound, it shows (`/mobium stages` in *Latest results*).
- **With a shader pack compute's frames are faster**, by 3–14 ms in B and D in every run, although its passes cost the
  GPU 1–2.8 ms more. The batch flushes a dispatch causes submit the frame's first part (shadow pass, terrain) early,
  so the GPU starts on it while the CPU still records; with the pack's 25–35 ms of GPU work per frame that matters more
  than the pass. A `glFlush` after the vertex stage's pass got half of D's difference back (63.7 → 56.3 ms, compute
  50.1), but with Mesa's threaded driver `glFlush` waits for the driver thread: 0.06 ms per frame in A, 2.5 ms in D.
  The dispatch's flushes happen on the driver thread.
- So the expand pass runs in the vertex stage without a shader pack and as a compute dispatch with one
  (`ExpandPass.stage`); `-Dmobium.offload.stage=compute|vertex` overrides that. At 1920×1080 the vertex stage is faster
  without a shader pack and both are equal with one (*Latest results*). Single frames in B and D vary by ±5 ms
  between runs of the same condition in the dev window. On the desktop's Nvidia GPU both stages cost the same in every
  setup (*Latest results*, *Desktop*).

### Iris's shadow pass

With Complementary Reimagined r5.9.3 at its defaults, as setups B and D run it:

- The shadow pass costs 0.43–0.47 ms in `control` (shadow terrain only) and up to 5.3 ms with entities; in D's mob
  pens without vertex offload, 5.0–5.3 ms, of which entity tessellation 2.2 ms. Fresh Animations makes the shadow pass's
  tessellation 2.4× as expensive, as it does the main pass's.
- **Cached block entities cost it nothing:** Complementary sets `shadowBlockEntities = false`, so
  `shadow_tessellate_block_entities` is 0.000 ms in every scene and `storage_room`'s shadow pass equals `control`'s.
- **Cached entities do cost it:** in `display_build` the shadow pass prepares the 500 displays again (prepare
  1.9–2.0 ms of a 4.2–4.6 ms pass), which the main pass takes from the cache.

### Frames between sessions follow the GPU clock

The iGPU picks its clock per workload, and CPU and GPU share one power budget. Between sessions, scenes where Mobium
does nothing moved by up to ±18 % with the clock: `control` 1.18× slower in D at 668–766 against 900–942 MHz, 0.85× in C
at 1160–1195 against 904–958 MHz. A's mob pens are faster with vertex offload in one session by as much as the clock
allows: their CPU work 1.82× lower, the frame 1.07× faster at 700 MHz (*Latest results*). So speed-ups are measured
within one session, alternating (`/mobium compare`, `/mobium stages`, `/mobium benchmark`), and `summary.csv` records
`gpu_mhz` and `gpu_throttle`.

- **A's mob pens with vertex offload are GPU-bound.** In one session their frame followed the clock: 3.25 ms at 700 MHz,
  2.93 ms at 845 MHz, 2.60 ms at 1065 MHz (`/mobium stages`, vertex stage), while the CPU work stayed at 1.03–1.10 ms.
- **The package power limit holds the iGPU's clock down**, which CPU and GPU share. The firmware picks the clock
  (`xe`, GuC SLPC, `power_profile` base) between the efficient frequency (`tile0/gt0/freq0/rpe_freq`, 650 MHz in a
  dev-client session) and 1950 MHz. In the dev client at 1423×800, `item_drops` with vertex offload kept the GPU busy
  90–95 % of the time (`gtidle/idle_residency_ms`) at only 750–850 MHz, and `xe` named the power limit as the reason in
  nearly every sample (`freq0/throttle/reasons`: `pl1`). So a GPU-bound frame does not get the GPU's top clock while the
  CPU draws power too. `summary.csv` records the reasons next to `gpu_mhz` (`gpu_throttle`), so a round tells a clock
  the power limit held down from a GPU that had little to do.
- **`display_build` does not get slower with vertex offload's items.** The static cache draws all 100 item displays, so
  vertex offload takes no item there: `self_check.py fabric --mode expand-cost --scene "display_build items"` (vertex
  offload off, on without its items, on with them, in rotating order) counted 0 item runs and 34 parts (the 17 shields)
  per frame with and without items. The frames of its rounds followed where the render thread ran (next section).

### Extract and submit follow the CPU's clock

With vertex offload on, `extract_entities` and `submit_entities` read higher in `item_drops` (*Latest results*: by
0.5–0.6 ms in A and C, by 1.2–1.6 ms in B and D, and Iris's `shadow_extract` and `shadow_submit` too) and by 5–8 % in
A's mob pens. Mobium runs the same code there with vertex offload off and on: the timers wrap only vanilla's calls, and
the one check per entity (`PartTransform.excludes`) runs in both. What changes is how fast the CPU runs it. The Core
Ultra 7 258V has four P-cores (4.7–4.8 GHz) and four LP E-cores (3.7 GHz, outside the P-cores' L3), and CPU and GPU
share the package's power limit. Measured in the Fabric dev client (854×480 and 1423×800) by sampling the render thread
every 2 ms from outside (its core in `/proc/<pid>/task/<tid>/stat`, that core's `scaling_cur_freq`, `xe`'s clock and
throttle reasons):

- **The CPU's clock drops while the GPU works.** With vertex offload the iGPU draws the items at three times the frame
  rate instead of waiting for the CPU, at 1,150–1,500 MHz with `pl1` as the reason it is not higher. In
  `/mobium compare vertex_offload 10 2 item_drops` with the render thread held on the P-cores, its core ran at
  1.8–2.1 GHz with vertex offload and at 2.5–2.6 GHz without, and the two stages followed the clock: `extract_entities`
  0.91 and `submit_entities` 1.73 ms at 1.8 GHz, 0.75–0.77 and 1.46–1.52 ms at 2.0–2.1 GHz, 0.74–0.79 and 1.39–1.47 ms
  without vertex offload.
- **The scheduler moves the render thread to the E-cores now and then**, where the same work takes about twice as long.
  Linux places threads by capacity (`cpu_capacity` 1005–1024 for the P-cores, 676 for the E-cores), so a thread that
  waits for the GPU for part of each frame can land on an E-core. In `profile-mobs --scene item_drops` at 1423×800,
  without vertex offload the render thread was busy 96–97 % of the time and never ran on an E-core; with it, it waited
  for the GPU (busy 81–84 %) and spent 45–50 % of its time on E-cores, and `extract_entities` read 0.89 against 0.69 ms,
  `submit_entities` 1.53 against 1.37 ms (no vertices: 0.60 and 1.40 ms, on P-cores). With a shader pack the frames show
  two modes: B's `item_drops` with vertex offload has `shadow_extract` at 0.30–0.45 ms in 13 % of its frames and at
  0.80–1.05 ms in the rest, without vertex offload at 0.35–0.50 ms in all. In `display_build` (dev client) the rounds of
  one condition whose render thread spent 21–31 % of its time on E-cores were up to 1.3× slower than one at 4 %. Java
  Flight Recorder's sampling, which stops the thread a thousand times a second, put it on E-cores for 60–84 % of a
  round.
- **One condition differs between sessions by as much:** C's suite run of `item_drops` with vertex offload had
  `submit_entities` at 1.44 ms, its `/mobium compare vertex_offload` runs at 2.30 ms, at the same frame time (3.7 ms).

So this is not work Mobium adds, but it is in the frame wherever the CPU limits it (A and C at 1920×1080), and the
laptop's speed-ups in *Latest results* include it. On the desktop, where CPU and GPU do not share a power limit, extract
and submit stay within 0.04 ms with vertex offload on OpenGL and the frame gains what the CPU saves (*Latest results*,
*Desktop*; the players' files in *Players' results* likewise).

### Slow vanilla `storage_room`

In three of five early sessions, vanilla `storage_room` ran at 15–18 ms per frame for the whole session
instead of 3.3–4.2 ms, while other scenes in the same sessions ran normally. The CPU stages grew only from about 2.3 to
3.4 ms, so about 13 ms per frame were spent waiting; the factor of 5 matches the iGPU's clock range (400–1950 MHz).
The likely cause is the clock dropping when vanilla's per-frame upload of every chest and sign vertex makes CPU and
GPU wait for each other; not confirmed, as no round that records `gpu_mhz` has had a vanilla `storage_room` run. A
baseline in this state does not count.

### Measurement pitfalls

- Vanilla's default 120 FPS cap, and its idle limit after 60 s without input (the bench handles the second).
- Vanilla's 10 FPS cap while an exclusive-fullscreen window is minimized or not focused: `throttled_frames` counts those
  frames and `bench_round.py` prints each focus change with the input around it. Nobody may use the computer during a
  round; the laptop's own screen stays on, so a click there takes the focus.
- Battery power (vanilla `storage_room` 9 → 42 ms on the dev laptop); the bench warns.
- The first run after a scene is built (the suite waits until the world has settled).
- The slow state of vanilla `storage_room` above.
- A bench kit from an outdated checkout measures the previous build; `prism_instances.py` refuses it, and `build` in
  `summary.csv` names the jar's commit.
- Prism ignores Java arguments outside `instance.cfg`'s `[General]` section and leaves duplicates of renamed folders;
  `prism_instances.py` handles both.
- Day-to-day speed of the laptop (`control` 1.02–1.11 ms in A over three sessions): compare within one session.
