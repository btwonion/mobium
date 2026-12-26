# CLAUDE.md

Mobium is a client-side Minecraft performance mod (Kotlin, mixins in Java) for Fabric/Quilt and NeoForge, built from
one source tree with [Stonecutter](https://stonecutter.kikugie.dev/) and
[Modstitch Toolkit](https://github.com/isXander/modstitch-toolkit). Targets: `26.3-fabric`, `26.3-neoforge`,
`26.4-fabric`, `26.4-neoforge` (`settings.gradle.kts`). When unsure about structure, follow `btwonion/autodrop`.

**The one rule:** Mobium may change how geometry reaches the GPU, never what ends up on screen.

## How it works

Two modules, each switching between Mobium's path and vanilla's, never between two pictures:

- **Static cache** (`cache/`): block entities and entities that stand still are captured once through vanilla's own
  submit and prepare, kept per (chunk section, render type) in GPU buffers and drawn with vanilla's
  `PreparedRenderType.drawFromBuffer` after `executeSolid` until they change.
- **Vertex offload** (`offload/`): models are still posed on the CPU (`setupAnim`, EMF), only `ModelPart.compile` and
  `ItemFeatureRenderer.prepareMainSubmit` are replaced. They reserve vertex bytes in vanilla's staged buffer and write
  records, and `expand.comp` writes the vertices into vanilla's uploaded buffer right after `upload()`, byte for byte
  what the CPU would have written (raw GL 4.3 in `gpu/gl`, raw Vulkan in `gpu/vk`, since Renderpearl has no compute).
  The CPU path is the reference: `OffloadValidation` compares byte for byte in dev, `OffloadCheck` samples on players'
  GPUs and switches the module off on a difference.
- **Core** (`core/`): `ModuleRules` (pure, unit-tested) resolves each module to on or one `OffReason`. The fallback
  ladder goes per submit, per type (3 failures), per module (exception or GPU error: off for the session, one toast).
- **Debug** (`debug/`, `bench/`): A/B key, F3 `mobium:modules` and `mobium:timings`, `/mobium bench|suite|compare|
  cachecost|stages|benchmark`, the self-check in `debug/selfcheck/`.

`docs/vanilla-notes.md` holds every vanilla, Sodium, Iris, EMF/ETF, Vitrail and driver detail the code relies on, by
section number (§0 the frame's stages, §10 the hook table). The code points at those numbers.

## Commands

JDK 25.

```bash
./gradlew build                            # all targets (CI). Jars in versions/<target>/build/libs/
./gradlew :26.3-fabric:test                # unit tests (src/test, pure Kotlin)
./gradlew :26.3-fabric:runClient           # dev client (game dir versions/<target>/run)
./gradlew :26.3-fabric:runClientGameTest   # Fabric client gametests (build runs them too: a game window opens)
./gradlew "Set active project to 26.3-neoforge"
python3 benchmark/self_check.py [fabric|neoforge] [--api opengl|vulkan] [--minecraft 26.4] [--mode gallery|offload|benchmark|expand-cost|…]
python3 benchmark/bench_full.py            # every benchmark round the release bar needs, unattended (--dry-run)
```

Run tasks take `-Pmobium.graphicsBackend=opengl|vulkan`, `-Pmobium.vulkanValidation`, `-Pmobium.vulkanCpuDevice`
(lavapipe on 26.4), `-Pmobium.tinyReserves`. The self-check writes `<game dir>/mobium-selfcheck/report.txt` and screenshots.

## Ground rules

- **You cannot see the game.** For every rendering change: extend `debug/selfcheck/SelfCheck.kt`, run it on both
  loaders, read its screenshots, and end the PR with a *How to verify* section (Gradle task, scene, keys, what correct
  and broken look like, benchmark numbers if performance changed).
- **Vertex offload writes exactly the CPU's bytes.** Any change to `expand.comp` or the records keeps `--mode offload`
  at 0 differing vertices in both expand stages, both arithmetics and on Vulkan.
- **Never guess the Minecraft API.** 26.x is unobfuscated: read the decompiled source. New findings go in a new section
  at the end of `docs/vanilla-notes.md`. Never renumber.
- **Vanilla first.** Every feature has a config switch, a per-type switch and a runtime fallback. New hooks ship
  disabled until their screenshot tests pass. Iris shader packs and EMF/ETF with Fresh Animations must keep working.
  Never bypass `setupAnim`.
- **Hot paths** (per frame, entity, part): no allocation, boxing, capturing lambdas or Kotlin collection operators.
  `@JvmField`, primitive arrays, `MemoryUtil`. Render thread only, Mobium starts no threads.
- **Other mods decide the load.** Nothing Mobium reserves (buffers, pools, lists) may be a limit: start it with
  `Reserve.start`, grow it with `Reserve.grown`, or leave the rest to vanilla. Put back every GL state a pass changes.
  After touching a reservation run `self_check.py --mode load --tiny-reserves`, where everything has to grow.
- **Mixins** stay thin: inject and forward to Kotlin, handlers prefixed `mobium$`, MixinExtras over `@Redirect` and
  `@Overwrite`, a comment naming the vanilla behaviour changed and its fallback. Compat mixins live in
  `mixins/compat/` and apply only when their mod is present (`MobiumMixinPlugin`).
- **Writing:** no semicolons or em dashes in anything a person reads (docs, comments, logs, messages, translations,
  commits, PRs). Comments say why, not what, and describe the code as it is now: no history, dates or names. Test
  results and measurements go in the PR and `../mobium-benchmarks`, not in docs or comments.

## Stonecutter

- Version and loader code lives in comments (`//? if >26.3`, `/*? if fabric {*/ … /*?} else {*/ … /*?}*/`). Each
  `//? if` stays on its own line directly above the line it guards. After touching directives, switch to another
  target and back and check `git diff` is empty.
- The repo is committed with `26.3-fabric` active. Switch back before committing.
- Edit only `src/`, never `versions/*/build/generated/stonecutter`. Shared properties in `gradle.properties`, per
  target ones (`vers.deps.*`, `modstitch.platform`) in `versions/<target>/gradle.properties`. A class that only moved
  package between versions is swapped in `build.gradle.kts` (`stonecutter { replacements }`).
- The configuration cache is on: task actions and provider lambdas capture locals, never `project` or script values.
  Dev-only mods go in `localRuntime`.

## Dev environment

- Worktrees lack the gitignored run folders. Copy `versions/26.3-fabric/run/`, `versions/26.3-neoforge/run/`,
  `versions/26.3-fabric/build/bench-world` and `bench-packs` from the main checkout before a self-check.
- Test assets in both `run/` folders: `shaderpacks/ComplementaryReimagined_r5.9.3.zip`,
  `resourcepacks/FreshAnimations_v1.10.3.zip`.
- Vulkan needs Khronos' validation layer (`VK_ADD_LAYER_PATH`, §21). Iris draws nothing on Vulkan, and on NeoForge it
  crashes with Complementary with or without Mobium (the self-check skips the pack there).
- 26.4 targets run with Sodium only (no Iris, EMF, ETF or Vitrail builds). Always name the API there, since 26.4's
  "Default" picks one at random. §20 and §28 describe the version the targets build against.

## Config and translations

konfig, `config/mobium.json` as `{"version", "config"}`. A format change bumps `CONFIG_VERSION` and adds a migration
branch. Unknown keys keep failing (no `ignoreUnknownKeys`). `en_us.json` and `de_de.json` keep identical keys
(`LangKeysTest`).

## Pull requests and releases

- One branch from `master` per piece of work, one PR. PRs are squash-merged, so the PR title and the branch's commit
  messages become `master`'s history. Merging is the maintainer's call.
- `changelog.md` holds only the upcoming release's notes: one line per entry, at most 120 characters, what changed for
  players.
- **Release bar**, a hard stop for every release (if it fails, stop and agree on the next step in the PR): the
  self-check on both loaders on OpenGL and Vulkan (regular and `--mode offload`) and the gametests show 0 changed
  pixels, 0 differing vertices and no validation-layer message from Mobium, and every `/mobium compare` in
  `bench_full.py`'s rounds has the frame with the module at most 1.03× the frame without it.
- Releases run from `release.yml` (`./gradlew releaseMod`), which only the maintainer runs, never Claude Code. Version:
  the next after `gh release list`, a new module is a new minor version, `mod.beta=0` is stable. `release.yml` also
  makes `README.md` the Modrinth and CurseForge description.
