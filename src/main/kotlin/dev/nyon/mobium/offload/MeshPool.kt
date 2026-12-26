package dev.nyon.mobium.offload

import dev.nyon.mobium.core.Reserve
import net.minecraft.client.model.geom.ModelPart
import org.lwjgl.system.MemoryUtil

/**
 * Vertex offload's cube meshes: the first time a cube is drawn, its faces are written once in the cube's local space,
 * one quad of [QUAD_WORDS] words each, in the layout of the path that would have drawn it (`expand.comp`):
 * - vanilla and EMF cubes as `Cube.compile` writes them: four vertices `x/16, y/16, z/16, u, v` from the polygons, in
 *   polygon order, then the face's `Direction` ordinal.
 * - vanilla cubes with Sodium as Sodium's `EntityRenderer.renderCuboid` writes them from its `ModelCuboid`
 *   ([SodiumCubes]): the corner origin and sizes, four vertices `corner, u, v`, in Sodium's face order, then the
 *   `Direction` ordinal with [SODIUM_LAYOUT] set.
 * - items' baked quads ([ItemMeshes]): four vertices `x, y, z, u, v` as `BakedQuad` holds them, then the `Direction`
 *   ordinal with the tint index, the light emission and whether NeoForge uses the quad's baked normal
 *   ([ITEM_TINT_SHIFT], [ITEM_EMISSION_SHIFT], [ITEM_BAKED_NORMAL]), then the quad's packed normal (Sodium's, or
 *   NeoForge's baked one).
 * The last word is 0 for cubes. The cube remembers where (`PartMeshHolder`, so a lookup is a few field reads). New
 * quads collect in [pending] until the expand pass uploads them. EMF's parts are cubes too. Render thread only.
 *
 * A cube that cannot be expanded (a polygon with other than four vertices, a normal that is not one of the six axis
 * directions, no `ModelCuboid`) is remembered as such and stays on the vanilla path. [clear] (resource reload, level
 * change) starts the pool over: every cube is written again when next drawn.
 *
 * Meshes are not dropped one by one, and a mod may build new models all the time. A pool that has reached [MAX_QUADS]
 * therefore takes no more ([hasRoom]): what is new stays on the vanilla path until [endFrame] starts the pool over.
 */
object MeshPool {
    const val QUAD_WORDS = 22

    /** Set in a quad's direction word when the quad has Sodium's layout. */
    const val SODIUM_LAYOUT = 0x100

    /** An item quad's tint index in its direction word ([ITEM_UNTINTED] for none), 4 bits. */
    const val ITEM_TINT_SHIFT = 12
    const val ITEM_UNTINTED = 0xF

    /** An item quad's light emission (0 to 15) in its direction word. */
    const val ITEM_EMISSION_SHIFT = 16

    /** Set in an item quad's direction word when NeoForge draws it with its baked normal (the quad's last word). */
    const val ITEM_BAKED_NORMAL = 0x200
    private const val QUAD_BYTES = QUAD_WORDS * 4
    private const val MAX_CUBOID_QUADS = 6
    private val INITIAL_PENDING_QUADS = Reserve.start(4096)

    /** 64 MB, half of what every Vulkan device can bind as one storage buffer. */
    private val MAX_QUADS = if (Reserve.tiny) 4096 else (64 shl 20) / QUAD_BYTES

    /** A pool that fills up again and again starts over this seldom, since every mesh in use is then written anew. */
    private val FRAMES_BETWEEN_RESETS = if (Reserve.tiny) 1 else 600

    /** Bumped by [clear]. A cube's mesh is valid while its generation matches. Starts at 1 (0 means never seen). */
    @JvmField
    var generation = 1

    /** Quads in the pool, uploaded or not. */
    @JvmField
    var quadCount = 0

    /** The first quad of [pending]: quads below it are on the GPU already. */
    @JvmField
    var uploadedQuads = 0

    private var full = false
    private var framesSinceReset = 0

    /** How often the pool started over because it was full. */
    var resets = 0
        private set

    private var pending = MemoryUtil.nmemAllocChecked(INITIAL_PENDING_QUADS.toLong() * QUAD_BYTES)
    private var pendingCapacity = INITIAL_PENDING_QUADS

    /** Address of the quads not uploaded yet ([quadCount] − [uploadedQuads] of them). */
    val pendingAddress: Long
        get() = pending

    /** Whether [quads] more fit and [otherwise] holds, the caller's own condition for taking more. If not, the caller leaves them to vanilla without remembering that. */
    fun hasRoom(quads: Int, otherwise: Boolean = true): Boolean {
        if (otherwise && quads <= MAX_QUADS - quadCount) return true
        full = true
        return false
    }

    /** Called between frames, when no record points into the pool. */
    fun endFrame() {
        framesSinceReset++
        if (!full || framesSinceReset < FRAMES_BETWEEN_RESETS) return
        resets++
        clear()
    }

