package dev.nyon.mobium.offload

import dev.nyon.mobium.core.Reserve
import net.minecraft.client.renderer.StagedVertexBuffer
import org.lwjgl.system.MemoryUtil

/**
 * One staged vertex buffer's records for the expand pass of this frame (`expand.comp`, which documents the
 * layout): per compiled part, and per run of an item's quads in one draw, one part record of [PART_WORDS] words (pose,
 * normal matrix, colour, overlay, light, flags, draw slot, sprite or tint colours, Iris's ids), per cube or quad run
 * one cube record of [CUBE_WORDS] words (first quad in the dispatch, first quad of its mesh, its part, its first vertex
 * in the draw), and per draw that got records a slot with the byte ranges reserved in it, which the upload leaves out
 * ([ReservedRanges]). Off-heap and reused from frame to frame. Grows by doubling. Render thread only.
 */
class OffloadBatch {
    @JvmField
    var partCount = 0

    @JvmField
    var cubeCount = 0

    @JvmField
    var quadCount = 0

    private var parts = MemoryUtil.nmemAllocChecked(INITIAL_PARTS.toLong() * PART_BYTES)
    private var partCapacity = INITIAL_PARTS
    private var cubes = MemoryUtil.nmemAllocChecked(INITIAL_CUBES.toLong() * CUBE_BYTES)
    private var cubeCapacity = INITIAL_CUBES

    /** The draws by slot. [slots] holds their first vertex once uploaded. */
    @JvmField
    val draws = ArrayList<StagedVertexBuffer.Draw>()

    /** Per slot, the byte ranges of the draw that vertex offload reserved. Kept across frames and reused by slot. */
    private val reserved = ArrayList<ReservedRanges>()
    private var slots = MemoryUtil.nmemAllocChecked(INITIAL_SLOTS.toLong() * 4)
    private var slotCapacity = INITIAL_SLOTS

    val isEmpty: Boolean
        get() = quadCount == 0

    val partsAddress: Long
        get() = parts

    val cubesAddress: Long
        get() = cubes

    val slotsAddress: Long
        get() = slots

    /** The slot of [draw] in this batch, adding it on first use this frame. */
    fun slotOf(draw: StagedVertexBuffer.Draw): Int {
        val partDraw = draw as PartDraw
        val slot = partDraw.`mobium$slot`()
        if (slot >= 0 && slot < draws.size && draws[slot] === draw) return slot
        val added = draws.size
        draws.add(draw)
        partDraw.`mobium$setSlot`(added)
        if (reserved.size == added) reserved.add(ReservedRanges())
        reserved[added].clear()
        return added
    }

    fun reserved(slot: Int): ReservedRanges = reserved[slot]

    /** The slot of [draw] if it has one in this batch this frame, else -1. */
    fun existingSlot(draw: StagedVertexBuffer.Draw): Int {
        val slot = (draw as PartDraw).`mobium$slot`()
        return if (slot >= 0 && slot < draws.size && draws[slot] === draw) slot else -1
    }

    /** Address of a new part record. The caller fills all [PART_WORDS] words. */
    fun addPart(): Long {
        if (partCount == partCapacity) {
            val capacity = Reserve.grown(partCapacity, partCount + 1)
            parts = MemoryUtil.nmemReallocChecked(parts, capacity.toLong() * PART_BYTES)
            partCapacity = capacity
        }
        return parts + (partCount++).toLong() * PART_BYTES
    }

    fun addCube(meshQuad: Int, quads: Int, part: Int, firstVertex: Int) {
        if (cubeCount == cubeCapacity) {
            val capacity = Reserve.grown(cubeCapacity, cubeCount + 1)
            cubes = MemoryUtil.nmemReallocChecked(cubes, capacity.toLong() * CUBE_BYTES)
            cubeCapacity = capacity
        }
        val address = cubes + (cubeCount++).toLong() * CUBE_BYTES
        MemoryUtil.memPutInt(address, quadCount)
        MemoryUtil.memPutInt(address + 4, meshQuad)
        MemoryUtil.memPutInt(address + 8, part)
        MemoryUtil.memPutInt(address + 12, firstVertex)
        quadCount += quads
    }

    /** Bytes of the uploaded vertex buffer up to the end of the last reservation. Set by [resolveSlots]. */
    @JvmField
    var vertexBytes = 0L

    /** Writes each draw's first vertex in the uploaded vertex buffer into [slots]. */
    fun resolveSlots() {
        if (draws.size > slotCapacity) {
            val capacity = Reserve.grown(slotCapacity, draws.size)
            slots = MemoryUtil.nmemReallocChecked(slots, capacity.toLong() * 4)
            slotCapacity = capacity
        }
        vertexBytes = 0L
        for (i in 0 until draws.size) {
            val draw = draws[i] as PartDraw
            val ranges = reserved[i]
            if (ranges.count > 0) vertexBytes = maxOf(vertexBytes, draw.`mobium$vertexOffset`().toLong() + ranges.end(ranges.count - 1))
            MemoryUtil.memPutInt(slots + i * 4L, draw.`mobium$vertexOffset`() / draw.`mobium$format`().vertexSize)
        }
    }

    fun clear() {
        partCount = 0
        cubeCount = 0
        quadCount = 0
        for (i in 0 until draws.size) (draws[i] as PartDraw).`mobium$setSlot`(-1)
        draws.clear()
    }

    companion object {
        const val PART_WORDS = 32
        const val PART_BYTES = PART_WORDS * 4
        const val CUBE_WORDS = 4
        const val CUBE_BYTES = CUBE_WORDS * 4
        private val INITIAL_PARTS = Reserve.start(4096)
        private val INITIAL_CUBES = Reserve.start(8192)
        private val INITIAL_SLOTS = Reserve.start(64)

        // Part record words, as in expand.comp.
        const val P_MATRIX = 0
        const val P_NORMALS = 12
        const val P_COLOR = 21
        const val P_OVERLAY = 22
        const val P_LIGHT = 23
        const val P_FLAGS = 24
        const val P_SLOT = 25
        const val P_SPRITE = 26

        /** Items have no sprite: their records hold the colours of four tint layers there (ABGR). */
        const val P_TINTS = 26
        const val P_IDS = 30

        const val KIND_GENERIC = 0
        const val KIND_TRANSLATION = 1
        const val KIND_IDENTITY = 2
        const val FLAG_SPRITE = 4
        const val FLAG_IRIS = 8
        const val FLAG_IRIS_FACE_NORMAL = 16
        const val FLAG_PACKED_NORMALS = 32
        const val FLAG_TRUSTED_NORMALS = 64

        /** An item submit's quads ([ItemTransform]): per-quad tint and light emission from the mesh. */
        const val FLAG_ITEM = 128

        /** An item written by Sodium's `BakedModelEncoder`: no matrix shortcuts, the quad's packed normal transformed. */
        const val FLAG_ITEM_SODIUM = 256

        /** The part's `EMFCube`s as EMF's Sodium vertex writer writes them (`EmfCompat.sodiumWriter`). */
        const val FLAG_EMF_WRITER = 512
    }
}
