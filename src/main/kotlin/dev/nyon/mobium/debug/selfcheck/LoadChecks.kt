package dev.nyon.mobium.debug.selfcheck

import dev.nyon.mobium.core.Reserve
import dev.nyon.mobium.offload.ExpandPass
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import org.lwjgl.opengl.GL15C
import org.lwjgl.opengl.GL30C
import org.lwjgl.opengl.GL32C
import org.lwjgl.opengl.GL43C

class IconFloodScreen(firstItem: Int) : Screen(Component.empty()) {
    private val stacks: List<ItemStack> = BuiltInRegistries.ITEM.asSequence()
        .drop(firstItem + 1).take(ICONS).map { item: Item -> ItemStack(item) }.toList()

    private fun icons(graphics: GuiGraphicsExtractor) {
        val columns = maxOf(1, width / ICON_SIZE)
        for (i in stacks.indices) graphics.item(stacks[i], i % columns * ICON_SIZE, i / columns * ICON_SIZE)
    }

    //? if >=26.4 {
    /*override fun extractRenderState(graphics: GuiGraphicsExtractor) = icons(graphics)

    override fun extractBackground(graphics: GuiGraphicsExtractor) {}
    *///?} else {
    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) = icons(graphics)

    override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {}
    //?}

    companion object {
        const val ICONS = 400
        val MIN_PASSES = if (Reserve.tiny) 100 else 300
        private const val ICON_SIZE = 16
    }
}

class ForeignStorageBuffers {
    private val buffers = IntArray(BINDINGS)

    fun bind() {
        for (i in 0 until BINDINGS) {
            buffers[i] = GL15C.glGenBuffers()
            GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffers[i])
            GL15C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, BYTES, GL15C.GL_STATIC_DRAW)
        }
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0)
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, buffers[0])
        GL30C.glBindBufferRange(GL43C.GL_SHADER_STORAGE_BUFFER, 1, buffers[1], RANGE_START, RANGE_SIZE)
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, buffers[2])
    }

    fun problem(): String? {
        if (ExpandPass.lastPasses == 0) return "no expand pass ran in the last frame"
        for (i in 0 until BINDINGS) {
            val bound = GL30C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, i)
            if (bound != buffers[i]) return "binding $i holds buffer $bound instead of ${buffers[i]}"
        }
        val start = GL32C.glGetInteger64i(GL43C.GL_SHADER_STORAGE_BUFFER_START, 1)
        val size = GL32C.glGetInteger64i(GL43C.GL_SHADER_STORAGE_BUFFER_SIZE, 1)
        return if (start == RANGE_START && size == RANGE_SIZE) null else "binding 1 holds the range $start + $size"
    }

    fun delete() {
        for (buffer in buffers) GL15C.glDeleteBuffers(buffer)
    }

    private companion object {
        const val BINDINGS = 3
        const val BYTES = 4096L
        const val RANGE_START = 1024L
        const val RANGE_SIZE = 512L
    }
}
