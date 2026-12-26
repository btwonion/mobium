# Vanilla notes (Minecraft 26.3)

How Minecraft 26.3 draws entities and block entities, where Sodium, Iris, EMF and ETF change that, and where Mobium
hooks in, read from the decompiled sources. Every claim below names the class and method it comes from. Section numbers are referenced from the code. New findings get a new section at
the end.

Sources read:

| What | Version | How |
| --- | --- | --- |
| Minecraft client | 26.3 (unobfuscated) | Vineflower 1.12 on Loom's `minecraft-client.jar`. NeoForge patches from MDG's `minecraft-patched-26.3.0.94-sources.jar` |
| Sodium | `mc26.3-0.9.2-fabric` | Vineflower on the Modrinth jar |
| Iris | `1.11.7+26.3-fabric` | Vineflower on the Modrinth jar |
| Entity Model Features | `3.3.12-fabric-26.3` | Vineflower on the Modrinth jar |
| Entity Model Features | `3.3.16-fabric-26.3`, `3.3.16-neoforge-26.3` | `javap -c -p` on the Modrinth jars (§31) |
| Entity Texture Features | `7.2.6-fabric-26.3` | Vineflower on the Modrinth jar |
| ImmediatelyFast | `1.17.1+26.3` (Fabric and NeoForge) | Its source at the tag `v1.17.1` (§30) |
| Enhanced Block Entities Reloaded | `0.13.3` (26.3) | Its source at the tag `0.13.3` (§30) |

Excerpts are shortened (`…`) and use the decompiler's names. Local variable names may differ from Mojang's.

---

## 0. The frame at a glance

26.3 splits world-object rendering into four stages that run at different times and touch different data. Posing
(`setupAnim`) and tessellation are not stages of their own: both happen inside **prepare**, per submit, right before
the vertices are written.

| # | Stage | Entry point | What happens |
| --- | --- | --- | --- |
| 1 | Extract | `LevelExtractor.extract(DeltaTracker, Camera, float)` | Culls entities and block entities and builds one render state object per visible object (`EntityRenderState`, `BlockEntityRenderState`). |
| 2 | Submit | `LevelRenderer.render(…)` → `submitFeatures(LevelRenderState, SubmitNodeCollector, boolean)` | Each renderer turns its state into submit records (`ModelFeatureRenderer.Submit`, `ItemFeatureRenderer.Submit`, …) in `SubmitNodeStorage`. No vertices yet. |
| 3 | Prepare | `FeatureRenderDispatcher.prepareFrame(SubmitNodeStorage)` | Records are grouped by phase and feature type. Each feature renderer writes vertices into **one shared `StagedVertexBuffer`** per frame. For models this is where `Model.setupAnim` and `ModelPart.render` run. Ends with one upload of all vertices to pooled GPU buffers. |
| 4 | Execute | `LevelRenderer.addMainPass(…)` → `PreparedFrame.executeSolid/executeTranslucent/executeOit/…` | Frame-graph passes draw the prepared groups through `PreparedRenderType.drawFromBuffer(ExecuteInfo, RenderPass)`. |

`LevelRenderer.render` (stages 2–4) in order: `submitFeatures` → `featureRenderDispatcher.prepareFrame(submitNodeStorage)`
→ build frame graph (`clear`, `sky`, `main` pass, entity-outline post chain) → `frame.execute(…)` →
`featureFrame.close()`.

Graphics layer: `com.mojang.renderpearl` with `api`, `backend` (`opengl`, `vulkan`, `common`, `api`) and `frontend`
exists, and `com.mojang.blaze3d` is still there too (`RenderSystem`, `vertex`, `platform`,
`pipeline`, …). Windowing moved from GLFW to SDL (`SDLVideo` in `GlDevice`).

---

## 1. Block entities: iteration, culling, submit

### Extract (vanilla)

`LevelExtractor.extractVisibleBlockEntities(Camera camera, float deltaPartialTick, LevelRenderState levelRenderState)`
walks the visible sections and the globally rendered block entities:

```java
ObjectListIterator iterator = this.levelRenderer.visibleSections().iterator();
while (iterator.hasNext()) {
   SectionRenderDispatcher.RenderSection section = …;
   List<BlockEntity> renderableBlockEntities = section.getSectionMesh().getRenderableBlockEntities();
   if (!renderableBlockEntities.isEmpty() && !(section.getVisibility(Util.getMillis(), chunkFadeDuration) < 0.3F)) {
      for (BlockEntity blockEntity : renderableBlockEntities) {
         … breakProgress = new ModelFeatureRenderer.CrumblingOverlay(progresses.last().getProgress(), poseStack.last()) …
         BlockEntityRenderState state = this.levelRenderer.blockEntityRenderDispatcher()
            .tryExtractRenderState(blockEntity, deltaPartialTick, breakProgress, false);
         if (state != null) levelRenderState.blockEntityRenderStates.add(state);
      }
   }
}
// then level.getGloballyRenderedBlockEntities() with isGloballyRendered = true
```

Culling is therefore: section visibility (frustum + occlusion graph via `visibleSections()`), section fade-in
(`getVisibility < 0.3` skips the section), and per block entity
`BlockEntityRenderer.shouldRender(T, Vec3 cameraPosition)` (default: within `getViewDistance()`, 64 blocks).

`BlockEntityRenderDispatcher.tryExtractRenderState(E, float partialTicks, CrumblingOverlay, boolean isGloballyRendered)`
allocates a **new render state per block entity per frame**:

```java
S state = renderer.createRenderState();
renderer.extractRenderState(blockEntity, state, partialTicks, cameraPosition, breakProgress);
```

`BlockEntityRenderState.extractBase` fills `blockPos`, `blockState`, `blockEntityType`, `lightCoords`
(`LightCoordsUtil.getLightCoords(level, pos)`) and `breakProgress`.

### Submit

`LevelRenderer.submitBlockEntities(PoseStack, LevelRenderState, SubmitNodeCollector)` (private) translates to the
block position relative to the camera and calls the public dispatcher:

```java
poseStack.translate(blockPos.getX() - camX, blockPos.getY() - camY, blockPos.getZ() - camZ);
this.blockEntityRenderDispatcher.submit(renderState, poseStack, submitNodeCollector, levelRenderState.cameraRenderState);
```

`BlockEntityRenderDispatcher.submit(S state, PoseStack, SubmitNodeCollector, CameraRenderState)` looks up the renderer
by `state.blockEntityType` and calls `BlockEntityRenderer.submit(…)` (wrapped in a crash report).

Example, `ChestRenderer.submit`: one `submitModel(model, open, poseStack, light, NO_OVERLAY, -1, spriteId, sprites, 0)`
using the atlas sprite as `UvMapping`, plus `order(1).submitCrumblingOverlay(…)` while breaking. `ChestRenderState.open`
comes from `ChestBlock.opennessCombiner(blockEntity)….get(partialTicks)` (`ChestLidController.getOpenness(float)`),
so a closed chest has `open == 0`. The chest model's state type is a boxed `Float`.

### What Sodium 0.9 replaces

`net.caffeinemc.mods.sodium.mixin.core.render.world.LevelExtractorMixin`:

- cancels `extractVisibleBlockEntities` at HEAD and calls
  `SodiumWorldRenderer.extractBlockEntities(Camera, float, Long2ObjectMap<SortedSet<BlockDestructionProgress>>, LevelRenderState)`,
  which iterates Sodium's own render lists (`RenderRegion.getCulledBlockEntities(sectionId)`, then
  `getGlobalBlockEntities`) and still calls vanilla `BlockEntityRenderDispatcher.tryExtractRenderState` per block entity.
- `@Overwrite`s `setBlocksDirty`, `setSectionDirtyWithNeighbors`, `setBlockDirty(BlockPos, boolean)` and
  `setSectionDirty(int, int, int, boolean)` to schedule its own rebuilds.

Submit is untouched: Sodium does not mixin `LevelRenderer.submitBlockEntities` or `BlockEntityRenderDispatcher`.
The Sodium 0.9.2 **NeoForge** jar additionally targets a NeoForge-patched
`extractVisibleBlockEntities(Camera, float, LevelRenderState, Frustum)` that NeoForge 26.3.0.94 does not have (crash on
startup). 0.9.3-beta.1, which the NeoForge target uses, has no such mixin.

**Consequence for the static cache:** the per-object choke points shared by vanilla, Sodium and Iris's shadow pass are
`BlockEntityRenderDispatcher.tryExtractRenderState` (extract) and `BlockEntityRenderDispatcher.submit` (submit).

---

## 2. Item frames, armor stands, display entities

All entities go through `LevelExtractor.extractVisibleEntities(Camera, Frustum, DeltaTracker, LevelRenderState)`
(`EntityRenderDispatcher.shouldRender(…)` frustum/distance test plus `isSectionCompiledAndVisible`) →
`EntityRenderDispatcher.extractEntity(Entity, float)`, and are submitted by
`EntityRenderDispatcher.submit(S, CameraRenderState, double x, double y, double z, PoseStack, SubmitNodeCollector)`:
translate by camera-relative position plus `renderer.getRenderOffset(state)`, `renderer.submit(…)`, then
`submitFlame` (if burning) and `submitShadow` (if `shadowPieces` is not empty). `EntityRenderer.submit` adds leashes and
the name tag.

| Entity | Renderer and submits |
| --- | --- |
| Item frame | `ItemFrameRenderer.submit`: frame block model via `BlockModelRenderState.submitWithZOffset(…)` (render type `RenderTypes.entitySolidZOffsetForward(LOCATION_BLOCKS)`). A held item via `ItemStackRenderState.submit(…)` → `submitItem`. A map via `MapRenderer.render(…)` → `submitCustomGeometry(pose, RenderTypes.text(mapTexture), …)` per map and per decoration. Rotation is `state.rotation`, glow frames use full-bright light. |
| Armor stand | `ArmorStandRenderer.submit` picks small/big model, then `LivingEntityRenderer.submit` (below). |
| Block display | `DisplayRenderer.BlockDisplayRenderer.submitInner` → `state.blockModel.submit(…)`. |
| Item display | `DisplayRenderer.ItemDisplayRenderer.submitInner` → `state.item.submit(…)`. |
| Text display | `DisplayRenderer.TextDisplayRenderer.submitInner` → text submits. |

`DisplayRenderer.submit` applies `calculateOrientation(…)` from `billboardConstraints()`: `FIXED` uses only the entity
rotation, `HORIZONTAL`/`VERTICAL`/`CENTER` use the camera rotation, then `transformation().get(interpolationProgress)`.
Only `FIXED` displays with finished interpolation have a camera-independent pose.

`LivingEntityRenderer.submit` submits the body with
`submitModel(this.model, state, poseStack, renderType, light, overlay, tint, null, outlineColor)` and, if it has layers,
**calls `this.model.setupAnim(state)` itself** before `layer.submit(…)` so that layers can read the posed parts (held
items, armor). The body is posed again in prepare, so a living entity with layers runs `setupAnim` at least twice per
frame.

---

## 3. The model feature renderer

### Submit record

`SubmitNodeCollection.submitModel(Model<? super S>, S state, PoseStack, RenderType, int light, int overlay, int tint,
@Nullable UvMapping, int outlineColor)`. It takes a `UvMapping`:

```java
PoseStack.Pose pose = poseStack.last().copy();
if (!renderType.isOutline()) {
   ModelFeatureRenderer.Submit<S> submit = new ModelFeatureRenderer.Submit<>(renderType, pose, model, state, lightCoords,
      overlayCoords, tintedColor, uvMapping, null);
   if (renderType == RenderTypes.waterMask()) this.waterMask.submit(submit);
   else if (!renderType.forceSolidModelPhase() && renderType.hasBlending()) this.translucentModels.submit(submit);
   else this.solid.submit(submit);
}
if (outlineColor != 0) { … this.outline.submit(new ModelFeatureRenderer.Submit<>(outlineRenderType, …)); }
```

The record keeps a **reference** to the shared `Model` and to the render state. Posing is deferred. A glowing entity
is submitted twice (normal + outline) and therefore posed and tessellated twice.

### Prepare: `setupAnim` runs right before tessellation

`ModelFeatureRenderer.prepareModel(ModelFeatureRenderer.Submit<S>)`, called from `buildGroup` for every submit of a
group:

```java
this.poseStack.last().set(submit.pose());
VertexConsumer buffer = this.getVertexBuilder(submit.renderType());
if (submit.sheetedDecalPose() != null) buffer = new SheetedDecalTextureGenerator(buffer, submit.sheetedDecalPose(), 1.0F);
else if (submit.uvMapping() != null) buffer = submit.uvMapping().wrap(buffer);
Model<? super S> model = submit.model();
model.setupAnim(submit.state());
model.renderToBuffer(this.poseStack, buffer, submit.lightCoords(), submit.overlayCoords(), submit.tintedColor());
```

`Model.setupAnim(S)` defaults to `resetPose()` (every part back to its initial pose). `Model.renderToBuffer` is
`final` and only calls `root().render(poseStack, buffer, light, overlay, color)`.

NeoForge 26.3.0.94 patches `prepareModel`: between `setupAnim` and `renderToBuffer` it calls
`ClientHooks.updateModelVisibility(model, state)` (part visibility from `RegisterRenderStateModifiersEvent`) and
afterwards `ClientHooks.resetVisibility(previous)`. Wrapping the two vanilla calls works on both loaders.

### Part tree walk

`ModelPart.render(PoseStack, VertexConsumer, int light, int overlay, int color)`:

```java
if (this.visible) {
   if (!this.cubes.isEmpty() || !this.children.isEmpty()) {
      poseStack.pushPose();
      this.translateAndRotate(poseStack);
      if (!this.skipDraw) this.compile(poseStack.last(), buffer, lightCoords, overlayCoords, color);
      for (ModelPart child : this.children.values()) child.render(poseStack, buffer, lightCoords, overlayCoords, color);
      poseStack.popPose();
   }
}
```

- `visible == false` hides the part **and its children**. `skipDraw` hides only the part's own cubes.
- Parts with neither cubes nor children are skipped without touching the pose stack.
- Children are visited in `Map` iteration order of `children` (the map passed to the constructor).
- `translateAndRotate`: translate by `(x, y, z) / 16`, rotate by `Quaternionf().rotationZYX(zRot, yRot, xRot)` if any
  angle is non-zero, scale by `(xScale, yScale, zScale)` if not 1.
- `compile` (private) → `Cube.compile(PoseStack.Pose, VertexConsumer, light, overlay, color)` per cube, which transforms
  each polygon normal with `pose.transformNormal` and each vertex position (`Vertex.x/16` …) with `pose.pose()` and
  writes `addVertex(x, y, z, color, u, v, overlay, light, nx, ny, nz)`. A cube has one `Polygon` per visible face
  (`visibleFaces`), four vertices each. UVs are baked into `Vertex.u/v` at construction (mirroring reverses the vertex
  order).

### UvMapping

`net.minecraft.client.renderer.texture.UvMapping` has `getU(float)`, `getV(float)` and
`default VertexConsumer wrap(VertexConsumer)` → `new SpriteCoordinateExpander(buffer, this)`, which only rewrites
`setUv(u, v)` to `setUv(mapping.getU(u), mapping.getV(v))`. Atlas sprites implement it (the chest passes
`sprites.get(spriteId)`). It is applied per submit, before the tree walk.

### Vertex format

`DefaultVertexFormat.ENTITY` (36 bytes): `Position` RGB32_FLOAT, `Color` RGBA8_UNORM, `UV0` RG32_FLOAT, `UV1`
RG16_SINT (overlay), `UV2` RG16_SINT (light), `Normal` RGBA8_SNORM.

---

## 4. Prepared frame: order, grouping, OIT

### Phases and groups

`SubmitNodeCollection(boolean useImprovedTransparency, TranslucentFeatureRenderPhase seeThrough)` creates the phases
`solid`, `waterMask`, `outline`, `alwaysOnTopGizmos`, `oitTranslucent` and, without improved transparency, separate
`shadows`, `nameTags`, `texts`, `shapeOutlines`, `translucentBlocksAndItems`, `translucentModels`,
`translucentCustomGeometry`, `breakingOverlay`, `afterTerrain`, `translucentGizmos`. **With improved transparency (OIT)
all of the translucent ones are the same `oitTranslucent` phase.** `SubmitNodeStorage.getSubmitsPerOrder()` holds one
collection per `order(int)` (crumbling overlays use order 1).

`SimpleFeatureRenderPhase.sortInto` emits per feature type first the unbatched submits, then one group per
`BatchableSubmit.batchKey()`. For models that is the `RenderType`, so solid models are grouped by render type.
Translucent phases (`TranslucentFeatureRenderPhase`) sort by `distanceToCameraSq()`.

`FeatureRenderDispatcher.prepareFrameWithContext`: `drainPhases(phase.sortInto(PhaseSubmitGrouper))` →
`beginPrepare` on every feature renderer → `group.prepare(…)` per feature type → `finishPrepare` →
`stagedVertexBuffer.upload()`.

`RenderTypeFeatureRenderer.prepareGroup` (base of the model, item, block model, text and custom geometry renderers)
creates a `Group` that appends one `StagedVertexBuffer.Draw` per render type (`getOrAddDraw` reuses an existing draw
of the same `PreparedRenderType` when the group may reorder). `RenderType.prepare()` resolves textures and writes the
**`DynamicTransforms` uniform from `RenderSystem.getModelViewMatrixCopy()`** at prepare time.

`StagedVertexBuffer` (one per `RenderBuffers`, `RenderBuffers.stagedVertexBuffer()`, initial 4 MiB): CPU
`BufferBuilder`s over one `ByteBufferBuilder`. `upload()` lays out all draws, writes them into a mapped staging
`GpuBuffer`, sorts quads where required, and `copyToBuffer`s into pooled vertex and index buffers. Pools are recycled
in `endFrame()`.

### Execute order in the level

`FeatureRenderDispatcher.renderAllFeatures(RenderPass, PreparedFrame)` (solid → translucent → translucent after
terrain → see-through → always on top) is **not** used for the level. It is used by `GameRenderer` (hand),
`GuiItemAtlas`, `PictureInPictureRenderer` and Iris's shadow pass. The level calls the phases itself from the `main`
frame pass in `LevelRenderer.addMainPass`:

1. Render pass "Main" (classic) or "Solid" (OIT): `executeSolid` → opaque terrain
   (`ChunkSectionLayerGroup.OPAQUE`), then `featureFrame.executeSolid(renderPass)`.
2. Classic transparency (same pass): `featureFrame.executeTranslucent` (first shadows, translucent models, name tags,
   texts and translucent custom geometry, then shape outlines and translucent gizmos, then translucent blocks and items,
   breaking overlay and water mask) → translucent terrain → `executeTranslucentAfterTerrain` → clouds, weather, world
   border.
