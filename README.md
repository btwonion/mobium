![Mobium: faster chests, signs, mobs and dropped items](https://raw.githubusercontent.com/btwonion/mobium/refs/heads/master/media/mobium-banner.png)

<!-- readme-sync:exclude -->
<div align="center">

[![Available on Modrinth](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/modrinth_vector.svg)](https://modrinth.com/mod/mobium)
[![Available on CurseForge](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/curseforge_vector.svg)](https://www.curseforge.com/minecraft/mc-mods/mobium-perf)

</div>
<!-- readme-sync:end -->

Mobium takes work off the CPU when the game draws chests, signs, mobs and dropped items. Every frame is still drawn
live from your view: Mobium keeps the shapes of things that stand still on the GPU instead of rebuilding them every
frame, and lets the GPU write the vertices of mobs and items.

Vanilla, Iris and Entity Model Features still decide how everything looks: Mobium changes how geometry reaches the GPU,
never what ends up on screen. It is a client-side performance mod for Fabric, Quilt and NeoForge.

## Performance

| Test scene | Without Mobium | With Mobium | Gain |
| --- | ---: | ---: | ---: |
| 1,000 chests and 300 signs | 300 FPS | 586 FPS | **+95 %** |
| 1,000 dropped items | 83 FPS | 239 FPS | **+188 %** |
| 1,000 dropped items with Complementary Reimagined | 11.7 FPS | 25.9 FPS | **+122 %** |
| 500 mobs | 287 FPS | 307 FPS | **+7 %** |
| 500 mobs with Fresh Animations | 101 FPS | 136 FPS | **+35 %** |
| 500 mobs with Fresh Animations and Complementary Reimagined | 13.6 FPS | 16.4 FPS | **+20 %** |

<sub>Average FPS on a laptop with Intel Arc 140V graphics, Sodium, OpenGL, 1920×1080. Raw data:
[btwonion/mobium-benchmarks](https://github.com/btwonion/mobium-benchmarks).</sub>

### Benchmarks wanted

These numbers come from one laptop. To find out how Mobium does on other hardware, we need your results. The
benchmark builds its own scenes, so results from different computers compare, and it takes about six minutes:

1. Create a new world: in the **World** tab set World Type to **Superflat** and the seed to `mobium`, and under
   **More → Data Packs** move **Mobium Benchmark** to the selected packs.
2. Type `/mobium benchmark` and leave the game alone until the result shows in chat. It measures a storage room and
   mob pens with Mobium off and on, and puts your settings back at the end.
3. Send us the file it names (in `mobium-bench` in your game folder, which opens when you click the name in chat): drop
   it in our [Discord server](https://nyon.dev/discord) or attach it to a
   [benchmark report](https://github.com/btwonion/mobium/issues/new?template=benchmark.yml) on GitHub.

The file already names your CPU, GPU, mods, shader pack and screen. The data pack is off in every other world, so the
scenes are only ever built in this one.

## Features

Mobium has two modules, each with its own switch in the settings. The **static cache** takes the things that stand
still, the **vertex offload** the things that move. Neither decides what is drawn: the game's own rendering code, your
resource packs and other mods still do.

| | Static cache | Vertex offload |
| --- | --- | --- |
| Takes | Chests, signs, heads, pots, shelves, item frames, armor stands and displays while they stand still | Mobs, armor, banners and other animated models, plus dropped items and items in hands, frames and displays |
| Saves | Rebuilding the object: its shape stays on the GPU and is drawn from there every frame until the object changes | Writing the vertices: the game still animates every model, the GPU writes the result |
| Needs | Nothing | OpenGL 4.3 or Minecraft's Vulkan renderer |

### Static cache

For things that stand still, the game's own rendering code builds the model once, resource packs and other mods'
changes included, and Mobium keeps its 3D shape on the GPU, not a picture of it. Every frame the GPU draws it like any
other model, from your view and with the game's lighting, fog and shader pack, but the CPU no longer rebuilds it. As
soon as something changes, such as a sign's text, the light or the item in a frame, Mobium has the game build it again.

- Chests of all kinds and shulker boxes
- Signs and hanging signs, with their text
- Skulls and heads, decorated pots, shelves
- Item frames, armor stands without armor, item and block displays

While a chest opens, a pot wobbles or anything else moves, the game draws it as usual.

### Vertex offload

Mobs, armor, banners and everything else built from model parts are still posed and animated by the game, Entity Model
Features and Fresh Animations. Only the last step moves: instead of the CPU writing every corner of every cube, a
shader on the GPU writes exactly the same vertices, also in Iris's shader pack formats. Items work the same way:
dropped items, items in hands, in frames and on displays keep the game's own models, colours and lighting, and the GPU
writes their faces. Mobium checks this on your GPU and lets the game draw as usual should a graphics driver ever
disagree.

The gain is largest where writing vertices is expensive: many mobs, piles of dropped items, Fresh Animations or a
shader pack. With only a few mobs on screen it can cost slightly more than it saves, which shows only at several
hundred FPS. On OpenGL it needs version 4.3, which current Windows and Linux drivers have and macOS does not. It runs
on Minecraft's Vulkan renderer too (see the FAQ).

## Usage

Mobium works out of the box.

- **Settings:** Mod Menu (Fabric), the mods list (NeoForge) or Mobium's pages in Sodium's video settings, with a
  switch for each module and every cached type.
- **Toggle key:** switches Mobium off and on live, to compare in the same spot. It is the key right of <kbd>P</kbd>
  (<kbd>]</kbd> on a US keyboard, <kbd>+</kbd> on a German one), listed as "Toggle Mobium" in the controls.
- **F3:** the debug entries `mobium:modules` and `mobium:timings` show what Mobium does and where the frame time goes.
- **`/mobium benchmark`:** measures Mobium off and on in a world made with the Mobium Benchmark data pack (see above).

If something goes wrong inside Mobium, it switches the affected part off, shows one message and lets the game draw as
usual.

## Compatibility

| Mod | Status |
| --- | --- |
| Sodium | Works, and Mobium adds its pages to Sodium's video settings |
| Iris with shader packs | Works, shadow pass included, tested with Complementary Reimagined. On Vulkan Iris draws no shader packs yet, and Mobium works as without Iris |
| Entity Model Features / Entity Texture Features, Fresh Animations | Works |
| Mod Menu | Opens Mobium's settings |
| ImmediatelyFast | Works |
| Enhanced Block Entities, Vanillate, Accelerated Rendering | These do the same job, so Mobium switches off its overlapping part |
| Vitrail (shader packs on Vulkan) | Partly: vertex offload works, the static cache stays off while Vitrail is installed |

## FAQ

**Do I need to install Mobium on the server?**

No. Mobium is client-side only and works in singleplayer and on any server.

**Does Mobium change how things look?**

It must not. Automated test scenes compare Mobium's picture pixel by pixel with the game's own. If you see a
difference, press the toggle key to check whether it goes away with Mobium off, and please report it, ideally with a
screenshot taken with Mobium on and one with it off.

**Does Mobium show prerendered images or fake frames?**

No. Mobium adds no frames and swaps in no pictures: the game draws every frame itself, from your view, with its own
lighting, fog and your shader pack. For chests, signs and other things that stand still, Mobium keeps their 3D shape on
the GPU, the way the game already keeps the blocks around you, so the CPU does not rebuild them every frame. When one
changes, the game builds it again. Mobs and items are not kept at all: the game animates them every frame, and only
writing their vertices moves to the GPU. Press the toggle key while you look around to compare with Mobium off.

**Does Mobium work with Vulkan?**

Yes, on OpenGL and on Minecraft's Vulkan renderer alike. Two things differ on Vulkan:

- Iris's shader packs do not work on Vulkan yet: with Iris installed the game runs without them there, and Mobium
  works as it does without Iris.
- Vitrail, a shader pack mod for the Vulkan renderer: Mobium's vertex offload works with it, but its static cache stays
  off while Vitrail is installed.

## Support

If you need help with any of my mods, join my [Discord server](https://nyon.dev/discord?utm_source=mobium), or open an issue on
[GitHub](https://github.com/btwonion/mobium/issues).
