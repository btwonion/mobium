# Architecture

How Mobium works (Minecraft 26.3 on Fabric/Quilt and NeoForge, the 26.4 pre-release on Fabric, `docs/vanilla-notes.md`
§28). Every vanilla, Sodium, Iris and EMF detail below is documented with its class and method in
`docs/vanilla-notes.md`. What is planned next is in `PLAN.md`.

**The one rule:** Mobium may change *how* geometry reaches the GPU, never *what* ends up on screen. Every module
switches between Mobium's path and vanilla's, never between two pictures.

## What Mobium does

| Module | What it does | Package | State |
| --- | --- | --- | --- |
| Static cache | Block entities and entities that stand still are captured once through vanilla's own submit and prepare and drawn from per-section GPU buffers until they change | `cache/` | On by default |
| Vertex offload | Model parts are posed on the CPU as before (`setupAnim`, EMF), but the GPU writes their vertices, byte for byte what the CPU would have written. The same for items' baked quads (dropped items, items in hands, frames and displays) | `offload/` | On by default where the GPU has compute shaders (OpenGL 4.3, or Vulkan) |

Both run on OpenGL and on Minecraft's Vulkan backend. While Vitrail is installed the static cache stays off
(`OffReason.UNTESTED`).

- **Must-have compatibility:** Iris shader packs, and EMF/ETF including Fresh Animations. Never bypass `setupAnim`.
- **Coexists with:** Sodium 0.9, Entity Culling, ImmediatelyFast, Mod Menu. Mods that do the same job (Enhanced Block
  Entities, Vanillate, Accelerated Rendering) switch off the module they overlap (`docs/compat.md`).
- **Non-goals:** game logic (Mobium is client-only), terrain (Sodium's job), occlusion culling (Entity Culling's),
  hiding or capping entities, shader packs that need patching.

## The frame Mobium plugs into

26.3 renders world objects in four stages (`docs/vanilla-notes.md` §0). Posing and writing vertices are one stage,
*prepare*, and every vertex of the frame ends up in one shared `StagedVertexBuffer` that is uploaded once.

```mermaid
flowchart LR
    E["1 · Extract<br/>LevelExtractor.extract<br/>render states"] --> S["2 · Submit<br/>LevelRenderer.submitFeatures<br/>submit records"]
    S --> P["3 · Prepare<br/>FeatureRenderDispatcher.prepareFrame<br/>setupAnim, ModelPart.compile, upload()"]
    P --> X["4 · Execute<br/>frame passes<br/>PreparedRenderType.drawFromBuffer"]
    C1["The static cache<br/>no state, no submit<br/>for unchanged objects"] -.-> E
    C1 -.-> S
    C2["The static cache<br/>capture new objects,<br/>upload changed buckets"] -.-> P
    C3["The static cache<br/>draw the section buckets<br/>after executeSolid"] -.-> X
    M1["Vertex offload<br/>compile → reserve vertices,<br/>write part records"] -.-> P
    M2["Vertex offload<br/>expand pass right after<br/>upload(), before any draw"] -.-> P
```

The same stages run for the hand, the GUI, picture-in-picture and Iris's shadow pass, each with its own staged
buffer. Vertex offload works in all of them, the static cache draws only in the level's main pass.

The GPU layer is Renderpearl (`com.mojang.renderpearl`: `api`, `frontend`, `backend` with `opengl` and `vulkan`).
OpenGL is 26.3's default, Vulkan opt-in. 26.4's "Default" picks one of the two at random at every start
(`docs/vanilla-notes.md` §5, §18, §20).

## Static cache

**What is cached** (`cache/CachePolicy.kt` for block entities, `cache/EntityPolicy.kt` for entities), every row with
its own switch:

| Object | Cached while | Vanilla while |
| --- | --- | --- |
| Chests (also trapped, copper, ender), shulker boxes | Closed | Opening, open, closing (+1 frame) |
| Signs and hanging signs, with text and glow ink | Always | Being edited, obfuscated, sprite or player-head text |
| Skulls and heads, decorated pots | Always | Pot wobbling, dragon head powered, player heads with an owner |
| Shelves and their items | Every item draws the same as at capture | An item is animated (a spinning compass) |
| Item frames, glow item frames | Item and rotation unchanged | A map in it, name tag, glowing, leash |
| Armor stands | Pose unchanged, no armor | Wobbling, hurt, armor, an owned player head |
| Item and block displays | `FIXED` billboard, interpolation finished | Moving or interpolating, other billboards |

