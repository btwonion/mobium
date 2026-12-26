package dev.nyon.mobium.offload

import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.vertex.VertexFormat
import com.mojang.renderpearl.api.buffers.GpuBuffer
import dev.nyon.mobium.gpu.gl.GlBufferHandle
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer
import dev.nyon.mobium.Mobium
import dev.nyon.mobium.core.Compat
import dev.nyon.mobium.core.CompatMod
import dev.nyon.mobium.core.EmfCompat
import dev.nyon.mobium.core.Fallback
import dev.nyon.mobium.core.IrisCompat
import dev.nyon.mobium.core.Module
import dev.nyon.mobium.core.SodiumCompat
import dev.nyon.mobium.debug.ExpandProfile
import dev.nyon.mobium.debug.Sections
import dev.nyon.mobium.gpu.gl.GlCompute
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.renderer.SpriteCoordinateExpander
import net.minecraft.client.renderer.StagedVertexBuffer
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.EntityType
import net.minecraft.util.ARGB
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Vector3f
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Vertex offload: a model part's cubes are not written vertex by vertex on the
 * CPU. [compile] reserves their vertices in the staged buffer instead and writes one part record and one record per
 * cube, and after the staged buffer's upload [ExpandPass] writes the vertices on the GPU, exactly as the CPU path would
 * have (`expand.comp`, docs/vanilla-notes.md §16). Posing, the part walk and EMF's and ETF's hooks run as before.
 * Vanilla's draws draw the vertices.
 *
 * Taken over: parts whose cubes are vanilla cubes (as vanilla or, with Sodium, as Sodium's cube path writes them) or
 * EMF's `EMFCube`s (Fresh Animations), written to a staged draw in the entity format or Iris's extended one, unsorted
 * quads, directly or through an atlas sprite. Everything else returns false and compiles as before. Render thread
 * only.
 */
object PartTransform {
    @JvmField
    var active = false

    /** True while `EntityRenderDispatcher.submit` runs the renderer of an entity type in [excludedTypes]. */
    @JvmField
    var submittingExcluded = false

    /** True while a model submitted by an excluded entity type tessellates: its parts compile as vanilla's. */
    @JvmField
    var excluded = false

    /** Entity types from `offload.excludedEntities` (ids that name no entity type are ignored). */
    private var excludedTypes: Set<EntityType<*>> = emptySet()

    /** Dev validation ([OffloadValidation]): every part taken over is also compiled on the CPU and compared. */
    @JvmField
    var validating = false

    /**
     * Set by [compile] when the part it just took over is compared with the CPU's ([validating], or a [OffloadCheck]
     * sample): the caller then compiles it once more into [validationConsumer] and calls [endValidation].
     */
    @JvmField
    var checkPart = false

    /** Parts and quads taken over in the last frame, for F3. */
    @JvmField
    var lastParts = 0

    @JvmField
    var lastQuads = 0

    private var parts = 0
    private var quads = 0

    /** Items and their quads taken over in the last frame ([ItemTransform]), for F3. */
    @JvmField
    var lastItems = 0

    @JvmField
    var lastItemQuads = 0

    @JvmField
    internal var items = 0

    @JvmField
    internal var itemQuads = 0

    /** A failure after a reservation: this frame's reserved vertices are blanked instead of expanded. */
    private var failedThisFrame = false

    /**
     * With Sodium, vanilla cubes are drawn by Sodium's cube path, so vertex offload reproduces that one
     * ([SodiumCubes]).
     */
    private val sodiumCubes = Compat.isLoaded(CompatMod.SODIUM)
    private val emfCube: Class<*>? = if (Compat.isLoaded(CompatMod.EMF) && EmfCompat.writerReadable) {
        runCatching { Class.forName("traben.entity_model_features.models.parts.EMFModelPartCustom\$EMFCube") }.getOrNull()
    } else {
        null
    }
    private var irisFormat: VertexFormat? = null
    private var irisFormatLooked = false

    private val normal = Vector3f()
    private val normals = IntArray(6)

    /** A valid address for the empty push's source. Nothing is read from it. */
    private val emptyPush = MemoryUtil.nmemAlloc(64)

    /**
     * Reads the excluded entity types and the item switch from the config. Called whenever the module states are
     * resolved.
     */
    fun configure(excludedEntities: List<String>, items: Boolean) {
        val types = HashSet<EntityType<*>>()
        for (id in excludedEntities) {
            val identifier = Identifier.tryParse(id) ?: continue
            BuiltInRegistries.ENTITY_TYPE.getOptional(identifier).ifPresent { types += it }
        }
        excludedTypes = types
        ItemTransform.enabled = items
    }

    /** Whether vertex offload leaves [type]'s models on the CPU path. Per entity per frame, no allocation. */
    @JvmStatic
    fun excludes(type: EntityType<*>?): Boolean = type != null && excludedTypes.isNotEmpty() && type in excludedTypes

    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        if (!active) MeshPool.clear()
    }

    /**
     * Takes over one part's cubes if it can. False means the caller compiles them as vanilla would. Called by the
     * wrappers of `ModelPart.compile` and EMF's `EMFModelPart.compile`.
     */
    @JvmStatic
    fun compile(
        cubes: List<ModelPart.Cube>,
        pose: PoseStack.Pose,
        consumer: VertexConsumer,
        light: Int,
        overlay: Int,
        color: Int
    ): Boolean {
        checkPart = false
        if (Sections.skipModelVertices) return true
        if (!active || excluded) return false
        try {
            return tryCompile(cubes, pose, consumer, light, overlay, color)
        } catch (e: Throwable) {
            failed(e)
            return false
        }
    }

    /**
     * Vertex offload fails: vertices reserved this frame may be left without records, so the upload hook blanks them
     * ([afterUpload]) instead of expanding. The caller writes its own vertices the vanilla way.
     */
    internal fun failed(e: Throwable) {
        failedThisFrame = true
        Fallback.moduleFailed(Module.VERTEX_OFFLOAD, e)
    }

    private fun tryCompile(
        cubes: List<ModelPart.Cube>,
        pose: PoseStack.Pose,
        consumer: VertexConsumer,
        light: Int,
        overlay: Int,
        color: Int
    ): Boolean {
        val builder: BufferBuilder
        var sprite: TextureAtlasSprite? = null
        if (consumer is BufferBuilder) {
            builder = consumer
        } else if (consumer is SpriteCoordinateExpander) {
            val delegate = consumer.delegate()
            val mapping = consumer.mapping()
            if (delegate !is BufferBuilder || mapping.javaClass !== TextureAtlasSprite::class.java) return false
            builder = delegate
            sprite = mapping as TextureAtlasSprite
        } else {
            return false
        }
        val target = builder as PartTarget
        val staged = target.`mobium$staged`() ?: return false
        val draw = target.`mobium$draw`() ?: return false
        if ((draw as PartDraw).`mobium$sorted`()) return false
        if (!target.`mobium$building`() || target.`mobium$topology`() != PrimitiveTopology.QUADS) return false
        val format = target.`mobium$format`()
        val iris = when {
            format === DefaultVertexFormat.ENTITY -> false
            format === irisFormat() -> true
            else -> return false
        }

        var quadTotal = 0
        var anySodiumLayout = false
        var anyEmfCube = false
        for (i in 0 until cubes.size) {
            val cube = cubes[i]
            val type = cube.javaClass
            // EMF's cubes write vanilla-style (or through EMF's writer, FLAG_EMF_WRITER). Vanilla cubes take Sodium's
            // path when Sodium is there.
            val sodiumLayout = if (type === emfCube) false else if (type === ModelPart.Cube::class.java) sodiumCubes else return false
            if (MeshPool.firstQuad(cube, sodiumLayout) < 0) return false
            quadTotal += MeshPool.quads(cube)
            if (sodiumLayout) anySodiumLayout = true
            if (type === emfCube) anyEmfCube = true
        }
        if (quadTotal == 0) return false
        val emfFlag = if (anyEmfCube && EmfCompat.sodiumWriter(consumer)) OffloadBatch.FLAG_EMF_WRITER else 0
        if (target.`mobium$vertexCount`() + quadTotal * 4 > MAX_VERTICES) return false

        // Everything checked: from here on the part is vertex offload's.
        val offset = reserve(builder, quadTotal, iris)
        val vertexSize = format.vertexSize
        var firstVertex = (target.`mobium$drawBytesBefore`() + offset) / vertexSize

        val batch = batchOf(staged)
        val partIndex = batch.partCount
        val slot = batch.slotOf(draw)
        val drawBytes = target.`mobium$drawBytesBefore`() + offset
        batch.reserved(slot).add(drawBytes, drawBytes + quadTotal * 4 * vertexSize)
        val flags = writePart(batch.addPart(), pose, light, overlay, color, sprite, iris, slot, emfFlag)
        for (i in 0 until cubes.size) {
            val cube = cubes[i]
            val cubeQuads = MeshPool.quads(cube)
            batch.addCube((cube as PartMeshHolder).`mobium$meshQuad`(), cubeQuads, partIndex, firstVertex)
            firstVertex += cubeQuads * 4
        }
        parts++
        quads += quadTotal
        if (validating || OffloadCheck.sample(OffloadCheck.path(flags, anySodiumLayout, ExpandPass.lastStage, ExpandPass.lastArithmetic))) {
            OffloadValidation.begin(staged, draw, (target.`mobium$drawBytesBefore`() + offset) / vertexSize, quadTotal * 4, format, sprite)
            checkPart = true
        }
        return true
    }

    /**
     * Reserves [quads] quads' vertices in [builder] (checked to be a staged builder that may take them). Returns the
     * byte offset of the first in the builder.
     */
    internal fun reserve(builder: BufferBuilder, quads: Int, iris: Boolean): Int {
        val offset = (builder as PartTarget).`mobium$reserve`(quads * 4)
        // Iris counts each vertex at the next endLastVertex to extend it, except after a Sodium push. An empty push
        // marks the reserved vertices as pushed (Iris's push TAIL hook), as Sodium's cube path would have. Iris has no
        // build for 26.4, where the target compiles against its 26.3 build.
        //? if <26.4
        if (iris) SodiumCompat.push(builder, MemoryStack.stackGet(), emptyPush, 0, builder.`mobium$format`())
        return offset
    }

    /** Whether [vertices] more fit into [target]'s builder (vanilla's limit for one mesh). */
    internal fun fits(target: PartTarget, vertices: Int): Boolean = target.`mobium$vertexCount`() + vertices <= MAX_VERTICES

    /** Writes the part record at [address], with [extraFlags] (`OffloadBatch.FLAG_ITEM`, …). Returns its flags. */
    internal fun writePart(
        address: Long,
        pose: PoseStack.Pose,
        light: Int,
        overlay: Int,
        color: Int,
        sprite: TextureAtlasSprite?,
        iris: Boolean,
        slot: Int,
        extraFlags: Int
    ): Int {
        val matrix: Matrix4f = pose.pose()
        MemoryUtil.memPutFloat(address, matrix.m00())
        MemoryUtil.memPutFloat(address + 4, matrix.m01())
        MemoryUtil.memPutFloat(address + 8, matrix.m02())
        MemoryUtil.memPutFloat(address + 12, matrix.m10())
        MemoryUtil.memPutFloat(address + 16, matrix.m11())
        MemoryUtil.memPutFloat(address + 20, matrix.m12())
        MemoryUtil.memPutFloat(address + 24, matrix.m20())
        MemoryUtil.memPutFloat(address + 28, matrix.m21())
        MemoryUtil.memPutFloat(address + 32, matrix.m22())
        MemoryUtil.memPutFloat(address + 36, matrix.m30())
        MemoryUtil.memPutFloat(address + 40, matrix.m31())
        MemoryUtil.memPutFloat(address + 44, matrix.m32())

        // Cube.compile's normals (pose.transformNormal per polygon, packed by BufferBuilder) and Sodium's (the same math)
        // come from the normal matrix on the GPU. A matrix the GPU's math is not written for (not finite, or so large
        // that squares overflow) is done here instead. Iris replaces vanilla-style quads' normals with the face normal
        // while it renders the level. Sodium-style quads keep theirs.
        var flags = extraFlags
        val faceNormalOnly = iris && IrisCompat.isRenderingLevel()
        val n = pose.normal()
        if (gpuNormals(n)) {
            MemoryUtil.memPutFloat(address + OffloadBatch.P_NORMALS * 4L, n.m00())
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_NORMALS + 1) * 4L, n.m01())
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_NORMALS + 2) * 4L, n.m02())
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_NORMALS + 3) * 4L, n.m10())
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_NORMALS + 4) * 4L, n.m11())
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_NORMALS + 5) * 4L, n.m12())
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_NORMALS + 6) * 4L, n.m20())
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_NORMALS + 7) * 4L, n.m21())
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_NORMALS + 8) * 4L, n.m22())
            if ((pose as PoseNormals).`mobium$trustedNormals`()) flags = flags or OffloadBatch.FLAG_TRUSTED_NORMALS
        } else {
            // The polygon normals are axis unit vectors, and the transform of -e is -(transform of e) bit for bit
            // up to the sign of zeros (same length, symmetric truncation), so three transforms cover all six.
            packNormal(pose, 1f, 0f, 0f, DIRECTION_EAST, DIRECTION_WEST)
            packNormal(pose, 0f, 1f, 0f, DIRECTION_UP, DIRECTION_DOWN)
            packNormal(pose, 0f, 0f, 1f, DIRECTION_SOUTH, DIRECTION_NORTH)
            for (d in 0 until 6) MemoryUtil.memPutInt(address + (OffloadBatch.P_NORMALS + d) * 4L, normals[d])
            flags = flags or OffloadBatch.FLAG_PACKED_NORMALS
        }

        MemoryUtil.memPutInt(address + OffloadBatch.P_COLOR * 4L, ARGB.toABGR(color))
        MemoryUtil.memPutInt(address + OffloadBatch.P_OVERLAY * 4L, overlay)
        MemoryUtil.memPutInt(address + OffloadBatch.P_LIGHT * 4L, light)

        val properties = matrix.properties()
        flags = flags or when {
            properties and PROPERTY_IDENTITY != 0 -> OffloadBatch.KIND_IDENTITY
            properties and PROPERTY_TRANSLATION != 0 -> OffloadBatch.KIND_TRANSLATION
            else -> OffloadBatch.KIND_GENERIC
        }
        if (sprite != null) {
            flags = flags or OffloadBatch.FLAG_SPRITE
            MemoryUtil.memPutFloat(address + OffloadBatch.P_SPRITE * 4L, sprite.u0)
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_SPRITE + 1) * 4L, sprite.u1 - sprite.u0)
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_SPRITE + 2) * 4L, sprite.v0)
            MemoryUtil.memPutFloat(address + (OffloadBatch.P_SPRITE + 3) * 4L, sprite.v1 - sprite.v0)
        }
        var ids = 0
        var item = 0
        if (iris) {
            flags = flags or OffloadBatch.FLAG_IRIS
            if (faceNormalOnly) flags = flags or OffloadBatch.FLAG_IRIS_FACE_NORMAL
            ids = (IrisCompat.currentEntity() and 0xFFFF) or (IrisCompat.currentBlockEntity() shl 16)
            item = IrisCompat.currentItem() and 0xFFFF
        }
        MemoryUtil.memPutInt(address + OffloadBatch.P_FLAGS * 4L, flags)
        MemoryUtil.memPutInt(address + OffloadBatch.P_SLOT * 4L, slot)
        MemoryUtil.memPutInt(address + OffloadBatch.P_IDS * 4L, ids)
        MemoryUtil.memPutInt(address + (OffloadBatch.P_IDS + 1) * 4L, item)
        return flags
    }

    /** Whether the GPU can do this normal matrix: every entry finite and small enough that no square overflows. */
    internal fun gpuNormals(n: Matrix3f): Boolean =
        abs(n.m00()) < NORMAL_LIMIT && abs(n.m01()) < NORMAL_LIMIT && abs(n.m02()) < NORMAL_LIMIT &&
            abs(n.m10()) < NORMAL_LIMIT && abs(n.m11()) < NORMAL_LIMIT && abs(n.m12()) < NORMAL_LIMIT &&
            abs(n.m20()) < NORMAL_LIMIT && abs(n.m21()) < NORMAL_LIMIT && abs(n.m22()) < NORMAL_LIMIT

    private fun packNormal(pose: PoseStack.Pose, x: Float, y: Float, z: Float, positive: Int, negative: Int) {
        pose.transformNormal(x, y, z, normal)
        normals[positive] = packNormal(normal.x, normal.y, normal.z)
        normals[negative] = packNormal(-normal.x, -normal.y, -normal.z)
    }

    // BufferBuilder.normalIntValue per component. The fourth byte stays 0. Its Mth.clamp (26.3) and Math.clamp (26.4)
    // return the same float for every input, NaN and -0.0 included.
    private fun packNormal(x: Float, y: Float, z: Float): Int =
        normalByte(x) or (normalByte(y) shl 8) or (normalByte(z) shl 16)

    private fun normalByte(c: Float): Int = (Math.clamp(c, -1.0f, 1.0f) * 127.0f).toInt() and 0xFF

    internal fun batchOf(staged: StagedVertexBuffer): OffloadBatch {
        val holder = staged as PartStaged
        holder.`mobium$batch`()?.let { return it }
        val batch = OffloadBatch()
        holder.`mobium$setBatch`(batch)
        return batch
    }

    internal fun irisFormat(): VertexFormat? {
        if (!irisFormatLooked) {
            irisFormatLooked = true
            irisFormat = if (Compat.isLoaded(CompatMod.IRIS) && SodiumCompat.canPush) IrisCompat.entityFormat() else null
        }
        return irisFormat
    }

    /** Called right before [staged]'s `upload()` (dev measurement only, [ExpandProfile]). */
    @JvmStatic
    fun beforeUpload() {
        if (ExpandProfile.enabled) ExpandProfile.uploadStart = System.nanoTime()
    }

    /** Runs the expand pass for what [staged] collected. Called right after its `upload()`. */
    @JvmStatic
    fun afterUpload(staged: StagedVertexBuffer) {
        if (ExpandProfile.enabled) ExpandProfile.lap(ExpandProfile.UPLOAD, ExpandProfile.uploadStart)
        val batch = (staged as PartStaged).`mobium$batch`() ?: return
        if (batch.isEmpty) return
        val vertexBuffer = checkNotNull(staged.`mobium$vertexBuffer`()) { "no vertex buffer after upload()" }
        try {
            batch.resolveSlots()
            if (failedThisFrame) {
                blank(batch, vertexBuffer)
            } else {
                ExpandPass.dispatch(batch, vertexBuffer)
                if (OffloadValidation.pending(staged)) compareWithCpu(staged, vertexBuffer)
            }
        } catch (e: Throwable) {
            Fallback.moduleFailed(Module.VERTEX_OFFLOAD, e)
            runCatching { blank(batch, vertexBuffer) }
        } finally {
            // Parts left uncompared (a blanked frame, an error) must not be compared against next frame's buffer.
            OffloadValidation.discard(staged)
            batch.clear()
        }
    }

    /**
     * Compares the parts of [staged] that were compiled on the CPU as well. In normal play ([OffloadCheck]) a differing
     * part gets the CPU's bytes in this frame and vertex offload switches off. The dev validation ([validating]) only
     * counts differences, for the self-check's and the gametests' reports.
     */
    private fun compareWithCpu(staged: StagedVertexBuffer, vertexBuffer: GpuBuffer) {
        OffloadValidation.check(staged, vertexBuffer, repair = !validating, stage = ExpandPass.stageName(ExpandPass.lastStage, ExpandPass.lastArithmetic))
    }

    /**
     * `StagedVertexBuffer.uploadDrawsToBuffers` copies one builder slice of [draw] into the staging buffer: leaves out
     * the reserved bytes (the expand pass writes them). False if [draw] has none, and the copy runs as before.
     */
    @JvmStatic
    fun copyWithoutReserved(staged: StagedVertexBuffer, target: ByteBuffer, slice: ByteBuffer, draw: StagedVertexBuffer.Draw): Boolean {
        val batch = (staged as PartStaged).`mobium$batch`() ?: return false
        if (batch.isEmpty) return false
        val slot = batch.existingSlot(draw)
        if (slot < 0) return false
        batch.reserved(slot).copyWithout(target, slice, target.position() - (draw as PartDraw).`mobium$vertexOffset`())
        return true
    }

    /** Drops what [staged] collected without an upload (its frame ended early). */
    @JvmStatic
    fun discard(staged: StagedVertexBuffer) {
        val batch = (staged as PartStaged).`mobium$batch`() ?: return
        if (!batch.isEmpty) {
            Mobium.LOGGER.debug("Mobium vertex_offload: records discarded without an upload")
            batch.clear()
        }
        OffloadValidation.discard(staged)
    }

    /**
     * After a failure: zeroes the vertices reserved in [batch], which the upload left out, so that this one frame draws
     * nothing for them (all at the origin, without area) instead of whatever the memory held. The parts that failed
     * were compiled by vanilla as well. From the next frame on the module is off.
     */
    private fun blank(batch: OffloadBatch, vertexBuffer: GpuBuffer) {
        if (vertexBuffer is GlBufferHandle) {
            for (slot in 0 until batch.draws.size) {
                val base = (batch.draws[slot] as PartDraw).`mobium$vertexOffset`().toLong()
                val ranges = batch.reserved(slot)
                for (i in 0 until ranges.count) {
                    GlCompute.clear(vertexBuffer.`mobium$handle`(), base + ranges.start(i), (ranges.end(i) - ranges.start(i)).toLong())
                }
            }
            return
        }
        var count = 0
        for (slot in 0 until batch.draws.size) count += batch.reserved(slot).count
        val starts = LongArray(count)
        val ends = LongArray(count)
        var next = 0
        for (slot in 0 until batch.draws.size) {
            val base = (batch.draws[slot] as PartDraw).`mobium$vertexOffset`().toLong()
            val ranges = batch.reserved(slot)
            for (i in 0 until ranges.count) {
                starts[next] = base + ranges.start(i)
                ends[next] = base + ranges.end(i)
                next++
            }
        }
        VulkanExpand.blank(vertexBuffer as VulkanGpuBuffer, starts, ends, count)
    }

    @JvmStatic
    fun endFrame() {
        failedThisFrame = false
        OffloadCheck.endFrame()
        OffloadValidation.poll()
        VulkanExpand.endFrame()
        ExpandPass.endFrame()
        MeshPool.endFrame()
        lastParts = parts
        lastQuads = quads
        lastItems = items
        lastItemQuads = itemQuads
        parts = 0
        quads = 0
        items = 0
        itemQuads = 0
    }

    /**
     * F3 `mobium:modules`: what vertex offload took over in the last frame, what its meshes hold and how it expands.
     */
    fun debugLine(): String = String.format(
        java.util.Locale.ROOT,
        "Mobium vertex offload: %d parts, %d quads, %d items, %d item quads in %d passes last frame, meshes %d quads, GPU %.1f MB, %s",
        lastParts, lastQuads, lastItems, lastItemQuads, ExpandPass.lastPasses, MeshPool.quadCount, ExpandPass.bytesAllocated / 1048576.0,
        ExpandPass.stageName
    )

    /** A new level, a resource reload or a render distance change: every mesh is written again. */
    @JvmStatic
    fun clearMeshes() {
        MeshPool.clear()
    }

    /** The consumer the validation's CPU compile writes into (a builder in the same format, same sprite). */
    @JvmStatic
    fun validationConsumer(): VertexConsumer = OffloadValidation.consumer()

    @JvmStatic
    fun endValidation() {
        checkPart = false
        try {
            OffloadValidation.end()
        } catch (e: Throwable) {
            Fallback.moduleFailed(Module.VERTEX_OFFLOAD, e)
        }
    }

    /**
     * The CPU compile for a comparison threw: vertex offload fails (the GPU's vertices of the part are drawn this
     * frame).
     */
    @JvmStatic
    fun validationFailed(error: Throwable) = Fallback.moduleFailed(Module.VERTEX_OFFLOAD, error)

    private const val MAX_VERTICES = 16777215

    /** Below this (and so finite) the three squares of a normal matrix column add up without overflow. */
    private const val NORMAL_LIMIT = 1.0e18f
    private const val PROPERTY_IDENTITY = 1 shl 2
    private const val PROPERTY_TRANSLATION = 1 shl 3

    private const val DIRECTION_DOWN = 0
    private const val DIRECTION_UP = 1
    private const val DIRECTION_NORTH = 2
    private const val DIRECTION_SOUTH = 3
    private const val DIRECTION_WEST = 4
    private const val DIRECTION_EAST = 5
}
