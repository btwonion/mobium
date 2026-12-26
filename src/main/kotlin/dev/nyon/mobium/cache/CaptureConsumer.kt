package dev.nyon.mobium.cache

import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.vertex.VertexFormat
import dev.nyon.mobium.core.Reserve
import net.minecraft.client.renderer.rendertype.RenderType
import org.lwjgl.system.MemoryUtil
import java.nio.ByteBuffer

/**
 * Captures what vanilla's feature renderers write for one object. While [active], a mixin on
 * `RenderTypeFeatureRenderer.getVertexBuilder` hands out [vertexBuilder] instead of the frame's shared staged buffer, so
 * vanilla's own `prepareModel` / text glyph writer (with every mod's hooks on them) writes the vertices and Mobium only
 * keeps them, in the vertex format the render type has at that moment. Render thread only.
 */
object CaptureConsumer {
    private val INITIAL_CAPACITY = Reserve.start(16 * 1024)

    @JvmField
    var active = false

    /** One per builder of a capture, in the order they are opened. Mods and player skins make ever new render types. */
    private val storage = ArrayList<ByteBufferBuilder>()
    private val builders = LinkedHashMap<RenderType, BufferBuilder>()

    /** The format each builder writes in. 26.4's `MeshData` no longer names it. */
    private val formats = HashMap<RenderType, VertexFormat>()

    @JvmStatic
    fun vertexBuilder(renderType: RenderType): VertexConsumer = builders.getOrPut(renderType) {
        if (storage.size == builders.size) storage += ByteBufferBuilder(INITIAL_CAPACITY)
        val bytes = storage[builders.size]
        val format = renderType.format()
        formats[renderType] = format
        BufferBuilder(bytes, renderType.primitiveTopology(), format)
    }

    fun begin() {
        check(!active) { "Capture already running" }
        builders.clear()
        formats.clear()
        active = true
    }

    /**
     * Ends the capture and copies every non-empty buffer into its own native memory, in the order the render types
     * were first used.
     */
    fun end(): List<CapturedMesh> {
        active = false
        val meshes = ArrayList<CapturedMesh>(builders.size)
        try {
            for ((renderType, builder) in builders) {
                builder.build()?.use { mesh ->
                    val source = mesh.vertexBuffer()
                    val copy = MemoryUtil.memAlloc(source.remaining())
                    MemoryUtil.memCopy(source, copy)
                    val state = mesh.drawState()
                    meshes += CapturedMesh(
                        renderType, copy, state.vertexCount(), formats.getValue(renderType), state.primitiveTopology()
                    )
                }
            }
        } catch (e: Throwable) {
            meshes.forEach(CapturedMesh::free)
            throw e
        } finally {
            builders.clear()
            formats.clear()
        }
        return meshes
    }

    fun abort() {
        active = false
        for (builder in builders.values) builder.build()?.close()
        builders.clear()
        formats.clear()
    }
}

/**
 * Vertices of one object for one render type, in block-local space (or entity-local for entities), in native memory
 * owned by this object until [free]. [format] is the format the vertices were written in, which Iris extends while a
 * shader pack is on.
 *
 * Only quads whose `Position` is the first attribute (three floats) can be drawn from the cache, because drawing moves
 * them to camera-relative space by adding an offset to those three floats ([SectionBucket]).
 */
class CapturedMesh(
    @JvmField val renderType: RenderType,
    @JvmField val vertices: ByteBuffer,
    @JvmField val vertexCount: Int,
    @JvmField val format: VertexFormat,
    @JvmField val topology: PrimitiveTopology
) {
    @JvmField
    val address: Long = MemoryUtil.memAddress(vertices)

    @JvmField
    val vertexSize: Int = format.vertexSize

    val bytes: Int
        get() = vertices.remaining()

    val drawable: Boolean
        get() {
            if (topology != PrimitiveTopology.QUADS || vertexCount % 4 != 0) return false
            val position = format.getElement(DefaultVertexFormat.POSITION_SEMANTIC_NAME) ?: return false
            return position.offset() == 0 && position.format() == GpuFormat.RGB32_FLOAT
        }

    fun free() = MemoryUtil.memFree(vertices)
}