Models EMF animates stay vanilla. Banners, bells, conduits and lecterns animate every frame. Vertex offload takes them.
Beds have no block entity in 26.3 (they are terrain).

**How it works** (`cache/StaticCache.kt`):

1. **Skip.** For an unchanged cached block entity, `BlockEntityRenderDispatcher.tryExtractRenderState` returns no
   state, whether vanilla's or Sodium's block entity loop asks. In Iris's shadow pass, which extracts again, and with
   the breaking overlay on it, the object is extracted and drawn by vanilla. Entities are always extracted
   (render states have no "unchanged" signal): the hook inside `EntityRenderDispatcher.submit` compares the fresh
   state with the captured one (position exactly, light, and per rule its inputs: `ItemFingerprint`,
   `BlockModelFingerprint`) and skips the renderer's submit while they match. Flames and shadows stay vanilla. The
   cache entry lives on the block entity or entity itself (`BlockEntityMixin`, `EntityMixin`), so the per-frame check
   needs no map lookup.
2. **Capture.** A new or changed object is drawn by vanilla in the frame it is seen and captured right after the
   level's prepare (`cache/Capture.kt`): its renderer submits into a private `SubmitNodeStorage` and vanilla's own
   feature renderers write into `CaptureConsumer`, so resource packs, EMF/ETF and Iris's entity ids apply as drawn.
   Vertices are kept in the vertex format active at capture, Iris's extended formats while a shader pack is on.
   Only what vanilla draws in the level's **solid** phase is accepted (models, block models, solid item quads,
   opaque sign text). Anything translucent, the crumbling overlay, custom geometry or glint fails the capture and the
   object stays vanilla. On Fabric, block models arrive as the renderer API's `ExtendedBlockModelSubmit`, which the
   capture lets Sodium's or Indigo's feature renderer write.
3. **Bucket.** Captured meshes are concatenated per (chunk section, render type) in a `SectionBucket`. The CPU keeps
   section-local vertices and writes camera-relative ones into the bucket's GPU buffer when the camera moved or a
   member changed (vanilla's entity and text shaders take the fog distance from the raw position, so an offset in
   the model-view matrix would change the fog, `docs/vanilla-notes.md` §15). With a still camera nothing is uploaded.
4. **Draw.** After the level pass's `PreparedFrame.executeSolid`, each visible bucket is drawn with
   `PreparedRenderType.drawFromBuffer` through `Gpu.backend` (`gpu/RenderpearlBackend.kt`): vanilla's pipeline and
   shaders, Iris's replacements included. No shader is changed.
5. **Invalidate.** Each rule's inputs are compared every frame (sign text, pot sherds, skull owner, items), block
   state by identity, light through `LightStamps` (the light epoch of each section's last update, so an update
   elsewhere costs one or two lookups per object), resource reload, level change and render distance through
   `LevelExtractor.allChanged` / `setLevel`, a shader pack switch through Iris's pipeline identity, and removed block
   entities through `BlockEntity.setRemoved`.
6. **Budget.** The cached vertex data (once on the GPU, once in system memory) is limited to `cache.memoryBudgetMb`
   (default 128, 16–1024 MB). Above it the farthest objects are evicted and stay vanilla until usage is below 75 %
   (`cache/MemoryBudget.kt`).

Iris's shadow pass draws cached objects through vanilla (the cache leaves that pass alone).

## Vertex offload

A model part keeps every CPU step up to its own `compile`: `setupAnim`, EMF's animations (evaluated inside
`ModelPart.render`), the part walk and its pose math, per-part texture overrides, ETF's emissive passes. Only
`compile`, which transforms each cube's corners and writes them vertex by vertex, is replaced
(`offload/PartTransform.kt`).

1. **Hooks.** `ModelPartMixin` wraps vanilla's `ModelPart.compile`. `compat.emf.EmfModelPartMixin` wraps EMF's
   override, which Fresh Animations' parts use. A part is taken when the consumer is a builder the frame's staged
   buffer opened (directly or through an atlas sprite), its draw is unsorted, its format is the entity format or
   Iris's 56-byte one, and every cube is a vanilla cube or EMF's `EMFCube`. Otherwise, and for entity types in
   `offload.excludedEntities`, vanilla compiles.
