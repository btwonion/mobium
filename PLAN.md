# Mobium: Plan

The current target: Mobium on Minecraft's Vulkan backend. Tick the checkboxes as tasks land and treat the release bar
(`docs/releasing.md`) as a hard stop. Keep *Current state* up to date at the end of every session. § numbers are
sections of `docs/vanilla-notes.md`.

---

## Current state

- Both modules run on Vulkan, vertex offload with doubles where the GPU has `shaderFloat64` and with integers
  elsewhere. The static cache stays off while Vitrail is installed.
- Vertex offload on Vulkan writes 0 differing vertices (self-check on both loaders, gametests on lavapipe in CI).
- Vertex offload draws items: dropped items, items in hands, frames and displays (`docs/benchmarks.md`, *Dropped
  items*, *Latest results*).
- The 26.4 targets (`26.4-fabric`, `26.4-neoforge`) build against the 26.4 release with Sodium 0.9.4. Gametests
  (Fabric) and self-check (both loaders, regular and `--mode offload`) pass there on OpenGL and Vulkan
  (`docs/compat.md`, *Minecraft 26.4*).
- Step 6's rounds ran on a desktop (Ryzen 7 7800X3D, RTX 4070 Ti, Windows 11) with the latest release's rendering:
  every `/mobium compare` on Vulkan (A, C) and OpenGL (A–D) holds the release bar, at most 1.012×
  (`docs/benchmarks.md`, *Latest results*).
- Open: the two checks under *Vertex offload without 64-bit floats*, and Iris, EMF, ETF and Vitrail on 26.4 once
  they publish builds for it (step 1).
- Open: on AMD's OpenGL driver the check finds positions one last bit off in the vertex stage and switches vertex
  offload off (`docs/compat.md`, [#70](https://github.com/btwonion/mobium/issues/70)).
- The config format is 1. Settings files of older formats do not decode and reset to the defaults once.
- ImmediatelyFast 1.17.1 works beside both modules. Enhanced Block Entities Reloaded 0.13.3 keeps the static cache off
  (§30, `docs/compat.md`).

---

## Vulkan (on 26.3) → release

**Goal:** both modules on Minecraft's Vulkan backend, with the same guarantee as on OpenGL: the same pixels and, for
vertex offload, the same vertex bytes as the game's own path.

1. **26.4.** The `26.4-fabric` and `26.4-neoforge` targets build against the 26.4 release (§20, §28). Iris, EMF, ETF
   and Vitrail have no 26.4 builds yet. Once one does, it goes on the 26.4 dev runtime (`vers.compatRuntime`) and the
   self-check covers it there.
2. **Tooling.** Done (§21).
3. **The static cache on Vulkan.** Done (§22).
4. **Vertex offload's dispatch on Vulkan.** Done (§23).
5. **Checks on Vulkan.** Done: self-check `--mode offload` on both loaders, the gametests on lavapipe in CI, vertex
   offload allowed on Vulkan by `ModuleRules`.
6. **Measure and document.**
   - [x] Benchmark rounds in the Prism instances on Vulkan for setups A and C and on OpenGL for A–D
         (`bench_full.py` runs both). B and D need Iris and stay on OpenGL.
   - [x] `docs/compat.md`, README, `changelog.md`.

**Release:** when the release bar (`docs/releasing.md`) holds on Vulkan in 26.3 as on OpenGL. If it does not, stop,
write up why in the PR and agree on the next step first.

**Decisions:**
- **Iris on Vulkan is not part of this target:** no Iris release draws on Vulkan, so setups B and D are measured on
  OpenGL only. With Iris installed and Vulkan chosen, both modules draw as without Iris (§21, `docs/compat.md`). When an
  Iris release draws on Vulkan: the self-check with it on Vulkan, both modules, before B and D are measured there.
- **Vitrail:** Vertex offload runs beside it. The static cache stays off while it is installed, since under a pack its
  buckets would need Vitrail's entity draw, which has no API (§27). Check again with each Vitrail release
  (`-Pmobium.vitrail`, `self_check.py --vitrail --vitrail-cache`).
- **GPUs without `shaderFloat64`:** Vertex offload computes its square roots and divisions in 32-bit integers there,
  with the same bytes (§26, which GPUs: `docs/compat.md`, *Known differences and limits*). On OpenGL those GPUs emulate
  doubles in the driver. The cost there is not measured *(verify)*.

---

## Vertex offload without 64-bit floats

Done except two checks on hardware Mobium has not run on (§26, `docs/architecture.md`, *Two arithmetics, same bytes*).

- [ ] On a real GPU without `shaderFloat64` (an Intel Iris Xe or Arc A-series laptop on Vulkan): the self-check's
      `--mode offload --api vulkan`, or in normal play F3 `mobium:modules` showing the GPU check without a difference.
- [ ] In a benchmark round: `expand-cost` and `mob_pen_live` with both arithmetics on GPUs with doubles (the Arc 140V,
      an Nvidia and an AMD card). If the integer arithmetic is no slower anywhere, it replaces the double one, and
      the `shaderFloat64` feature set and its mixin go.
