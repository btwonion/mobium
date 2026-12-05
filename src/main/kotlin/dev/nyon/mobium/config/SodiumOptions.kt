package dev.nyon.mobium.config

import dev.nyon.mobium.Mobium
import dev.nyon.mobium.config.screen.MobiumSettingsScreen
import dev.nyon.mobium.core.Module
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPointForge
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder
import net.caffeinemc.mods.sodium.api.config.structure.OptionGroupBuilder
import net.caffeinemc.mods.sodium.api.config.structure.OptionPageBuilder
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier

/**
 * Mobium's pages in Sodium's video settings, one per section of [MobiumSettingsScreen]. Only Sodium loads this class
 * (Fabric entrypoint `sodium:config_api_user`, the annotation on NeoForge). The bindings read and write the live
 * config. Sodium's Apply saves it once.
 */
@ConfigEntryPointForge(Mobium.MOD_ID)
class SodiumOptions : ConfigEntryPoint {
    private val save = StorageEventHandler { applyConfig(config) }
    private val defaults = Config()

    override fun registerConfigLate(builder: ConfigBuilder) {
        val general = builder.createOptionGroup()
            .addOption(
                builder.createBooleanOption(id("enabled"))
                    .setName(Component.translatable("mobium.settings.enabled"))
                    .setTooltip(Component.translatable("mobium.settings.enabled.tooltip"))
                    .setStorageHandler(save)
                    .setDefaultValue(defaults.enabled)
                    .setBinding({ config.enabled = it }, { config.enabled })
            )

        val cache = builder.createOptionGroup()
            .addOption(
                builder.createBooleanOption(id("cache_enabled"))
                    .setName(Component.translatable("mobium.settings.module_enabled"))
                    .setTooltip { _: Boolean -> moduleTooltip(Module.STATIC_CACHE) }
                    .setStorageHandler(save)
                    .setDefaultValue(defaults.cache.enabled)
                    .setBinding({ config.cache.enabled = it }, { config.cache.enabled })
            )
            .addOption(
                builder.createIntegerOption(id("memory_budget"))
                    .setName(Component.translatable("mobium.settings.memory_budget"))
                    .setTooltip(Component.translatable("mobium.settings.memory_budget.tooltip"))
                    .setStorageHandler(save)
                    .setRange(CacheConfig.MIN_MEMORY_BUDGET_MB, CacheConfig.MAX_MEMORY_BUDGET_MB, MobiumSettingsScreen.MB_STEP)
                    .setValueFormatter { Component.translatable("mobium.settings.megabytes", it) }
                    .setDefaultValue(defaults.cache.memoryBudgetMb)
                    .setBinding({ config.cache.memoryBudgetMb = it }, { config.cache.memoryBudgetMb })
            )
        addTypeSwitches(builder, cache)

        val offload = builder.createOptionGroup()
            .addOption(
                builder.createBooleanOption(id("parts_enabled"))
                    .setName(Component.translatable("mobium.settings.module_enabled"))
                    .setTooltip { _: Boolean -> moduleTooltip(Module.VERTEX_OFFLOAD) }
                    .setStorageHandler(save)
                    .setDefaultValue(defaults.offload.enabled)
                    .setBinding({ config.offload.enabled = it }, { config.offload.enabled })
            )
            .addOption(
                builder.createBooleanOption(id("offload_items"))
                    .setName(Component.translatable("mobium.settings.offload_items"))
                    .setTooltip(Component.translatable("mobium.settings.offload_items.tooltip"))
                    .setStorageHandler(save)
                    .setDefaultValue(defaults.offload.items)
                    .setBinding({ config.offload.items = it }, { config.offload.items })
            )

        builder.registerModOptions(Mobium.MOD_ID)
            .addPage(page(builder, "mobium.settings.general", general))
            .addPage(page(builder, "mobium.module.static_cache", cache))
            .addPage(page(builder, "mobium.module.vertex_offload", offload))
    }

    /** The group stays unnamed: Sodium heads it with the page's name already, as on its own pages. */
    private fun page(builder: ConfigBuilder, nameKey: String, group: OptionGroupBuilder): OptionPageBuilder =
        builder.createOptionPage().setName(Component.translatable(nameKey)).addOptionGroup(group)

    /** One switch per static cache type, resolved through the live config on every read and write. */
    private fun addTypeSwitches(builder: ConfigBuilder, group: OptionGroupBuilder) {
        val defaultSwitches = defaults.cache.types.switches()
        for ((index, entry) in defaultSwitches.withIndex()) {
            val key = entry.first
            group.addOption(
                builder.createBooleanOption(id("type_$key"))
                    .setName(Component.translatable("mobium.settings.type.$key"))
                    .setTooltip(Component.translatable("mobium.settings.type.$key.tooltip"))
                    .setStorageHandler(save)
                    .setDefaultValue(entry.second.get())
                    .setBinding(
                        { config.cache.types.switches()[index].second.set(it) },
                        { config.cache.types.switches()[index].second.get() }
                    )
            )
        }
    }

    private fun moduleTooltip(module: Module): Component =
        MobiumSettingsScreen.withModuleState(Component.translatable("mobium.settings.module_enabled.tooltip"), module)

    private fun id(path: String): Identifier = Identifier.fromNamespaceAndPath(Mobium.MOD_ID, path)
}