2. **Three cube paths.** A vanilla cube is written as vanilla writes it, or, with Sodium installed, as Sodium's
   `ModelCuboid` path writes it (corners by a chain of additions, its own face order, `offload/SodiumCubes.kt`). EMF's
   cubes are written as EMF writes them. Vertex offload reproduces whichever path would have drawn the part.
3. **Meshes.** The first time a cube is drawn, its faces are written once in the cube's local space, in the layout of
   that path (`offload/MeshPool.kt`). The mesh is kept on the cube object, so EMF's cubes work too, and written again
   after a reload.
4. **Reserve and record.** Instead of writing vertices, `compile` reserves their bytes in the staged builder (leaving
   Iris's per-vertex state as after a Sodium push) and writes one 128-byte part record (pose, normal matrix or packed
   normals, colour, overlay, light, flags, draw slot, sprite, Iris's three entity ids) and one 16-byte record per cube
   into the staged buffer's `OffloadBatch` (off-heap, per frame).
5. **Upload.** `StagedVertexBuffer.upload()` lays out the draws and copies them to the GPU as usual, except that the
   reserved ranges are left out of the copy into the staging buffer (`offload/ReservedRanges.kt`).
6. **Expand.** Right after `upload()` and before anything is drawn from it, `offload/ExpandPass.kt` uploads new meshes
   and the frame's records and runs `assets/mobium/shaders/expand.comp` once per quad, writing the reserved
   vertices into the vertex buffer vanilla just filled, followed by a vertex-attribute barrier. Vanilla's own draws
   then draw them, in vanilla's order. The pass is raw OpenGL 4.3 on the buffers' GL names (`gpu/gl/GlCompute.kt`),
   because Renderpearl has no compute or storage buffers. On Vulkan (`offload/VulkanExpand.kt`, raw Vulkan in
   `gpu/vk/VkCompute.kt`) the same shader, compiled to SPIR-V, runs as a compute dispatch in a command buffer of
   Mobium's own that Renderpearl's encoder appends to the frame right after `upload()`. Three `require = 0` mixins
   (`mixins/vulkan`, `gpu/vk/VulkanSupport.kt`) give vertex buffers storage usage and enable `shaderFloat64` where the
   GPU has it (`docs/vanilla-notes.md` §23). While an installed mod keeps vertex offload on the vanilla path (an
   overlapping mod), the device and its buffers stay vanilla's.
7. **Two stages, same bytes.** Mesa's iris records a compute dispatch in a batch of its own and flushes both batches
   around it, a fixed GPU cost per frame however few parts there are. So without a shader pack the same shader runs
   compiled as a vertex shader, drawn as points with rasterisation off (the *vertex stage*, where vertex shaders may
   write three storage buffers). With a shader pack it stays a compute dispatch, whose early flushes help a GPU-heavy
   frame. `ExpandPass.stage` chooses, `-Dmobium.offload.stage=compute|vertex` overrides (`docs/benchmarks.md`,
   *Vertex offload's fixed cost*). On Vulkan only the compute dispatch exists.

**Exactness.** The shader repeats the Java code's float operations in their order (`precise`, JOML without fused
multiply-adds, Sodium's and Iris's own formulas), gives square roots and divisions the correctly rounded float (GPUs
do not round them correctly: Mesa on the Arc 140V was off in 24k of 3.3M normals), and writes Iris's per-quad
extension (face normal, mid UV, tangent) as Iris does on the CPU (`docs/vanilla-notes.md` §16).

**Two arithmetics, same bytes.** The correctly rounded square roots and divisions exist twice in the shader
(`ExpandPass.arithmetic`): the GPU's double result corrected with exact double residuals, or, compiled with
`MOBIUM_INTEGER`, computed bit by bit in 32-bit integers, which needs no 64-bit floats (`docs/vanilla-notes.md` §26).
Doubles run where shaders have them (every OpenGL 4.3 context, Vulkan devices with `shaderFloat64`), the integer
variant elsewhere (most Intel GPUs before Xe2, Snapdragon X, Macs through MoltenVK). Which is faster is not measured.
`-Dmobium.offload.arithmetic=integer` runs a whole session as on a GPU without doubles (on Vulkan the device is then
created without `shaderFloat64`). The checks force both arithmetics through
`ExpandPass.forcedArithmetic`, and the GPU check of normal play samples each arithmetic as a path of its own.

**Checks.** The CPU path is the reference. `offload/OffloadValidation.kt` compiles parts on the CPU as well, reads the
GPU's vertices back and compares them byte for byte (bytes the CPU never writes left out):

- every part in the dev validation (self-check `--mode offload`, the Fabric gametests on Mesa's software renderer).
- on players' GPUs, the first 64 parts of each shader path, at most 8 per frame (`offload/OffloadCheck.kt`,
  `offload/PathSampler.kt`). On a difference the compared parts get the CPU's bytes in that frame and vertex offload
  switches off until restart, with one toast and the GPU named in the log. F3 `mobium:modules` shows the parts compared.
  On Vulkan, which cannot wait for the GPU inside a frame, the compared span is copied out and compared a few frames
  later, and the compared parts always get the CPU's bytes in their frame.

**Not taken:** translucent models without improved transparency (sorted on upload, which reads the CPU's vertices),
glint, outline and the breaking overlay (other formats or consumers), other cube classes and vertex formats.

### Items

Items go through the same pass (`offload/ItemTransform.kt`, `docs/vanilla-notes.md` §25). Their render states, the
copies a stack draws and their submits stay vanilla. Only `ItemFeatureRenderer.prepareMainSubmit`, which writes each
baked quad vertex by vertex, is replaced (`ItemFeatureRendererMixin`, config `offload.items`).

1. **Meshes.** One mesh per list of baked quads (`ItemQuads.solid()` / `translucent()`, made once per model), written
   the first time the list is drawn (`offload/ItemMeshes.kt`): positions and UVs as `BakedQuad` holds them, the face,
   tint index and light emission per quad, and with Sodium the packed normal Sodium writes the quad with, read from
   Sodium itself (on NeoForge, without Sodium's path, NeoForge's baked normal, which its `putBakedQuad` draws instead of
   the face's).
2. **Runs.** The submit's quads are walked in runs of one render type (the standard glint is just another render
   type): the builder is fetched once per run (vanilla asks per quad, and Iris's and ETF's hooks on that call cost as
   much as the vertices), the run's vertices are reserved and one part record (pose, normal matrix, light, overlay,
   four tint colours in the sprite's words) and one record for the run are written. A run whose builder vertex offload
   cannot write for is written with vanilla's `putBakedQuad` in its place, so the draws keep vanilla's order.
3. **Two item paths.** The shader writes a quad as vanilla's `putBakedQuad` does (also while Iris extends the format,
   where Sodium hands item quads to vanilla's code), or, with Sodium and the entity format, as Sodium's
   `BakedModelEncoder` does: the generic matrix product and the quad's own normal through the normal matrix. Tint
   colour and light emission come per quad from the mesh. With Sodium, the sprites of a taken submit are marked as
   drawn, as Sodium's `putBakedQuad` does, so their animations keep running.

The checks are the parts' ones: every run in the dev validation, the first runs of each path in normal play. **Not
taken:** the special glint (decal UVs), outlines (other render types and colours), translucent items without improved
transparency (sorted), Fabric renderer API meshes (`ExtendedItemSubmit`), quads with NeoForge baked colours other
than white or different baked normals per vertex, more than four tint layers, and items of entity types in
`offload.excludedEntities` (`minecraft:item` for dropped items).

## Core

- **Module states** (`core/ModuleState.kt`, `core/ModuleStates.kt`). The pure, unit-tested `ModuleRules` resolve each
  module from the config, the A/B key, overlapping and untested mods, failures, the backend and compute support, with
  one `OffReason` when it is off (`failed`, `global_switch`, `ab_toggle`, `config`, `overlap`, `untested`, `backend`,
  `no_compute`). `ModuleStates` re-resolves on every change and logs each transition. Modules ask
  `isActive()` per frame.
- **Fallback ladder** (`core/Fallback.kt`). Per submit: anything unknown (a wrapped consumer, another format, a cube
  class Mobium does not know) takes vanilla's path. Per type: a type that fails 3 times stays vanilla. Per module: an
  exception or GPU error switches the module off for the session, with one log line and one toast. The pure
  bookkeeping (`FailureLedger`) is unit-tested.
- **Capabilities** (`core/Capabilities.kt`): the backend from `DeviceInfo.backendName()`, OpenGL compute, whether
  shaders have 64-bit floats (OpenGL 4.0, or `shaderFloat64` enabled on Vulkan), whether vertex shaders may write
  storage buffers, multi-draw indirect. Logged at startup.
- **Compat** (`core/Compat.kt`, `IrisCompat.kt`, `EmfCompat.kt`): which compat mods are loaded, Iris's shader pack and
  vertex formats, EMF's animated roots, overlapping mods. Compat mixins (`mixins/compat/`) apply only when their mod
  is present (`MobiumMixinPlugin`) and are optional where they only measure.
- **Threads.** Everything runs on the render thread. Mobium starts no threads.

## GPU layer

`gpu/GpuBackend.kt` is what the modules need from the GPU: buffers, uploads, fences, and drawing a buffer range with a
vanilla render type. `gpu/RenderpearlBackend.kt` implements it on Renderpearl, which covers OpenGL and Vulkan alike,
and counts Mobium's GPU memory for F3. Compute has no Renderpearl API: vertex offload's expand pass uses raw OpenGL 4.3
(`gpu/gl/GlCompute.kt`) on Renderpearl's `GlBuffer.handle()`, and raw Vulkan (`gpu/vk/VkCompute.kt`: shaderc, VMA
buffers, a compute pipeline, descriptor pools) on `VulkanGpuBuffer.vkBuffer()`, reaching the `VulkanDevice` through
`FrontendGpuDeviceAccessor`. `gpu/RingBuffer.kt` (frames in flight with fences) and its unit-tested arithmetic
`RingAllocator.kt` are not used: on OpenGL the expand pass orphans its record buffer, on Vulkan it keeps mapped
upload buffers of its own per frame in flight (`RingAllocator.FRAMES_IN_FLIGHT`).

## Debug and measurement

- **A/B key** (`debug/AbToggle.kt`): switches all of Mobium off and on live without touching the settings. A physical
  key position (SDL scancode, right of P: `]` on a US keyboard, `+` on a German one). The action bar shows `Mobium: ON`
  or `Mobium: OFF` like the settings' switch, and it is rebound under Controls → Key Binds → Mobium.
- **F3 entries:** `mobium:modules` (`debug/ModuleLines.kt`: states and reasons, GPU memory, cached objects, the GPU
  check, failed types) and `mobium:timings` (`debug/DebugLines.kt`: the `debug/Sections.kt` timers around extract,
  submit, pose, tessellate, prepare and draw, and Iris's shadow pass, averaged over 64 frames).
- **Benchmarks** (`bench/`): `/mobium bench`, `suite`, `compare` (a module off and on), `cachecost`, `stages`, the
  players' `/mobium benchmark` with its built-in data pack, and the unattended rounds (`BenchAutorun`). Protocol and
  results in `docs/benchmarks.md`.
- **Dev only:** `debug/Validation.kt` (`/mobium debug validate`: a frame with Mobium against the next with vanilla,
  pixel by pixel), `/mobium debug fail <module>` (one toast, the module on vanilla until restart),
  `/mobium debug gpucheck`, `debug/ExpandProfile.kt` (CPU time and Renderpearl's GPU timestamps of the expand pass, on
  both backends), `debug/VulkanValidation.kt` (a debug messenger of Mobium's own on Vulkan with the validation layer,
  which sorts out the messages Mobium's objects or calls raise) and `debug/selfcheck/` (the in-game self-check that
  `benchmark/self_check.py` drives, `--api opengl` or `vulkan`).

## Tests

- **Unit tests** (`src/test`, pure Kotlin, `./gradlew :26.3-fabric:test`): module rules, the failure ledger, ring and
  memory-budget arithmetic, light stamps, the path sampler, frame statistics, comparison maths, machine state and OS
  strings, the config format and translation keys. On Fabric also the expand shader compiled to SPIR-V in every
  variant, both arithmetics, the integer one without any 64-bit type (`ExpandShaderTest`: ModDevGradle gives the
  unit tests no LWJGL).
- **Client gametests** (`src/gametest`, Fabric only, mod id `mobium-test`): startup on the requested graphics API, the
  benchmark world and scenes with screenshots and vertex offload's byte-for-byte validation (each stage and arithmetic
  the GPU has), the settings screen and the fallback toast. On the Fabric target `check` depends on `runClientGameTest`,
  so `build` starts the game. CI runs them under `xvfb-run` on Mesa's software OpenGL and a second time on Vulkan with
  Mesa's lavapipe (`-Pmobium.graphicsBackend=vulkan`), on both Fabric targets, naming the API in both runs (26.4's
  "Default" picks one at random, and lavapipe there needs `-Pmobium.vulkanCpuDevice`). Screenshots land in
  `versions/<target>/build/run/clientGameTest/screenshots/`.
