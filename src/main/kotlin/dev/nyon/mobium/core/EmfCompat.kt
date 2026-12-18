package dev.nyon.mobium.core

import com.mojang.blaze3d.vertex.VertexConsumer
import dev.nyon.mobium.Mobium
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter
import net.minecraft.client.model.Model
import traben.entity_model_features.EMF
import traben.entity_model_features.models.parts.EMFModelPartRoot
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

/**
 * Calls into Entity Model Features (3.3.12 and 3.3.16). Only call these after checking
 * `Compat.isLoaded(CompatMod.EMF)`.
 */
object EmfCompat {
    private const val WRITER = "traben.entity_model_features.models.parts.EMFSodiumVertexWriter"

    /**
     * True when EMF replaced the model's root with a custom model that animates
     * (`EMFModelPartRoot.containsCustomAnims`, e.g. a resource pack's chest that breathes): a cached picture would
     * freeze it.
     */
    fun isAnimated(model: Model<*>): Boolean = (model.root() as? EMFModelPartRoot)?.containsCustomAnims == true

    /** EMF 3.3.16's `EMFSodiumVertexWriter` (docs/vanilla-notes.md §31), null before. */
    private val writer: Class<*>? =
        runCatching { Class.forName(WRITER, false, EmfCompat::class.java.classLoader) }.getOrNull()

    private val writerDisabled: MethodHandle?
    private val writerEnabled: MethodHandle?
    private val writerAvailable: MethodHandle?

    /**
     * False when EMF has the writer but Mobium cannot read its state: its cubes are then left to EMF, since their bytes
     * depend on it.
     */
    @JvmField
    val writerReadable: Boolean

    init {
        var disabled: MethodHandle? = null
        var enabled: MethodHandle? = null
        var available: MethodHandle? = null
        if (writer != null) {
            try {
                val boolean = Boolean::class.javaPrimitiveType!!
                val lookup = MethodHandles.privateLookupIn(writer, MethodHandles.lookup())
                val bridge = Class.forName("$WRITER\$Bridge", false, writer.classLoader)
                val bridgeLookup = MethodHandles.privateLookupIn(bridge, MethodHandles.lookup())
                available = bridgeLookup.findStaticGetter(bridge, "AVAILABLE", boolean)
                enabled = lookup.findStatic(writer, "isEnabled", MethodType.methodType(boolean))
                disabled = lookup.findStaticGetter(writer, "disabled", boolean)
            } catch (e: Exception) {
                Mobium.LOGGER.warn(
                    "Mobium vertex_offload: EMF's Sodium vertex writer cannot be read, EMF's parts stay on the CPU", e
                )
            }
        }
        writerDisabled = disabled
        writerEnabled = enabled
        writerAvailable = available
        writerReadable = writer == null || disabled != null
    }

    private var availableRead = false
    private var available = false

    /** EMF has the writer, and it is on (`EMFSodiumVertexWriter.write` before Sodium's `tryOf`). */
    fun sodiumWriterOn(): Boolean {
        val disabled = writerDisabled ?: return false
        if (disabled.invokeExact() as Boolean || !(writerEnabled!!.invokeExact() as Boolean)) return false
        if (!availableRead) {
            available = writerAvailable!!.invokeExact() as Boolean
            availableRead = true
        }
        return available
    }

    /**
     * Whether `EMFCube.compile` writes into [consumer] through EMF's writer (pushed through Sodium, positions in its
     * own order) instead of vertex by vertex: `EMFSodiumVertexWriter.write`'s conditions. Per part, allocates nothing.
     */
    @JvmStatic
    fun sodiumWriter(consumer: VertexConsumer): Boolean {
        if (!sodiumWriterOn()) return false
        //? if >=26.4 {
        /*return VertexBufferWriter.`sodium$tryOf`(consumer) != null
        *///?} else {
        return VertexBufferWriter.tryOf(consumer) != null
        //?}
    }

    /**
     * Dev only (self-check): EMF's setting "Sodium fast vertex writing", which the writer follows unless
     * `-Demf.sodiumVertexWriter` is given.
     */
    fun setSodiumWriting(on: Boolean) {
        val config = EMF.config().getConfig()
        config.javaClass.getField("sodiumFastVertexWriting").setBoolean(config, on)
    }
}