    /**
     * The first quad of [cube]'s mesh, writing it on first sight in Sodium's layout if [sodium]. -1 if the cube stays
     * on the vanilla path, for good or while the pool is full. A cube's layout never changes: its class and Sodium's presence decide it.
     */
    fun firstQuad(cube: ModelPart.Cube, sodium: Boolean): Int {
        val holder = cube as PartMeshHolder
        if (holder.`mobium$meshGeneration`() == generation) return holder.`mobium$meshQuad`()
        if (!hasRoom(if (sodium) MAX_CUBOID_QUADS else cube.polygons.size)) return -1
        val quad = if (sodium) writeSodium(cube) else write(cube)
        holder.`mobium$setMesh`(generation, quad, if (quad < 0) 0 else quadCount - quad)
        return quad
    }

    /** The number of quads of [cube]'s mesh. Only valid after [firstQuad] returned a quad. */
    fun quads(cube: ModelPart.Cube): Int = (cube as PartMeshHolder).`mobium$meshQuads`()

    fun uploaded() {
        uploadedQuads = quadCount
    }

    fun clear() {
        generation++
        quadCount = 0
        uploadedQuads = 0
        full = false
        framesSinceReset = 0
        ItemMeshes.clear()
    }

    /** Address for [quads] new quads after the pool's last. [commit] adds them once written. */
    fun appendAddress(quads: Int): Long {
        ensurePending(quadCount - uploadedQuads + quads)
        return pending + (quadCount - uploadedQuads).toLong() * QUAD_BYTES
    }

    /** Adds the [quads] quads written at [appendAddress]. Returns the first one's index. */
    fun commit(quads: Int): Int {
        val first = quadCount
        quadCount += quads
        return first
    }

    private fun write(cube: ModelPart.Cube): Int {
        val polygons = cube.polygons
        for (polygon in polygons) {
            if (polygon.vertices().size != 4 || direction(polygon) < 0) return -1
        }
        val first = quadCount
        ensurePending(first - uploadedQuads + polygons.size)
        var address = pending + (first - uploadedQuads).toLong() * QUAD_BYTES
        for (polygon in polygons) {
            for (vertex in polygon.vertices()) {
                // Vertex.worldX() and EMF's EMFCube.compile both divide by 16 per vertex.
                MemoryUtil.memPutFloat(address, vertex.x() / 16.0f)
                MemoryUtil.memPutFloat(address + 4, vertex.y() / 16.0f)
                MemoryUtil.memPutFloat(address + 8, vertex.z() / 16.0f)
                MemoryUtil.memPutFloat(address + 12, vertex.u())
                MemoryUtil.memPutFloat(address + 16, vertex.v())
                address += 20
            }
            MemoryUtil.memPutInt(address, direction(polygon))
            MemoryUtil.memPutInt(address + 4, 0)
            address += 8
        }
        quadCount = first + polygons.size
        return first
    }

    private fun writeSodium(cube: ModelPart.Cube): Int {
        if (!SodiumCubes.read(cube)) return -1
        val bounds = SodiumCubes.bounds
        var faces = 0
        for (face in 0 until 6) if (SodiumCubes.drawFace[face]) faces++
        val first = quadCount
        ensurePending(first - uploadedQuads + faces)
        var address = pending + (first - uploadedQuads).toLong() * QUAD_BYTES
        for (face in 0 until 6) {
            if (!SodiumCubes.drawFace[face]) continue
            for (i in 0 until 6) MemoryUtil.memPutFloat(address + i * 4L, bounds[i])
            for (v in 0 until 4) {
                // ModelCuboid.textures packs (u, v) as Int2: u's bits low, v's high (little endian).
                val texture = SodiumCubes.textures[face * 4 + v]
                MemoryUtil.memPutInt(address + 24 + v * 12L, SodiumCubes.positions[face * 4 + v])
                MemoryUtil.memPutInt(address + 28 + v * 12L, texture.toInt())
                MemoryUtil.memPutInt(address + 32 + v * 12L, (texture ushr 32).toInt())
            }
            MemoryUtil.memPutInt(address + 72, 0)
            MemoryUtil.memPutInt(address + 76, 0)
            MemoryUtil.memPutInt(address + 80, SodiumCubes.NORMAL_DIRECTIONS[SodiumCubes.normals[face]] or SODIUM_LAYOUT)
            MemoryUtil.memPutInt(address + 84, 0)
            address += QUAD_BYTES
        }
        quadCount = first + faces
        return first
    }

    private fun ensurePending(quads: Int) {
        if (quads <= pendingCapacity) return
        val capacity = Reserve.grown(pendingCapacity, quads)
        pending = MemoryUtil.nmemReallocChecked(pending, capacity.toLong() * QUAD_BYTES)
        pendingCapacity = capacity
    }

    /**
     * The `Direction` ordinal (DOWN, UP, NORTH, SOUTH, WEST, EAST) whose unit vector is exactly the polygon's normal,
     * or -1. Vanilla and EMF polygons take theirs from `Direction.getUnitVec3f()`.
     */
    private fun direction(polygon: ModelPart.Polygon): Int {
        val normal = polygon.normal()
        val x = normal.x()
        val y = normal.y()
        val z = normal.z()
        return when {
            x == 0f && z == 0f && y == -1f -> 0
            x == 0f && z == 0f && y == 1f -> 1
            x == 0f && y == 0f && z == -1f -> 2
            x == 0f && y == 0f && z == 1f -> 3
            y == 0f && z == 0f && x == -1f -> 4
            y == 0f && z == 0f && x == 1f -> 5
            else -> -1
        }
    }
}