- **Self-check** (`benchmark/self_check.py [fabric|neoforge] [--api opengl|vulkan] [--minecraft 26.4]`,
  `debug/selfcheck/`): starts each dev client with a request file. Inside the game it walks through the checks
  (screens opened the loader's way, both languages, the Sodium pages, and in the benchmark world key presses, commands
  and pixel comparisons against vanilla), writes `<game dir>/mobium-selfcheck/report.txt` plus screenshots, restores
  every option it touched and closes the game. `--minecraft 26.4` runs the pre-release target (its world from `./gradlew :26.4-fabric:runBenchWorld`), where the steps for
  Sodium, Iris and EMF are skipped (none has a 26.4 build). On Vulkan it runs with the validation layer and fails on any message Mobium's objects or calls raise.
  `--from-options` chooses the API in `options.txt` as players do instead of by launch argument, which keeps Iris
  installed on Vulkan, where it does not run (`docs/vanilla-notes.md` §21). The shader pack steps are skipped while
  Iris does not run. `--mode` runs one part instead:
  - `gallery`: the `cache_gallery` scene only (every cached type, effects, shader pack, Fresh Animations). Failed count
    checks name why an object was not cached.
  - `offload`: vertex offload's GPU vertices against the CPU's and pictures against vanilla in `mob_pen_live` and
    `part_gallery` (with a row of dropped items of every item path), with the four setups' models, both expand
    stages and both arithmetics. `--arithmetic integer` starts the game as on a GPU without 64-bit floats.
  - `benchmark`: the players' `/mobium benchmark` with 5-second runs, its refusals and the built-in pack.
  - `profile-mobs [--scene <scene>]`: vertex offload off, on and without vertices (models' and items'), and one more
    run with vertex offload under Java Flight Recorder that the averages leave out (`--scene item_drops` for items).
    `profile` records `storage_room` under Java Flight Recorder with the static cache and without Mobium.
  - `expand-cost [--scene <scene>]`: vertex offload's fixed cost per frame (compute against the vertex stage, CPU time
    per step, GPU timestamps of the frame and of each pass, `ExpandProfile`). `--scene "display_build items"` measures
    vertex offload off, on without its items (`offload.items`) and on with them.
  - `cachecost`: `/mobium cachecost 20 2` in the dev window (a hint, not the protocol). `iris-without-mobium`: the first
    shader pack with Mobium off.

