package dev.nyon.mobium.config.screen

import dev.nyon.mobium.config.CacheConfig
import dev.nyon.mobium.config.Config
import dev.nyon.mobium.config.applyConfig
import dev.nyon.mobium.config.config
import dev.nyon.mobium.core.Module
import dev.nyon.mobium.core.ModuleStates
import net.minecraft.client.Minecraft
import net.minecraft.client.OptionInstance
import net.minecraft.client.Options
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.layouts.LinearLayout
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.options.OptionsSubScreen
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import kotlin.reflect.KMutableProperty0

/** Edits a copy of the config: Done and Escape apply it ([applyConfig]), Cancel discards it. */
class MobiumSettingsScreen(parent: Screen) :
    OptionsSubScreen(parent, Minecraft.getInstance().options, Component.translatable("mobium.settings.title")) {
    private val draft: Config = config.deepCopy()

    override fun addOptions() {
        val list = list ?: return
        list.addHeader(Component.translatable("mobium.settings.general"))
        list.addBig(toggle("mobium.settings.enabled", draft::enabled))

        val cache = draft.cache
        list.addHeader(Component.translatable("mobium.module.static_cache"))
        list.addSmall(moduleToggle(Module.STATIC_CACHE, cache::enabled), memoryBudget(cache))
        val types = cache.types
        val switches = types.switches().map { (key, property) -> toggle("mobium.settings.type.$key", property) }
        list.addSmall(*switches.toTypedArray())

        list.addHeader(Component.translatable("mobium.module.vertex_offload"))
        list.addSmall(
            moduleToggle(Module.VERTEX_OFFLOAD, draft.offload::enabled),
            toggle("mobium.settings.offload_items", draft.offload::items)
        )
    }

    override fun addFooter() {
        val footer = layout.addToFooter(LinearLayout.horizontal().spacing(8))
        footer.addChild(Button.builder(CommonComponents.GUI_DONE) { onClose() }.build())
        footer.addChild(Button.builder(CommonComponents.GUI_CANCEL) { minecraft.gui.setScreen(lastScreen) }.build())
    }

    override fun onClose() {
        list?.applyUnsavedChanges()
        if (draft != config) applyConfig(draft)
        minecraft.gui.setScreen(lastScreen)
    }

    private fun toggle(key: String, property: KMutableProperty0<Boolean>): OptionInstance<Boolean> =
        OptionInstance.createBoolean(key, tooltip(key), property.get()) { property.set(it) }

    private fun moduleToggle(module: Module, property: KMutableProperty0<Boolean>): OptionInstance<Boolean> {
        val key = "mobium.settings.module_enabled"
        val text = withModuleState(Component.translatable("$key.tooltip"), module)
        val tooltip = OptionInstance.TooltipSupplier<Boolean> { Tooltip.create(text) }
        return OptionInstance.createBoolean(key, tooltip, property.get()) { property.set(it) }
    }

    private fun memoryBudget(cache: CacheConfig): OptionInstance<Int> {
        val key = "mobium.settings.memory_budget"
        return OptionInstance(
            key,
            tooltip(key),
            { caption, steps -> Options.genericValueLabel(caption, Component.translatable("mobium.settings.megabytes", steps * MB_STEP)) },
            OptionInstance.IntRange(CacheConfig.MIN_MEMORY_BUDGET_MB / MB_STEP, CacheConfig.MAX_MEMORY_BUDGET_MB / MB_STEP),
            cache.memoryBudgetMb.coerceIn(CacheConfig.MIN_MEMORY_BUDGET_MB, CacheConfig.MAX_MEMORY_BUDGET_MB) / MB_STEP
        ) { cache.memoryBudgetMb = it * MB_STEP }
    }

    private fun <T : Any> tooltip(key: String): OptionInstance.TooltipSupplier<T> =
        OptionInstance.cachedConstantTooltip(Component.translatable("$key.tooltip"))

    companion object {
        const val MB_STEP = 16

        fun withModuleState(tooltip: Component, module: Module): Component {
            val status = ModuleStates.statusIfSwitchedOn(module)
            val reason = status.reason ?: return tooltip
            val state = Component.translatable(reason.translationKey, status.detail)
            return Component.empty().append(tooltip).append("\n\n")
                .append(Component.translatable("mobium.settings.module_state", state))
        }
    }
}