3. OIT (`GameRenderer.useImprovedTransparency()`): `executeOit` loops `OitStage.values()` = `DEPTH_BOUNDS`,
   `TRANSMITTANCE`, `ACCUMULATE`. Per stage it renders OIT terrain, then opens a pass from
   `OitRenderPassProvider.createRenderPass(stage, …)` and calls `featureFrame.executeOit(stage, renderPass)`, which
   draws every `oitTranslucent` group with `PreparedRenderType.drawFromBufferOit(info, stage, renderPass)` (the render
   type's `OitPipelineSet.getPipeline(stage)`). **Every translucent feature is drawn three times**. Vertices are
   uploaded once. After `DEPTH_BOUNDS` a depth-bounds cull pass runs. The stages end in an "OIT Composite" pass.
4. "Outline" pass into the entity outline target (`executeOutline`), "See through features", "Always on top features".

Each draw is `PreparedRenderType.drawFromBuffer(StagedVertexBuffer.ExecuteInfo, RenderPass)`:

```java
renderPass.setPipeline(RenderSystem.getCompiledPipeline(renderPipeline));
RenderSystem.bindDefaultUniforms(renderPass);
renderPass.setUniform("DynamicTransforms", this.dynamicTransforms);
renderPass.setVertexBuffer(0, info.vertexBuffer().slice());
for (PreparedRenderType.Texture texture : this.textures) renderPass.setUniform(texture.name, texture.textureView, texture.sampler);
renderPass.setIndexBuffer(indexBuffer, info.indexType());
renderPass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0);
```

`ExecuteInfo(GpuBuffer vertexBuffer, @Nullable GpuBuffer customIndexBuffer, IndexType, int baseVertex, int firstIndex,
int indexCount, PrimitiveTopology)` is a public record, so Mobium can draw its own vertex buffers through exactly this
path (with `RenderSystem.getSequentialBuffer(topology)` as index buffer for unsorted quads).

---

## 5. Renderpearl

| Topic | Finding |
| --- | --- |
| Device | `RenderSystem.getDevice()` / `tryGetDevice()` → `GpuDevice` (`FrontendGpuDevice` around a `GpuDeviceBackend`). `getDeviceInfo()` → `DeviceInfo(name, vendorName, driverInfo, isZZeroToOne, backendName, timestampPeriod, DeviceLimits, DeviceFeatures, underlyingExtensions, HintsAndWorkarounds, DeviceType)`. `backendName` is `"OpenGL"` (`GlHeuristics.createDeviceInfo`) or `"Vulkan"` (`VulkanDevice`). |
| Features | `DeviceFeatures(wireframeFillMode, shaderDrawParameters, multiDrawDirectInterleaved, multiDrawDirectSeparate, multiDrawIndirect, drawIndirect, nonZeroFirstInstance, persistentMapping)`. On GL, `underlyingExtensions` lists only the extensions Mojang enabled, not all of them. |
| Buffers | `GpuDevice.createBuffer(Supplier<String> label, @Usage int usage, long size)` or `(…, ByteBuffer data)`. Usages: `MAP_READ 1`, `MAP_WRITE 2`, `HINT_CLIENT_STORAGE 4`, `COPY_DST 8`, `COPY_SRC 16`, `VERTEX 32`, `INDEX 64`, `UNIFORM 128`, `UNIFORM_TEXEL_BUFFER 256`, `INDIRECT_PARAMETERS 512`. **No storage-buffer usage.** |
| Upload | `CommandEncoder.writeToBuffer(GpuBufferSlice, ByteBuffer)`, `copyToBuffer(GpuBufferSlice, GpuBufferSlice)`, `GpuBuffer.map(offset, length, read, write)` → `GpuBufferSlice.MappedView`. `createFence()`. Vanilla stages through a mapped buffer and copies (`StagedVertexBuffer.uploadDrawsToBuffers`). |
| Drawing | `CommandEncoder.createRenderPass(RenderPassDescriptor)`. `RenderPass.setPipeline(CompiledRenderPipeline)`, `setUniform(name, GpuBufferSlice / GpuTextureView + GpuSampler)`, `setVertexBuffer(slot, slice)`, `setIndexBuffer(GpuBuffer, IndexType)`, `drawIndexed`, `multiDrawIndexed`, `drawIndexedIndirect`, `pushConstants`. Pipelines come from `RenderSystem.getCompiledPipeline(RenderPipeline)`. |
| Compute | **None in the API.** No compute pipeline, no dispatch, no storage buffers. `VulkanDevice` creates an internal `computeQueue` (falls back to the graphics queue) but does not expose compute. The Vulkan backend in detail: §18. |
| GL interop | Buffers from the GL backend are `com.mojang.renderpearl.backend.opengl.GlBuffer` (returned unwrapped by `FrontendGpuDevice.createBuffer`) with public `int handle()`. LWJGL capabilities are created on the render thread in the `GlDevice` constructor (`GL.createCapabilities()`), so `GL.getCapabilities()` works there. Mobium's GL compute path therefore uses raw GL 4.3 on a Renderpearl-created buffer's handle plus `glMemoryBarrier`. |
| Backend selection | `PreferredGraphicsApi` from the options or the launch argument. OpenGL is 26.3's default (§21, 26.4: §20). |

---

## 6. Change signals

| Signal | Where it surfaces on the client | Notes |
| --- | --- | --- |
| Block entity data | `ClientPacketListener.handleBlockEntityData(ClientboundBlockEntityDataPacket)` → `BlockEntity.loadWithComponents(…)` | No render notification: vanilla re-extracts every frame. |
| Block events (chest lid, …) | `Level.blockEvent(BlockPos, Block, int, int)` → `BlockState.triggerEvent(…)`. Lids animate through `ChestLidController.getOpenness(float)` | The render state's `open` is non-zero while opening/closing. |
| Block state change | `ClientLevel.sendBlockUpdated(BlockPos, BlockState, BlockState, int)` → `LevelExtractor.blockChanged`. `ClientLevel.setBlocksDirty(BlockPos, BlockState, BlockState)` → `LevelExtractor.setBlockDirty` (only if `ModelManager.requiresRender(old, new)`) | Both mark the 3×3×3 neighbourhood of sections dirty. |
| Light change | `ClientChunkCache.onLightUpdate(LightLayer, SectionPos)` → `levelExtractor.setSectionDirty(x, y, z)`. Light packets: `ClientPacketListener.readSectionList(…)` → `ClientLevel.setSectionDirtyWithNeighbors` | Block entity light is read in `extractBase` every frame. |
| Section dirty (all of the above) | `LevelExtractor.setSectionDirty(int, int, int, boolean)` → `SectionUpdateTracker.setDirty` | **Sodium `@Overwrite`s this and its siblings**. Hook the `ClientLevel`/`ClientChunkCache` callers instead (Sodium only touches `ClientLevel.<init>`/`unload`, `ClientChunkCache.drop`/`replaceWithPacketData`). |
| Resource reload | `Minecraft` registers `ResourceManagerReloadListener`s in order. `EntityRenderDispatcher` (~l. 623) and `BlockEntityRenderDispatcher` (l. 633, rebuilds all renderers and models) come before `LevelExtractor` (l. 655) | Register Mobium's listener through the loader APIs. It runs after the vanilla ones. |
| Render distance | `LevelExtractor.extract` compares `options.getEffectiveRenderDistance()` with `lastViewDistance` → `allChanged()` | |
| Level change | `LevelExtractor.setLevel(@Nullable ClientLevel)` → `allChanged()` / reset. Fabric: `ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE` (`Minecraft.updateLevelInEngines`) | Sodium injects at `setLevel` RETURN. |

---

## 7. Iris 1.11.7

### Extended vertex formats

`net.irisshaders.iris.vertices.IrisVertexFormats.ENTITY` (56 bytes):

| Offset | Attribute | Format |
| --- | --- | --- |
| 0 | `Position` | RGB32_FLOAT |
| 12 | `Color` | RGBA8_UNORM |
| 16 | `UV0` | RG32_FLOAT |
| 24 | `UV1` | RG16_SINT |
| 28 | `UV2` | RG16_SINT |
| 32 | `Normal` | RGBA8_SNORM |
| 36 | `iris_Entity` | RGBA16_UINT: (entity id, block entity id, item id, 0) |
| 44 | `mc_midTexCoord` | RG32_FLOAT |
| 52 | `at_tangent` | RGBA8_SNORM |

`ENTITY_GLINT_SPECIAL` is the same plus `UV3`. `TERRAIN` and `GLYPH` are the block and text equivalents.

### How the extra attributes are written

`net.irisshaders.iris.mixin.vertices.MixinBufferBuilder` swaps the format **when the `BufferBuilder` is constructed**
(`@ModifyVariable` on `<init>`): `DefaultVertexFormat.ENTITY` → `IrisVertexFormats.ENTITY` if
`!ImmediateState.skipExtension.get() && ImmediateState.isRenderingLevel && Iris.isPackInUseQuick()`. Then:

- `addVertex(FFF)` RETURN writes `iris_Entity` from `CapturedRenderingState.INSTANCE.getCurrentRenderedEntity()`,
  `…BlockEntity()`, `…Item()`, **per vertex**.
- `endLastVertex` HEAD collects four vertices of a quad and calls `fillExtendedData(4)`:
  - `midTexCoord` = mean of the four UVs.
  - while rendering the level, the vertex **normal is replaced** by the face normal
    `NormalHelper.computeFaceNormal` (normalised cross product of the diagonals `v2 − v0` and `v3 − v1`).
  - `at_tangent` = `NormalHelper.computeTangent(nx, ny, nz, polygon)` from vertices 0–2 (positions projected on the
    normal plane, UV deltas, `w` = handedness sign), packed with `NormI8.pack`.
  Triangles use `computeTangentSmooth` with the per-vertex normal instead.

### Entity ids in 26.3

`MixinEntityRenderDispatcher` / `MixinBlockEntityRenderDispatcher` set `CapturedRenderingState` around `submit`
(`blockStateIds.applyAsInt(state.blockState)` for block entities). `MixinModelSubmit` stores the ids **in each
`ModelFeatureRenderer.Submit`** at construction (`iris$capture`), and `MixinModelFeatureRenderer`
`@WrapMethod`s `prepareModel` to restore them (`iris$set`) while the vertices are written, then resets them to 0.
Item, block model, text and custom geometry submits have equivalent mixins.

### Shader-pack reload and shadow pass

- No reload event in the API (`net.irisshaders.iris.api.v0.IrisApi`: `isShaderPackInUse()`,
  `isRenderingShadowPass()`, `assignPipeline(RenderPipeline, IrisProgram)`, `registerShadowRenderCallback(…)`, …).
  Reloads go through `Iris.reload()` → `destroyEverything()` → `loadShaderpack()`. Detect a change by polling
  `isShaderPackInUse()` (and the active pipeline) per frame or with a compat mixin on `Iris.reload`.
- `ShadowRenderer` owns its **own** `SubmitNodeStorage` and `FeatureRenderDispatcher` (with its own `RenderBuffers`).
  Per shadow pass it extracts entities against a shadow frustum (`extractVisibleEntities`), block entities through
  `SodiumWorldRenderer.extractBlockEntities`, submits them through the vanilla `EntityRenderDispatcher.submit` and
  `BlockEntityRenderDispatcher.submit`, runs `prepareFrame` and draws with `FeatureRenderDispatcher.renderAllFeatures`.
  So every Mobium hook on submit/prepare also fires in the shadow pass, with a different staged buffer and model-view.
- For the shadow-pass timers (`ShadowRenderer`, identical signatures in the Fabric and
  NeoForge jars): the pass is `renderShadows(LevelRendererAccessor, Camera, CameraRenderState)`, called by Iris's
  `MixinLevelRenderer.iris$renderTerrainShadows` right before `LevelRenderer.addMainPass`, i.e. inside
  `LevelRenderer.render` after the level's own `prepareFrame` (`RenderSystem.isRenderingLevel` is true, so a timer on
  `PreparedFrame.executePhase` sees the shadow draws too). Entity extraction is Iris's own private
  `extractVisibleEntities(Camera, Frustum, DeltaTracker, LevelRenderState)` (a copy of vanilla's loop calling
  `EntityRenderDispatcher.extractEntity`), not `LevelExtractor`'s. Block entities come from the private
  `extractVisibleBlockEntities(SodiumWorldRenderer, float, Camera, LevelRenderState, boolean)`. Submits run in the
  private `renderEntities(…)` and `renderBlockEntities(…)` (both return the count), then
  `featureRenderDispatcher.prepareFrame(submitNodeStorage)` and `FeatureRenderDispatcher.renderAllFeatures`. The
  shadow renderer's `levelRenderState` is reset at the start of each pass's entity part only, so its entity render
  states live until the next shadow pass (vanilla clears the level's list right after `submitEntities`).

---

## 8. EMF and ETF

### EMF 3.3.12

- Replaces model roots with its own part classes (`traben.entity_model_features.models.parts.EMFModelPartRoot`,
  `EMFModelPartVanilla`, `EMFModelPartCustom`, all extending `EMFModelPart extends ModelPart`). **`EMFModelPart`
  overrides `ModelPart.render`**: `renderWithTextureOverride` can switch to another render type per part
  (`provider.getBuffer(layer)` on an ETF provider, or a fresh `stagedVertexBuffer().appendDraw(…)`), and
  `renderLikeVanilla` repeats the vanilla walk (`translateAndRotate`, `compile`, children) on the possibly different
  consumer.
- Animation runs inside `setupAnim` of the replaced roots. `Mixin_ModelRenderer` (priority 900) injects into
  `ModelFeatureRenderer.prepareModel` **after `Model.setupAnim`** to apply biped armour poses.
- Also hooks `LivingEntityRenderer`, `EntityRenderDispatcher`, `ItemFrameRenderer`, `BannerRenderer`, block entity
  renderer factories (`MixinBlockEntityRendererFactories`: custom block entity models, e.g. animated chests),
  `ModelPart` (`render` HEAD), `Cube`, `Model`.
- **EMF already throttles animations**: `utils.EMFLODHandler.isLODSkippingThisFrame(String modelId)` with
  `EMFConfig.animationLODDistance = 20` (on by default, scaled by FOV and optionally FPS and mob size, with villagers,
  horses and blazes exempt) and `animationFrameSkipDuringIrisShadowPass = true`.

### ETF 7.2.6

- `MixinVertexConsumerProvider$Immediate` targets `RenderTypeFeatureRenderer.getVertexBuilder` (priority 800):
  `@ModifyVariable` HEAD swaps the render type (random/variant textures) and records it at RETURN.
- `MixinModelPart` (priority 2000) on `ModelPart.render` HEAD/RETURN. Together with `ETFVertexConsumer` on
  `BufferBuilder` it knows the texture of the consumer being drawn.
- Emissive layers: `ETFUtils2.renderEmissive(ETFTexture, URenderTypeToVertexConsumer provider, RenderMethodForOverlay)`
  takes a new consumer for `RenderTypes.beaconBeam(emissive, true)` (bright mode) or
  `RenderTypes.entityTranslucent(emissive)` from the same group and **re-renders the part tree** into it with light
  `15728882`. `renderEnchanted` does the same with `armorCutoutNoCullGlint`. Both run at the root (part depth 1) after
  the normal walk. Also hooks `BlockEntityRenderDispatcher.submit` HEAD/RETURN, `ChestSpecialRenderer`, `SpriteId`,
  `SpriteCoordinateExpander`, `SheetedDecalTextureGenerator`.

**Consequence for vertex offload:** walking EMF trees ourselves would skip EMF's per-part render-type switches and ETF's
overlay passes. The safe interception point is below them: `ModelPart.compile(PoseStack.Pose, VertexConsumer, int,
int, int)` (per part, all cubes, one pose) or `Cube.compile`, where the pose, the target consumer (= render type /
staged draw) and light/overlay/colour are all final. EMF's `renderLikeVanilla` reaches the same `compile`.

---

## 9. Sodium 0.9

- **Model-part fast path still exists**: `mixin.features.render.entity.CubeMixin` builds a `ModelCuboid` per
  `ModelPart.Cube` and cancels `Cube.compile` (inject before `pose.pose()`) when the consumer converts to Sodium's
  `VertexBufferWriter`, writing the cube with `client.render.immediate.model.EntityRenderer.renderCuboid(…)`.
  `ModelPartMixin` `@Overwrite`s `ModelPart.translateAndRotate`. A Mobium hook on `ModelPart.compile` runs before
  Sodium's, so handled parts never reach it and fallback parts keep Sodium's path.
- Mods can switch Sodium mixins off statically with the `"sodium:options"` custom value in `fabric.mod.json`
  (Iris uses `"mixin.features.render.world.sky": false`).
- Entity culling: `features.render.entity.cull.EntityRendererMixin`. Shadows: `ShadowFeatureRendererMixin`.
- Config API: `net.caffeinemc:sodium-fabric-api` / `sodium-neoforge-api` (`0.9.2+mc26.3`, `0.9.3-beta.1+mc26.3`) on
  `https://maven.caffeinemc.net/releases`, classes `net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint` and
  `ConfigEntryPointForge` (both jars). Iris registers through the `sodium:config_api_user` entrypoint
  (`net.irisshaders.iris.compat.sodium.config.IrisConfig`).
- Iris 1.11.7 on Fabric depends on `sodium: 0.9.x`, on NeoForge on `[0.6,)`.

---

## 10. Hook list

Every Mobium mixin (`src/main/java/dev/nyon/mobium/mixins`). Each one's comment names its fallback.

| Hook | Target class / method | Injection | Module |
| --- | --- | --- | --- |
| Block entity extract | `BlockEntityRenderDispatcher.tryExtractRenderState` (vanilla's overload and NeoForge's with `Frustum`, §13) | `@WrapMethod`: no state for a cached, unchanged object (reached by vanilla, Sodium and Iris's shadow pass) | 1 |
| Entity submit | `EntityRenderDispatcher.extractEntity` RETURN (the state's entity, `EntityRenderStateMixin`). The `EntityRenderer.submit` call in `submit` | `@Inject`, `@WrapOperation`: skip the renderer's submit for cached, unchanged entities. Mark excluded entity types for vertex offload | 1, 2 |
| Capture | `RenderTypeFeatureRenderer.getVertexBuilder` HEAD (§13) | `@Inject`, cancellable, only while a capture runs | 1 |
| Cache prepare and draw | the `prepareFrame` call in `LevelRenderer.render` (cache prepare after the level's). The `PreparedFrame.executeSolid` call in `LevelRenderer.executeSolid` (draw, §28) | `@WrapOperation`, `@Inject` AFTER | 1 |
| Invalidation | `ClientChunkCache.onLightUpdate` HEAD (light stamps). `LevelExtractor.setLevel` / `allChanged` RETURN (clears the cache and vertex offload's meshes, also reached by reloads and render distance changes, §6). `LevelExtractor.extract` HEAD (Iris pipeline switch). `BlockEntity.setRemoved` HEAD. Cache entries on `BlockEntity` and `Entity` | `@Inject`, fields | 1, 2 |
| Part records | `ModelPart.compile` (private) and EMF's `EMFModelPart.compile` (`compat.emf.EmfModelPartMixin`, optional). Mesh fields on `ModelPart.Cube` | `@WrapMethod`: reserve the vertices and write records when the consumer is a staged builder of an unsorted draw in the entity format or Iris's and every cube is vanilla's or an `EMFCube`. Else original | 2 |
| Item records | `ItemFeatureRenderer.prepareMainSubmit` (private) | `@WrapMethod`, per run of quads with one render type. Untaken runs through vanilla's `putBakedQuad` in place (§25) | 2 |
| Staged builders and upload | `StagedVertexBuffer.getVertexBuilder` (`NEW BufferBuilder`: tag it with its draw), `uploadDrawsToBuffers` (`ByteBuffer.put`: leave the reserved ranges out), `upload` HEAD and RETURN (expand pass), `endDraw` HEAD. Fields on `BufferBuilder` and `StagedVertexBuffer.Draw` | `@ModifyExpressionValue`, `@WrapOperation`, `@Inject` | 2 |
| Exclusions and Iris ids | `ModelFeatureRenderer.Submit.<init>` and `ItemFeatureRenderer.Submit.<init>` RETURN (carry the marks). `setupAnim` / `renderToBuffer` in `ModelFeatureRenderer.prepareModel` | `@Inject`, `@WrapOperation` | 2, timers |
| OpenGL buffer name | `GlBuffer.handle()` (package-private class in 26.4, named by string, §28) | interface `GlBufferHandle` | 2 |
| Vulkan | `VulkanConst.bufferUsageToVk` (storage and copy usage), `VulkanFeatureSets.optionalFeatureSets` (`shaderFloat64`), `VulkanDevice.<init>` TAIL (the device and its feature set) (§23) | `@ModifyReturnValue`, `@Inject`, all `require = 0` | 2 |
| Frame and shutdown | `Minecraft.runTick` HEAD (frame start), `renderFrame` before `CommandEncoder.submit` (dev GPU timer), `close` before `shutdownRenderer` (free Vulkan objects), `tick` TAIL (keys, suite, autorun) | `@Inject` | all |
| Timers | `LevelExtractor.extractVisibleEntities` / `extractVisibleBlockEntities`, `LevelRenderer.submitEntities` / `submitBlockEntities`, `PreparedFrame.executePhase(…, OitStage, RenderPass)` | `@WrapMethod`, `@Inject` | measurement |
| Shadow pass timers | Iris `ShadowRenderer.renderShadows`, `extractVisibleEntities` / `extractVisibleBlockEntities`, `renderEntities` / `renderBlockEntities`, its `prepareFrame` call (`compat.iris.ShadowRendererMixin`, §7) | `@Inject`, `@WrapOperation`, all `require = 0` | measurement |

---

## 11. Data and command formats (found while writing the benchmark datapack)

- Block states in NBT (e.g. `block_display`'s `block_state`) are an id string (`"minecraft:stone"`) or a compound with
  **`id`** and properties. The old `{Name: …}` form fails with "No key id" and leaves the display empty.
- Item frames and paintings (`BlockAttachedEntity`) read `block_pos` and reject it unless it lies within 16 blocks of
  the entity's position at load time. `/summon` sets the position after loading, so the NBT needs `Pos` as well.
- Gamerules are `snake_case` registry ids (`advance_time`, `spawn_mobs`, `random_tick_speed`,
  `max_block_modifications`, …).
- Loot table entries use `modifier` (not `functions`). `exploration_map` creates real map data
  (`MapItem.applyNewSavedData` + `renderBiomePreviewMap`) but finds nothing when structures are disabled
  (`ChunkGenerator.findNearestMapStructure`).
- Item frames only take the map path (`ItemFrameRenderState.mapId`) when the client has the map's data
  (`ItemFrameRenderer.extractRenderState` → `level.getMapData`). Otherwise the map renders as an item.
- `pack.mcmeta` for 26.3 data packs: `"min_format": 121, "max_format": 121`.

---

## 12. Frame-rate limits that distort measurements

- `Options.framerateLimit()` defaults to 120. `Options.UNLIMITED_FRAMERATE_CUTOFF` (260) means unlimited.
- `FramerateLimitTracker.getThrottleReason()`: with `inactivityFpsLimit` = AFK (default) the limit drops to 30 FPS after
  60 s without input and to 10 FPS after 10 min (`onInputReceived()` resets it). An iconified window, or an unfocused
  exclusive-fullscreen one, runs at 10 FPS. `/mobium bench` resets the idle timer every frame while it records.

## 13. Capturing an object through vanilla

- `SubmitNodeStorage` can be instantiated and used as a private collector. `drainPhases` hands over each non-empty
  phase and `FeatureRenderPhase.sortInto(Output)` empties it into any `FeatureRenderPhase.Output`.
- `RenderTypeFeatureRenderer.buildGroup(FeatureFrameContext, List)` (protected, reached with an `@Invoker`) runs a
  feature renderer's own vertex writing. `ModelFeatureRenderer.buildGroup` ignores the context and calls
  `prepareModel` per submit. Redirecting `getVertexBuilder` at its head hands it any `VertexConsumer`
  (`new BufferBuilder(ByteBufferBuilder, PrimitiveTopology, VertexFormat)` → `build()` → `MeshData`).
- NeoForge adds `tryExtractRenderState(…, Frustum)` and deprecates the vanilla overload, which forwards to it. Vanilla's
  `LevelExtractor` calls the new one (culling by `getRenderBoundingBox`), Sodium the old one.
- Light reaching a block entity: `ClientChunkCache.onLightUpdate` fires for sections the client light engine changed
  (`LayerLightSectionStorage.swapSectionMap`), not for section data the server sends (`queueSectionData`). Those
  only mark sections dirty for a rebuild, and only when the packet asks for it.

## 14. Settings, toasts and loader hooks

Looked up for the settings screens, the fallback toast and the benchmark's environment columns.

| Topic | Finding |
| --- | --- |
| Options screens | `net.minecraft.client.gui.screens.options.OptionsSubScreen(Screen lastScreen, Options, Component title)`: `addOptions()` fills `list` (`OptionsList`: `addHeader(Component)`, `addBig(OptionInstance / AbstractWidget)`, `addSmall(OptionInstance...)`), `addFooter()` puts a Done button into `layout` (`HeaderAndFooterLayout`), `onClose()` applies the list and returns to `lastScreen`, `removed()` saves `options.txt`. `Screen.keyPressed` calls `onClose()` on Escape (`KeyEvent.isEscape`, `shouldCloseOnEsc`), so Escape keeps an options screen's changes. Two footer buttons: `layout.addToFooter(LinearLayout.horizontal().spacing(8))` as in `WorldOptionsScreen`. Vanilla's two-button screens put Done first and Cancel second (`ManageServerScreen`, `CreateFlatWorldScreen`). |
| Option widgets | `OptionInstance.createBoolean(captionKey, TooltipSupplier, initial, ValueUpdateListener)`. Generic `OptionInstance(captionKey, tooltip, CaptionBasedToString, ValueSet, initial, listener)` with `OptionInstance.IntRange(min, max)` (slider, applied immediately) or `OptionInstance.Enum(values, codec)` (cycle button). `Options.genericValueLabel(caption, Component)` formats "Caption: value". A slider's message is the `CaptionBasedToString` result as is (`OptionInstance.OptionInstanceSliderButton.updateMessage`), while a cycle button puts the caption in front itself (`CycleButton.Builder.create` and `createFullName`: `CommonComponents.optionNameValue(name, value)` unless `DisplayState.VALUE`), so an `Enum` option returns only the value, as vanilla's `cloudStatus` does (`(caption, value) -> value.caption()`). A boolean option's button reads `CommonComponents.optionStatus(name, value)`: `options.on.composed` / `options.off.composed` ("%s: ON" / "%s: OFF"). The listener only fires while the game is running. |
| Toasts | `SystemToast.add(ToastManager, SystemToast.SystemToastId, Component title, Component message)`. The manager is `minecraft.gui.toastManager()`, `ToastManager.getToast(Class, token)` finds a shown toast by its id. Screens open with `minecraft.gui.setScreen(…)`. |
| Monitor and window | `Window.findBestMonitor()` → `Monitor` record (`name()`, `currentMode()`). `Window.getActiveVideoMode()` (render thread). `Window.getWidth()/getHeight()` are the framebuffer size. The game logs "Exclusive target … on monitor …" whenever the fullscreen window moves. |
| Dev environment | Fabric `FabricLoader.isDevelopmentEnvironment`. NeoForge (FML 12) `FMLLoader.getCurrent().isProduction()`. |
| NeoForge config button | `ModLoadingContext.get().registerExtensionPoint(IConfigScreenFactory::class.java) { IConfigScreenFactory { container, parent -> screen } }` from the `@Mod` object's constructor (same as autodrop). |
| Sodium Config API (0.9.2 Fabric, 0.9.3-beta.1 NeoForge) | `ConfigEntryPoint.registerConfigLate(ConfigBuilder)`. Fabric entrypoint `sodium:config_api_user`, NeoForge class annotation `@ConfigEntryPointForge("<modid>")` (the annotation is in both API jars). `builder.registerModOptions(modId).addPage(builder.createOptionPage().setName(…).addOptionGroup(…))`. Each page is one entry in the sidebar under the mod's header. The option list scrolls through every page with a header per mod and per page, and a header per group only when the group has a name (`OptionGroupBuilder.setName` is optional, Sodium's own groups have none). Options from `createBooleanOption / createIntegerOption / createEnumOption(Identifier, Class) / createExternalButtonOption(Identifier)` with `setName`, `setTooltip`, `setDefaultValue`, `setBinding(Consumer, Supplier)`, `setStorageHandler(StorageEventHandler)` (called once after Apply), `setRange(min, max, step)`, `setValueFormatter`, `setElementNameProvider`, `setScreenConsumer(Consumer<Screen>)`. A boolean option also takes `setTooltip(Function<Boolean, Component>)`, which `StatefulOption.getTooltip()` calls with the current value every time it is read. |
| Overlapping mods | `Compat.kt`. |
| Driving the client in-process (self-check) | `KeyMapping.click(InputConstants.Key)` counts a press for every mapping on that key (the keyboard handler's path). `Screenshot.takeScreenshot(RenderTarget, Consumer<NativeImage>)` / `Screenshot.grab(dir, name, target, 1, callback)` read the last frame asynchronously (`gameRenderer.mainRenderTarget()`). `minecraft.createWorldOpenFlows().openWorld(levelId, onCancel)` opens a save. `disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)` returns to the title screen like "Save and Quit" (`disconnectWithSavingScreen` alone stays on "Saving world"). `ClientPacketListener.sendUnattendedCommand` runs client commands on both loaders (NeoForge patches it through `ClientCommandHandler`). Changing `options.cloudStatus()` switches `graphicsPreset` to custom, and `OptionsSubScreen.removed()` saves `options.txt`. |
| NeoForge mod list (26.3.0.94) | `net.neoforged.neoforge.client.gui.modlist.ModListScreen.create(lastScreen)`. Its Config button's message is `neoforge.screen.mods.button.config`, active when `IConfigScreenFactory.getForMod` finds a factory. Startup warnings show `LoadingErrorScreen` ("Proceed" runs its `nextScreenTask`). `logoFile` in `neoforge.mods.toml` is deprecated (`iconFile` for square icons, `bannerFile`). |
| Sodium internals (both loaders) | `ConfigManager.CONFIG` (`client.config.structure.Config`): `getModOptions()` (records with `configId()`, `pages()` of `OptionPage` records with `name()`, `groups()`), `getOption(Identifier)`, `applyAllOptions()`. `StatefulOption.modifyValue(v)` is what a control does. `VideoSettingsScreen.createScreen(parent, OptionPage)` opens on a page. The NeoForge jar nests these classes, so Mobium reaches them by reflection (dev self-check only). |

## 15. Static cache findings

Looked up for the static cache. The self-check compares every finding below against vanilla pixel by pixel.

| Topic | Finding |
| --- | --- |
| Signs | The board is part of the terrain mesh. `AbstractSignRenderer.submit` only submits the text, one `submitText(…, Font.DisplayMode.POLYGON_OFFSET, light, color, 0, outlineColor)` per line and side. Glowing text uses light `15728880`. Glowing text gets the 8× outline (`Font.prepare8xTextOutline`, drawn in `DisplayMode.NORMAL` before the text) when its colour is black or `isOutlineVisible(pos)`: the camera entity is within 16 blocks of the sign's centre, or the first-person player is scoping. `HangingSignRenderer` is the same with other transformations. |
| Sign text phase | `SubmitNodeCollection.submitTextPart` puts text into the **solid** phase when `canRenderAsSolid`: content is `Content.Text`, `alpha(color) == 255`, `alpha(backgroundColor) == 0` and `RenderSystem.isRenderingLevel`. Sign text always qualifies (`DyeColor` stores `ARGB.opaque(textColor)`, `ARGB.scaleRGB` keeps alpha), so it is drawn in `executeSolid`, not with the translucent features. |
| Text pipelines | `RenderPipelines.TEXT` / `TEXT_POLYGON_OFFSET`: blend `TRANSLUCENT`, depth test `GREATER_THAN_OR_EQUAL` with depth write (polygon offset bias `1, 10` for the latter). `text.fsh` discards `alpha < 0.1`. `text`, `text_grayscale` and `text_see_through` do not `sortOnUpload`, so their quads keep submission order. `text_polygon_offset`, `text_grayscale_polygon_offset` and `text_grayscale_see_through` do (`RenderTypes`): without improved transparency vanilla sorts their quads by distance on upload (`RenderTypeFeatureRenderer.Group.getOrAddDraw`). Sign text is drawn in `POLYGON_OFFSET` mode (`GlyphRenderTypes.select`), the glow-ink outline in `NORMAL` mode. The static cache draws captured quads in the order it captured them. |
| Text input | `SignText` is immutable (every `with…` returns a new object) except `getRenderMessages`, which **caches the first caller's line splitting**. Read styles through `getMessages(filtered)` and `Component.visit` instead. Obfuscated styles pick a random glyph on every `Font.getGlyph`. `ObjectContents` (sprites, player heads) switch the style's font to `FontDescription.AtlasSprite` / `PlayerSprite` (`ObjectContents.visit`). |
| Beds | No block entity any more: `BlockEntityTypes` has no `BED` and there is no `BedRenderer`. Beds are terrain like sign boards. |
| Chests | `ChestRenderer` handles chests, trapped, copper and ender chests (`LidBlockEntity.getOpenNess`). A double chest is two block entities, each drawing its half (`DOUBLE_CHEST_LEFT/RIGHT`), with the lid openness and `BrightnessCombiner` light of both. Shulker boxes: `ShulkerBoxBlockEntity.getProgress(partialTicks)`. |
| **Fog uses the raw position** | `entity.vsh` and `text.vsh` compute `fog_spherical_distance(Position)` and `fog_cylindrical_distance(Position)` from the vertex attribute, not from `ModelViewMat * Position` (`block.vsh` adds `ModelOffset` first, while the entity and text shaders ignore it). Vertices drawn in section-local space with the offset in the model-view matrix (the chest prototype) therefore get the fog of a closer object. Overworld environmental fog runs from 0 to 1024 blocks (`EnvironmentAttributes.FOG_START_DISTANCE` default 0, `FOG_END_DISTANCE` 1024), so the error is everywhere. Render-distance fog (`FogRenderer.setupFog`: last `clamp(renderDistance·16/10, 4, 64)` blocks) and rain (`-160` on the start) make it large. The static cache therefore uploads camera-relative positions. |
| Capturing inside the level render | `LevelExtractor.extract` runs from `GameRenderer` **before** `LevelRenderer.render`, which sets `RenderSystem.isRenderingLevel` (and Iris's `ImmediateState.isRenderingLevel`) for its whole body. Captures run in the static cache's prepare step, after `prepareFrame` and before the frame graph executes. `CommandEncoder.writeToBuffer` refuses to run inside an open render pass, which is not the case there. |
| GPU writes | `FrontendCommandEncoder.writeToBuffer` needs `USAGE_COPY_DST`. On GL it is `bufferSubData` on the buffer's handle. |
| Removed block entities | `LevelChunk.removeBlockEntity` / `clearAllBlockEntities` call `BlockEntity.setRemoved` on the client too, but a removed block entity can still reach `tryExtractRenderState` for a while (seen with Sodium: a section's block entity list is replaced only with its mesh). |
| Lightmap flicker | `LightmapRenderStateExtractor` changes `blockLightFlicker` randomly on every client tick (`/tick freeze` does not stop it), so two pictures of block-lit surfaces from different ticks differ by a level or so. Compare frames of the same tick. |
| Item states | `ItemStackRenderState.isAnimated` only means glint or animated textures (it exists for the GUI item atlas). Items whose model is chosen per frame (compass, clock: `RangeSelectItemModel` / `SelectItemModel`) are not flagged. `appendModelIdentityElement` is a no-op except in the GUI atlas's tracking subclass. `ItemFeatureRenderer` derives the `SPECIAL` glint's UVs from the submit's (camera-relative) pose (`computeFoilDecalPose`). |
| Key bindings | `KeyMapping` stores SDL **scancodes** (`InputConstants.KEY_W = 26`, `KEY_RBRACKET = 48`), i.e. physical key positions. `InputConstants.Key.getDisplayName` names them through the current layout (`SDL_GetKeyFromScancode` → `SDL_GetKeyName`). A default of `KEY_RBRACKET` is the key right of P: `]` on US, `+` on German keyboards, where `]` itself (AltGr+9) never matches. Show `KeyMapping.getTranslatedKeyMessage()` instead of naming the key in texts. |
| Entity submit | `EntityRenderDispatcher.submit` translates by the camera-relative position plus `getRenderOffset`, calls `renderer.submit`, then submits the flame and the shadow itself. Name tags and leashes come from `EntityRenderer.submit`. Entities are always extracted (`LevelExtractor.extractVisibleEntities` adds every state). |
| Entity render states | `EntityRenderer.createRenderState(entity, partialTicks)` makes a **new** state object every frame and the state has no reference to its entity, so the static cache adds one (`EntityRenderStateMixin`, set after `EntityRenderDispatcher.extractEntity`). Shadows go into `SubmitNodeCollection.shadows`, flames into the solid phase. Who keeps states past the frame: `LevelRenderer.submitFeatures` clears the level's list right after `submitEntities`. `PlayerRenderState.avatarRenderState` lives until the next extraction (`GameRenderer` resets it when no level is drawn). `ItemPickupParticle` keeps the picked-up item's state for its few ticks (`ClientPacketListener`). Iris's shadow renderer keeps its pass's states until the next pass. Only the cached types' states outside the shadow pass get the reference. |
| Iris entity ids | Iris's `entity_render_context.MixinEntityRenderDispatcher` sets `CapturedRenderingState`'s current entity right after `pushPose` in `EntityRenderDispatcher.submit` and clears it before `popPose`. Model, block-model and item submits copy the id when they are created (`iris$capture`) and restore it in `buildGroup`. Entity captures therefore submit through `EntityRenderDispatcher.submit` (at 0, 0, 0), not `renderer.submit`. |
| Item frames | `ItemFrameRenderer.getRenderOffset` is (`direction` × 0.3, −0.25, …), and `submit` translates it back first, so the picture is relative to the state's x/y/z. Frame: `BlockModelRenderState.submitWithZOffset` → `submitBlockModel` with `entitySolidZOffsetForward` (solid phase, and `BlockModelFeatureRenderer.buildGroup` does not read the frame context). A map: `MapRenderer.render` → custom geometry with `RenderTypes.text(…)`, which blends (translucent phase). NeoForge posts `RenderItemInFrameEvent` around the item and map. Glow frames: block light at least 5 for the frame, full bright for the item. |
| Armor stands | `ArmorStandRenderState` declares `leftArmPose`/`rightArmPose` (`Rotations`), hiding `ArmedEntityRenderState`'s `ArmPose` fields of the same names. `setupRotations` wobbles while `wiggle` (game time since the last hit + partial tick) is below 5. `HumanoidModel.setupAnim` bobs the arms with `ageInTicks`, but `ArmorStandArmorModel.setupAnim` then sets every head, body, arm and leg rotation from the poses, so a still stand's picture does not depend on time. Armor is drawn from copies of the equipment stacks (`HumanoidMobRenderer.getEquipmentIfRenderable`). A skull on the head becomes `wornHeadType`/`wornHeadProfile`. |
| Display entities | `Display.calculateInterpolationProgress` returns exactly 1.0 once an interpolation has finished (or when there is none). `Display.renderState()` (transformation, billboard, brightness, shadow, glow colour) is replaced as a whole whenever one of them changes. `DisplayRenderer.calculateOrientation`: only `FIXED` ignores the camera. Block displays: `BlockModelResolver.update` refills the state every frame with the baked model's parts (same objects until a reload). Special renderers (chests, heads) go through `submitSpecialRenderer`. |
| Submit orders | `SubmitNodeCollector.order(n)` gives each order its own `SubmitNodeCollection`. `FeatureRenderDispatcher` prepares and draws the orders one after another. `EquipmentLayerRenderer` puts each armor layer (dye, overlay, trim) into the next order so they draw over each other at equal depth. Eyes, energy swirls and the breeze's wind use order 1. The static cache only takes order 0, so armor and those layers stay vanilla. |
| Fabric renderer API (Fabric) | `fabric-renderer-api-v1`'s `BlockModelRenderStateMixin` fills a mesh (`setupMesh`) instead of `modelParts` for models that emit through its `QuadEmitter` (vanilla's own models included), and `submitModel` then submits an `ExtendedBlockModelSubmit` (`SubmitNodeCollectionMixin`, with `SubmitNodeStorageMixin` forwarding to order 0), drawn by the renderer implementation's `ExtendedBlockModelFeatureRenderer` (Sodium's in the dev client, Indigo's without Sodium), a `RenderTypeFeatureRenderer` whose `buildGroup` writes through `getVertexBuilder` and ignores the context. Items with a mesh become `ExtendedItemSubmit` the same way. The mesh is not visible in `BlockModelRenderState`'s vanilla fields, so a cached block model must be compared by its inputs (the block state). |

### Iris 1.11.7 with a shader pack

- `MixinRenderType` makes `RenderType.format()` return `IrisVertexFormats.ENTITY` / `GLYPH` / `TERRAIN` only while
  `ImmediateState.isRenderingLevel` and a pack is in use, so a capture outside `LevelRenderer.render` would write the
  vanilla format.
- `MixinBlockEntityRenderDispatcher` sets `ImmediateState.isRenderingBEs` and the block entity id
  (`WorldRenderingSettings.getBlockStateIds()`, only while rendering the level) around `submit`. While it is set,
  `MixinModelStorageTrigger` wraps model and custom geometry render types and `MixinGlyphRenderType` glyph render types
  in `OuterWrappedRenderType("iris:block_entity", …, BlockEntityRenderStateShard)`. A capture through
  `BlockEntityRenderDispatcher.submit` inside the level render gets the same wrapped render types and ids.

## 16. Vertex offload findings

Read for vertex offload (Vineflower 1.12 on the 26.3 client jar, Sodium `mc26.3-0.9.2-fabric`, Iris
`1.11.7+26.3-fabric`, EMF `3.3.12-fabric-26.3`). Vertex offload has to write exactly the vertices the path it replaces
would have written, so this section names, per path, the order of the float operations as well.

| Topic | Finding |
| --- | --- |
| Who compiles a part | Three paths reach the GPU, depending on the part's class and the mods: (1) vanilla `ModelPart.compile` → `Cube.compile` per cube. (2) with Sodium, `CubeMixin` cancels `Cube.compile` before `pose.pose()` whenever the consumer converts to `VertexBufferWriter` (`BufferBuilder`, `SpriteCoordinateExpander` and `SheetedDecalTextureGenerator` over one) and writes the cube with `EntityRenderer.renderCuboid`. (3) EMF's parts. **EMF makes `ModelPart` and its private `compile` extendable** (access widener: `extendable class ModelPart`, `extendable method ModelPart compile`, `extendable class ModelPart$Cube`, `accessible field … cubes / children / polygons`), and `EMFModelPart.compile` overrides it (loops the cubes, catches `IllegalStateException`). Fresh Animations' parts are `EMFModelPartCustom` with `EMFModelPartCustom$EMFCube extends Cube`, whose `compile` override writes vanilla-style per vertex, so Sodium's path never sees them. `EMFModelPartVanilla` (EMF's wrapper of vanilla parts) keeps vanilla `Cube`s, which take Sodium's path. A hook on `ModelPart.compile` alone therefore misses every EMF part. `EMFModelPart.compile` needs its own (compat) hook. |
| Vanilla cube math | `Cube.compile`: per polygon `pose.transformNormal(polygon.normal, v)` (`Matrix3f.transform` then normalise when the pose's normals are not trusted), per vertex `pose.pose().transformPosition(x/16, y/16, z/16)` (JOML) and `addVertex(x, y, z, color, u, v, overlay, light, nx, ny, nz)`. `BufferBuilder.normalIntValue` packs `(int)(clamp(c, -1, 1) · 127) & 0xFF` (truncation). Polygon order DOWN, UP, WEST, NORTH, EAST, SOUTH (only `visibleFaces`), UVs baked into `Vertex.u/v`. A mirrored cube swaps min/max x, mirrors the X faces' normals and reverses each polygon's vertex order. EMF's `EMFCube.compile` is the same math (in 3.3.16 only without its Sodium vertex writer, §31). |
| Sodium cube math | `ModelCuboid` precomputes the corner origin `/16`, the sizes and the UVs (`scaleU · (u + …)` with `scaleU = 1/textureWidth`, so the UVs can differ from vanilla's `u/xTexSize` in the last bit). `prepareVertices`: corner 000 = `MatrixHelper.transformPosition*` (`m00·x + (m10·y + (m20·z + m30))`, no fused multiply-add), the three axis vectors `m0j · size`, the other seven corners by additions in a fixed chain (`c100 = c000 + vx`, `c110 = c100 + vy`, `c010 = c000 + vy`, `c001 = c000 + vz`, `c101 = c100 + vz`, `c111 = c110 + vz`, `c011 = c010 + vz`). Normals once per normal matrix for six directions (`MatrixHelper.transformNormal(normal, trustedNormals, dir)`: ± a column, normalised with `Math.invsqrt(fma(x, x, fma(y, y, z·z)))`, `NormI8.pack` truncating like vanilla). Face order DOWN, UP, EAST, NORTH, WEST, SOUTH (not vanilla's), one `VertexBufferWriter.push` of 4 × faces vertices per cube. |
| Sodium push | `BufferBuilderMixin.push(stack, src, count, format)`: `buffer.reserve(count · vertexSize)`, a copy (same format) or a `VertexSerializer` (other format), `vertices += count`, `vertexPointer` = last vertex, `elementsToFill = 0`. It does **not** call `endLastVertex`. `SpriteCoordinateExpanderMixin.push` rewrites the UVs with `UvMapping.getU/getV` first. A sprite's `getU(u)` is `u0 + (u1 − u0) · u`. |
| Iris on vertices | Two paths with a shader pack: vertices written one by one (vanilla and EMF cubes) go through `MixinBufferBuilder`: `endLastVertex` HEAD counts vertices and every fourth runs `fillExtendedData`: mid UV (`sum / 4`), **the normal replaced by the face normal** (`computeFaceNormalManual`: cross product of the diagonals `v2 − v0`, `v3 − v1`, JOML `normalize`), tangent from that normal (`computeTangent`). Pushed vertices (Sodium's cubes) go through Iris's `ModelToEntityVertexSerializer` (ENTITY → Iris ENTITY): the **normal stays**, the tangent comes from the unpacked normal (`NormI8.unpack* = byte · 0.007874016`), mid UV `(u0 + u1 + u2 + u3) · 0.25`, ids from `CapturedRenderingState` per push. Iris's `push` TAIL sets `skipEndVertexOnce`, so the next `endLastVertex` does not count the pushed vertex. `NormalHelper.rsqrt(x)` is `(float) (1.0 / Math.sqrt(x))` in double, `x == 0 → 1`. |
| Builders and draws | `StagedVertexBuffer.getVertexBuilder(draw)` returns the open `BufferBuilder` while the draw stays the same, otherwise finishes it (`build()` → `MeshData`, appended to its draw) and opens a new one over the shared `ByteBufferBuilder`. A draw's bytes are its builders' slices in order. `upload()` lays the draws out back to back (`vertexOffset` rounded to the vertex size), copies all slices into a mapped staging buffer and `copyToBuffer`s it into one pooled vertex buffer (usage `COPY_DST | VERTEX`). Only sorted draws (`quadSorting != null`: `sortOnUpload` render types without OIT) read the CPU vertices again (`decodeSortingPoints`). So a vertex's final place is `draw.vertexOffset + (bytes of the draw's earlier builders) + (its offset in its builder)`, known after `upload()`. |
| GL state | Renderpearl's GL backend does not cache the bound program (`GlStateManager._glUseProgram` calls through). `GlCommandEncoder` caches the last pipeline only within a render pass (reset in `createRenderPass`) and binds UBOs with `glBindBufferRange`. `copyToBuffer` is an immediate `glCopyBufferSubData`. Buffers are created with `glBufferStorage`/`glNamedBufferStorage` or `glBufferData`. GL lets any buffer object be bound as a shader storage buffer, so compute can write the pooled vertex buffer through its handle between `upload()` and the first draw, followed by `glMemoryBarrier(GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT)`. |
| Where EMF animates | Fresh Animations' animations are evaluated inside `ModelPart.render` (`EMFModelPartRoot.animate` from `EMFModelPartWithState.render`), not in `Model.setupAnim`, so they are part of `tessellate_entities` and stay on the CPU with vertex offload. Their time is EMF's `frame_time` (`EMFMath.getFrameTime`), which is 0 only while the game is paused: with `/tick freeze` two vanilla frames still differ in about 600 pixels of `mob_pen_live`, behind a pause screen in none. |
| Bytes the CPU never writes | `BufferBuilder` writes three bytes of the entity format's normal (byte 35 is left as the memory was). Iris's `ModelToEntityVertexSerializer` (Sodium's pushed cubes) writes three of the four shorts of `iris_Entity` (bytes 42–43 stay), its per-vertex path writes 0 there. Vertex offload writes 0 into all of them. Nothing reads them (two vanilla frames show no noise from them). |
| GPU rounding | Mesa on the Intel Arc 140V does not round `sqrt(double)` and double division correctly: Iris's face normal of an axis-aligned face came out as 0.99999994 instead of 1.0 (packed 126 instead of 127) in 24k of 3.3M vertices. The expand pass therefore corrects its square roots and divisions to the neighbouring float with exact double residuals (`expand.comp`). Double multiplication and addition are correctly rounded. Without 64-bit floats it computes them in integers instead (§26). |
| Iris's per-vertex counter | Iris counts each vertex written one by one at the next `endLastVertex`, except right after a Sodium push (`skipEndVertexOnce`). Vertex offload ends the vertex in progress (`endLastVertex`), reserves, and then pushes zero vertices through Sodium's `VertexBufferWriter`, which leaves Iris's state as after Sodium's own cube push. A Sodium push right after vertices written one by one loses the last of them in Iris's count (an Iris quirk). With vertex offload taking both kinds of cube there are no vertices written one by one left to mix in. |
| Upload of reserved bytes | `StagedVertexBuffer.uploadDrawsToBuffers` copies every builder slice with `ByteBuffer.put(slice.byteBuffer())` into the mapped staging buffer. Vertex offload wraps that call and leaves out its reserved ranges (8 % of the render thread's samples in setup D went to that copy). The GPU copy from staging to the vertex buffer still copies the whole range. The expand pass overwrites the reserved part after it. |
| Compute on Mesa's iris | Measured (Mesa 26.2.5, Arc 140V, `INTEL_DEBUG=submit` in the dev client): iris records `glDispatchCompute` in a compute batch of its own, apart from the render batch that holds the draws and vanilla's `copyToBuffer` from the staging buffer. The expand pass writes the vertex buffer the render batch just copied into, and the render batch's draws read it, so every pass flushes both batches in the middle of the frame (`iris_batch.c:361`, a cross-batch dependency) and the GPU waits for each: three submissions per frame instead of the frame's own one (`iris_fence.c:247`), 0.22 ms more GPU time per frame (timestamps from frame start to submit) in `display_build` with 17 shields as in `mob_pen_live` with 500 mobs. The same shader compiled as a vertex shader and drawn as `GL_POINTS` with `GL_RASTERIZER_DISCARD`, writing the storage buffers from the vertex stage (`GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS` is 16 there, while OpenGL allows 0), stays in the render batch: one submission per frame, as with vertex offload off. iris runs Gallium's threaded context (a driver thread `gdrv0`), not glthread, so `glGetInteger` does not wait for the driver thread. |
| Sodium on NeoForge | Sodium 0.9.3-beta.1 for NeoForge is a jar in a jar (`META-INF/jarjar/…-mod.jar`), so only its API is on Mobium's compile classpath. Its cube path (`CubeMixin`, `EntityRenderer`, `ModelCuboid`, `MatrixHelper`, `BufferBuilderMixin`, `SpriteCoordinateExpanderMixin`, `NormI8`) is line for line the same as 0.9.2's for Fabric. Vertex offload reads `ModelCuboid` by reflection (`offload/SodiumCubes.kt`), finding Sodium's field on `ModelPart.Cube` by its type. Sodium caches the six packed normals per normal matrix (`prevNormalMatrix`) without the trusted-normals flag. Two consecutive poses with the same normal matrix but different flags would reuse normals computed with the other flag. Vertex offload computes them per part and so differs from Sodium only in that case. |

## 17. Built-in data packs and world checks (`/mobium benchmark`)

Read for the players' benchmark (Vineflower 1.12 on Loom's 26.3 `minecraft-merged.jar`, Fabric API
`0.164.0+26.3` with `fabric-resource-loader-v1` `3.1.0+5af7744b5d`, NeoForge `26.3.0.94` and MDG's
`minecraft-patched-26.3.0.94-sources.jar`). NeoForge has `AddPackFindersEvent`. Fabric API for 26.3 has no
`fabric-resource-loader-v0`, so no `ResourceManagerHelper`.

| Topic | Finding |
| --- | --- |
| New packs in a world | `MinecraftServer.configurePackRepository(repository, config, initMode, safeMode)`: the world's enabled packs, then every available pack that is in neither list and whose `PackSource.shouldAddAutomatically()` is true ("Found new data pack …, loading it automatically"), in new worlds and in existing ones alike. `PackSource.BUILT_IN`, `DEFAULT`, `WORLD` and `SERVER` add themselves, `FEATURE` does not. `PackSource.create(UnaryOperator<Component> decorator, boolean addAutomatically)` makes others. Create New World starts from `WorldDataConfiguration.DEFAULT` (only `vanilla`) and `tryApplyNewDataPacks` writes the selection as `DataPackConfig(enabled, disabled = every other available id)`. |
| Fabric built-in packs | `net.fabricmc.fabric.api.resource.v1.ResourceLoader.registerBuiltinPack(Identifier id, ModContainer, Component displayName, PackActivationType)` serves `resourcepacks/<id path>` of the mod's root paths as a resource pack and/or a data pack (whichever of `assets/`, `data/` exists), pack id `id.toString()`, source `BuiltinModPackSource` (`shouldAddAutomatically` true, shown as "built-in: <mod name>"). `PackActivationType.NORMAL` keeps it off anyway: `ModPackResourcesUtil.createDefaultDataConfiguration()` (Create New World's start) puts it into `disabled`, and `MinecraftServerMixin` redirects the `getDisabled().contains(id)` check of `configurePackRepository` to report it as disabled unless the activation type is `DEFAULT_ENABLED`/`ALWAYS_ENABLED`. `CreateWorldScreenMixin` adds `ModResourcePackCreator(SERVER_DATA)` to the screen's repositories, so the pack is listed under More → Data Packs. Namespaces must match `[a-z0-9-_.]+`. |
| NeoForge built-in packs | `AddPackFindersEvent` (mod bus) is posted by `ResourcePackLoader.populatePackRepository` for `ServerPacksSource.createPackRepository` (every world), `createVanillaTrustedRepository`, and Create New World's two repositories (patched into `CreateWorldScreen.openCreateWorldScreen` and `getDataPackSelectionSettings`). `addPackFinders(Identifier packLocation, PackType, Component name, PackSource, boolean alwaysActive, Pack.Position)` reads `packLocation.path` inside the jar of the mod named by its namespace, pack id `"mod/" + packLocation`, `PackSelectionConfig(alwaysActive, position, false)`. Whether a world picks it up by itself is the `PackSource`'s `shouldAddAutomatically()` (above), so Mobium passes its own source with `false`. |
| Pack descriptions | `pack.mcmeta`'s `description` is a text component: `{"translate": …, "fallback": …}` shows in the client's language. |
| Superflat | `FlatLevelSource.settings()` → `FlatLevelGeneratorSettings.getLayers()`: one block state per layer height (`updateLayers`). The default (Classic) preset is bedrock 1, dirt 2, grass block 1, so the first air block is `minY + 4` = −60, the scenes' `GROUND`. `WorldData.isFlatWorld()` is only the `SpecialWorldProperty`. The generator is `server.overworld().chunkSource.generator`. |
| Seeds | `WorldOptions.parseSeed`: a number as is, any other text as `String.hashCode()` (so "mobium" is `"mobium".hashCode().toLong()`). `ServerLevel.getSeed()`. |
| Graphics preset | `Options.renderDistance`, `simulationDistance`, `entityDistanceScaling`, `entityShadows` and other preset options call `setGraphicsPresetToCustom()` on change unless `isApplyingGraphicsPreset` is set. `GraphicsPreset.apply` (on setting the preset) sets all of them, FANCY with render distance 16, although a fresh `options.txt` has FANCY with render distance 12. Setting the old preset back after a change can therefore change the render distance. `OptionInstance.set` calls its listener only when the value changes and the game is running. `fov` (`IntRange(30, 110)`) and `framerateLimit` / `enableVsync` do not touch the preset. |
| Integrated server distances | `IntegratedServer.tickServer` copies `options.renderDistance` and `simulationDistance` to the player list every tick. |
| Chat links | `ClickEvent.OpenFile(Path)` and `ClickEvent.OpenUrl(URI)`. `Screen.defaultHandleClickEvent` opens files and folders with `Blaze3D.openPath`, URLs through `ConfirmLinkScreen`. Vanilla's screenshot message uses `OpenFile` on a client system message. |
| CPU name | `DebugEntrySystemSpecs.getCpuInfo()` (public, cached): OSHI's `"<logical cores>x <processor name>"`, as F3 shows it. |
| Saving options | `Options.save()` runs when an options screen closes and on F11 (`Minecraft.toggleFullscreen`), not when the game quits. |

---

## 18. Vulkan backend (26.3)

Read for Mobium on Vulkan (Vineflower 1.12 on Loom's 26.3 `minecraft-client.jar`:
`com.mojang.renderpearl.backend.vulkan`, `frontend`, `api`, and `StagedVertexBuffer`). 26.4's backend is in §20. Vulkan
is an option in 26.3. What 26.4's "Default" picks is in §20 (*Graphics API*).

| Topic | Finding |
| --- | --- |
| Reaching the backend | `RenderSystem.getDevice()` is a `FrontendGpuDevice` around a private `GpuDeviceBackend backend`. On Vulkan that is a `VulkanDevice` with public `vkDevice()`, `vma()` (the VMA allocator), `instance()`, `graphicsQueue()`, `computeQueue()` and `transferQueue()` (own queue families where the GPU has them, else the graphics queue), and `createCommandEncoder()`, which returns its one `VulkanCommandEncoder` (the frontend wraps it in `FrontendCommandEncoder`). `VulkanBackend` requires a queue family that does graphics, compute and present together, so compute work can always go on the graphics queue. |
| Buffers | `VulkanGpuBuffer.Direct`, allocated through VMA, with public `vkBuffer()`. `VulkanConst.bufferUsageToVk` maps Renderpearl's usages one to one: `COPY_DST` → `TRANSFER_DST`, `COPY_SRC` → `TRANSFER_SRC`, `VERTEX` → `VERTEX_BUFFER`, `INDEX` → `INDEX_BUFFER`, `UNIFORM` → `UNIFORM_BUFFER`, `UNIFORM_TEXEL_BUFFER` → `UNIFORM_TEXEL_BUFFER`, `INDIRECT_PARAMETERS` → `INDIRECT_BUFFER`. **No buffer is ever a storage buffer** (`VK_BUFFER_USAGE_STORAGE_BUFFER_BIT`), so binding one to a shader's storage block is invalid. `MAP_READ` / `MAP_WRITE` ask for host-visible, coherent memory. The transient memory blocks (`VulkanTransientMemory`, behind `CommandEncoder.transientMemory()`) are created with a fixed usage (471: transfer source and target, uniform texel, uniform, index, vertex, indirect), no storage either. |
| Staged vertex buffer | `StagedVertexBuffer`'s three pools: staging usage 22 (`MAP_WRITE`, `HINT_CLIENT_STORAGE`, `COPY_SRC`), vertex 40 (`COPY_DST`, `VERTEX`), index 72 (`COPY_DST`, `INDEX`). `upload()` maps a staging buffer and `copyToBuffer`s it into a pooled vertex buffer, as on OpenGL (§16). |
| Recording and submission | One `VulkanCommandEncoder`. Commands go into a current command buffer, begun on demand (`commandBuffer()` throws while a render pass is open), object-initialisation commands into a second one. `submit()` ends both, adds them to one `VulkanQueue.Submission` on the graphics queue, signals a timeline semaphore, waits for the submit two frames back (`MAX_SUBMITS_IN_FLIGHT = 2`, 5 s timeout) and resets that frame's command pool. Public for other code: `allocateAndBeginTransientCommandBuffer()` (a one-time-submit buffer from the current frame's pool), `execute(VkCommandBuffer)` (ends the current command buffer and appends the given one to the same submission, so it runs in order, and throws inside a render pass), `waitSemaphore` / `signalSemaphore`, and the static `memoryBarrier(VkCommandBuffer, MemoryStack)`. |
| Ordering | `writeToBuffer` (transient staging plus `vkCmdCopyBuffer`) and `copyToBuffer` (`vkCmdCopyBuffer`) record into the frame's command buffer, each followed by a full barrier (`vkCmdPipelineBarrier2KHR`, all commands to all commands, memory read and write). Anything executed after `StagedVertexBuffer.upload()` therefore sees the uploaded vertices. |
| Device features | Required (`VulkanFeatureSets.REQUIRED_FEATURESET`): `VK_KHR_dynamic_rendering`, `VK_KHR_push_descriptor`, `VK_KHR_synchronization2`, `VK_EXT_vertex_attribute_divisor`, `VK_KHR_swapchain`. `multiDrawIndirect`, `drawIndirectFirstInstance`, `samplerAnisotropy`, `shaderDrawParameters`, `timelineSemaphore`, `hostQueryReset`, `synchronization2`, `dynamicRendering`, `vertexAttributeInstanceRateDivisor`. Optional where supported (`optionalFeatureSets()`): calibrated timestamps, `fillModeNonSolid`, NV diagnostic checkpoints or the AMD buffer marker, `VK_EXT_multi_draw`. The portability subset where present. **Not enabled: `shaderFloat64` and `vertexPipelineStoresAndAtomics`.** A feature has to be enabled when the device is created. The sets come from the static `requiredFeatureSets()` and `optionalFeatureSets()`. |
| Shaders and pipelines | GLSL is compiled to SPIR-V with LWJGL's shaderc (`frontend.shaders.GlslCompiler`, `SpvModule` with SPIR-V reflection). `VulkanRenderPipeline` builds graphics pipelines whose descriptors are uniform buffers, combined image samplers and texel buffers. Push descriptors (required extension) bind them. No compute pipelines. |
| Timestamps | `GpuDevice.createTimestampQueryPool(int)` and `CommandEncoder.writeTimestamp(GpuQueryPool, int)`, on both backends. |

What it means for Mobium: the static cache uses only Renderpearl's API and works unchanged (§22). Vertex offload's
expand pass runs as a command buffer of its own, recorded with `allocateAndBeginTransientCommandBuffer` and handed to
`execute` right after `upload()`, and needs storage usage on vanilla's vertex buffers and its own, an optional device
feature set for `shaderFloat64`, and the shader in Vulkan's GLSL dialect (§23).

## 19. GPU driver string (`/mobium benchmark`)

Read (Vineflower 1.12 on Loom's 26.3 `minecraft-client.jar`: `com.mojang.renderpearl.api.device.DeviceInfo`,
`backend.opengl.GlHeuristics`, `backend.vulkan.VulkanDevice` and `VulkanPhysicalDevice`,
`net.minecraft.client.gui.components.debug.DebugEntrySystemSpecs`), so the benchmark file can name the driver.

| Topic | Finding |
| --- | --- |
| Where it is | `RenderSystem.getDevice().getDeviceInfo().driverInfo()` (record component of `DeviceInfo`, §5). Mobium keeps it as `Capabilities.driverInfo`. There is no separate driver version field. |
| OpenGL | `GlHeuristics.createDeviceInfo` passes `GlStateManager._getString(7938)`, i.e. `glGetString(GL_VERSION)`. What follows the context version is the driver's own text (not in the source: drivers put their version there, e.g. Mesa `4.6 (Core Profile) Mesa <version>`, Nvidia `4.6.0 NVIDIA <version>`). `name()` is `GL_RENDERER` (7937), `vendorName()` `GL_VENDOR` (7936). |
| Vulkan | `VulkanDevice` passes `VulkanPhysicalDevice.driverInfo()`: `String.format(Locale.ROOT, "%s %s %s")` of the device's `apiVersion` (decoded as `major.minor.patch`), `VkPhysicalDeviceDriverProperties.driverNameString()` and `.driverInfoString()`. |
| Line breaks | F3's system entry shows `backendName() + " " + firstLine(driverInfo())` (`DebugEntrySystemSpecs.display`), so the string may span lines. The CPU line there (`getCpuInfo`) collapses whitespace with `replaceAll("\\s+", " ")`. Mobium does the same with the driver string before it writes it to a CSV line (`BenchEnvironment.snapshot`). |

## 20. Vulkan backend in 26.4

Read (Vineflower 1.12 on Mojang's 26.4 client jar, the version §28 names, and on the 26.3 client jar from the same
manifest: `com.mojang.renderpearl` and `com.mojang.blaze3d` complete, `StagedVertexBuffer`, `PreferredGraphicsApi`, the
`Minecraft` constructor, `Main`), diffed against §18 and against every call §23 makes. Also read: computelib
(`github.com/nonamecrackers2/computelib`, branch `26.2`, its only one).

| Topic | Finding |
| --- | --- |
| Compute and storage buffers | Still none. `ShaderType` is `VERTEX` and `FRAGMENT`, `UniformType` gained only `INPUT_ATTACHMENT`, no compute pipeline class, no `STORAGE_BUFFER` anywhere in Renderpearl. Vertex offload's own Vulkan dispatch stays necessary. |
| Mobium's hooks | All where they are in 26.3, with the same names, signatures and bodies: `VulkanConst.bufferUsageToVk(int)`, `VulkanFeatureSets.optionalFeatureSets()` and `VK10_FEATURES_STRUCT`, the records `FeatureSet` and `VulkanFeature` (`backend.vulkan.init`), the `VulkanDevice` constructor (`VulkanInstance`, `VulkanPhysicalDevice`, `FeatureSet enabledFeatureSet`, `VkDevice`, `long vma`, `CheckpointExtension`) and its `vkDevice()`, `vma()`, `instance()`, `createCommandEncoder()`, `VulkanCommandEncoder.allocateAndBeginTransientCommandBuffer()`, `execute(VkCommandBuffer)` and `createFence()` (`GpuFence.awaitCompletion`, which still throws for a wait on the current submission), `VulkanGpuBuffer.vkBuffer()`, `StagedVertexBuffer.upload()`, `FrontendGpuDevice.backend`. `VulkanDevice` still has no getter for its physical device. |
| Vulkan version and libraries | The instance and VMA are created for Vulkan 1.2 (`VulkanInstance`: `apiVersion(VK_API_VERSION_1_2)`, `VulkanBackend`: `vulkanApiVersion(VK_API_VERSION_1_2)`, and a device below 1.2 is refused). The version's library list has LWJGL 3.4.3 with `lwjgl-shaderc`, `lwjgl-spvc`, `lwjgl-vma` and `lwjgl-vulkan`, as 26.3's. |
| Buffer usages | `GpuBuffer`'s usage bits are unchanged (`MAP_READ` 1 … `INDIRECT_PARAMETERS` 512, so 1024 and up are unused), and so is `VulkanConst.bufferUsageToVk`. `VulkanConst` changed only in the texture usage mapping and gained `toVk(StencilTest.Op)`. The transient memory blocks keep usage 471. |
| Device features | `REQUIRED_FEATURESET` dropped `VK_KHR_dynamic_rendering` and **`VK_KHR_push_descriptor`** (with the `dynamicRendering` feature). Still required: `VK_KHR_synchronization2`, `VK_EXT_vertex_attribute_divisor`, `VK_KHR_swapchain` and the same core features. Still a queue family with graphics, compute and present together. `optionalFeatureSets()` gained `DXGI_FEATURESET` (`VK_KHR_external_semaphore_win32`, `VK_KHR_external_memory_win32`: on Windows, Vulkan's images can be presented through a DXGI swapchain, `D3D12GpuSurface`, `DeviceFeatures.dxgiSurface`). `VulkanBackend` enables optional sets as in 26.3 (`isSupported`, then `checkCondition`, log "Enabling optional FeatureSet […]"). **Still not enabled: `shaderFloat64`, `vertexPipelineStoresAndAtomics`.** |
| Device choice | **CPU devices are skipped** (`VulkanBackend`: `VK_PHYSICAL_DEVICE_TYPE_CPU`, log "Skipping CPU device: …") unless the system property `renderpearl.vulkan.allowcpudevice` is set (any value). Mesa's lavapipe is one, so without the property a machine with only lavapipe gets no Vulkan device and the game falls back to OpenGL (§21). `VulkanUtils.KNOWN_PROBLEMATIC_DEVICES` (59 Intel device ids in 26.3) is empty. |
| Graphics API | `GpuBackend.createDevice` takes the application name and version before the `GpuDebugOptions`, which gained `shaderDebug` and `strictValidation` (replacing the constant `STRICT_VALIDATION = IS_RUNNING_IN_IDE`). `--graphicsBackend` and `--vulkanValidation` are unchanged. `PreferredGraphicsApi.getBackendsToTry()`: `VULKAN` tries Vulkan, then OpenGL. `OPENGL` the reverse. **`DEFAULT` picks one of the two orders at random at every start** (`new Random().nextBoolean()`). The `Minecraft` constructor no longer changes the option after an unclean start. |
| Render passes | Real `VkRenderPass`es instead of dynamic rendering: `RenderPassCache` per `RenderPassLayout` (new API type: attachment formats and subpasses), a `VkFramebuffer` per pass (destroyed when the frame completes), `vkCmdBeginRenderPass2`. `CommandEncoder.createRenderPass` takes a `RenderPassLayout`. `RenderPass` gained `layout()`, `activeSubpass()`, `nextSubpass()`, `setViewport(x, y, width, height)` and `setUniform(String, GpuTextureView)` for input attachments. Pipelines are created against a render pass layout's subpass. `drawMultipleIndexed(draws, dynamicUniforms, argument)` and its `Draw(firstIndex, indexCount, baseVertex, uploader)` no longer carry vertex or index buffers (they are the pass's bound ones). `setVertexBuffer`, `setIndexBuffer` and `drawIndexed` are unchanged. Stencil is new: `DepthStencilState.stencilTest` (`StencilTest`), `CommandEncoder.clearStencilTexture`. |
| Descriptors | No push descriptors: before a draw whose bindings changed, `VulkanRenderPass.pushDescriptors()` allocates a descriptor set from the encoder's current `DescriptorPool` (4096 uniform buffers, 4096 combined image samplers, 128 uniform texel buffers, 1024 sets, or a new pool when that one is full), writes it with `vkUpdateDescriptorSets` and binds it with `vkCmdBindDescriptorSets`. At `submit()` the frame's pool goes into the encoder's destruction queue, which resets it two submissions later. The set layouts lost the push-descriptor flag. The pool has no storage buffer descriptors. |
| Command encoder | Unchanged for vertex offload's dispatch: `allocateAndBeginTransientCommandBuffer()`, `execute(VkCommandBuffer)`, `createFence()`, `waitSemaphore` / `signalSemaphore`, the static `memoryBarrier`, the full barrier after `writeToBuffer` and `copyToBuffer`, `MAX_SUBMITS_IN_FLIGHT = 2`. The wait for the submission two frames back logs after 5 s and gives up after 6 s. `copyTextureToBuffer` lost its `Runnable` callback. `clearColorAndDepthTextures` with a region and `writeToTexture(…, NativeImage …)` left `CommandEncoder`. |
| Backend access | `FrontendGpuDevice.backend` (private `GpuDeviceBackend`) and `VulkanDevice`'s `vkDevice()`, `vma()`, `instance()`, `graphicsQueue()`, `computeQueue()`, `createCommandEncoder()` are unchanged. `VulkanDevice` gained `renderpassCache()`. `FrontendGpuDevice`'s constructor takes the `GpuDebugOptions`. `DeviceLimits` gained `maxTexelBufferElements`. |
| Shaders | GLSL left Renderpearl: `RenderPipeline`, `ShaderSource`, `GlslCompiler` and `PipelineBuilder` are now in `com.mojang.blaze3d.pipeline`, and `VertexFormat` / `VertexFormatElement` in `com.mojang.blaze3d.vertex` (were `com.mojang.renderpearl.api.vertex`, and Mobium imports `VertexFormat` in seven files). Renderpearl takes SPIR-V only: `GpuDevice.createSpvModule(name, ByteBuffer spv, ShaderType, entryPoint)` and a synchronous `compilePipeline(CompiledRenderPipeline.CreateInfo)` checked by `PipelineValidator`, which also validates every module `createSpvModule` takes (`validateSPIRV`, which declares `ShaderCompileException`). Mobium makes no Renderpearl shader modules (§23). `GlslCompiler` still uses LWJGL's shaderc (target environment Vulkan 1.2, optimisation level 0). OpenGL still turns the SPIR-V back into GLSL with SPIRV-Cross (`GlPipelineRecompiler`), as in 26.3. |
| Staged vertex buffer | `StagedVertexBuffer` differs from 26.3's only in `VertexFormat`'s import (same pools and usages as §18, the same `upload()`). |
| Vertex writing | `QuadInstance` holds one colour and a brightness per vertex (`getColor()`, `getBrightness(vertex)`, while `getColor(vertex)` and `multiplyColor` are gone), and `VertexConsumer.putBakedQuad` / `putBakedQuadWithGlint` write `ARGB.scaleRGB(tint, brightness)` per vertex (per channel `channel * brightness / 255` in integers, clamped: the tint itself at brightness 255, the default, which `ItemFeatureRenderer` leaves). `putBlockBakedQuad` left `VertexConsumer` (sections have a `SectionBufferBuilder`), and `MeshData.DrawState` has no `VertexFormat`. Vertex offload's item path sets the tint with `QuadInstance.setColor(int)`, which is unchanged, and never the brightness (§25). |
| computelib | A NeoForge library for Minecraft 26.2 (`neo_version=26.2.0.88`, `mod_license=MIT License` in its `gradle.properties`, no licence file of its own), "highly experimental", with compute shaders and storage buffers on OpenGL 4.3 and Vulkan. It adds a usage bit `USAGE_SHADER_STORAGE_BUFFER = 1024` and maps it to `VK_BUFFER_USAGE_STORAGE_BUFFER_BIT` in a mixin on `bufferUsageToVk`, where Mobium's own hook sits too (§23). Not a dependency for Mobium: no Fabric, no 26.3 or 26.4 build, and its mixins target 26.2's classes. |

What it means for Mobium: Renderpearl still has no compute pipelines or storage buffers, so vertex offload keeps its raw
Vulkan (§23), and every class and method that path hooks or calls is unchanged. What the 26.4 targets need: §28.

## 21. Graphics API at launch, validation layer and timestamps (26.3)

Read: Vineflower 1.12 on Mojang's 26.3 client jar (`net.minecraft.client.main.Main`, the `Minecraft` constructor,
`PreferredGraphicsApi`, `Options`, and in `com.mojang.renderpearl` `VulkanInstance`, `VulkanDebug`, `VulkanQueryPool`,
`VulkanCommandEncoder.writeTimestamp`, `GlQueryPool`), Sodium `mc26.3-0.9.2-fabric` (`DrawBackend`), Iris 1.11.7 from
its crash and with `javap` on its Fabric jar (`IrisMixinPlugin` and its mixin configs), and `IrisShaders/Iris`'s
branches `26.3` and `26.3-new` at `343c67f4`. Then tried in both dev clients on Mesa 26.2.5's ANV (Intel Arc 140V) with
validation layer 1.4.341. Iris's Vulkan branch is read, not run.

| Topic | Finding |
| --- | --- |
| Graphics API at launch | `Main` accepts `--graphicsBackend default`, `opengl` or `vulkan` (`PreferredGraphicsApi`) as `GameConfig.forcedGraphicsApi`. The `Minecraft` constructor then ignores the option `preferredGraphicsBackend` in `options.txt` (log: "Graphics backend forced to vulkan by launch argument"). `PreferredGraphicsApi.getBackendsToTry()`: `VULKAN` tries Vulkan, then OpenGL. The others OpenGL, then Vulkan. A backend that fails to start therefore ends silently on the other one. Only `Using graphics backend …` in the log and `DeviceInfo.backendName()` tell. Without the argument, an unclean last start turns the option `vulkan` into `default` and `default` into `opengl`. |
| Validation layer | `--vulkanValidation` → `GameConfig.vulkanValidation` → `GpuDebugOptions.useValidationLayers`. `VulkanInstance` enables `VK_LAYER_KHRONOS_validation` when the loader lists it (log: "Enabling Vulkan validation layers", else "requested but not found") and then always names objects with their Renderpearl label (`vkSetDebugUtilsObjectNameEXT`, Mobium's buffers as "Mobium …"). Renderpearl's messenger (`VulkanDebug.Enabled`) takes its severities from the option `glDebugVerbosity` (default 1: errors only, 2 adds warnings, 3 info, 4 verbose), logs errors with five caller frames outside Renderpearl and LWJGL and returns `VK_TRUE` for them, warnings and info without a stack. A messenger of Mobium's own gets every message independently (`debug/VulkanValidation.kt`). The layer reports one message at most 10 times (`duplicate_message_limit`, environment `VK_LAYER_DUPLICATE_MESSAGE_LIMIT`), so vanilla's repeats could hide Mobium's of the same kind. The dev runs raise the limit. At `vkDestroyDevice` the layer lists pipelines and uniform buffers vanilla never destroys (seen on NeoForge), after Mobium's messenger is gone. The layer comes with the system (Fedora `vulkan-validation-layers`). Without root, `VK_ADD_LAYER_PATH` pointing at a directory with the layer's JSON, its `library_path` made absolute, works too. |
| Timestamps | `GpuDevice.createTimestampQueryPool(size)` and `CommandEncoder.writeTimestamp(pool, index)` on both backends. OpenGL: `glQueryCounter(GL_TIMESTAMP)`. `getValue` is empty until `GL_QUERY_RESULT_AVAILABLE`. Nanoseconds (`DeviceInfo.timestampPeriod()` is 1.0). Vulkan: a `VK_QUERY_TYPE_TIMESTAMP` pool. `writeTimestamp` host-resets the query (`vkResetQueryPool`, so it must not be pending) and records `vkCmdWriteTimestamp2KHR` at all commands into the encoder's current command buffer (which throws inside a render pass when none is open). `getValues` reads 64-bit results with availability, without waiting. Ticks times `DeviceInfo.timestampPeriod()` (the device limit) are nanoseconds. |
| Sodium on Vulkan | Sodium 0.9.2 has Vulkan draw paths of its own (`DrawBackend.VK_MULTIDRAW` where `multiDrawDirectInterleaved`, else `VK_INDIRECT`). Both dev clients run with it on Vulkan. |
| Iris on Vulkan | Iris 1.11.7 (the newest release, none for 26.4) does not draw on Vulkan. Its `IrisMixinPlugin` reads `preferredGraphicsBackend` from `options.txt` when the mixin configs load: with `vulkan` there, the configs that use the plugin skip every mixin except `VKOnly_InitKeys` (the shader pack key offers to switch to OpenGL, `IrisVKOnly`), the configs without it (`mixins.iris.fabric.json`, `mixins.iris.forge.json`, the max-FPS fix) still apply, and Iris never initialises (`Iris.onEarlyInitialize` is not called). Mobium finds Iris by mod id and its calls into Iris answer as with no pack loaded, so both modules run as without Iris (`self_check.py --api vulkan --from-options`). After an unclean start Minecraft turns `vulkan` into `default` after Iris has read it, so that one start runs on OpenGL with Iris's mixins off (read, not run). With any other value in `options.txt` and the game started on Vulkan by launch argument, **Iris stops the game** before the title screen: `Iris.duringRenderSystemInit` (in `RenderSystem.initRenderer`) calls `glGetInteger` without an OpenGL context and LWJGL aborts the JVM. So the dev clients started on Vulkan by launch argument leave Iris out (`build.gradle.kts`). `-Pmobium.graphicsBackendFrom=options` keeps it. |
| Iris's Vulkan branch | `IrisShaders/Iris` has no 26.4 branch. Its branch `26.3-new` (version 1.12.0 in `build.gradle.kts`, for 26.3 with Sodium 0.9.3-beta.3, not released: its CI uploads `iris-artifacts`) draws shader packs on Vulkan with a backend of its own (`net.irisshaders.iris.vulkan`: graphics and compute pipelines, storage buffers from Renderpearl's VMA, a sampler heap, shaders patched to Vulkan GLSL). It has no `IrisMixinPlugin`, and `IrisRenderSystem.initRenderer` asks OpenGL only under `GraphicsBackend.isOpenGL()`: the startup path above is gone. It hooks Renderpearl's Vulkan classes, three of them Mobium's too (§23): `VulkanFeatureSets` (replaces `REQUIRED_FEATURESET` by one that also requires `independentBlend`, `fragmentStoresAndAtomics`, `vertexPipelineStoresAndAtomics`, `shaderStorageImageWriteWithoutFormat` and six descriptor indexing features, overwrites `requiredIfExtensionsAvailableFeatureSets()` and adds geometry, tessellation and pipeline library sets to the set `optionalFeatureSets()` returns), `VulkanDevice` (`<init>` at `TAIL` and `close`, a pipeline cache), `VulkanConst` (`toVk(GpuFormat)` only, not `bufferUsageToVk`), and `VulkanCommandEncoder` (at the head of `execute`, `writeToBuffer`, `copyToBuffer` and `submit`, and around `vkCmdBeginRenderingKHR` / `vkCmdEndRenderingKHR`, 26.3's dynamic rendering, which 26.4 no longer uses, §20). It does not enable `shaderFloat64`. |
| Aperture | No public repository, release or Modrinth project. The `IrisShaders` organisation has an example pack (`Aperture-Example-Pack`, shaders in Slang) and a docs page (`docs`: `aperture/migration.mdx`, marked outdated). The request for Vulkan support in Iris's tracker (`IrisShaders/Iris#3416`) is open without an answer from a maintainer. |
| EMF and ETF on Vulkan | EMF 3.3.12 and ETF 7.2.6 ran the self-check's gallery with Fresh Animations on both loaders. |
| Validation messages | Vanilla raises `WARNING-Shader-OutputNotConsumed` at `vkCreateGraphicsPipelines` (a vertex shader output no fragment shader reads), 6–16 per session, e.g. on `minecraft:pipeline/animate_sprite_blit`. Mobium's probe sorts these out. |

## 22. The static cache on Vulkan (26.3)

Tried with the static cache allowed on Vulkan (`ModuleRules`) and nothing else changed:
both dev clients on Mesa 26.2.5's ANV (Intel Arc 140V) with the validation layer (§21), the self-check's whole
scenario and `--mode gallery`.

| Topic | Finding |
| --- | --- |
| Drawing | The cache's path works on Vulkan as it is: buckets in Renderpearl buffers (usage `VERTEX` and `COPY_DST`, filled with `writeToBuffer`), drawn inside vanilla's `main` render pass at the end of `PreparedFrame.executeSolid` with the vanilla render type's pipeline and the shared sequential quad index buffer (`RenderpearlBackend.drawQuads`). No raw OpenGL in `cache/`. |
| Uniforms in the prepare stage | `RenderType.prepare()` from the cache's prepare, after the level's own, writes `DynamicTransforms` into the frame's uniform storage on Vulkan as on OpenGL (§10's open point): every picture matches vanilla. |
| Vitrail | Hooks the same places as Mobium (§27). |

## 23. Vertex offload on Vulkan (26.3)

Built against Renderpearl as in §18 and LWJGL 3.4.3's shaderc and VMA, and tried in both dev clients on Mesa 26.2.5's
ANV (Intel Arc 140V) with the validation layer of §21, with `vulkaninfo` from Fedora's `vulkan-tools` 1.4.341 for the
device properties.

| Topic | Finding |
| --- | --- |
| Storage and copy usage | `VulkanConst.bufferUsageToVk` maps every Renderpearl buffer's usage (§18). Mobium's hook adds `STORAGE_BUFFER` (the pass writes the vertices) and `TRANSFER_SRC` (the check copies them out) to buffers with `USAGE_VERTEX` while vertex offload can run on Vulkan (`VulkanSupport.storageVertexBuffers`). The staged pool's vertex buffers (`COPY_DST` and `VERTEX`) are among them. Whether the hook applied is checked once at startup by calling the method. |
| 64-bit floats | A `FeatureSet` of Mobium's own, `VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderFloat64")`, added to `optionalFeatureSets()`: `VulkanBackend` enables it like its own sets where the GPU has the feature (log: "Enabling optional FeatureSet [Mobium vertex offload (shaderFloat64)]"). The `VulkanDevice` constructor's `FeatureSet` argument tells whether it was enabled (`FeatureSet.contains`). Renderpearl keeps it in a private field. Both Intel's ANV and lavapipe have `shaderFloat64`. The set is not offered while an installed mod keeps vertex offload on the vanilla path (`VulkanSupport.heldBack`). The device and the buffer usages are then vanilla's. Nor with `-Dmobium.offload.arithmetic=integer`. A device without the feature runs the expand pass's integer arithmetic (§26). |
| Startup order | The backend asks for the optional feature sets when it creates the device, after the mods are known on both loaders: Fabric runs the client entrypoint on the render thread before the window, NeoForge constructs the mod on a mod loading worker before `Minecraft` logs "Backend library" (both dev clients' logs: "Compat mods" precedes "Enabling optional FeatureSet"). If the device ever came first, Mobium would leave it alone and vertex offload would stay off on Vulkan with a log line. |
| Device properties | `VulkanDevice` has no public getter for its physical device. LWJGL's `VkDevice.getPhysicalDevice()` gives it. Float controls come from `VkPhysicalDeviceVulkan12Properties` (Vulkan 1.2, the version Renderpearl creates). ANV: round to nearest even, signed zero/Inf/NaN preserve and denormal preserve for 32 and 64 bit, `roundingModeIndependence` NONE, `denormBehaviorIndependence` ALL, `maxComputeWorkGroupCount[0]` 2³¹ − 1, `minStorageBufferOffsetAlignment` 4. lavapipe: the same without denormal preserve, alignment 16, `maxStorageBufferRange` 128 MiB. AMD's Windows driver: `maxComputeWorkGroupCount[0]` 2³² − 1. The limits are `uint32_t`, which LWJGL returns as `int`, so that one reads as −1. |
| Shader | `expand.comp` compiles for Vulkan 1.2 with shaderc (as Renderpearl's `GlslCompiler`: target environment Vulkan 1.2, no optimisation) with two changes under `#ifdef VULKAN`, which glslang defines: a push-constant block instead of `layout(location)` uniforms, and the float execution modes through `GL_EXT_spirv_intrinsics`, `spirv_execution_mode(capabilities = [cap], mode, width)` (the requirements go inside the parentheses): `RoundingModeRTE` and `SignedZeroInfNanPreserve` for 32 and 64 bit (set for both widths, as `roundingModeIndependence` NONE requires), `DenormPreserve` for 32 bit where `denormBehaviorIndependence` is ALL. `precise` becomes `NoContraction`. A unit test compiles all eight variants. |
| Dispatch | A command buffer from `VulkanCommandEncoder.allocateAndBeginTransientCommandBuffer()` with the mesh upload (`vkCmdCopyBuffer`), a barrier, the compute dispatch (descriptor set of three storage buffers from pools of Mobium's own, §33, six words of push constants) and a barrier from compute writes to all commands. Ended by Mobium (`execute` does not end it) and appended with `execute`, right after `StagedVertexBuffer.upload()`. Renderpearl's own full barrier after the upload's copy orders vanilla's copy before the dispatch. |
| Memory | Buffers from Renderpearl's VMA allocator (`VulkanDevice.vma()`): per frame in flight a persistently mapped upload buffer for the records and new mesh quads (copied in with `memCopy`: no `ByteBuffer` or buffer slice per upload, only LWJGL's struct wrappers per dispatch) and a descriptor pool, reused once a Renderpearl fence (`VulkanCommandEncoder.createFence()`, which waits for the current submission) has signalled. The meshes in a device-local buffer. Everything is freed before `RenderSystem.shutdownRenderer()` after `vkDeviceWaitIdle`. |
| Check | The compared span is copied into a host-visible buffer behind the dispatch. In normal play the CPU's bytes are then copied over every compared part and the span copied again, so that no compared part is drawn from the GPU. The comparison runs when the copy's fence has signalled (a few frames later). A difference switches vertex offload off as on OpenGL. `/mobium debug gpucheck` flips the bit in the read-back copy. |

## 24. The light shader pack (MakeUp - Ultra Fast 9.6)

Read from the pack's `shaders/shaders.properties` and `shaders/lib/config.glsl` (Modrinth
`makeup-ultra-fast-shaders` 9.6, for Iris and OptiFine, 26.3 listed) and from Iris 1.11.7's
`PackShadowDirectives` (`javap -c` on the Fabric jar).

| Topic | Finding |
| --- | --- |
| Shadows | `SHADOW_CASTING` is on by default (`config.glsl`) and enables `program.shadow` (and the per-dimension shadow programs). The defaults match the `medium` profile (`SHADOW_QTY_SLIDER` 2, `SHADOW_DISTANCE_SLIDER` 1). The `no_effects` and `shadowless_*` profiles turn it off. `shadow.culling = true` |
| Entities in the shadow pass | `shaders.properties` sets neither `shadowEntities` nor `shadowBlockEntities` nor `shadowPlayer`, so Iris's defaults apply: `PackShadowDirectives` sets `shouldRenderEntities` and `shouldRenderBlockEntities` from `OptionalBoolean.orElse(true)` and `shouldRenderPlayer` from `orElse(false)`. Block entities therefore cast shadows, unlike with Complementary Reimagined (`shadowBlockEntities = false`) |
| Distant Horizons | `dhShadow.enabled = false` |

## 25. Vertex offload for items (26.3)

Read for vertex offload's items (Vineflower 1.12 on the 26.3 client jar and NeoForge's patched sources, Sodium
`mc26.3-0.9.2-fabric` and `mc26.3-0.9.3-beta.1-neoforge`, Iris `1.11.7+26.3-fabric`, ETF `7.2.6-fabric-26.3`, Fabric API
0.164.0, JOML 1.10.9). As for parts (§16), vertex offload has to write the bytes of the path that would have written
each item quad, so the order of the float operations is named per path.

| Topic | Finding |
| --- | --- |
| Who writes item quads | `ItemFeatureRenderer.prepareMainSubmit`: sets its one `QuadInstance`'s light and overlay from the submit, then per quad the render type by the foil (`NONE` `itemRenderType`, `STANDARD` `itemGlintRenderType`, `SPECIAL` `itemGlintSpecialRenderType` with `putBakedQuadWithGlint`, which computes decal UVs), the colour `getLayerColorSafe(tintLayers, material)` (the tint layer's colour if the quad is tinted and the layer exists, else −1) and `getVertexBuilder(renderType).putBakedQuad(pose, quad, instance)`. Outline submits go to `prepareOutlineSubmit`, which sets only the colour and keeps the light and overlay the last main submit left in the instance. Iris sets its entity, block entity and item ids around `prepareSubmit` (`MixinItemFeatureRenderer`, HEAD and RETURN), from the submit (`MixinItemSubmit.iris$capture`). Fabric's renderer API meshes take `ExtendedItemSubmit`s and another renderer (only models baked through the API, `MeshQuadCollection`, while vanilla's generated and block models are plain `QuadCollection`s). |
| Quad lists | `ItemQuads.split` makes the `solid` and `translucent` lists once per model at bake time (for a model without translucent quads `solid` is `all`), so a list's identity names a model until the next resource reload. `SubmitNodeCollection.submitItem` sends `translucent` to `translucentBlocksAndItems` and `solid` to the solid phase. `ITEM_TRANSLUCENT` render types `sortOnUpload`, so their draws are sorted on the CPU unless improved transparency is on. A sprite is translucent when it has alpha other than 0 and 255 (`MaterialInfo.of`, `transparency.hasTranslucent()`). |
| Generated item models | `ItemModelGenerator.bakeSideFaces` makes one side quad per sprite pixel edge between opaque and transparent, plus front and back: bamboo 66 quads, string 112, a stick 54. Sodium replaces it (`ItemModelGeneratorMixin` → `ImprovedItemModelBuilder`) with runs of edges merged per row or column: bamboo 56, string 84. Block items use their block model (cobblestone 6). |
| Vanilla math | `VertexConsumer.putBakedQuad`: the normal once per quad, `pose.transformNormal(direction.getUnitVec3f())` (as `Cube.compile`, §16). Per vertex `matrix.transformPosition(position)` (JOML `mulPosition`: identity and translation-only shortcuts by the matrix's properties), `instance.getColor(v)`, `getLightCoordsWithEmission(v, material.lightEmission())` (`LightCoordsUtil.lightCoordsWithEmission`: unchanged for emission 0, else block and sky light raised to it and repacked `block << 4 \| sky << 20`), `UVPair.unpackU/V(packedUV)`, `addVertex(…)`: `BufferBuilder`'s entity fast path when the format is `DefaultVertexFormat.ENTITY` (`entityFormat`, by identity), else the generic element writes. |
| NeoForge | `putBakedQuad` is patched: each vertex's colour times the quad's baked colour (`ARGB.multiply`, the identity for white), and where `bakedNormals` specifies a normal (`BakedNormals.isUnspecified`: low 24 bits 0) that normal replaces the face's: `BakedNormals.unpack` (`byte / 127.0F`), then `Vector3f.mul(normal matrix)` (JOML: `m0j·x + (m1j·y + m2j·z)`, fused multiply-adds off), **not normalised**, packed by `BufferBuilder`. NeoForge's `FaceBakery` gives every baked quad one (`BakedNormals.of(computeQuadNormal(…))`, the packed cross product of the diagonals), so on NeoForge vanilla's item quads always take this path. Baked colours are white unless a model sets a face colour (`ExtraFaceData.color`). Vertex offload takes quads with white baked colours and the same baked normal on all four vertices. |
| Sodium | `BufferBuilderMixin.putBakedQuad` overrides it: for other formats with vanilla's, for the block or entity format with `BakedModelEncoder.writeQuadVertices`, which pushes the four vertices at once. Per vertex the position comes from `MatrixHelper.transformPosition*` (the generic product without shortcuts), the normal from `MatrixHelper.transformNormal(normal matrix, trustedNormals, getAccurateNormal(v))` (`NormI8` unpack (`byte · 0.007874016F`), `m0j·x + (m1j·y + m2j·z)`, JOML's `Math.invsqrt(Math.fma(x, x, Math.fma(y, y, z·z)))` unless trusted (without fused multiply-adds), `NormI8.pack` like vanilla) and the colour from `instance.getColor(v)` (on NeoForge `ColorMixer.mulComponentWise` with `getColor(v)`), then `ColorARGB.toABGR`. In both cases it marks the quad's sprite active (`SpriteUtil`: Sodium animates only active sprites, and Iris hooks the same call). `getAccurateNormal(v)` is the vertex normal or, when that is 0, the face normal computed at bake time. On Fabric `getVertexNormal` is the face normal and `getColor` −1. On NeoForge 0.9.3-beta.1 `getColor` is the baked colour and `getVertexNormal` −1 for unspecified baked normals, so vanilla item quads there are drawn with the packed normal `0xFFFFFFFF`. Vertex offload stores whatever Sodium reports per quad (read through `ModelQuadView`, once per mesh) and takes quads whose four normals agree and whose Sodium colours are −1. `mulComponentWise(c, −1)` is `c`. |
| Iris | With a shader pack the staged builder's format is Iris's entity format (§7), which is not `DefaultVertexFormat.ENTITY`, so Sodium hands item quads to vanilla's `putBakedQuad`, and Iris extends them per quad as it does vanilla cubes: mid UV, the face normal while rendering the level, tangent, ids per vertex. |
| Glint | `ITEM_CUTOUT_GLINT` is the item shader with the `GLINT` define, the entity format and the glint texture through a texture transform: the standard glint writes the same vertices with another render type. The transform (`TextureTransform.setupGlintTexturing`) scrolls with `Util.getMillis()` times the glint speed option, the wall clock, so it moves while the game is paused or ticks are frozen and two frames differ on enchanted items by a colour step. The self-check's and the gametests' picture comparisons set the glint speed to 0. |
| Builders | `RenderTypeFeatureRenderer.Group.getVertexBuilder` keeps the last render type's draw and `StagedVertexBuffer.getVertexBuilder` returns the open builder for the same draw, so asking once per run of quads with one render type gives the builder vanilla's per-quad calls give. Iris `@WrapMethod`s `StagedVertexBuffer.getVertexBuilder` (`MixinBufferSource.iris$redirectBegin`: sets and resets `ImmediateState.skipExtension`, a `ThreadLocal`, which only matters when a builder is created) and ETF modifies the render type and records its data on the returned consumer per call (`MixinVertexConsumerProvider$Immediate`). Per quad, as vanilla calls it, this was a quarter of the render thread with 2,550 dropped bamboo items in the dev client (Sodium, Iris without a pack, ETF), as much as the vertex writes. |
| Dropped items | `ItemEntityRenderer.submit` submits the stack 1 to 5 times (`ItemClusterRenderState.getRenderedAmount`: 1, up to 16, 32, 48, more), each a `Pose.copy()` and an `ItemFeatureRenderer.Submit`, after `ItemStackRenderState.getModelBoundingBox()`, which transforms every distinct point of the model each frame (the render state is new every frame, so its cached box is too). Items are drawn up to 16 blocks times the entity view scale (`Entity.shouldRenderAtSqrDistance`, `clamp(renderDistance / 8, 1, 2.5)`): 24 blocks at render distance 12. On the client an item on the ground still runs `Entity.move` every fourth tick (`ItemEntity.tick`), which looks up the neighbouring entities for collisions. |

## 26. Vertex offload without 64-bit floats

Worked out for GPUs without 64-bit floats in shaders (Vulkan devices without `shaderFloat64`: most Intel GPUs before
Xe2, Snapdragon X, Macs through MoltenVK). Read: Java 25's `Math.sqrt` and float division (IEEE 754 binary32/binary64,
JLS §15.17), the GLSL 4.60 specification (§5.9 integer operations, §8.3 `findMSB`), the SPIR-V 1.6 specification
(capabilities `Float64` 10, `Int64` 11, execution modes `RoundingModeRTE` 4462, `SignedZeroInfNanPreserve` 4461) and
the Vulkan 1.2 float controls properties. Tried in both dev clients on Mesa's ANV and iris (Intel Arc 140V).

| Topic | Finding |
| --- | --- |
| What needs doubles | Only the correctly rounded square roots and divisions (`sqrtFloat`, `divideFloat`, `irisRsqrt`, §16): every other operation of the expand pass is a 32-bit float multiplication, addition or subtraction, which GPUs round correctly. |
| Integer arithmetic | `MOBIUM_INTEGER` computes the three results in 32-bit unsigned integers: square roots bit by bit (two bits of the number per step, the remainder at most twice the root), divisions by long division (one quotient bit per step, the remainder as the sticky bit), each with a fixed number of steps (sqrt 25, division 25, rsqrt 51 + 25). Shifts, comparisons, additions and subtractions of `uint` are exact in GLSL and SPIR-V on every GPU (wrapping modulo 2³², shift counts below 32), so nothing depends on how a driver rounds or fuses. No `umulExtended` is needed: the plan's expectation was a Newton step plus an exact integer residual, but the operands fit in 32 bits step by step, and a residual check would still need a first guess the GPU rounds its own way. |
| Square root | x = m · 2^(e − 150) with e odd and 2²³ ≤ m < 2²⁵ (an even exponent moves one bit into m). √x = √(m · 2²⁵) · 2^((e − 175) / 2). s = ⌊√(m · 2²⁵)⌋ has 25 bits: the result's 24 and the rounding bit. An even s rounds down. An odd s never lies on a midpoint, since s² is odd and m · 2²⁵ even, so it rounds up: the result's mantissa is (s + 1) / 2, a carry into the exponent included. Every result is normal (√(2⁻¹⁴⁹) ≈ 2^−74.5). Java's `(float) Math.sqrt((double) x)` rounds twice, but double rounding is innocuous for square roots since 53 ≥ 2 · 24 + 2 (Figueroa, "When is double rounding innocuous?", 1995), so it is the correctly rounded float square root. |
| Division | Both mantissas into [2²³, 2²⁴) (denormals shifted up), the dividend's doubled when it is smaller, so the quotient lies in [1, 2): 25 quotient bits by long division, then the remainder's sticky bit. Rounded to nearest, ties to even, at the result's last bit, which for a denormal result lies higher (1 + (1 − field) bits dropped, everything at 26 or more). The rounded mantissa adds into the exponent field, so a carry gives the next power of two and a field past 254 gives infinity. The largest field (403, a denormal divisor) still fits in 32 bits shifted by 23. Zeros, infinities and NaNs as IEEE (and Java) define them. |
| Iris's rsqrt | `NormalHelper.rsqrt` is `(float) (1.0 / Math.sqrt(value))`: three roundings, for which no theorem applies. The integer variant computes the correctly rounded float 1 / √value instead: value = v · 2^(e − shift − 150) with an even exponent and 2²⁴ ≤ v < 2²⁶, 1 / √value = √(2⁷⁴ / v) · 2^(−37 − (e − shift − 150) / 2), q = ⌊√⌊2⁷⁴ / v⌋⌋ (51 quotient bits, then the square root bit by bit: the floor of the floor's root is the floor of the root) with 25 bits, 2²⁵ only for v = 2²⁴, and rounded like the square root: q² · v = 2⁷⁴ would need q = 1. That this equals Java's three roundings for every float is shown by the comparison below, not by a proof. |
| Compared with Java | A Java copy of the three GLSL functions, line for line (`int` with unsigned comparisons for `uint`), against `Math.sqrt`, `1.0 / Math.sqrt` and float division: all 2³² float bit patterns for the square root, the rsqrt, 1 / x, x / 1 and x / 127 (the divisions the shader makes: `divideFloat(1.0, …)`, NeoForge's baked normal `byte / 127`). 4 · 10⁹ random pairs a / b, a third of them with quotients in the denormal range and a third overflowing. 84 million exact quotients and ties of small integers and denormals. 0 differences (NaNs compared as NaN). The double variant only handles positive finite inputs. The integer variant takes every float as Java does. |
| GLSL and SPIR-V | The integer functions use `uint`, `int`, shifts, `findMSB` (never on 0: a denormal's mantissa is not 0) and `out`/`inout` parameters, all GLSL 4.30. glslang compiles the variant for Vulkan without the `Float64` or `Int64` capability and with 32-bit types only (`ExpandShaderTest` reads the SPIR-V's `OpCapability`, `OpTypeInt` and `OpTypeFloat`). Vulkan requires `shaderFloat64` to be enabled for a module that declares `Float64` (the SPIR-V environment appendix of the Vulkan specification). The `precise` floats elsewhere in the shader stay `NoContraction`. |
| Float controls | The double variant sets `RoundingModeRTE` and `SignedZeroInfNanPreserve` for 32 and 64 bit together (§23). The integer variant sets them for 32 bit. The 64-bit rounding mode as well where `roundingModeIndependence` is NONE, which asks all widths to use the same mode, and no rounding mode at all where the device then lacks it for 64 bit. ANV reports independence NONE and round to nearest even for both widths, so its integer variant declares the 64-bit rounding mode without any 64-bit type. |
| Which variant runs | `ExpandPass.arithmetic`: doubles where shaders have them (every OpenGL 4.3 context, which includes 4.0's doubles, and Vulkan devices with `shaderFloat64` enabled), integers elsewhere. On OpenGL, GPUs without doubles in hardware still report core 4.0 or later, and the driver emulates them. Whether the integer variant is faster there is not measured. `-Dmobium.offload.arithmetic=integer` runs a session as on a GPU without them: no `shaderFloat64` on Vulkan, integers on both backends. |
| Results | With the integer rounding deliberately truncated (square root and rsqrt), the scenes without a shader pack still compared without a difference, since the packed normals hide a last-bit error. The GPU check of normal play found the difference in Iris's tangent with a shader pack and switched vertex offload off. So `--mode offload` needs the shader pack to catch rounding errors. |

## 27. Vitrail 0.13.0-beta with both modules (26.3)

Read from Vitrail's source at tag `v0.13.0-beta` (GitHub `avpbynf/Vitrail-Shaders`, LGPL-3.0) and its Modrinth jar
`vitrail-0.13.0-beta+mc26.3` (project `vitrail-shaders`), then run in both dev clients on Vulkan with the validation
layer (§21) on Mesa 26.2.6's ANV (Intel Arc 140V): `-Pmobium.vitrail` puts the jar on the runtime classpath (both
loaders read the one jar), `self_check.py --api vulkan --vitrail`.

| Topic | Finding |
| --- | --- |
| Release and requirements | 0.13.0-beta (13 Oct 2026) is the newest for 26.3, a pre-release like every Vitrail release. One jar for Fabric and NeoForge (`fabric.mod.json` and `neoforge.mods.toml` side by side), Minecraft `[26.3, 26.4)`, Sodium 0.9.x required on both loaders (it renders through Sodium's Vulkan draw paths), on Fabric the Fabric API modules `fabric-key-mapping-api-v1` and `fabric-lifecycle-events-v1`. Chloride optional. It draws on Vulkan only: on OpenGL it stands aside. It switches Sodium's `mixin.features.render.world.sky` off through `sodium:options`, as Iris does. |
| Choosing a pack | `<game dir>/vitrail/pack.txt` (`pack=<file name>`, `enabled=true`, read by `settings.PackFile`), the pack's options in `shaderpacks/<pack>.txt` like Iris. `render.PackChoice.reload(gameDirectory)` reads both again on the render thread (what its settings screen, the `R` key and `K` call). `render.PackChain.drawingPack()` tells whether a pack draws. `PackChoice.lastError()` why not. Complementary Reimagined r5.9.3 loads and draws through it (log "Read 9 programs of ComplementaryReimagined_r5.9.3", 33 program names recognised, 1 not served per dimension, the `clrwl_*` names of Colorwheel unrecognised). |
| Entity vertex format | While a pack draws entities or the hand, a `VertexFormat` object of Vitrail's own (`render.EntityMesh`): the six elements of `DefaultVertexFormat.ENTITY` then `EntityIds` (4 × u16), `MidTexCoord` (2 × f32), `Tangent` (4 × snorm8), 56 bytes, Iris's three in Iris's order (§7) but another object. Settled at the world rebuild that follows a pack load, never mid-frame. Every `RenderPipeline` declaring the entity format then reports this one, so the staged buffer's draws and their builders are built in it (log "The entity mesh carries 56 bytes a vertex instead of 36"). Without a pack, or with one that serves neither entities nor the hand, the game's own format stays (log "the entity mesh keeps the game's own format"). A moving block's mesh likewise gets a 48-byte format of its own. |
| `BufferBuilder` | `BufferBuilderMixin` finds its elements at `<init>` RETURN and does nothing for a builder whose format lacks `MidTexCoord`, so the game's 36-byte entity format is untouched. For Vitrail's formats it writes the three ids and stand-ins at `beginVertex` RETURN and fills the polygon's `MidTexCoord` and `Tangent` at the next `beginVertex` or at `build` HEAD. A cube Sodium writes in bulk is converted by Vitrail's serializer registered with Sodium (`sodium.EntityMeshSerializer`). |
| Submission | `BlockEntityRenderDispatcher.submit` and `EntityRenderDispatcher.submit`: `@Inject` HEAD and RETURN (the block entity mark and the pack's ids), plus `@WrapWithCondition` on `submitShadow` (no ground oval while the pack has a shadow map). `ModelFeatureRenderer.Submit.<init>` RETURN keeps mark and ids on the submit. `ModelFeatureRenderer.prepareModel` HEAD/RETURN puts them back while the vertices are written. `StagedVertexBuffer.Draw` gets a field only. Mobium's `@WrapMethod`s and `@WrapOperation`s on the same methods apply beside them on both loaders (no mixin errors). |
| Drawing entities | `RenderTypeFeatureRenderer.executeGroup`: `@WrapOperation` on `StagedVertexBuffer.getExecuteInfo` (the draw's origin) and on `PreparedRenderType.drawFromBuffer`, where `render.EntityDraw` records the draw itself, in a render pass of its own over the pack's colour targets with the pack's `gbuffers_*` program, and lets the game's call through only for draws it does not serve. `executeGroup` RETURN closes that pass. The pack's composite chain then writes the picture over the level's main target. Draws recorded outside `executeGroup` into the level's `main` pass are not seen by it. Its shadow walk (`render.ShadowGeometry`) extracts and submits casters through the game's dispatchers into a storage of its own and draws them with `FeatureRenderDispatcher.renderAllFeatures`. |
| Vulkan device and buffers | Vitrail composes its own features (`vertexPipelineStoresAndAtomics`, `shaderFloat16`, `independentBlend`, …) onto the feature set `VulkanBackend.createDevice` hands the device (`@WrapOperation` on the inner `createDevice(FeatureSet, VulkanPhysicalDevice)`), after the optional sets are resolved: Mobium's `shaderFloat64` set and Vitrail's features are both enabled (log). `VulkanConstMixin` hooks `textureUsageToVk` (storage image usage), Mobium `bufferUsageToVk`. Its 26.3 `VulkanDeviceMixin` ends a held geometry pass before `createTexture` and `createBuffer`, its `CommandEncoderMixin` before fences, copies and transfers. |
| A mod keeping both modules off | With Vitrail in `UntestedMod` for both modules the device and its buffers are the game's: no "Enabling optional FeatureSet [Mobium vertex offload (shaderFloat64)]", both modules "vanilla (untested: Vitrail)", the A/B key logs `ab_toggle` and back. |
| Vertex offload | Without a pack the entity format is the game's and vertex offload runs as without Vitrail (`--mode offload` with Vitrail installed: 0 differing vertices on both loaders). With a pack the staged builders have Vitrail's format, which is neither `DefaultVertexFormat.ENTITY` nor Iris's, so `PartTransform` and `ItemTransform` leave every part and item to the CPU by themselves. On NeoForge, where the self-check skips the pack with Iris, the shader pack steps run through Vitrail. |
| Static cache | Without a pack the cache matches vanilla. With a pack it captures in Vitrail's 56-byte format and draws its buckets at the end of `executeSolid` into the level's `main` pass with the vanilla pipeline (§22), outside `executeGroup`, so Vitrail never draws them with the pack's program: on Fabric the cached objects are missing (the pack's composites cover the `main` target), on NeoForge they show but darker (not traced why). Drawing them under a pack would take the buckets through Vitrail's door (its pass over the pack's colour targets with `gbuffers_entities` or `gbuffers_block` and the ids and block-entity mark Vitrail keeps per draw), for which Vitrail has no API. Hence the cache stays off while Vitrail is installed. |

## 28. The 26.4 targets

The targets are `26.4-fabric` and `26.4-neoforge` (`settings.gradle.kts`, Stonecutter version `26.4`) and build
against the release `26.4` (`vers.mcVersion`). Read: Vineflower 1.12 on Mojang's 26.4 and 26.3 client jars, every class
a Mobium mixin targets diffed between the two and every hooked method's body compared. For a new 26.4 version: the
client jar's class files compared with those of the version the targets built against before (classes that did not
change are byte-identical), and every changed class Mobium's jar names (mixin targets, accessors, calls) read again.
Also read: Fabric API's POM and jar, Fabric Loader's `McVersionLookup`, the version lists of NeoForge's Maven and of
Modrinth, NeoForge's userdev sources and its patched Minecraft sources, FancyModLoader's jars, KotlinLangForge's jar and
repository, Sodium's API and mod jars (`javap`), Loom's repository, and CurseForge's game versions on other mods' files
(`api.cfwidget.com`).

| Topic | Finding |
| --- | --- |
| Fabric | Fabric Loader reads `26.4-snapshot-N` as `26.4-alpha.N`, `26.4-pre-N` as `26.4-pre.N` and `26.4-rc-N` as `26.4-rc.N` (`McVersionLookup.normalizeVersion`), so `vers.mcVersionRange` (`~26.4`) accepts 26.4.x and leaves out 26.5's snapshots (`26.5-alpha.N`). Fabric API `0.169.2+26.4` (Modrinth lists it under `26.4`) declares `"minecraft": "~26.4-"` and Fabric Loader 0.20.0. It has `fabric-renderer-api-v1` (with `ExtendedBlockModelSubmit` as in 26.3's, the same record components), `fabric-renderer-indigo`, `fabric-model-loading-api-v1` and `fabric-content-registries-v0`, as 26.3's does, and `fabric-client-gametest-api-v1`. A Fabric API build whose required mixin injections find no target stops the game at startup (`-Dmixin.ignoreRequired=true` does not change that), so `vers.deps.fapi` moves with `vers.mcVersion`. Mod Menu `22.0.0-beta.2` (Modrinth: `26.4-rc-1`) declares `>=26.4-`. |
| NeoForge | `26.4.0.0-beta` is NeoForge's first 26.4 build. It runs on FancyModLoader 13.0.0, whose classes differ from 12.0.17's (NeoForge 26.3) only in `FMLLoader`, which finds Minecraft's jar by `net/minecraft/util/DevUtil.class` instead of `SharedConstants`, and in the version classes. `vers.mcVersionRange` (`[26.4,26.5-alpha)`) is a Maven range whose upper bound sorts below every 26.5 snapshot, pre-release and release candidate. NeoForge's `RegisterDebugEntriesEvent` is gone (F3 entries below). The dev client's game directory is `versions/26.4-neoforge/run` (26.3's is the repository's `run/`). 26.4's `ErrorScreen.getNarrationMessage` joins its message into the narration (26.3's has no override), and NeoForge's `LoadingErrorScreen` passes `null` as that message, so the startup warning screen (`showLoadWarnings`, on by default) crashes the client with a `NullPointerException` in `Component.visitUnbounded` whenever any mod causes a loading warning. Outside production NeoForge's `LogoFileWarningsHandler` warns for every mod whose `neoforge.mods.toml` has `logoFile` without `iconFile` or `bannerFile`, which is why Mobium's names its square icon as `iconFile` (the mod list reads it on 26.3 too). |
| KotlinLangForge | Mobium's language loader on NeoForge (`klf`, `vers.deps.klf`). Its jar names the Minecraft versions it accepts one by one, in `neoforge.mods.toml` (`versionRange = "[1.21.9],…,[26.2],[26.3]"` for the `3.1` builds, which cover 1.21.9 to 26.3) and again in `META-INF/klf-build.properties` (`supportedMinecraftVersions`, which `MinecraftVersionCompatibility` checks when it loads a mod). Both lists come from `vers.supportedMcVersions` in its `klf/versions/3.1-neoforge/gradle.properties`. Builds that leave 26.4 out make FancyModLoader refuse KotlinLangForge and with it Mobium. 2.20.2 is the first that lists 26.4, and it is published only for Kotlin 2.5.0 (`2.20.2-k2.5.0-3.1+neoforge`). Its coordinates name the Kotlin version (`klf` and `kotlin` in `gradle/libs.versions.toml`), so Mobium builds with Kotlin 2.5.0 and Fabric Language Kotlin's build for it. FancyModLoader 13's classes that KotlinLangForge implements and calls (`IModLanguageLoader`, `ModContainer`, `IModInfo`, `ModFileScanData`) are byte-identical to 12's, so the same KotlinLangForge code runs on 26.3 and 26.4. |
| Sodium | `0.9.4` for 26.4 (Modrinth `mc26.4-0.9.4-fabric` and `-neoforge`, its API `0.9.4+mc26.4` on CaffeineMC's Maven). The targets compile against it and run it in the dev clients (`vers.compatRuntime`). Its API takes `VertexFormat` from `com.mojang.blaze3d.vertex`, and every method of its interfaces that vanilla classes implement carries a `sodium$` prefix: `VertexBufferWriter.sodium$push`, `sodium$of`, `sodium$tryOf`, `ModelQuadView.sodium$getAccurateNormal`, `sodium$getColor` and the rest. `ItemMeshes` looks up the two `ModelQuadView` methods by name. `ModelCuboid` (`SodiumCubes`) and the config classes the self-check calls (`ConfigManager`, `OptionPage`, `VideoSettingsScreen.createScreen`) are unchanged. `BakedModelEncoder.writeQuadVertices` (its item path) writes per vertex the position, one colour per quad (`QuadInstance.getColor()`, times `sodium$getColor(vertex)` where `PlatformRuntimeInformation.usesBakedQuadColorMultiplication()`), the UVs, `QuadInstance.overlayCoords()`, `getLightCoordsWithEmission(vertex, sodium$getLightEmission())` and the transformed `sodium$getAccurateNormal(vertex)`, then one `sodium$push` in `EntityVertex.FORMAT`. Of its mixins, 26.4's adds `GlFallbackAllocatorMixin` (it waits before reusing a rotated OpenGL fallback buffer), `BlocksMixin`, `VoxelShapeAccessor` and debug screen hooks. It `breaks` Iris up to 1.12.0. |
| Other compat mods | No 26.4 build of Iris, EMF, ETF or Vitrail on Modrinth. The targets compile against their 26.3 builds and leave them off the dev runtime classpath (`vers.compatRuntime=sodium`). Mobium's compat mixins apply only with the mod loaded. Two calls name the old `VertexFormat` package in Iris's signatures and are compiled out on 26.4: `IrisCompat.entityFormat` and the empty Sodium push in `PartTransform.reserve`, which runs only with Iris. |
| Build | Loom before 1.19.7 cannot set up 26.4: `LibraryContext.supportsJava19OrLater` reads the LWJGL version as numbers, and 26.4's libraries are Mojang's own builds (`org.lwjgl:lwjgl:3.4.3-mojang`, likewise lz4-java and JNA). Loom 1.19.7 drops the suffix first (`FabricMC/fabric-loom` #1683, on its `dev/1.19` branch only) and needs Gradle 9.8 or newer, so `gradle/libs.versions.toml` names Loom 1.19.7 and the wrapper is Gradle 9.9.3. ModDevGradle sets up NeoForge 26.4 as it is. |
| Moved and removed | `VertexFormat` and `VertexFormatElement` moved from `com.mojang.renderpearl.api.vertex` to `com.mojang.blaze3d.vertex`, otherwise identical (a Stonecutter string replacement in `build.gradle.kts`). `MeshData.DrawState` has no format: the static cache's capture keeps the format each builder was made with. `GlBuffer` is package-private, its `handle()` public: vertex offload reads OpenGL buffers through `GlBufferHandle` (`GlBufferMixin`, by class name). `Mth.clamp` is gone. `BufferBuilder.normalIntValue` uses `Math.clamp`, which returns the same float for every input, NaN and -0.0 included, so vertex offload's normals use it on both versions. `FormattedText.visit` stops after 65,536 steps with a terminator. `visitUnbounded` is 26.3's `visit`. `MinecraftServer.createCommandSourceStack()` is `@Nullable`: null when `findRespawnDimension()` finds no level (`createCommandSourceStack(ServerLevel)` takes one), so the benchmark's and self-check's server commands skip a null source (`SceneBuilder.silentSource`). |
| Signs | `DyeColor` has no colours. `AbstractSignRenderer` picks the text colour from `BRIGHT_TEXT_COLORS` (glowing) or `DARK_TEXT_COLORS` (`ColorCollection`s by dye). Glowing black text always has the outline `-988212`, other glowing text has one while `drawOutline` (camera within 16 blocks or scoping), as in 26.3, where black was the only dye with text colour 0. |
| F3 entries | `DebugScreenEntries.register` is gone: entries live in the client registry `ClientRegistries.DEBUG_SCREEN_ENTRY` (`BuiltInClientRegistries`, filled and frozen by `ClientBootstrap.bootstrap` → `BuiltinRegistryBuilder.bootStrap`). Fabric API's `BuiltInClientRegistriesMixin` (`fabric-registry-sync-v0`) delays that freeze, so on Fabric Mobium registers its two entries with `Registry.register` from its client initialiser. NeoForge posts a `RegisterEvent` for every client registry (`ClientRegistryManager.postRegisterEvents` unfreezes `BuiltInClientRegistries` around them), and Mobium registers its entries in the one for `ClientRegistries.DEBUG_SCREEN_ENTRY`. `DebugScreenEntryList` takes `ResourceKey<DebugScreenEntry>`. `DebugScreenDisplayer` lost `addLine` and groups lines by `DebugGroup` objects (`DebugGroup.Builder`: titled or titleless, accent colour, preferred column) instead of ids, and gained facts and custom renderers. Each Mobium entry keeps one titleless group. |
| Commands | The client completes commands in a `CommandDispatcher<SuggestionContext>` (`SuggestionBox`, source `ClientSuggestionContext`). Its custom suggestions are vanilla's `CustomSuggestion` types behind `CustomSuggestion.BrigadierWrapper` (`toBrigadier()`), whose `getSuggestions` throws for a source that is not a `SuggestionContext`. NeoForge's `ClientCommandHandler.mergeServerCommands` copies every client command into that tree on login and unwraps each argument's provider with `CustomSuggestion.unwrapOrThrow`, so a client command whose `suggests` is any other provider (a lambda) throws there and the player is disconnected ("Network Protocol Error"). Fabric API's `FabricClientCommandSource` extends `SuggestionContext` (mixed into `ClientSuggestionContext`) and takes any provider. Mobium's fixed word lists use `SuggestLiteralString`, which suggests the values that match the typed text. |
| Screens | `Screen.extractRenderState` and `extractBackground` take only the `GuiGraphicsExtractor`. `KeyEvent(key, scancode, modifiers, repeat)` has a `repeat` flag that 26.3's three-argument record lacks. |
| Hooks | Unchanged target classes: `BlockEntityRenderDispatcher`, `BlockModelRenderState`, `ModelPart` and its `Cube`, `EntityRenderState`, `ItemFeatureRenderer` and its `Submit`, `ItemStackRenderState` and its layers, `ModelFeatureRenderer` and its `Submit`, `PoseStack.Pose`, `RenderTypeFeatureRenderer`. `StagedVertexBuffer` and its `Draw` differ only in `VertexFormat`'s import, `BufferBuilder` in the `MeshData` format and `Math.clamp`. In changed classes the hooked methods are unchanged (`EntityRenderDispatcher.extractEntity` and `submit`, which gained a public `extractShadow(state, level)` beside them, `ClientChunkCache.onLightUpdate`, `LevelExtractor.setLevel`, `allChanged`, `extract`, `extractVisibleBlockEntities`, `LevelRenderer.submitEntities`, `submitBlockEntities`, `Minecraft.tick`, `PreparedFrame.executePhase`, `BlockEntity.setRemoved`, `Options.isApplyingGraphicsPreset`) or changed around the call Mobium hooks: `LevelRenderer.render` (sky and cloud targets, one fog buffer, the `prepareFrame` call as before), `executeSolid` (takes `(ChunkSectionsToRender, ChunkSectionsToRender.ImprovedFogTextures, PreparedFrame, RenderPass, boolean hasWaterMask)`, 26.3 `(ChunkSectionsToRender, PreparedFrame, RenderPass)`. Both make one `PreparedFrame.executeSolid(RenderPass)` call, after the opaque chunk layers, and the static cache's `@Inject` there takes only the render pass, with `@Local(argsOnly = true)`, so one handler fits both), `Minecraft.runTick`, `renderFrame` (`CommandEncoder.submit` as before), `close` (also closes the signaling service the constructor makes, authlib's `MinecraftServicesSignalingService`, which is null with `--offlineDeveloperMode`, and calls `shutdownRenderer` as before), `LevelExtractor.extractVisibleEntities` (`Math.clamp`). The Vulkan hooks are as in §20. |
| Improved fog | An option of its own, `improvedFog` (`options.txt`, default on, off in the Fast preset and on in Fancy and Fabulous). In 26.3 improved fog comes with improved transparency. With it the sky is drawn into its own `sky` target and blitted after the solid phase, and terrain pipelines sample it (`BindGroupLayouts.SKY_SAMPLER`, define `IMPROVED_FOG`). Clouds join the fog only with improved transparency as well (`CLOUDS_SAMPLER`, `CLOUDS_IN_FOG`). Entity, item and block-entity pipelines take no fog texture, and the static cache draws inside `executeSolid`, before the sky blit, where vanilla's solid features are drawn. |
| Water mask | `LevelRenderer` runs `executeWaterMask` only when `PreparedFrame.hasAnyWaterMask()`, and terrain pipelines check the mask (`CHECK_WATER_MASK`) only then. None of the objects the static cache takes (block entities, item frames, armor stands, displays) submits a water mask. |
| Graphics API | `PreferredGraphicsApi.DEFAULT` tries Vulkan or OpenGL first at random at every start (§20): runs that must know their API name it (`-Pmobium.graphicsBackend`). Lavapipe needs `-Pmobium.vulkanCpuDevice` (`renderpearl.vulkan.allowcpudevice`). Not by default, since `VulkanBackend` takes the first suitable device and replaces it only by a discrete GPU, so a lavapipe listed before an integrated GPU would win. |
| Releases | `releaseMod` publishes both targets like the others, under `26.4` (`vers.supportedMcVersions`) on Modrinth and CurseForge. For a target built against a snapshot, pre-release or release candidate, CurseForge has one game version for that version's snapshots, pre-releases and release candidates together (Polymer's `26.3-rc-1` and `26.1-rc-2` builds are filed under `26.3-snapshot` and `26.1-snapshot`), so `build.gradle.kts` renames `-snapshot-<n>`, `-pre-<n>` and `-rc-<n>` to `-snapshot` there. The publish plugin looks the name up, ignoring case, and fails the upload when it finds none. Which game versions CurseForge has is not public without an API token: Fabric API's 26.4 builds, `0.169.2+26.4` included, are filed under `26.4-snapshot`, and no other mod's file shows `26.4` yet. |
| Log noise | On Vulkan the validation layer reports `VUID-vkDestroyDevice-device-05137` at shutdown for objects the game never destroys: textures (401 map textures in `map_wall`, on NeoForge the mod list's icons `neoforge:mod/icon/…`) and the buffers `ScreenSize UBO` and `shared_error`. Dev runs log "Signaling authentication rejected; reconnect disabled for this service" once at startup from authlib's `MinecraftServicesSignalingService` (the dev account is not signed in, and with `--offlineDeveloperMode` the game makes no signaling service). Neither is Mobium's. |

## 29. Which monitor a fullscreen window is on (SDL 3.4, Wayland)

Read: vanilla's `Window` and `MonitorManager` (Vineflower 1.12), SDL's `release-3.4.x` (`SDL_video.c`,
`wayland/SDL_waylandwindow.c`, `wayland/SDL_waylandvideo.c`). A Wayland protocol trace (`WAYLAND_DEBUG=client`) of the
dev client. Used by `bench/BenchAutorun.kt`.

| Topic | Finding |
| --- | --- |
| What SDL reports | For a window with `SDL_WINDOW_FULLSCREEN`, `SDL_GetDisplayForWindow` returns the display of the fullscreen mode last given (`current_fullscreen_mode.displayID`) and `SDL_GetWindowPosition` that display's origin, whether or not the compositor moved the window there. Vanilla's `MonitorManager.findBestMonitor` is `getMonitor(SDL_GetDisplayForWindow(handle))`, so `Window.findBestMonitor()`, `getActiveVideoMode()` and the "Exclusive target … on monitor …" log line name the requested monitor, not the one shown. |
| Where it really is | On Wayland SDL learns the output from `wl_surface.enter`/`leave`: `Wayland_move_window` sends `SDL_EVENT_WINDOW_MOVED` with that output's logical origin (`display->x/y`, the same as `SDL_GetDisplayBounds`) and `SDL_EVENT_WINDOW_DISPLAY_CHANGED` when it changes. A fullscreen window on two outputs waits for the `leave`. Vanilla's `Window.onMove` stores the move event's coordinates, so `Window.getX()/getY()` is the origin of the monitor the compositor shows the window on. |
| Moving | `SDL_SetWindowFullscreenMode` with another display's mode, then `SDL_SetWindowFullscreen(true)`, ends in `Wayland_SetWindowFullscreen`, which sends `xdg_toplevel.set_fullscreen(output)` when that output is not the last entered one, and returns at once (`SDL_FULLSCREEN_PENDING`). Both calls report success before the compositor answers. |
| Observed | Laptop (built-in panel 1728×1080 at (0,335)) with an external AOC 1920×1080, GNOME, Mesa 26.2.7, game started by Prism (Flatpak). On OpenGL the window moves to the AOC at the first try. On Vulkan it stayed on the built-in panel through ten tries, 3 s apart. With the built-in panel turned off the game opens on the AOC and needs no move. |

## 30. ImmediatelyFast 1.17.1 and Enhanced Block Entities Reloaded 0.13.3 (26.3)

Read: ImmediatelyFast's source at the tag `v1.17.1` (its `26.3` branch has since added only a GUI feature), Enhanced
Block Entities Reloaded's at the tag `0.13.3`, and vanilla's `RenderTypeFeatureRenderer`, `TextFeatureRenderer`,
`GlyphRenderTypes`, `RenderTypes` (its bytecode too, for the lambda names), `BeaconRenderer`, `GlCommandEncoder` and
the feature render phases (Vineflower 1.12).

| Topic | Finding |
| --- | --- |
| EBE | Mod id `enhancedblockentities` (`mod.id` in its `gradle.properties`, the original mod's id), builds for Fabric, NeoForge and Forge. It draws chests, signs, bells, shulker boxes and decorated pots as baked block models in the terrain mesh, one config switch per type, all on by default (beds have no block entity in 26.3, §15). `BlockEntityRenderDispatcherMixin` cancels `tryExtractRenderState` at its head with no state while such a block entity stands still (`EnhancedBlockEntityRegistry.Entry.condition`), and cancels `BlockEntityRenderDispatcher.submit` for its types to draw them with its own renderer while they animate. |
| ImmediatelyFast | Mod id `immediatelyfast`, builds for Fabric and NeoForge. Each feature is a switch in `config/immediatelyfast.json`, read once at startup: `ImmediatelyFastMixinPlugin` leaves out the mixins of a switched-off feature. On by default: `enhanced_batching`, `skip_text_translucency_sorting`, `fast_text_lookup`, `map_atlas_generation`, `font_atlas_resizing`, `batch_animated_item_updates` (GUI), `avoid_redundant_framebuffer_switching` (switched off by itself on Intel UHD and Xe Graphics on OpenGL) and `fix_slow_buffer_upload_on_apple_gpu` (active only on Apple GPUs on OpenGL without `GL_ARB_direct_state_access` and `GL_ARB_buffer_storage`). Off by default: `experimental_sign_text_buffering`, which it also switches off itself while Iris is installed. Iris is the only mod it looks for. |
| Enhanced batching | `enhanced_batching.MixinRenderTypeFeatureRenderer_Group` makes every `RenderTypeFeatureRenderer.Group` reorderable (`canReorder` true, where vanilla passes `!strictlyOrdered`). Groups of the solid phases may reorder in vanilla already (`SimpleFeatureRenderPhase.sortFeatureInto`). Groups of the translucent phases, whose submits arrive in distance order (`TranslucentFeatureRenderPhase.sortInto`), may not. With it `getOrAddDraw` also hands a translucent submit the first draw of its render type when that type consolidates. With Iris installed, banner pattern render types (`Sheets.BANNER_SHEET`, also inside Iris's `OuterWrappedRenderType`) never take an earlier draw, in any phase (`enhanced_batching.compat.iris`). `MixinScissorState` gives `ScissorState` an `equals` and a `hashCode`. |
| Text sorting | `skip_text_translucency_sorting.MixinRenderTypes` redirects the `sortOnUpload` call in `lambda$static$22`, `lambda$static$23` and `lambda$static$25`, which its comments name as the polygon-offset and grayscale see-through text types. In 26.3 those lambdas build `end_crystal_beam`, `beacon_beam` and `entity_shadow`: the text types are `lambda$static$28` to `lambda$static$33`, in Mojang's jar and in Loom's alike. Only `beacon_beam`'s lambda calls `sortOnUpload`, and that one match meets the mixin config's `defaultRequire` of 1. Text therefore stays sorted as in vanilla (§15), and both beacon beam render types lose their sorting instead. |
| Text lookup | `fast_text_lookup` keeps the builder of the last render type in `TextFeatureRenderer.GlyphRenderer` and calls `getVertexBuilder` only when the render type changes. `TextFeatureRenderer.buildGroup` makes a new `GlyphRenderer` per call, so a kept builder never outlives one group. |
| Sign text buffering | With `experimental_sign_text_buffering` on (and Iris absent), `MixinAbstractSignRenderer` cancels `AbstractSignRenderer.submitSignText` and submits one custom geometry quad on its atlas instead (`submitCustomGeometry` with `RenderTypes.text` of the atlas). A text without a slot is drawn into the atlas first, inside that submit, through `FeatureRenderDispatcher.prepareFrame` and `renderAllFeatures`. A slot is freed 5 seconds after the last `submitSignText` that used it (`SignTextCache.slotCache`, `expireAfterAccess`). Obfuscated text is never buffered. |
| Maps | `map_atlas_generation` draws maps from shared atlas textures: `MapRenderer.extractRenderState` puts the atlas into `MapRenderState.texture`, and `render` writes the map's UVs in it. A map keeps its place in the atlas until `MapTextureManager.resetData`, and its updates are copied into the atlas (`MapInstance.updateTextureIfNeeded`). |
| Font atlas | `font_atlas_resizing` replaces the 256 in every `FontTexture` method with `font_atlas_size` (1024 by default), so glyph pages are larger. |
| OpenGL state | `avoid_redundant_framebuffer_switching` skips the `glBindFramebuffer(GL_FRAMEBUFFER, 0)` at the start of `GlCommandEncoder.submitRenderPass` (and binds 0 before presenting), so a pass's framebuffer stays bound until the next pass binds its own. `fix_slow_buffer_upload_on_apple_gpu` turns a `writeToBuffer` that covers a whole buffer into `glBufferData`. Neither touches the Vulkan backend. |
| Beacon beams | `BeaconRenderer` submits its beam as custom geometry with `RenderTypes.beaconBeam(texture, false)` and `(texture, true)`. |

**What this means for Mobium:**

- EBE and the static cache take over the same block entities in the same two methods: the cache skips unchanged
  objects in `tryExtractRenderState` and captures new ones through `submit`, where EBE draws its own renderer or
  nothing. Hence the static cache stays off while EBE is installed (`OverlappingMod`). Vertex offload hooks neither
  method (it replaces `ModelPart.compile` and items' quads, §16, §25) and keeps running.
- No ImmediatelyFast injection is in a method Mobium hooks (§10). The classes both touch (`Minecraft`,
  `DebugScreenEntries`, `AbstractSignRenderer`) are hooked in other methods, or Mobium only calls into them. Mobium
  detects nothing for it. Per feature:
  - Enhanced batching: the static cache captures only the solid phase, through `buildGroup` with `getVertexBuilder`
    redirected (§13), where no `Group` exists. Vertex offload works on the builder a group hands out (§16), and
    solid-phase groups merge draws in vanilla already.
  - Text sorting: misses text in 26.3 (above). Beacon beams are custom geometry, which neither module takes.
  - Text lookup: the capture's `buildGroup` makes its own `GlyphRenderer`, so its glyphs go into the capture buffer.
  - Sign text buffering: the buffered quad is custom geometry, which the capture rejects (`Capture.Collector`). Each
    sign fails its capture once and stays vanilla until its inputs change, and its slot stays alive because vanilla
    submits it every frame. The capture runs after vanilla's own submit of the same frame, so the slot exists and no
    atlas draw runs inside it.
  - Maps: item frames holding a map are not cached (`ItemFrameRenderState.mapId`, `cache/EntityPolicy.kt`), and a map
    is custom geometry, which vertex offload does not take.
  - Font atlas: the cache captures glyphs with the UVs vanilla writes, whatever the page size.
  - OpenGL state: vertex offload's vertex-stage pass draws its points with `GL_RASTERIZER_DISCARD` and binds no
    framebuffer (`offload/ExpandPass.kt`), so the framebuffer left bound does not matter. The static cache's buffer
    writes keep their bytes under `glBufferData`.

## 31. EMF 3.3.16's Sodium vertex writer (26.3)

Read: `javap -c -p` on EMF `3.3.16-fabric-26.3` and `3.3.16-neoforge-26.3` (`EMFSodiumVertexWriter`, its `Bridge`,
`EMFModelPartCustom$EMFCube`, `EMFModelPart` are the same bytecode on both loaders) and on Sodium `mc26.3-0.9.2-fabric`
(`VertexBufferWriter`, `BufferBuilderMixin`, `SpriteCoordinateExpanderMixin`). Sodium `0.9.3-beta.1` for NeoForge has
the same `VertexBufferWriter`.

| Topic | Finding |
| --- | --- |
| When it writes | `EMFCube.compile` first calls `EMFSodiumVertexWriter.write(polygons, pose, consumer, light, overlay, color)` and returns if that returned true. Otherwise the vertex by vertex loop of 3.3.12 runs (§16). `write` returns false unless all of these hold: `disabled` is false, `isEnabled()`, `Bridge.AVAILABLE`, and Sodium's `VertexBufferWriter.tryOf(consumer)` is not null. A cube without vertices returns true and writes nothing. |
| `disabled` | A private static field, set for the session when the writer throws, except an `IllegalStateException` whose message contains `uilding`, which it rethrows. |
| `isEnabled()` | False while `EMF.isLoadingPhase`. Else the JVM property `emf.sodiumVertexWriter` when it is set and not blank (anything but `false`, case ignored, turns it on), read once when the class loads. Else `EMFConfig.sodiumFastVertexWriting` (default true, the setting "Sodium fast vertex writing"), read at every call. |
| `Bridge.AVAILABLE` | Set once when `Bridge` loads: Sodium's `VertexBufferWriter` has `sodium$tryOf` and `sodium$push` or `tryOf` and `push`, and `EntityVertex.FORMAT` exists with `STRIDE` 36. Logs `Custom model support for Sodium vertex writing enabled`. |
| Consumers | `tryOf` is not null for a `BufferBuilder` (`canUseIntrinsics` keeps the default true) and for a `SpriteCoordinateExpander` whose delegate passes `tryOf` (decided in its constructor). The new accessor mixins `SpriteCoordinateExpanderAccessor` and `VertexMultiConsumerDoubleAccessor` target ETF's `CancelTarget` and change nothing. |
| What it writes | `fill` per polygon: `pose.transformNormal(polygon.normal(), v)`, each component packed as `(int)(max(-1, min(1, c)) · 127) & 255`, the same bytes as `BufferBuilder.normalIntValue` for every float. Per vertex `x/16, y/16, z/16` and the position from the matrix entries **`((m00·x + m10·y) + m20·z) + m30`**, left to right and without shortcuts for identity or translation matrices, where JOML's `transformPosition` adds `m00·x + (m10·y + (m20·z + m30))`. Then the colour ARGB to ABGR (as `ARGB.toABGR`), the raw `u, v`, overlay, light and the packed normal: 36 bytes in `EntityVertex.FORMAT`, the entity format's layout. One `push` per cube of all its vertices, polygons and vertices in the order of the vertex by vertex loop. |
| Where the push lands | A builder in the entity format copies the bytes (§16, *Sodium push*). Iris's format takes them through `ModelToEntityVertexSerializer`, so the normal stays and mid UV and tangent are those of pushed vertices (§16, *Iris on vertices*). Through a sprite, `SpriteCoordinateExpanderMixin` rewrites the UVs with `UvMapping.getU/getV`, as vanilla's `setUv` does. Apart from Iris's data, only the positions can differ from the vertex by vertex loop, in their last bits. |

**What this means for Mobium:**

- `EmfCompat.sodiumWriter` decides per part with `EMFCube`s, from `write`'s own state: `disabled` and `isEnabled()`
  through `MethodHandles.privateLookupIn`, `Bridge.AVAILABLE` once, then Sodium's `tryOf` on the consumer. The part then
  gets `FLAG_EMF_WRITER`, and `expand.comp` writes those cubes' positions in EMF's order and treats them as pushed for
  Iris. Before 3.3.16 (no writer class) or with the writer off, the cubes keep the vertex by vertex order. When the
  handles cannot be made, EMF's cubes stay on the CPU.
- The validation compiles into a `BufferBuilder` or a sprite over one, for which `tryOf` answers as for the staged
  builder, so the CPU's reference takes the path the staged builder would have.

## 32. Sodium 0.9.4 for 26.3

Read: `javap -p` on Sodium `mc26.3-0.9.4-fabric` and `mc26.3-0.9.4-neoforge` (its nested `-mod` jar) from Modrinth,
against every Sodium member Mobium's 26.3 classes reference.

| Topic | Finding |
| --- | --- |
| Names | As on 26.4 (§28), every method of Sodium's interfaces that vanilla classes implement carries a `sodium$` prefix: `VertexBufferWriter.sodium$tryOf`, `sodium$of`, `sodium$push`, `ModelQuadView.sodium$getAccurateNormal`, `sodium$getColor` and the rest. `0.9.2` (Fabric) and `0.9.3-beta.1` (NeoForge) have them without. A call compiled against one name throws `NoSuchMethodError` on the other. |
| Iris | Iris `1.12.3+26.3` needs Sodium 0.9.4 (Sodium `breaks` Iris up to 1.12.0). Its `ShadowRenderer.renderShadows` calls a new private `renderShadowPass`, which now holds the shadow pass's `FeatureRenderDispatcher.prepareFrame` call. |
| Unchanged | `ModelCuboid`'s fields and `shouldDrawFace` (`SodiumCubes`), `SpriteUtil.markSpriteActive` and the config builder API. `push` takes `com.mojang.renderpearl.api.vertex.VertexFormat` on 26.3, as in 0.9.2. |

**What this means for Mobium:** `SodiumCompat` looks up `tryOf`, `push` and the two `ModelQuadView` methods once,
`sodium$` name first, so one jar runs with either Sodium. Without `push` Iris's vertices stay on the CPU, without the
quad methods Sodium's item path does, and without `tryOf` EMF's cubes never take `FLAG_EMF_WRITER` (EMF's own writer is
then off too, its `Bridge.AVAILABLE` needs one of the names).

## 33. What sets the load on vertex offload (26.3)

Read: `GuiItemAtlas`, `GuiRenderer`, `StagedVertexBuffer`, `VulkanCommandEncoder` and `VulkanCommandPool` (Vineflower
1.12), Iris 1.11.7's `ShaderStorageBuffer`, `ShaderStorageBufferHolder` and `IrisRenderingPipeline`, and Complementary
Reimagined r5.9.3's `shaders.properties`.

| Topic | Finding |
| --- | --- |
| Item icons | `GuiItemAtlas.drawToSlot` calls `FeatureRenderDispatcher.prepareFrame` for every icon that is new to the atlas (or animated), so each is a staged upload and an expand pass of its own. The creative inventory's first page has 57 at once. Recipe viewers with an item list beside the inventory have hundreds. The atlas is thrown away when the GUI scale changes. |
| Vulkan sets and command buffers | One descriptor set and one transient command buffer per pass. Vanilla's `VulkanCommandPool` allocates command buffers in blocks of 32 as needed. A descriptor pool has the size it was created with, then `vkAllocateDescriptorSets` returns `VK_ERROR_OUT_OF_POOL_MEMORY` (-1000069000). |
| Frames in flight | `VulkanCommandEncoder.submit` waits for the submission two before the new one, so three frames later nothing recorded in a frame is still running, whichever pass of it a fence came from. |
| Vertex buffer size | `StagedVertexBuffer`'s pool hands out buffers up to four times as large as asked (`MAX_REUSE_SIZE_FACTOR`), so the whole buffer can be past `maxStorageBufferRange` (at least 128 MiB) while the frame's vertices are not. |
| Shader packs' storage buffers | Iris binds a pack's `bufferObject.<n>` to storage buffer binding `n` with `glBindBufferBase` when it creates the pipeline and when the window size changes, not every frame. Whoever changes a binding takes it from the pack until then. Complementary has `bufferObject.0` and `bufferObject.3` with world space reflections on. |

**What this means for Mobium:** how many passes, parts, draws, models and render types a frame has is up to other mods.
Everything reserved for them starts at `Reserve.start` and grows (`Reserve.grown`), and what cannot grow for ever
(the mesh pool) hands over to vanilla and starts over. The OpenGL pass puts back the storage buffers it found.