## Config and settings

`config/mobium.json` through konfig, `{"version", "config"}`, format version 1 (`config/ConfigHandler.kt`). A file of
another format gets the defaults, a format change bumps `CONFIG_VERSION` and adds a migration branch, and unknown keys
keep failing. Contents (`config/Config.kt`): the global switch, the static cache's switch (`cache`) with its memory
budget and eight type switches, and vertex offload's switch (`offload`) with its item switch and excluded entity types.
One settings screen built from vanilla's option widgets (`config/screen/MobiumSettingsScreen.kt`) edits a copy and
applies it on Done and Escape, as vanilla's options screens keep their changes. Cancel drops it. It opens from Mod Menu
(Fabric) and the NeoForge mod list. With Sodium, Mobium's pages in its video settings (`config/SodiumOptions.kt`,
Sodium Config API), one per section of the settings screen (General, Static cache, Vertex offload), have the same
options. On both, a module switch's tooltip adds why the module draws vanilla when it is
switched on (`ModuleStates.statusIfSwitchedOn`: another mod, the GPU, a failure, the A/B key). `en_us` and `de_de` keep
identical keys (`LangKeysTest`).

## Package map

```
dev.nyon.mobium
├── MobiumEntrypoint.kt, Mobium.kt, MobiumKeys.kt   # loader entrypoints (Stonecutter), bootstrap, key bindings
├── bench/        # /mobium bench, suite, compare, cachecost, stages, benchmark, plus FrameRecorder, BenchPack,
│                 #   BenchAutorun, ModuleComparison, CacheCost
├── cache/        # Static cache: StaticCache, Capture, CaptureConsumer, SectionBucket, Cache/EntityPolicy, fingerprints,
│                 #   LightStamps, MemoryBudget, CachedBlockEntity/CachedEntity, ExtendedSubmits (Fabric renderer API)
├── config/       # Config, ConfigHandler, settings screen, ModMenuImpl, SodiumOptions
├── core/         # ModuleState (rules), ModuleStates, Fallback, Capabilities, Compat, IrisCompat, EmfCompat
├── debug/        # AbToggle, F3 entries, Sections, Validation, ExpandProfile, VulkanValidation, selfcheck/
├── gpu/          # GpuBackend, RenderpearlBackend, RingBuffer + RingAllocator (unused), gl/GlCompute,
│                 #   vk/VkCompute, vk/VulkanSupport
└── offload/      # Vertex offload: PartTransform, ItemTransform, OffloadHooks, MeshPool, ItemMeshes, SodiumCubes,
                  #   OffloadBatch, ReservedRanges, ExpandPass, VulkanExpand, OffloadValidation, OffloadCheck, PathSampler
```

