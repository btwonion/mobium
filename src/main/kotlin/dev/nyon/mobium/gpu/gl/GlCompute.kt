package dev.nyon.mobium.gpu.gl

import org.lwjgl.opengl.GL11C
import org.lwjgl.opengl.GL15C
import org.lwjgl.opengl.GL20C
import org.lwjgl.opengl.GL30C
import org.lwjgl.opengl.GL31C
import org.lwjgl.opengl.GL32C
import org.lwjgl.opengl.GL43C

/**
 * Raw OpenGL 4.3 for vertex offload's expand pass, which Renderpearl has no API for (docs/vanilla-notes.md §5, §16):
 * programs (compute, or a lone vertex shader for the point-draw variant), shader storage buffers and their uploads.
 * Renderpearl's GL backend does not cache the bound program, the vertex array or the storage buffer bindings, and binds
 * its pipeline anew in every render pass, so a pass between render passes only has to put back the program, the vertex
 * array and the storage buffers it replaced ([StorageBindings]). Render thread only, with the game's GL context current.
 */
object GlCompute {
    /**
     * Compiles and links a program of one shader of type [stage] (`GL_COMPUTE_SHADER` or `GL_VERTEX_SHADER`). Throws
     * with the driver's log if that fails.
     */
    fun createProgram(name: String, source: String, stage: Int = GL43C.GL_COMPUTE_SHADER): Int {
        val shader = GL20C.glCreateShader(stage)
        GL20C.glShaderSource(shader, source)
        GL20C.glCompileShader(shader)
        if (GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) == GL20C.GL_FALSE) {
            val log = GL20C.glGetShaderInfoLog(shader)
            GL20C.glDeleteShader(shader)
            throw IllegalStateException("$name does not compile: $log")
        }
        val program = GL20C.glCreateProgram()
        GL20C.glAttachShader(program, shader)
        GL20C.glLinkProgram(program)
        GL20C.glDetachShader(program, shader)
        GL20C.glDeleteShader(shader)
        if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) == GL20C.GL_FALSE) {
            val log = GL20C.glGetProgramInfoLog(program)
            GL20C.glDeleteProgram(program)
            throw IllegalStateException("$name does not link: $log")
        }
        return program
    }

    /** A new storage buffer of [bytes] bytes whose contents the CPU replaces ([upload]). */
    fun createBuffer(bytes: Long): Int {
        val buffer = GL15C.glGenBuffers()
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer)
        GL15C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, bytes, GL15C.GL_DYNAMIC_DRAW)
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0)
        return buffer
    }

    /** Gives [buffer] fresh storage of [bytes] bytes (orphaning the old, which the GPU may still read). */
    fun orphan(buffer: Int, bytes: Long) {
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer)
        GL15C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, bytes, GL15C.GL_STREAM_DRAW)
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0)
    }

    fun upload(buffer: Int, offset: Long, bytes: Long, address: Long) {
        if (bytes == 0L) return
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer)
        GL15C.nglBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, offset, bytes, address)
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0)
    }

    fun copy(source: Int, target: Int, bytes: Long) {
        if (bytes == 0L) return
        GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, source)
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, target)
        GL31C.glCopyBufferSubData(GL31C.GL_COPY_READ_BUFFER, GL31C.GL_COPY_WRITE_BUFFER, 0, 0, bytes)
        GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, 0)
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0)
    }

    /**
     * Reads [bytes] bytes of [buffer] at [offset] into [address], waiting for the GPU (vertex offload's comparison
     * only).
     */
    fun read(buffer: Int, offset: Long, bytes: Long, address: Long) {
        GL43C.glMemoryBarrier(GL43C.GL_BUFFER_UPDATE_BARRIER_BIT)
        GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, buffer)
        GL15C.nglGetBufferSubData(GL31C.GL_COPY_READ_BUFFER, offset, bytes, address)
        GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, 0)
    }

    /** Sets [bytes] bytes of [buffer] at [offset] to zero (both multiples of 4). */
    fun clear(buffer: Int, offset: Long, bytes: Long) {
        if (bytes == 0L) return
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer)
        GL43C.nglClearBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, GL30C.GL_R32UI, offset, bytes, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT, 0L)
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0)
    }

    /** The most bytes of a storage buffer a shader may reach through one binding. */
    fun maxStorageRange(): Long = GL32C.glGetInteger64(GL43C.GL_MAX_SHADER_STORAGE_BLOCK_SIZE)

    /**
     * What is bound to the first [count] storage buffer binding points, to put back after a pass that uses them. Iris
     * binds a shader pack's storage buffers once when the pack loads, so a pass that left its own or none there would
     * take them away from the pack for good.
     */
    class StorageBindings(private val count: Int) {
        private val buffers = IntArray(count)
        private val starts = LongArray(count)
        private val sizes = LongArray(count)

        fun save() {
            for (i in 0 until count) {
                buffers[i] = GL30C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, i)
                if (buffers[i] == 0) continue
                starts[i] = GL32C.glGetInteger64i(GL43C.GL_SHADER_STORAGE_BUFFER_START, i)
                sizes[i] = GL32C.glGetInteger64i(GL43C.GL_SHADER_STORAGE_BUFFER_SIZE, i)
            }
        }

        fun restore() {
            for (i in 0 until count) {
                // A buffer bound whole reports size 0.
                if (buffers[i] == 0 || sizes[i] == 0L) {
                    GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, i, buffers[i])
                } else {
                    GL30C.glBindBufferRange(GL43C.GL_SHADER_STORAGE_BUFFER, i, buffers[i], starts[i], sizes[i])
                }
            }
        }
    }

    fun deleteBuffer(buffer: Int) {
        if (buffer != 0) GL15C.glDeleteBuffers(buffer)
    }
}
