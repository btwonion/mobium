package dev.nyon.mobium.core

import com.mojang.blaze3d.vertex.VertexConsumer
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter
import org.lwjgl.system.MemoryStack
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

/**
 * Sodium's interface methods on vanilla classes, looked up by name since 0.9.4 prefixes them with `sodium$` on every
 * Minecraft version and earlier builds do not (docs/vanilla-notes.md §32). Only call these after checking
 * `Compat.isLoaded(CompatMod.SODIUM)`.
 */
object SodiumCompat {
    private val writer = VertexBufferWriter::class.java

    private val tryOf: MethodHandle? = find("tryOf") {
        MethodHandles.publicLookup().findStatic(writer, it, MethodType.methodType(writer, VertexConsumer::class.java))
            .asType(MethodType.methodType(Any::class.java, VertexConsumer::class.java))
    }

    private val push: MethodHandle? = find("push") {
        val format = writer.methods.first { m -> m.name == it }.parameterTypes[3]
        val long = Long::class.javaPrimitiveType
        val int = Int::class.javaPrimitiveType
        MethodHandles.publicLookup()
            .findVirtual(writer, it, MethodType.methodType(Void.TYPE, MemoryStack::class.java, long, int, format))
            .asType(MethodType.methodType(Void.TYPE, Any::class.java, MemoryStack::class.java, long, int, Any::class.java))
    }

    /** False if Sodium has neither name for `VertexBufferWriter.push`: Iris's vertices then stay on the CPU. */
    @JvmField
    val canPush = push != null

    /** False if Sodium has neither name for `VertexBufferWriter.tryOf`: EMF's cubes then take their own path. */
    @JvmField
    val canTryOf = tryOf != null

    /** `VertexBufferWriter.tryOf(consumer) != null`, false if Sodium has neither name. */
    @JvmStatic
    fun isWriter(consumer: VertexConsumer): Boolean {
        val handle = tryOf ?: return false
        return handle.invokeExact(consumer) != null
    }

    /** `VertexBufferWriter.push`. Only after [canPush]. */
    @JvmStatic
    fun push(writer: Any, stack: MemoryStack, src: Long, count: Int, format: Any) {
        push!!.invokeExact(writer, stack, src, count, format)
    }

    /** `ModelQuadView`'s `int name(int)`, typed `(Any, Int) -> Any`, null if Sodium has neither name. */
    fun quadViewMethod(name: String): MethodHandle? = find(name) {
        val view = Class.forName("net.caffeinemc.mods.sodium.client.model.quad.ModelQuadView")
        val int = Int::class.javaPrimitiveType
        MethodHandles.publicLookup().findVirtual(view, it, MethodType.methodType(int, int))
            .asType(MethodType.methodType(Any::class.java, Any::class.java, int))
    }

    private inline fun find(name: String, lookup: (String) -> MethodHandle): MethodHandle? =
        runCatching { lookup("sodium\$$name") }.getOrNull() ?: runCatching { lookup(name) }.getOrNull()
}