Mixins live in `src/main/java/dev/nyon/mobium/mixins` (compat mixins in `compat/emf` and `compat/iris`, Renderpearl's
Vulkan backend in `vulkan/`), shaders in
`src/main/resources/assets/mobium/shaders`, unit tests (pure Kotlin) in `src/test`, Fabric client gametests in
`src/gametest`. The hook table is `docs/vanilla-notes.md` §10.

## Design decisions

| Decision | Why |
| --- | --- |
| Capture through vanilla's own submit and prepare instead of building meshes | Resource packs, EMF/ETF and Iris's formats and ids are right by construction. Nothing downstream has to know Mobium exists |
| Draw through `PreparedRenderType.drawFromBuffer`, never Mobium's own shaders | Vanilla's pipelines and Iris's replacements stay in charge of what is drawn |
| One bucket per (section, render type), camera-relative vertices written by the CPU | A per-object offset would need a shader change Iris packs do not expect. An offset in the model-view matrix changes the fog |
| Vertex offload replaces `ModelPart.compile`, not the part walk | EMF overrides `render` and `compile` and animates inside `render`. Sodium's cube path sits below `compile` |
| Expand into vanilla's own uploaded vertex buffer | Vanilla's draw order and sorting stay untouched, and no draw call is added |
| The CPU path is the reference, compared byte for byte | A Kotlin copy of the shader's math would only test the copy. The 24k wrong normals on the Arc 140V were found this way |
| Measure what Mobium can change | GPU work that vanilla pays as well cannot be taken away, so `/mobium cachecost` and the CPU work of `/mobium compare` leave it out (`docs/benchmarks.md`, *What each module achieved*) |
| Vanilla first | Every feature has a config switch, a per-type switch and a runtime fallback. New hooks ship off until their screenshot tests pass |

## Project

| Topic | Value |
| --- | --- |
| Name, mod id | Mobium, `mobium` (mod id `mobium-test` for the gametests) |
| Maven group, package | `dev.nyon`, `dev.nyon.mobium` (mixins in `dev.nyon.mobium.mixins`) |
| Author, repository | `btwonion`, `btwonion/mobium`. Modrinth `mobium`, CurseForge `mobium-perf` |
| License | GPL-3.0 |
| Loaders | Fabric (and Quilt) and NeoForge from one source tree (Stonecutter, modstitch). Client only |
| Targets | `26.3-fabric`, `26.3-neoforge`, and `26.4-fabric` for the 26.4 pre-release (`settings.gradle.kts`) |
| Languages | Kotlin for all logic, Java for mixins. Java 25 |
| Config | konfig, `config/mobium.json` |
| Translations | `en_us.json`, `de_de.json` with identical keys |
| House structure | `btwonion/autodrop`, `btwonion/better-boat-movement` |
