package dev.nyon.mobium.debug.selfcheck

import com.mojang.blaze3d.platform.NativeImage
import dev.nyon.konfig.config.loadConfig
import dev.nyon.mobium.Mobium
import dev.nyon.mobium.MobiumKeys
import dev.nyon.mobium.bench.BenchOptions
import dev.nyon.mobium.bench.BenchPack
import dev.nyon.mobium.bench.BenchSuite
import dev.nyon.mobium.bench.FrameRecorder
import dev.nyon.mobium.bench.MachineState
import dev.nyon.mobium.bench.SceneBuilder
import dev.nyon.mobium.cache.ArmorStands
import dev.nyon.mobium.cache.Displays
import dev.nyon.mobium.cache.EntityPolicy
import dev.nyon.mobium.cache.EntityStateSource
import dev.nyon.mobium.cache.ItemFrames
import dev.nyon.mobium.cache.Lids
import dev.nyon.mobium.cache.Pots
import dev.nyon.mobium.cache.Shelves
import dev.nyon.mobium.cache.Signs
import dev.nyon.mobium.cache.Skulls
import dev.nyon.mobium.cache.StaticCache
import dev.nyon.mobium.config.CacheConfig
import dev.nyon.mobium.config.Config
import dev.nyon.mobium.config.applyConfig
import dev.nyon.mobium.config.config
import dev.nyon.mobium.config.screen.MobiumSettingsScreen
import dev.nyon.mobium.core.Capabilities
import dev.nyon.mobium.core.Compat
import dev.nyon.mobium.core.CompatMod
import dev.nyon.mobium.core.EmfCompat
import dev.nyon.mobium.core.Fallback
import dev.nyon.mobium.core.GraphicsBackend
import dev.nyon.mobium.core.IrisCompat
import dev.nyon.mobium.core.Module
import dev.nyon.mobium.core.ModuleStates
import dev.nyon.mobium.core.OffReason
import dev.nyon.mobium.core.Reserve
import dev.nyon.mobium.core.SodiumCompat
import dev.nyon.mobium.debug.AbToggle
import dev.nyon.mobium.debug.ExpandProfile
import dev.nyon.mobium.debug.ModuleLines
import dev.nyon.mobium.debug.Sections
import dev.nyon.mobium.debug.Validation
import dev.nyon.mobium.debug.VulkanValidation
import dev.nyon.mobium.gpu.vk.VulkanSupport
import dev.nyon.mobium.offload.ExpandPass
import dev.nyon.mobium.offload.ItemMeshes
import dev.nyon.mobium.offload.MeshPool
import dev.nyon.mobium.offload.OffloadCheck
import dev.nyon.mobium.offload.PartTransform
import dev.nyon.mobium.offload.OffloadValidation
import jdk.jfr.Configuration
import jdk.jfr.Recording
import net.minecraft.client.CloudStatus
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.Options
import net.minecraft.client.Screenshot
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus
//? if >=26.4 {
/*import net.minecraft.client.gui.components.debug.DebugCustomRenderer
import net.minecraft.client.gui.components.debug.DebugFact
import net.minecraft.client.gui.components.debug.DebugGroup
import java.util.function.Consumer
*///?}
import net.minecraft.client.gui.components.events.ContainerEventHandler
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.client.gui.components.toasts.ToastManager
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.packs.PackSelectionModel
import net.minecraft.client.gui.screens.packs.PackSelectionScreen
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.chat.GuiMessage
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ParticleStatus
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.packs.repository.ServerPacksSource
import net.minecraft.world.flag.FeatureFlags
import net.minecraft.world.level.DataPackConfig
import net.minecraft.world.level.WorldDataConfiguration
import net.minecraft.world.level.levelgen.presets.WorldPresets
import net.minecraft.world.level.block.Blocks
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Locale

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.Button
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonInfo
import net.minecraft.network.chat.contents.TranslatableContents
import org.lwjgl.opengl.GL30C
import org.lwjgl.opengl.GL43C

/*? if fabric {*/
import dev.nyon.mobium.config.ModMenuImpl
/*?} else {*/
/*import net.minecraft.client.gui.components.AbstractSelectionList
import net.minecraft.client.gui.components.EditBox
import net.neoforged.neoforge.client.gui.modlist.ModListScreen
*//*?}*/

/**
 * Dev-only self-check that walks through a PR's *How to verify* inside the running game, so the same scenario runs on
 * both loaders without anyone at the keyboard. Started by the file `<game dir>/mobium-selfcheck/request` (deleted
 * when read) in a development environment only. Writes `report.txt` and screenshots to `<game dir>/mobium-selfcheck/`
 * and closes the game when done.
 *
 * The regular scenario: the settings screen opened the loader's way (Mod Menu's factory on Fabric, the NeoForge mod
 * list's Config button), in English and German without untranslated keys, Mobium's Sodium page and its Apply path, and
 * in the benchmark world's `storage_room` the A/B key, F3 `mobium:modules` and `/mobium debug fail` with pixel
 * comparisons against the vanilla picture. The world "Mobium Bench" has to be in `saves/`.
 */
object SelfCheck {
    private const val WORLD = "Mobium Bench"
    private const val SCENE = "storage_room"
    private const val TICKS_PER_SECOND = 20
    private const val GALLERY = "cache_gallery"
    private const val IRIS_WITHOUT_MOBIUM = "iris-without-mobium"
    private const val PROFILE = "profile"
    private const val PROFILE_MOBS = "profile-mobs"
    private const val EXPAND_COST = "expand-cost"
    private const val DISPLAY_SCENE = "display_build"
    private const val OFFLOAD = "offload"
    private const val LOAD = "load"
    private const val MOB_SCENE = "mob_pen_live"
    private const val PART_GALLERY = "part_gallery"
    private const val CACHE_COST = "cachecost"
    private const val GALLERY_ONLY = "gallery"
    private const val BENCHMARK = "benchmark"
    private const val BENCHMARK_WORLD = "Mobium Benchmark Check"
    private const val BENCHMARK_RUN_SECONDS = 5
    private const val CHESTS = 1000
    private const val SIGNS = 300

    /**
     * Cached entities in the gallery (benchmark/generate.py): 6 of 7 item frames (the map stays vanilla), 3 of 6 armor
     * stands (armor, name tag, glowing stay vanilla), 4 of 6 displays (billboard, stained glass).
     */
    private const val GALLERY_ENTITIES = "6 3 4"

    // Must match X0 / Z0 / GROUND in benchmark/generate.py.
    private const val X0 = -3840
    private const val Z0 = -2816
    private const val GROUND = -60

    /** A made-up entity id for the breaking overlay, so that the server sends it to the player. */
    private const val BREAKER_ID = 0x7FFF0000

    private var steps: Iterator<Wait>? = null
    private var current: Wait? = null
    private lateinit var directory: Path
    private val results = ArrayList<String>()
    private var failures = 0
    private var restoreOptions: (() -> Unit)? = null
    private var renderDistanceBefore = 12

    /** One thing the scenario waits for. Checked once per client tick. A timeout fails the check if [required]. */
    private class Wait(val description: String, val timeoutTicks: Int, val required: Boolean, val condition: () -> Boolean) {
        var waited = 0
    }

    fun startIfRequested(minecraft: Minecraft) {
        if (!Compat.isDevelopment) return
        val directory = minecraft.gameDirectory.toPath().resolve("mobium-selfcheck")
        val request = directory.resolve("request")
        if (!Files.exists(request)) return
        val mode = Files.readString(request).trim()
        Files.delete(request)
        this.directory = directory
        Files.createDirectories(directory.resolve("screenshots"))
        Mobium.LOGGER.info("Mobium self-check started ({} on {}{})", Compat.LOADER, minecraft.gameDirectory, if (mode.isEmpty()) "" else ", $mode")
        graphicsApi()
        val argument = mode.substringAfter(' ', "")
        steps = when (mode.substringBefore(' ')) {
            IRIS_WITHOUT_MOBIUM -> irisWithoutMobium(minecraft)
            PROFILE -> profile(minecraft)
            PROFILE_MOBS -> profileMobs(minecraft, argument.ifEmpty { MOB_SCENE })
            EXPAND_COST -> expandCost(
                minecraft,
                argument.substringBefore(' ').ifEmpty { DISPLAY_SCENE },
                when {
                    argument.endsWith(" stages") -> STAGES
                    argument.endsWith(" items") -> ITEMS
                    else -> null
                }
            )
            OFFLOAD -> offload(minecraft)
            LOAD -> load(minecraft)
            CACHE_COST -> cacheCost(minecraft)
            GALLERY_ONLY -> galleryOnly(minecraft)
            BENCHMARK -> benchmark(minecraft)
            else -> scenario(minecraft)
        }.iterator()
    }

    /**
     * The graphics API the launch asked for (`self_check.py --api`, Gradle property `mobium.graphicsBackend`), which
     * Minecraft leaves for the other one when it fails to start, and on Vulkan whether the validation layer listens.
     */
    private fun graphicsApi() {
        val running = Capabilities.current?.backendName ?: "no device"
        results += "NOTE graphics: ${Capabilities.current?.describe() ?: running}"
        val wanted = System.getProperty("mobium.graphicsBackend")
        if (wanted != null && wanted != "default") check("graphics API", running.equals(wanted, ignoreCase = true), "asked for $wanted, running on $running")
        if (Compat.isLoaded(CompatMod.IRIS)) irisState()
        if (VulkanValidation.requested && running == "Vulkan") {
            val detail = when {
                !VulkanValidation.layerPresent -> "${VulkanValidation.LAYER} is not installed (Fedora: vulkan-validation-layers)"
                !VulkanValidation.installed -> "Mobium's messenger is not listening, see the log"
                else -> "listening, duplicate message limit ${System.getenv("VK_LAYER_DUPLICATE_MESSAGE_LIMIT") ?: "10 (the layer's default)"}"
            }
            check("Vulkan validation layer", VulkanValidation.installed && VulkanValidation.layerPresent, detail)
            if (VulkanValidation.installed) {
                check("Vulkan validation check catches a message from Mobium's code (probe)", VulkanValidation.probe())
            }
        }
    }

    private fun irisRuns(): Boolean = Compat.isLoaded(CompatMod.IRIS) && IrisCheck.running()

    /**
     * With Iris installed, whether it runs. Iris 1.11.7 switches its own mixins off when options.txt chooses Vulkan
     * (`self_check.py --from-options`, docs/vanilla-notes.md §21) and then never initialises. Mobium still finds it by
     * mod id, so its calls into Iris have to answer "no shader pack" there.
     */
    private fun irisState() {
        if (IrisCheck.running()) return
        results += "NOTE Iris is installed but does not run (its mixins are off on Vulkan), so the shader pack checks are skipped"
        // The pipeline is Iris's vanilla one, which its PipelineManager creates on first use and no reload replaces.
        val answers = "shader pack ${IrisCompat.isShaderPackInUse()}, shadow pass ${IrisCompat.isRenderingShadowPass()}, " +
            "pipeline ${IrisCompat.pipeline()?.javaClass?.simpleName}, rendering level ${IrisCompat.isRenderingLevel()}"
        check(
            "Iris not running: IrisCompat reports no shader pack",
            !IrisCompat.isShaderPackInUse() && !IrisCompat.isRenderingShadowPass() && !IrisCompat.isRenderingLevel() &&
                IrisCompat.pipeline()?.javaClass?.simpleName == "VanillaRenderingPipeline",
            answers
        )
    }

    /** Mobium's validation messages fail the check. The others are noted and listed in `validation.txt`. */
    private fun validationMessages() {
        if (!VulkanValidation.installed) return
        val mobium = VulkanValidation.keptMobium
        val count = VulkanValidation.mobiumMessages
        check("no Vulkan validation messages from Mobium", count == 0, if (count == 0) "" else "$count: ${mobium.take(3).joinToString(" | ")}")
        results += "NOTE ${VulkanValidation.otherMessages} other Vulkan validation messages (vanilla, Sodium, drivers)"
        Files.write(
            directory.resolve("validation.txt"),
            listOf("Mobium's (${VulkanValidation.mobiumMessages}):") + mobium + listOf("", "Others (${VulkanValidation.otherMessages}):") + VulkanValidation.keptOther
        )
    }

    fun tick() {
        val iterator = steps ?: return
        // Nobody touches the game during the self-check. Without this vanilla caps the frame rate after 60 s without
        // input (FramerateLimitTracker), and waits counted in frames (the cache's pauses, its sweep) take far longer.
        Minecraft.getInstance().framerateLimitTracker.onInputReceived()
        val wait = current
        if (wait != null) {
            if (!wait.condition()) {
                if (++wait.waited < wait.timeoutTicks) return
                if (wait.required) check("wait: ${wait.description}", false, "not reached after ${wait.timeoutTicks / TICKS_PER_SECOND} s")
            }
            current = null
        }
        try {
            if (iterator.hasNext()) {
                current = iterator.next()
            } else {
                steps = null
            }
        } catch (e: Exception) {
            Mobium.LOGGER.error("Mobium self-check aborted", e)
            check("scenario", false, "aborted: $e")
            steps = null
            finish(Minecraft.getInstance())
        }
    }

    private fun ticks(count: Int) = Wait("$count ticks", count, required = false) { false }

    private fun until(description: String, seconds: Int, condition: () -> Boolean) =
        Wait(description, seconds * TICKS_PER_SECOND, required = true, condition)

    /** Like [until], but a timeout is no failure of its own: a check with details follows. */
    private fun upTo(description: String, seconds: Int, condition: () -> Boolean) =
        Wait(description, seconds * TICKS_PER_SECOND, required = false, condition)

    private fun check(name: String, passed: Boolean, detail: String = "") {
        if (!passed) failures++
        val line = "${if (passed) "PASS" else "FAIL"} $name${if (detail.isEmpty()) "" else ": $detail"}"
        results += line
        Mobium.LOGGER.info("Mobium self-check {}", line)
    }

    /**
     * Remembers the game options the scenario changes and restores and saves them when it ends, so the dev game
     * directory keeps the player's settings.
     */
    private fun snapshotOptions(minecraft: Minecraft) {
        val options = minecraft.options
        val pause = options.pauseOnLostFocus
        val particles = options.particles().get()
        val framerateLimit = options.framerateLimit().get()
        val vsync = options.enableVsync().get()
        val fov = options.fov().get()
        val onboarding = options.onboardAccessibility
        val clouds = options.cloudStatus().get()
        val preset = options.graphicsPreset().get()
        val language = options.languageCode
        val glintSpeed = options.glintSpeed().get()
        renderDistanceBefore = options.renderDistance().get()
        // A window that loses focus would otherwise open the pause menu in the middle of the world checks.
        options.pauseOnLostFocus = false
        restoreOptions = {
            options.pauseOnLostFocus = pause
            options.onboardAccessibility = onboarding
            options.cloudStatus().set(clouds)
            options.particles().set(particles)
            options.framerateLimit().set(framerateLimit)
            options.enableVsync().set(vsync)
            options.fov().set(fov)
            options.glintSpeed().set(glintSpeed)
            options.renderDistance().set(renderDistanceBefore)
            // Changing the clouds or the render distance turns the preset to "custom". Setting the old preset again
            // restores it.
            options.graphicsPreset().set(preset)
            if (options.languageCode != language) {
                minecraft.languageManager.setSelected(language)
                options.languageCode = language
            }
            options.save()
        }
    }

    private fun scenario(minecraft: Minecraft) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        applyConfig(Config())
        check("startup state", ModuleStates.isActive(Module.STATIC_CACHE), ModuleStates.status(Module.STATIC_CACHE).describe())

        openSettingsThroughLoader(minecraft)
        settingsPages(minecraft, "en")

        setLanguage(minecraft, "de_de")
        minecraft.gui.setScreen(MobiumSettingsScreen(TitleScreen()))
        settingsPages(minecraft, "de")
        val german = widgetTexts(minecraft.gui.screen())
        check("German is shown", german.any { "Allgemein" in it } && german.any { "Statischer Cache" in it }, german.take(6).joinToString(" | "))
        setLanguage(minecraft, "en_us")
        closeSettings(minecraft)

        if (Compat.isLoaded(CompatMod.SODIUM)) {
            check(
                "Sodium's vertex writer and quad methods found",
                SodiumCompat.canTryOf && SodiumCompat.canPush && ItemMeshes.sodiumNormals,
                "tryOf ${SodiumCompat.canTryOf}, push ${SodiumCompat.canPush}, quad normals ${ItemMeshes.sodiumNormals}"
            )
            sodiumPages(minecraft)
        }

        minecraft.gui.setScreen(TitleScreen())
        yield(ticks(5))
        persistence()

        if (Files.isDirectory(minecraft.gameDirectory.toPath().resolve("saves").resolve(WORLD))) {
            inWorld(minecraft)
        } else {
            check("world", false, "saves/$WORLD is missing. Copy versions/26.3-fabric/build/bench-world/$WORLD")
        }

        applyConfig(saved)
        if (minecraft.level != null) {
            minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
            yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        }
        finish(minecraft)
    }

    /** `--mode gallery`: only the world part's gallery checks (cached types, effects, packs), for quick iterations. */
    private fun galleryOnly(minecraft: Minecraft) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        applyConfig(Config())
        inWorld(minecraft, galleryOnly = true)
        applyConfig(saved)
        if (minecraft.level != null) {
            minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
            yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        }
        finish(minecraft)
    }

    /** Waits for the title screen, past the loader's warning screen and the first-start accessibility screen. */
    private suspend fun SequenceScope<Wait>.titleScreen(minecraft: Minecraft) {
        var handled: Screen? = null
        yield(until("title screen", 120) {
            val screen = minecraft.gui.screen()
            // Each start screen is handled once. Closing it takes a few ticks.
            if (screen != null && screen !== handled) {
                if (screen.javaClass.simpleName == "LoadingErrorScreen") {
                    handled = screen
                    continueAfterLoadingWarnings(screen)
                } else if (screen is AccessibilityOnboardingScreen) {
                    handled = screen
                    results += "NOTE the first-start accessibility screen was skipped (restored afterwards)"
                    minecraft.options.onboardAccessibility = false
                    screen.onClose()
                }
            }
            screen is TitleScreen
        })
        yield(ticks(40))
        results += "NOTE the A/B key reads \"${MobiumKeys.AB_TOGGLE.translatedKeyMessage.string}\" on this keyboard layout"
    }

    /**
     * `--mode iris-without-mobium`: Mobium switched off, the gallery with the first shader pack for 20 seconds. Tells
     * whether a crash with a shader pack happens without Mobium too.
     */
    private fun irisWithoutMobium(minecraft: Minecraft) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        applyConfig(Config(enabled = false))
        minecraft.createWorldOpenFlows().openWorld(WORLD) { }
        yield(until("world loaded", 180) { minecraft.level != null && minecraft.player != null && minecraft.gui.screen() == null })
        yield(ticks(40))
        if (buildScene(minecraft, GALLERY) && ShaderPackCheck.available) {
            val pack = ShaderPackCheck.firstPack()
            if (pack == null) {
                check("shader pack present", false, "no zip in shaderpacks/")
            } else {
                val restore = ShaderPackCheck.select(pack, mapOf("TAA_DEFINE" to "0", "CLOUD_SPEED_MULT" to "0"))
                yield(until("shader pack $pack in use", 120) { ShaderPackCheck.inUse() })
                yield(ticks(20 * TICKS_PER_SECOND))
                check("shader pack $pack rendered for 20 s with Mobium off", !StaticCache.active, ModuleStates.status(Module.STATIC_CACHE).describe())
                screenshot(minecraft, "iris-without-mobium")
                yield(until("screenshot iris-without-mobium", 10) { shotDone })
                restore()
                yield(until("shader pack off", 120) { !ShaderPackCheck.inUse() })
            }
        }
        applyConfig(saved)
        minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
        yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        finish(minecraft)
    }

    /**
     * `--mode cachecost`: `/mobium cachecost 20 2` in the dev client's window (not the protocol's 1920×1080 or the
     * benchmark machine, so only a hint), including its run with the cache's draw calls skipped. The medians file is
     * copied into `mobium-selfcheck/`. Then `display_build` and `map_wall` with the cache off and on, 15 s each, twice.
     */
    private fun cacheCost(minecraft: Minecraft) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        applyConfig(Config())
        minecraft.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF)
        minecraft.options.enableVsync().set(false)
        minecraft.createWorldOpenFlows().openWorld(WORLD) { }
        yield(until("world loaded", 180) { minecraft.level != null && minecraft.player != null && minecraft.gui.screen() == null })
        yield(ticks(40))
        val bench = minecraft.gameDirectory.toPath().resolve("mobium-bench")
        val before = if (Files.isDirectory(bench)) Files.list(bench).use { it.toList() }.toSet() else emptySet()
        checkNotNull(minecraft.player).connection.sendUnattendedCommand("mobium cachecost 20 2", null)
        yield(ticks(TICKS_PER_SECOND))
        yield(until("cachecost plan finished", 900) { !BenchSuite.isActive })
        val file = Files.list(bench).use { files -> files.filter { it !in before && it.fileName.toString().startsWith("cachecost-") }.findFirst().orElse(null) }
        if (file == null) {
            check("cachecost medians written", false)
        } else {
            Files.copy(file, directory.resolve(file.fileName))
            val lines = Files.readAllLines(file)
            val window = minecraft.window
            results += "NOTE window ${window.width}x${window.height}: " + lines.filter { it.startsWith("#") }.joinToString(" | ")
            for (line in lines.drop(1).filter { !it.startsWith("#") }) results += "NOTE " + line.split(',').take(4).joinToString(" ")
            check("cachecost medians written", true, file.toString())
        }
        // First look at the entity scenes: the static cache off and on, alternating, 15 s each.
        for (scene in listOf("display_build", "map_wall")) {
            if (!buildScene(minecraft, scene)) continue
            for (cache in listOf(false, true, false, true)) {
                config.cache.enabled = cache
                ModuleStates.refresh("self-check")
                yield(ticks(3 * TICKS_PER_SECOND))
                val summary = bench.resolve("summary.csv")
                // The last row rather than the row count: a summary.csv with older columns is renamed and starts over.
                val lastBefore = if (Files.exists(summary)) Files.readAllLines(summary).lastOrNull() else null
                checkNotNull(minecraft.player).connection.sendUnattendedCommand("mobium bench $scene 15", null)
                yield(until("bench $scene (cache $cache)", 60) {
                    Files.exists(summary) && Files.readAllLines(summary).let { it.size > 1 && it.last() != lastBefore }
                })
                val row = Files.readAllLines(summary).let { lines -> lines.first().split(',').zip(lines.last().split(',')).toMap() }
                results += "NOTE $scene, cache ${if (cache) "on" else "off"}: ${row["avg_ms"]} ms, extract " +
                    "${row["extract_entities_ms"]}, submit ${row["submit_entities_ms"]}, prepare ${row["prepare_ms"]} | " +
                    StaticCache.debugLine()
            }
        }
        applyConfig(saved)
        minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
        yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        finish(minecraft)
    }

    /**
     * `--mode benchmark`: the players' `/mobium benchmark`, reached as a player reaches it. Creates a world through Create
     * New World (Superflat, seed mobium, the built-in pack selected in its Data Packs screen, where it must be listed and
     * off), runs `/mobium benchmark 5` (dev-only short runs) and checks the options and modules while it runs, the CSV
     * and the chat result, and that every option and the A/B state are back afterwards. Then `/mobium stop` and leaving
     * the world during a run, the refusal without the pack, and that a world which has never seen the pack does not
     * switch it on. Deletes the world it made.
     */
    private fun benchmark(minecraft: Minecraft) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        applyConfig(Config())
        deleteBenchmarkWorlds(minecraft)
        existingWorldKeepsPackOff(minecraft)

        CreateWorldScreen.openFresh(minecraft) { minecraft.gui.setScreen(TitleScreen()) }
        yield(until("Create New World screen", 120) { minecraft.gui.screen() is CreateWorldScreen })
        val create = minecraft.gui.screen() as CreateWorldScreen
        val ui = create.uiState
        val enabledAtStart = ui.settings.dataConfiguration().dataPacks().enabled
        check("pack off in a new world", BenchPack.ID !in enabledAtStart, enabledAtStart.toString())
        ui.setName(BENCHMARK_WORLD)
        ui.setSeed("mobium")
        val flat = ui.normalPresetList.firstOrNull { it.preset()?.`is`(WorldPresets.FLAT) == true }
        check("Superflat is a world type", flat != null)
        if (flat != null) ui.setWorldType(flat)
        CreateWorldScreen::class.java.getDeclaredMethod("openDataPackSelectionScreen", WorldDataConfiguration::class.java)
            .apply { isAccessible = true }.invoke(create, ui.settings.dataConfiguration())
        yield(until("Data Packs screen", 60) { minecraft.gui.screen() is PackSelectionScreen })
        val packs = minecraft.gui.screen() as PackSelectionScreen
        val model = PackSelectionScreen::class.java.getDeclaredField("model").apply { isAccessible = true }.get(packs) as PackSelectionModel
        val entry = model.unselected.filter { it.id == BenchPack.ID }.findFirst().orElse(null)
        check(
            "pack listed under Data Packs, not selected", entry != null && model.selected.noneMatch { it.id == BenchPack.ID },
            model.unselected.map { it.id }.toList().toString()
        )
        if (entry == null) {
            minecraft.gui.setScreen(TitleScreen())
            applyConfig(saved)
            finish(minecraft)
            return@sequence
        }
        val title = entry.title.string
        check("pack name translated", "Mobium Benchmark" in title, "$title: ${entry.description.string}")
        entry.select()
        packs.onClose()
        yield(until("pack applied in Create New World", 120) {
            val screen = minecraft.gui.screen()
            screen is CreateWorldScreen && BenchPack.ID in screen.uiState.settings.dataConfiguration().dataPacks().enabled
        })
        CreateWorldScreen::class.java.getDeclaredMethod("onCreate").apply { isAccessible = true }.invoke(minecraft.gui.screen())
        yield(until("benchmark world created", 300) { minecraft.level != null && minecraft.player != null && minecraft.gui.screen() == null })
        yield(ticks(40))
        val server = checkNotNull(minecraft.singleplayerServer)
        check("pack on in the world made with it", BenchPack.ID in server.packRepository.selectedIds, server.packRepository.selectedIds.toString())

        // The player's values before the benchmark. FOV, frame cap and VSync set apart from the benchmark's own.
        val options = minecraft.options
        options.fov().set(80)
        options.framerateLimit().set(120)
        options.enableVsync().set(true)
        val before = optionValues(minecraft)
        results += "NOTE options before: $before"
        val bench = minecraft.gameDirectory.toPath().resolve("mobium-bench")
        val filesBefore = if (Files.isDirectory(bench)) Files.list(bench).use { it.toList() }.toSet() else emptySet()
        minecraft.gui.hud.chat.clearMessages(false)
        benchmarkCommand(minecraft)
        yield(ticks(TICKS_PER_SECOND))
        check("benchmark started", BenchSuite.isActive, chatLines(minecraft).joinToString(" | "))
        if (!BenchSuite.isActive) {
            leaveBenchmarkWorld(minecraft, saved)
            return@sequence
        }
        yield(until("first run recording", 180) { FrameRecorder.isActive })
        val during = optionValues(minecraft)
        check(
            "benchmark options while it runs",
            during == optionValues(BenchOptions.RENDER_DISTANCE, BenchOptions.ENTITY_DISTANCE, BenchOptions.FOV, Options.UNLIMITED_FRAMERATE_CUTOFF, false, before.last()),
            during.toString()
        )
        check("Mobium off in the first run", AbToggle.mobiumOff && !StaticCache.active && !PartTransform.active, ModuleStates.status(Module.STATIC_CACHE).describe())
        yield(until("second run recording", 120) { FrameRecorder.isActive && !AbToggle.mobiumOff })
        check(
            "Mobium on in the second run", StaticCache.active && PartTransform.active == ModuleStates.isActive(Module.VERTEX_OFFLOAD),
            "${ModuleStates.status(Module.STATIC_CACHE).describe()}, ${ModuleStates.status(Module.VERTEX_OFFLOAD).describe()}"
        )
        yield(until("benchmark finished", 600) { !BenchSuite.isActive })
        yield(ticks(10))
        screenshot(minecraft, "benchmark_result")
        val chat = chatLines(minecraft)
        for (line in chat.filter { "FPS without Mobium" in it || "Saved as" in it }) results += "NOTE chat: $line"
        check("result in chat", chat.count { "FPS without Mobium" in it } == 2 && chat.any { "Saved as benchmark-" in it }, chat.joinToString(" | "))
        checkRestored(minecraft, "after the benchmark", before)

        val file = Files.list(bench).use { files -> files.filter { it !in filesBefore && it.fileName.toString().startsWith("benchmark-") }.findFirst().orElse(null) }
        if (file == null) {
            check("benchmark CSV written", false)
        } else {
            Files.copy(file, directory.resolve(file.fileName))
            val lines = Files.readAllLines(file)
            val rows = lines.drop(1).filter { !it.startsWith("#") }
            val notes = lines.filter { it.startsWith("#") }.associate { it.removePrefix("# ").substringBefore(',') to it.substringAfter(',') }
            results += "NOTE ${file.fileName}: " + notes.entries.joinToString(", ") { "${it.key} ${it.value}" }
            check(
                "benchmark CSV: two scenes, Mobium off and on, two runs each",
                rows.size == 4 && rows.all { it.split(',')[2] == "2" } && BenchSuite.BENCHMARK_SCENES.all { scene -> rows.count { it.startsWith("$scene,") } == 2 },
                rows.joinToString(" | ") { it.split(',').take(4).joinToString(" ") }
            )
            val keys = listOf("storage_room_speedup", "mob_pen_live_speedup", "os", "cpu", "gpu", "driver", "resolution", "power", "seed_mobium", "build")
            check("benchmark CSV: gains and environment", keys.all { it in notes } && notes["seed_mobium"] == "true", keys.filter { it !in notes }.toString())
            check(
                "benchmark CSV: OS and driver named",
                !notes["os"].isNullOrBlank() && !notes["driver"].isNullOrBlank(), "os ${notes["os"]}, driver ${notes["driver"]}"
            )
        }

        // /mobium stop during a run.
        benchmarkCommand(minecraft)
        yield(until("recording again", 180) { FrameRecorder.isActive })
        checkNotNull(minecraft.player).connection.sendUnattendedCommand("mobium stop", null)
        yield(ticks(5))
        check("/mobium stop ends the benchmark", !BenchSuite.isActive && !FrameRecorder.isActive)
        checkRestored(minecraft, "after /mobium stop", before)

        // Without the pack the command refuses and touches nothing.
        serverCommand(minecraft, "datapack disable \"${BenchPack.ID}\"")
        yield(until("pack switched off", 60) { !SceneBuilder.hasScene(server, SCENE) })
        minecraft.gui.hud.chat.clearMessages(false)
        benchmarkCommand(minecraft)
        yield(ticks(5))
        check("refused without the pack", !BenchSuite.isActive && optionValues(minecraft) == before, chatLines(minecraft).joinToString(" | "))
        serverCommand(minecraft, "datapack enable \"${BenchPack.ID}\"")
        yield(until("pack switched on again", 60) { SceneBuilder.hasScene(server, SCENE) })

        // Leaving the world during a run.
        benchmarkCommand(minecraft)
        yield(until("recording before leaving", 180) { FrameRecorder.isActive })
        minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
        yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        yield(ticks(5))
        check("leaving the world ends the benchmark", !BenchSuite.isActive && !FrameRecorder.isActive)
        checkRestored(minecraft, "after leaving the world", before)

        deleteBenchmarkWorlds(minecraft)
        applyConfig(saved)
        finish(minecraft)
    }

    private fun benchmarkCommand(minecraft: Minecraft) =
        checkNotNull(minecraft.player).connection.sendUnattendedCommand("mobium benchmark $BENCHMARK_RUN_SECONDS", null)

    private suspend fun SequenceScope<Wait>.leaveBenchmarkWorld(minecraft: Minecraft, saved: Config) {
        minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
        yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        deleteBenchmarkWorlds(minecraft)
        applyConfig(saved)
        finish(minecraft)
    }

    /** The options `/mobium benchmark` sets, the graphics preset last. Equal lists mean equal options. */
    private fun optionValues(minecraft: Minecraft): List<String> {
        val options = minecraft.options
        return optionValues(
            options.renderDistance().get(), options.entityDistanceScaling().get(), options.fov().get(),
            options.framerateLimit().get(), options.enableVsync().get(), options.graphicsPreset().get().serializedName
        )
    }

    private fun optionValues(renderDistance: Int, entityDistance: Double, fov: Int, framerateLimit: Int, vsync: Boolean, preset: String) =
        listOf("render $renderDistance", "entities $entityDistance", "fov $fov", "fps $framerateLimit", "vsync $vsync", preset)

    private fun checkRestored(minecraft: Minecraft, moment: String, before: List<String>) {
        val after = optionValues(minecraft)
        check("options and graphics preset back $moment", after == before, "$after, before $before")
        check(
            "Mobium back on $moment",
            !AbToggle.mobiumOff && StaticCache.active == (ModuleStates.isActive(Module.STATIC_CACHE) && StaticCache.anyTypeAllowed()) &&
                PartTransform.active == ModuleStates.isActive(Module.VERTEX_OFFLOAD),
            ModuleStates.status(Module.STATIC_CACHE).describe()
        )
    }

    /**
     * What loading an existing world that has never seen the pack does (`MinecraftServer.configurePackRepository` with
     * only `vanilla` enabled and nothing disabled): the pack must stay off.
     */
    private fun existingWorldKeepsPackOff(minecraft: Minecraft) {
        val packs = directory.resolve("datapacks")
        Files.createDirectories(packs)
        val repository = ServerPacksSource.createPackRepository(packs, minecraft.directoryValidator())
        val config = MinecraftServer.configurePackRepository(
            repository, WorldDataConfiguration(DataPackConfig(listOf("vanilla"), listOf()), FeatureFlags.DEFAULT_FLAGS), false, false
        )
        check("pack available to worlds", repository.isAvailable(BenchPack.ID), repository.availableIds.toString())
        check("pack off in an existing world", BenchPack.ID !in config.dataPacks().enabled, config.dataPacks().enabled.toString())
    }

    /** Removes the worlds an earlier `--mode benchmark` made ("Mobium Benchmark Check", "… (1)"). */
    private fun deleteBenchmarkWorlds(minecraft: Minecraft) {
        val saves = minecraft.gameDirectory.toPath().resolve("saves")
        if (!Files.isDirectory(saves)) return
        val worlds = Files.list(saves).use { files -> files.filter { it.fileName.toString().startsWith(BENCHMARK_WORLD) }.toList() }
        for (world in worlds) world.toFile().deleteRecursively()
    }

    /** The chat's messages, newest first (dev check only: the list is private). */
    private fun chatLines(minecraft: Minecraft): List<String> {
        val field = ChatComponent::class.java.getDeclaredField("allMessages").apply { isAccessible = true }
        return (field.get(minecraft.gui.hud.chat) as List<*>).map { (it as GuiMessage).content().string }
    }

    /**
     * `--mode profile`: `storage_room` recorded with Java Flight Recorder (method samples every millisecond), 20 s with
     * the static cache and 20 s with Mobium off, to `mobium-selfcheck/storage_room-{cache,vanilla}.jfr`.
     */
    private fun profile(minecraft: Minecraft) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        applyConfig(Config())
        minecraft.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF)
        minecraft.options.enableVsync().set(false)
        minecraft.createWorldOpenFlows().openWorld(WORLD) { }
        yield(until("world loaded", 180) { minecraft.level != null && minecraft.player != null && minecraft.gui.screen() == null })
        yield(ticks(40))
        minecraft.options.cloudStatus().set(CloudStatus.OFF)
        if (!minecraft.gui.hud.isHidden) minecraft.gui.hud.toggle()
        if (buildScene(minecraft, SCENE)) {
            for ((name, mobium) in listOf("cache" to true, "vanilla" to false)) {
                if (!mobium) applyConfig(Config(enabled = false))
                yield(ticks(5 * TICKS_PER_SECOND))
                val recording = Recording(Configuration.getConfiguration("profile"))
                recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(1))
                val before = StaticCache.totals.copyOf()
                val framesBefore = Sections.frame
                recording.start()
                yield(ticks(20 * TICKS_PER_SECOND))
                recording.stop()
                val totals = LongArray(3) { StaticCache.totals[it] - before[it] }
                results += "NOTE $name: ${Sections.frame - framesBefore} frames, ${totals[0]} fast, ${totals[1]} full checks, " +
                    "${totals[2]} light updates"
                val file = directory.resolve("$SCENE-$name.jfr")
                recording.dump(file)
                recording.close()
                check("recorded $file", Files.size(file) > 0, StaticCache.debugLine())
            }
        }
        applyConfig(saved)
        minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
        yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        finish(minecraft)
    }

    /**
     * `--mode profile-mobs`: `mob_pen_live` with vanilla models (no packs, though the dev client still has EMF, ETF and Iris),
     * with Fresh Animations (setup C), then also with the first shader pack (setup D), each with vertex offload off and
     * on and with the models' vertex writes skipped ([recordMobs]). One JFR recording per setup goes to
     * `mobium-selfcheck/mob_pen_live-{plain,c,d}.jfr`. The measurement basis for vertex offload: how much of the model
     * tessellation is the vertex work it replaces.
     */
    private fun profileMobs(minecraft: Minecraft, scene: String) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        // Another scene than the mob pens measures what vertex offload does for its block entities: the static cache is
        // off.
        val mobs = scene == MOB_SCENE
        applyConfig(Config().also { if (!mobs) it.cache.enabled = false })
        minecraft.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF)
        minecraft.options.enableVsync().set(false)
        minecraft.createWorldOpenFlows().openWorld(WORLD) { }
        yield(until("world loaded", 180) { minecraft.level != null && minecraft.player != null && minecraft.gui.screen() == null })
        yield(ticks(40))
        minecraft.options.cloudStatus().set(CloudStatus.OFF)
        if (!minecraft.gui.hud.isHidden) minecraft.gui.hud.toggle()
        val repository = minecraft.resourcePackRepository
        repository.reload()
        val fresh = repository.availableIds.firstOrNull { "fresh" in it.lowercase(Locale.ROOT) }
        if (fresh == null) results += "NOTE no Fresh Animations zip in resourcepacks/, setup C runs without it"
        if (buildScene(minecraft, scene)) {
            recordMobs(minecraft, scene, "plain")
            if (!mobs) {
                // Only the vanilla models for other scenes.
            } else if (fresh != null) {
                repository.addPack(fresh)
                minecraft.options.updateResourcePacks(repository)
                yield(ticks(10))
                yield(until("resource pack $fresh loaded", 120) { minecraft.gui.overlay() == null })
            }
            if (mobs) recordMobs(minecraft, scene, "c")
            val pack = if (mobs && ShaderPackCheck.available) ShaderPackCheck.firstPack() else null
            if (pack == null) {
                results += "NOTE no shader pack, setup D skipped"
            } else {
                val restore = ShaderPackCheck.select(pack, emptyMap())
                yield(until("shader pack $pack in use", 120) { ShaderPackCheck.inUse() })
                recordMobs(minecraft, scene, "d")
                restore()
                yield(until("shader pack off", 120) { !ShaderPackCheck.inUse() })
            }
            if (mobs && fresh != null) {
                repository.removePack(fresh)
                minecraft.options.updateResourcePacks(repository)
                yield(ticks(10))
                yield(until("resource pack $fresh removed", 120) { minecraft.gui.overlay() == null })
            }
        }
        applyConfig(saved)
        minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
        yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        finish(minecraft)
    }

    /**
     * [MOB_SCENE] for 6 × 8 s, alternating vertex offload off, vertex offload on and [Sections.skipModelVertices] (the
     * models write no vertices, so they vanish), with the stage timers sampled once a second (each a 64-frame average).
     * The last is the most vertex offload can take off the CPU. A seventh run with vertex offload, which the averages
     * leave out, is recorded with Java Flight Recorder (method samples every millisecond, allocation samples): its
     * sampling stops the render thread a thousand times a second, and the scheduler then moves it to the slower cores
     * now and then.
     */
    private suspend fun SequenceScope<Wait>.recordMobs(minecraft: Minecraft, scene: String, setup: String) {
        yield(ticks(10 * TICKS_PER_SECOND))
        Sections.forceTimers = true
        val names = listOf("Vertex offload off", "Vertex offload on", "no vertices")
        val sums = Array(names.size) { DoubleArray(Sections.COUNT) }
        val frameMs = DoubleArray(names.size)
        val partsBefore = config.offload.enabled
        for (round in 0 until 7) {
            // Rounds 0 to 5 alternate the three conditions. Round 6 is Java Flight Recorder's, with vertex offload.
            val condition = if (round == 6) 1 else round % names.size
            config.offload.enabled = condition == 1
            ModuleStates.refresh("self-check")
            Sections.skipModelVertices = condition == 2
            yield(ticks(2 * TICKS_PER_SECOND))
            val recording = if (round == 6) Recording(Configuration.getConfiguration("profile")) else null
            recording?.enable("jdk.ExecutionSample")?.withPeriod(Duration.ofMillis(1))
            // Allocation samples too: vertex offload's per-part path must not allocate (CLAUDE.md, *Hot paths*).
            recording?.enable("jdk.ObjectAllocationSample")?.with("throttle", "1000/s")?.withStackTrace()
            val framesBefore = Sections.frame
            val start = System.nanoTime()
            recording?.start()
            repeat(8) {
                yield(ticks(TICKS_PER_SECOND))
                if (recording == null) for (i in 0 until Sections.COUNT) sums[condition][i] += Sections.averageMillis(i) / 16
            }
            recording?.stop()
            if (recording == null) frameMs[condition] += (System.nanoTime() - start) / 1e6 / (Sections.frame - framesBefore) / 2
            if (recording != null) {
                val file = directory.resolve("$scene-$setup.jfr")
                recording.dump(file)
                recording.close()
                check("recorded $file", Files.size(file) > 0)
            }
        }
        Sections.skipModelVertices = false
        Sections.forceTimers = false
        config.offload.enabled = partsBefore
        ModuleStates.refresh("self-check")
        val window = minecraft.window
        for ((index, name) in names.withIndex()) {
            results += String.format(Locale.ROOT, "NOTE %s, setup %s, %s, window %dx%d: frame %.2f ms: ", scene, setup, name, window.width, window.height, frameMs[index]) +
                Sections.NAMES.indices.filter { sums[index][it] > 0.0005 }
                    .joinToString { String.format(Locale.ROOT, "%s %.3f", Sections.NAMES[it], sums[index][it]) }
        }
    }

    /**
     * `--mode expand-cost`: vertex offload's fixed cost per frame
     * in [scene] (default `display_build`, where vertex offload takes only the 17 shields) with the default config, the
     * static cache on as in the benchmark. `mob_pen_live` also with Fresh Animations (setup C) and with the first
     * shader pack on top (setup D). Each setup is measured by [recordExpand]. With [only] set, only those conditions:
     * [STAGES] (`--scene "mob_pen_live stages"`) compute against the vertex stage, in all four setups. [ITEMS]
     * (`--scene "display_build items"`) vertex offload off and on with and without its items, with vanilla models only.
     */
    private fun expandCost(minecraft: Minecraft, scene: String, only: List<ExpandCondition>?) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        applyConfig(Config())
        minecraft.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF)
        minecraft.options.enableVsync().set(false)
        minecraft.createWorldOpenFlows().openWorld(WORLD) { }
        yield(until("world loaded", 180) { minecraft.level != null && minecraft.player != null && minecraft.gui.screen() == null })
        yield(ticks(40))
        minecraft.options.cloudStatus().set(CloudStatus.OFF)
        if (!minecraft.gui.hud.isHidden) minecraft.gui.hud.toggle()
        val repository = minecraft.resourcePackRepository
        repository.reload()
        val fresh = if (scene == MOB_SCENE) repository.availableIds.firstOrNull { "fresh" in it.lowercase(Locale.ROOT) } else null
        if (only === ITEMS) {
            if (buildScene(minecraft, scene)) recordExpand(minecraft, scene, "plain", ITEMS)
        } else if (only === STAGES && buildScene(minecraft, scene)) {
            // Compute against the vertex stage with the models of all four setups: A, B (the shader pack), D (and
            // Fresh Animations), C (Fresh Animations alone).
            recordExpand(minecraft, scene, "a", STAGES)
            val pack = if (ShaderPackCheck.available) ShaderPackCheck.firstPack() else null
            var restore: (() -> Unit)? = null
            if (pack != null) {
                restore = ShaderPackCheck.select(pack, emptyMap())
                yield(until("shader pack $pack in use", 120) { ShaderPackCheck.inUse() })
                recordExpand(minecraft, scene, "b", STAGES)
            }
            if (fresh != null) {
                repository.addPack(fresh)
                minecraft.options.updateResourcePacks(repository)
                yield(ticks(10))
                yield(until("resource pack $fresh loaded", 120) { minecraft.gui.overlay() == null })
                if (restore != null) recordExpand(minecraft, scene, "d", STAGES)
            }
            if (restore != null) {
                restore()
                yield(until("shader pack off", 120) { !ShaderPackCheck.inUse() })
            }
            if (fresh != null) {
                recordExpand(minecraft, scene, "c", STAGES)
                repository.removePack(fresh)
                minecraft.options.updateResourcePacks(repository)
                yield(ticks(10))
                yield(until("resource pack $fresh removed", 120) { minecraft.gui.overlay() == null })
            }
        } else if (buildScene(minecraft, scene)) {
            recordExpand(minecraft, scene, "plain")
            if (fresh != null) {
                repository.addPack(fresh)
                minecraft.options.updateResourcePacks(repository)
                yield(ticks(10))
                yield(until("resource pack $fresh loaded", 120) { minecraft.gui.overlay() == null })
                recordExpand(minecraft, scene, "c")
                val pack = if (ShaderPackCheck.available) ShaderPackCheck.firstPack() else null
                if (pack != null) {
                    val restore = ShaderPackCheck.select(pack, emptyMap())
                    yield(until("shader pack $pack in use", 120) { ShaderPackCheck.inUse() })
                    recordExpand(minecraft, scene, "d")
                    restore()
                    yield(until("shader pack off", 120) { !ShaderPackCheck.inUse() })
                }
                repository.removePack(fresh)
                minecraft.options.updateResourcePacks(repository)
                yield(ticks(10))
                yield(until("resource pack $fresh removed", 120) { minecraft.gui.overlay() == null })
            }
        }
        applyConfig(saved)
        minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
        yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        finish(minecraft)
    }

    /**
     * One setup of `--mode expand-cost`: vertex offload off, vertex offload with the compute dispatch, vertex offload
     * with the vertex-stage variant ([ExpandPass.STAGE_VERTEX]) and the models' vertex writes skipped, 8 s each, in 4
     * rounds whose order rotates, so that every condition comes first once (the laptop's clocks drift within a round).
     * Reports the frame times, the GPU time per frame, the stage timers and [ExpandProfile]'s CPU time per step. Each
     * condition is logged, so that a driver's own log (Mesa's `INTEL_DEBUG=submit`) can be split by it.
     */
    private suspend fun SequenceScope<Wait>.recordExpand(
        minecraft: Minecraft,
        scene: String,
        setup: String,
        conditions: List<ExpandCondition> = COST_CONDITIONS
    ) {
        yield(ticks(10 * TICKS_PER_SECOND))
        Sections.forceTimers = true
        val names = conditions.map { it.name }
        val rounds = maxOf(names.size, 4)
        val samples = 8
        val sums = Array(names.size) { DoubleArray(Sections.COUNT) }
        val steps = Array(names.size) { DoubleArray(ExpandProfile.COUNT) }
        val frameMs = DoubleArray(names.size)
        val passes = DoubleArray(names.size)
        val gpuMs = DoubleArray(names.size)
        val passUs = DoubleArray(names.size)
        val mhz = DoubleArray(names.size)
        val runFrames = Array(names.size) { ArrayList<Double>() }
        val taken = Array(names.size) { DoubleArray(2) }
        val clockFile = MachineState.SYSTEM.gpuClockFile()
        val partsBefore = config.offload.enabled
        val itemsBefore = config.offload.items
        val forcedBefore = ExpandPass.forcedStage
        for (run in 0 until names.size * rounds) {
            val condition = (run + run / names.size % names.size) % names.size
            val settings = conditions[condition]
            config.offload.enabled = settings.parts
            config.offload.items = settings.items
            ExpandPass.forcedStage = settings.stage
            ModuleStates.refresh("self-check")
            Sections.skipModelVertices = settings.skipVertices
            Mobium.LOGGER.info("Mobium self-check: expand-cost {}, {}, round {}", setup, names[condition], run / names.size + 1)
            yield(ticks(2 * TICKS_PER_SECOND))
            ExpandProfile.reset()
            ExpandProfile.enabled = true
            val framesBefore = Sections.frame
            val start = System.nanoTime()
            repeat(samples) {
                yield(ticks(TICKS_PER_SECOND))
                for (i in 0 until Sections.COUNT) sums[condition][i] += Sections.averageMillis(i) / (samples * rounds)
                if (clockFile != null) mhz[condition] += MachineState.readClock(clockFile).toDouble() / (samples * rounds)
                taken[condition][0] += PartTransform.lastParts.toDouble() / (samples * rounds)
                taken[condition][1] += PartTransform.lastItems.toDouble() / (samples * rounds)
            }
            val frames = (Sections.frame - framesBefore).toDouble()
            val runMs = (System.nanoTime() - start) / 1e6 / frames
            runFrames[condition] += runMs
            frameMs[condition] += runMs / rounds
            ExpandProfile.enabled = false
            for (i in 0 until ExpandProfile.COUNT) steps[condition][i] += ExpandProfile.nanos[i] / 1e3 / frames / rounds
            passes[condition] += ExpandProfile.passes / frames / rounds
            if (ExpandProfile.gpuFrames > 0) gpuMs[condition] += ExpandProfile.gpuNanos / 1e6 / ExpandProfile.gpuFrames / rounds
            if (ExpandProfile.passGpuFrames > 0) passUs[condition] += ExpandProfile.passGpuNanos / 1e3 / ExpandProfile.passGpuFrames / rounds
        }
        Mobium.LOGGER.info("Mobium self-check: expand-cost {} done", setup)
        Sections.skipModelVertices = false
        Sections.forceTimers = false
        config.offload.enabled = partsBefore
        config.offload.items = itemsBefore
        ExpandPass.forcedStage = forcedBefore
        ModuleStates.refresh("self-check")
        val window = minecraft.window
        for ((index, name) in names.withIndex()) {
            results += String.format(
                Locale.ROOT, "NOTE %s, setup %s, %s, window %dx%d: frame %.3f ms (rounds %s), GPU %.3f ms at %.0f MHz, " +
                    "expand passes on the GPU %.1f µs, vertex offload took %.0f parts and %.0f item runs per frame | ",
                scene, setup, name, window.width, window.height, frameMs[index],
                runFrames[index].joinToString(" ") { String.format(Locale.ROOT, "%.3f", it) }, gpuMs[index], mhz[index],
                passUs[index], taken[index][0], taken[index][1]
            ) +
                Sections.NAMES.indices.filter { sums[index][it] > 0.0005 }
                    .joinToString { String.format(Locale.ROOT, "%s %.3f", Sections.NAMES[it], sums[index][it]) } +
                String.format(Locale.ROOT, " | µs per frame: %.2f expand passes, ", passes[index]) +
                ExpandProfile.NAMES.indices.joinToString { String.format(Locale.ROOT, "%s %.1f", ExpandProfile.NAMES[it], steps[index][it]) }
        }
        check("expand-cost, setup $setup: every condition measured", frameMs.all { it > 0.0 })
    }

    private class ExpandCondition(
        val name: String,
        val parts: Boolean,
        val stage: Int = ExpandPass.STAGE_COMPUTE,
        val skipVertices: Boolean = false,
        val items: Boolean = true
    )

    private val COST_CONDITIONS = listOf(
        ExpandCondition("Vertex offload off", parts = false),
        ExpandCondition("compute", parts = true),
        ExpandCondition("vertex stage", parts = true, stage = ExpandPass.STAGE_VERTEX),
        ExpandCondition("no vertices", parts = false, skipVertices = true)
    )

    private val STAGES = listOf(
        ExpandCondition("compute", parts = true),
        ExpandCondition("vertex stage", parts = true, stage = ExpandPass.STAGE_VERTEX)
    )

    /**
     * Vertex offload's items (`offload.items`) off and on, in the vertex stage, which A and C use without a shader
     * pack.
     */
    private val ITEMS = listOf(
        ExpandCondition("Vertex offload off", parts = false),
        ExpandCondition("items off", parts = true, stage = ExpandPass.STAGE_VERTEX, items = false),
        ExpandCondition("items on", parts = true, stage = ExpandPass.STAGE_VERTEX)
    )

    /**
     * `--mode offload`: vertex offload in `mob_pen_live` and `part_gallery` with the models of the four benchmark
     * setups (vanilla, with the first shader pack, with the pack and Fresh Animations, with Fresh Animations), the
     * last two also with EMF's Sodium vertex writer off. In each: the GPU's vertices against the CPU's for every part
     * it takes over ([OffloadValidation], byte for byte), then Mobium's picture against vanilla's behind a pause
     * screen, and two vanilla frames as the floor. Last, the GPU check of normal play ([gpuCheck]).
     */
    private fun offload(minecraft: Minecraft) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        applyConfig(Config())
        minecraft.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF)
        minecraft.options.enableVsync().set(false)
        // The enchantment glint scrolls with the wall clock (TextureTransform.setupGlintTexturing), also while paused,
        // so two frames differ on the gallery's enchanted items whoever draws them. At speed 0 it stands still.
        minecraft.options.glintSpeed().set(0.0)
        minecraft.createWorldOpenFlows().openWorld(WORLD) { }
        yield(until("world loaded", 180) { minecraft.level != null && minecraft.player != null && minecraft.gui.screen() == null })
        yield(ticks(40))
        minecraft.options.cloudStatus().set(CloudStatus.OFF)
        if (!minecraft.gui.hud.isHidden) minecraft.gui.hud.toggle()
        check("Vertex offload active", ModuleStates.isActive(Module.VERTEX_OFFLOAD), ModuleStates.status(Module.VERTEX_OFFLOAD).describe())
        val vulkan = Capabilities.current?.backend == GraphicsBackend.VULKAN
        results += "NOTE expand pass: ${ExpandPass.describeChoice()}" + if (vulkan) " | Vulkan: ${VulkanSupport.describe()}" else ""
        // -Pmobium.offloadArithmetic=integer (self_check.py --arithmetic integer): as on a GPU without 64-bit floats.
        if (ExpandPass.integerOnly) {
            check(
                "integer arithmetic only, as on a GPU without 64-bit floats in shaders",
                !ExpandPass.doubles && !(vulkan && VulkanSupport.float64), ExpandPass.describeChoice()
            )
        }
        val repository = minecraft.resourcePackRepository
        repository.reload()
        val fresh = repository.availableIds.firstOrNull { "fresh" in it.lowercase(Locale.ROOT) }
        // The four benchmark setups' models in turn: A (vanilla models), B (with the shader pack), D (and Fresh
        // Animations), C (Fresh Animations without the pack). In each the mob pens and the part gallery.
        partsScenes(minecraft, "vanilla models")
        /*? if fabric {*/
        val pack = if (ShaderPackCheck.available) ShaderPackCheck.firstPack() else null
        /*?} else {*/
        /*// Iris 1.11.7 on NeoForge crashes with Complementary Reimagined r5.9.3 (see inWorld). Vitrail loads it.
        val pack: String? = if (ShaderPackCheck.vitrail) ShaderPackCheck.firstPack() else null
        *//*?}*/
        var restorePack: (() -> Unit)? = null
        if (pack == null) {
            results += "NOTE no shader pack (none in shaderpacks/, NeoForge, or Iris not running), the shader pack checks were skipped"
        } else {
            restorePack = ShaderPackCheck.select(pack, mapOf("TAA_DEFINE" to "0", "CLOUD_SPEED_MULT" to "0"))
            yield(until("shader pack $pack in use", 120) { ShaderPackCheck.inUse() })
            yield(ticks(5 * TICKS_PER_SECOND))
            partsScenes(minecraft, "vanilla models, shader pack")
        }
        if (fresh == null) {
            results += "NOTE no Fresh Animations zip in resourcepacks/, the Fresh Animations checks were skipped"
        } else {
            repository.addPack(fresh)
            minecraft.options.updateResourcePacks(repository)
            yield(ticks(10))
            yield(until("resource pack $fresh loaded", 120) { minecraft.gui.overlay() == null })
            yield(ticks(5 * TICKS_PER_SECOND))
            if (restorePack != null) {
                partsScenes(minecraft, "Fresh Animations, shader pack")
                withoutEmfWriter(minecraft, "Fresh Animations, shader pack")
            }
        }
        if (restorePack != null) {
            restorePack()
            yield(until("shader pack off", 120) { !ShaderPackCheck.inUse() })
            yield(ticks(3 * TICKS_PER_SECOND))
        }
        if (fresh != null) {
            partsScenes(minecraft, "Fresh Animations")
            withoutEmfWriter(minecraft, "Fresh Animations")
            repository.removePack(fresh)
            minecraft.options.updateResourcePacks(repository)
            yield(ticks(10))
            yield(until("resource pack $fresh removed", 120) { minecraft.gui.overlay() == null })
        }
        loadChecks(minecraft)
        gpuCheck(minecraft)
        applyConfig(saved)
        minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
        yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        finish(minecraft)
    }

    /** `--mode load`: the mob pens and the part gallery with vanilla's models, then [loadChecks]. */
    private fun load(minecraft: Minecraft) = sequence {
        snapshotOptions(minecraft)
        titleScreen(minecraft)
        val saved = config.deepCopy()
        applyConfig(Config())
        minecraft.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF)
        minecraft.options.enableVsync().set(false)
        minecraft.options.glintSpeed().set(0.0)
        minecraft.createWorldOpenFlows().openWorld(WORLD) { }
        yield(until("world loaded", 180) { minecraft.level != null && minecraft.player != null && minecraft.gui.screen() == null })
        yield(ticks(40))
        minecraft.options.cloudStatus().set(CloudStatus.OFF)
        if (!minecraft.gui.hud.isHidden) minecraft.gui.hud.toggle()
        partsScenes(minecraft, "vanilla models")
        loadChecks(minecraft)
        applyConfig(saved)
        minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE)
        yield(until("back on the title screen", 120) { minecraft.level == null && minecraft.gui.screen() is TitleScreen })
        finish(minecraft)
    }

    /**
     * What other mods may do to vertex offload: a screen that draws hundreds of new item icons in one frame, each with
     * an expand pass of its own, and storage buffers bound where the expand pass binds its own. With
     * `-Pmobium.tinyReserves` everything Mobium reserves starts at its smallest, so every scene goes through growing.
     */
    private suspend fun SequenceScope<Wait>.loadChecks(minecraft: Minecraft) {
        if (!buildScene(minecraft, MOB_SCENE)) return
        if (Capabilities.current?.backend == GraphicsBackend.OPENGL) {
            for (stage in intArrayOf(ExpandPass.STAGE_VERTEX, ExpandPass.STAGE_COMPUTE)) {
                if (stage == ExpandPass.STAGE_VERTEX && !ExpandPass.vertexStores) continue
                ExpandPass.forcedStage = stage
                val foreign = ForeignStorageBuffers()
                foreign.bind()
                yield(ticks(5))
                val problem = foreign.problem()
                foreign.delete()
                check("another mod's storage buffers stay bound, ${ExpandPass.stageName(stage, ExpandPass.arithmetic)}", problem == null, problem ?: "")
            }
            ExpandPass.forcedStage = -1
            /*? if fabric {*/
            val pack = if (ShaderPackCheck.available) ShaderPackCheck.firstPack() else null
            /*?} else {*/
            /*val pack: String? = null
            *//*?}*/
            if (pack == null) {
                results += "NOTE no shader pack (none in shaderpacks/, NeoForge, or Iris not running), its storage buffers were not checked"
            } else {
                // Complementary's world space reflections keep their data in the pack's storage buffer 0.
                val restore = ShaderPackCheck.select(pack, mapOf("COLORED_LIGHTING" to "128", "WORLD_SPACE_REFLECTIONS" to "1"))
                yield(until("shader pack $pack in use", 120) { ShaderPackCheck.inUse() })
                yield(ticks(3 * TICKS_PER_SECOND))
                val buffer = GL30C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, 0)
                check("the shader pack keeps its storage buffer 0", buffer != 0 && ExpandPass.lastPasses > 0, "buffer $buffer, ${ExpandPass.lastPasses} expand passes in the last frame")
                restore()
                yield(until("shader pack off", 120) { !ShaderPackCheck.inUse() })
                yield(ticks(TICKS_PER_SECOND))
            }
        }
        OffloadValidation.reset()
        PartTransform.validating = true
        minecraft.gui.setScreen(IconFloodScreen(0))
        yield(ticks(10))
        PartTransform.validating = false
        yield(upTo("validation read-backs", 5) { OffloadValidation.settled })
        check(
            "${IconFloodScreen.ICONS} new item icons in one frame: GPU vertices equal the CPU's",
            OffloadValidation.compared > 0 && OffloadValidation.mismatched == 0L && OffloadValidation.unmatchedParts == 0,
            OffloadValidation.summary()
        )
        screenshot(minecraft, "icon-flood")
        yield(until("screenshot icon-flood", 10) { shotDone })
        minecraft.gui.setScreen(IconFloodScreen(IconFloodScreen.ICONS))
        yield(ticks(10))
        minecraft.gui.setScreen(null)
        yield(ticks(TICKS_PER_SECOND))
        check("a frame had ${IconFloodScreen.MIN_PASSES} expand passes", ExpandPass.peakPasses >= IconFloodScreen.MIN_PASSES, "at most ${ExpandPass.peakPasses}")
        val status = ModuleStates.status(Module.VERTEX_OFFLOAD)
        check("vertex offload is still on after the icons", ModuleStates.isActive(Module.VERTEX_OFFLOAD), status.describe())
        if (Reserve.tiny) check("tiny reserves: the mesh pool filled up and started over", MeshPool.resets > 0, "${MeshPool.resets} times")
    }

    /**
     * Mobium's picture against vanilla's like [comparePair], but with the game paused behind a screen that draws
     * nothing ([StillScreen]): Fresh Animations' animations run on EMF's frame time, which only stops while the game is
     * paused (docs/vanilla-notes.md §16, *Where EMF animates*). First two vanilla frames show
     * what changes on its own. Where nothing does, Mobium's picture must match exactly. A shader pack can still change
     * a few thousand pixels from frame to frame in some scenes (Complementary in the part gallery, with identical
     * vertices). There Mobium's picture may differ from vanilla's by at most twice that floor.
     */
    private suspend fun SequenceScope<Wait>.comparePaused(minecraft: Minecraft, name: String, file: String) {
        minecraft.gui.setScreen(StillScreen())
        yield(until("game paused ($name)", 10) { minecraft.isPaused })
        yield(ticks(TICKS_PER_SECOND))
        KeyMapping.click(MobiumKeys.AB_TOGGLE.defaultKey)
        yield(ticks(TICKS_PER_SECOND / 2))
        val floorPair = Validation.capturePair(toggle = false)
        yield(until("noise pictures ($name)", 10) { floorPair.done })
        var floor: Validation.FrameDiff? = null
        val first = floorPair.first
        val second = floorPair.second
        if (first != null && second != null) {
            floor = Validation.compare(first, second)
            results += "NOTE $name, two vanilla frames: $floor"
            if (!floor.identical) second.writeToFile(directory.resolve("screenshots").resolve("$file-vanilla2.png"))
            first.close()
            second.close()
        }
        KeyMapping.click(MobiumKeys.AB_TOGGLE.defaultKey)
        yield(ticks(TICKS_PER_SECOND / 2))
        val pair = Validation.capturePair()
        yield(until("pictures ($name)", 10) { pair.done })
        val mobium = pair.first
        val vanilla = pair.second
        if (mobium == null || vanilla == null || floor == null) {
            check("$name: pictures taken", false)
        } else {
            mobium.writeToFile(directory.resolve("screenshots").resolve("$file-mobium.png"))
            vanilla.writeToFile(directory.resolve("screenshots").resolve("$file-vanilla.png"))
            val diff = Validation.compare(mobium, vanilla)
            if (floor.identical) {
                check("$name: Mobium and vanilla pictures match", diff.identical, "$diff")
            } else {
                val withinNoise = diff.changed <= 2 * floor.changed && diff.differing <= 2 * floor.differing + 10
                check("$name: Mobium and vanilla pictures match within the frame-to-frame noise", withinNoise, "$diff, noise $floor")
            }
            mobium.close()
            vanilla.close()
        }
        minecraft.gui.setScreen(null)
        yield(ticks(TICKS_PER_SECOND))
    }

    /** A pause screen that draws nothing: the game pauses, the world stays visible and unblurred. */
    private class StillScreen : Screen(Component.empty()) {
        //? if >=26.4 {
        /*override fun extractRenderState(graphics: GuiGraphicsExtractor) {}

        override fun extractBackground(graphics: GuiGraphicsExtractor) {}
        *///?} else {
        override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {}

        override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {}
        //?}
    }

    /** The mob pens and the part gallery: [validateParts] and [comparePaused] in each. */
    private suspend fun SequenceScope<Wait>.partsScenes(minecraft: Minecraft, setup: String) {
        for ((scene, file) in listOf(MOB_SCENE to "pens", PART_GALLERY to "gallery")) {
            if (!buildScene(minecraft, scene)) continue
            val name = "$setup, $scene"
            // While a pack draws through Vitrail, builders have its entity format, which vertex offload leaves to the
            // CPU (docs/vanilla-notes.md §27): no part may be taken there.
            val vitrailPack = ShaderPackCheck.vitrail && ShaderPackCheck.inUse()
            // Both stages where the GPU has the vertex stage (which one runs depends on the shader pack), compute else.
            // Each with both arithmetics where shaders have 64-bit floats (which one runs depends on the GPU), with
            // integers else.
            for (stage in intArrayOf(ExpandPass.STAGE_VERTEX, ExpandPass.STAGE_COMPUTE)) {
                if (stage == ExpandPass.STAGE_VERTEX && !ExpandPass.vertexStores) continue
                for (arithmetic in intArrayOf(ExpandPass.ARITHMETIC_DOUBLE, ExpandPass.ARITHMETIC_INTEGER)) {
                    if (arithmetic == ExpandPass.ARITHMETIC_DOUBLE && !ExpandPass.doubles) continue
                    ExpandPass.forcedStage = stage
                    ExpandPass.forcedArithmetic = arithmetic
                    val variant = ExpandPass.stageName(stage, arithmetic)
                    validateParts("$name, $variant", expectParts = !vitrailPack)
                    // With no part taken the expand pass does not run, so lastStage and lastArithmetic are stale.
                    if (vitrailPack) continue
                    check("parts, $name, $variant: the expand pass ran as asked", ExpandPass.lastStage == stage && ExpandPass.lastArithmetic == arithmetic,
                        ExpandPass.stageName(ExpandPass.lastStage, ExpandPass.lastArithmetic))
                }
            }
            if (vitrailPack) {
                check("parts, $name: no part taken in Vitrail's vertex format", OffloadValidation.compared == 0L, OffloadValidation.summary() + " | " + PartTransform.debugLine())
            }
            ExpandPass.forcedStage = -1
            ExpandPass.forcedArithmetic = -1
            comparePaused(minecraft, "parts: $name", "parts-${file}-${setup.replace(", ", "-").replace(' ', '-')}")
        }
    }

    /**
     * [partsScenes] once more with EMF's Sodium vertex writer switched off by its setting, where EMF has it and it is
     * on: its cubes are then written vertex by vertex again (docs/vanilla-notes.md §31).
     */
    private suspend fun SequenceScope<Wait>.withoutEmfWriter(minecraft: Minecraft, setup: String) {
        if (!Compat.isLoaded(CompatMod.EMF)) return
        if (!EmfCompat.sodiumWriterOn()) {
            results += "NOTE $setup: EMF's Sodium vertex writer absent or off, its off checks were skipped"
            return
        }
        EmfCompat.setSodiumWriting(false)
        check("$setup: EMF's Sodium vertex writer off", !EmfCompat.sodiumWriterOn())
        partsScenes(minecraft, "$setup, EMF writer off")
        EmfCompat.setSodiumWriting(true)
    }

    /**
     * Vertex offload's GPU check in normal play ([OffloadCheck]): it compared parts in the setups before without
     * finding a difference. Then `/mobium debug gpucheck` makes it find one in the mob pens, as on a driver that rounds
     * otherwise: the CPU's vertices replace the GPU's in that frame, vertex offload switches off with one toast, and
     * Mobium's picture matches vanilla's. Last in `--mode offload`, since the module stays off until restart.
     */
    private suspend fun SequenceScope<Wait>.gpuCheck(minecraft: Minecraft) {
        val line = debugLines().firstOrNull { "GPU check" in it } ?: "no F3 line"
        check(
            "GPU check compared parts in normal play, no difference",
            OffloadCheck.checkedParts > 0 && OffloadCheck.failures == 0 && ModuleStates.isActive(Module.VERTEX_OFFLOAD), line
        )
        if (!buildScene(minecraft, MOB_SCENE)) return
        OffloadValidation.reset()
        minecraft.player?.connection?.sendUnattendedCommand("mobium debug gpucheck", null)
        yield(ticks(10))
        val status = ModuleStates.status(Module.VERTEX_OFFLOAD)
        check(
            "a GPU difference switches vertex offload off",
            status.reason == OffReason.FAILED && "differ" in status.detail && !PartTransform.active, status.describe()
        )
        check(
            "the frame with the difference got the CPU's vertices",
            OffloadValidation.repaired > 0 && OffloadValidation.unrepaired == 0L,
            "${OffloadValidation.repaired} vertices repaired, ${OffloadValidation.unrepaired} still differing"
        )
        val toasts = failureToasts(minecraft.gui.toastManager())
        check("one failure toast for the GPU difference", toasts == 1, "$toasts toasts")
        comparePaused(minecraft, "parts: after a GPU difference", "parts-gpu-difference")
    }

    /** One second of [OffloadValidation] over everything vertex offload takes over. */
    private suspend fun SequenceScope<Wait>.validateParts(name: String, expectParts: Boolean) {
        OffloadValidation.reset()
        PartTransform.validating = true
        yield(ticks(TICKS_PER_SECOND))
        PartTransform.validating = false
        // On Vulkan the last frames' comparisons arrive once the GPU is done with them.
        yield(upTo("validation read-backs", 5) { OffloadValidation.settled })
        val passed = OffloadValidation.mismatched == 0L && OffloadValidation.unmatchedParts == 0 &&
            (OffloadValidation.compared > 0 || !expectParts)
        check("parts, $name: GPU vertices equal the CPU's", passed, OffloadValidation.summary() + " | " + PartTransform.debugLine() +
            OffloadValidation.reports.joinToString("") { " | $it" })
    }

    /**
     * NeoForge stops on "Mods loaded with warnings" until someone presses "Proceed to main menu". This presses it
     * (through the screen's private task) and notes it in the report. The warnings themselves are in the log.
     */
    private fun continueAfterLoadingWarnings(screen: Screen) {
        val task = screen.javaClass.getDeclaredField("nextScreenTask").apply { isAccessible = true }.get(screen) as Runnable
        results += "NOTE the loader showed mod loading warnings (see the log) and the check continued"
        task.run()
    }

    // region settings

    private suspend fun SequenceScope<Wait>.openSettingsThroughLoader(minecraft: Minecraft) {
        val title = minecraft.gui.screen() ?: TitleScreen()
        /*? if fabric {*/
        minecraft.gui.setScreen(ModMenuImpl().modConfigScreenFactory.create(title))
        yield(ticks(5))
        check("Mod Menu opens the settings", minecraft.gui.screen() is MobiumSettingsScreen, "${minecraft.gui.screen()}")
        /*?} else {*/
        /*val modList = ModListScreen.create(title)
        minecraft.gui.setScreen(modList)
        yield(ticks(10))
        widgets(modList).filterIsInstance<EditBox>().firstOrNull()?.value = "mobium"
        yield(ticks(5))
        val list = widgets(modList).filterIsInstance<AbstractSelectionList<*>>().firstOrNull()
        val entry = list?.children()?.firstOrNull()
        if (list != null && entry != null) {
            // Entry is protected, so select through the public setSelected(E), as a click on the row does.
            AbstractSelectionList::class.java.methods.first { it.name == "setSelected" && it.parameterCount == 1 }.invoke(list, entry)
        }
        yield(ticks(5))
        screenshot(minecraft, "neoforge-mod-list")
        yield(until("screenshot neoforge-mod-list", 10) { shotDone })
        val configButton = widgets(modList).filterIsInstance<Button>().firstOrNull {
            (it.message.contents as? TranslatableContents)?.key == "neoforge.screen.mods.button.config"
        }
        check("mod list has an active Config button for Mobium", configButton?.active == true, "button: $configButton, entry: $entry")
        configButton?.onPress(MouseButtonInfo(0, 0))
        yield(ticks(5))
        check("the Config button opens the settings", minecraft.gui.screen() is MobiumSettingsScreen, "${minecraft.gui.screen()}")
        *//*?}*/
    }

    /** Screenshots of the whole list and a check that no visible text is an untranslated key. */
    private suspend fun SequenceScope<Wait>.settingsPages(minecraft: Minecraft, language: String) {
        val screen = minecraft.gui.screen()
        if (screen !is MobiumSettingsScreen) {
            check("settings screen ($language)", false, "open screen is $screen")
            return
        }
        val texts = ArrayList<String>()
        for (page in 0..3) {
            yield(ticks(5))
            texts += widgetTexts(screen)
            screenshot(minecraft, "settings-$language-$page")
            yield(until("screenshot settings-$language-$page", 10) { shotDone })
            screen.mouseScrolled(screen.width / 2.0, screen.height / 2.0, 0.0, -6.0)
        }
        val raw = texts.filter { "mobium." in it || "key.mobium" in it }
        check("settings texts translated ($language)", raw.isEmpty() && texts.size > 20, "${texts.size} texts, raw keys: $raw")
        // A cycle button adds its caption itself. A label that adds it too reads "Preset: Preset: Off".
        val doubled = texts.filter { text ->
            val caption = text.substringBefore(": ", "")
            caption.isNotEmpty() && text.removePrefix("$caption: ").startsWith("$caption: ")
        }
        check("settings captions shown once ($language)", doubled.isEmpty(), doubled.joinToString(" | "))
    }

    /** Escape keeps a change, Cancel drops it, and the A/B key does nothing while Mobium is off in the settings. */
    private suspend fun SequenceScope<Wait>.closeSettings(minecraft: Minecraft) {
        val before = config.deepCopy()
        for (cancel in listOf(false, true)) {
            val screen = MobiumSettingsScreen(TitleScreen())
            minecraft.gui.setScreen(screen)
            yield(ticks(5))
            val texts = widgetTexts(screen)
            val switch = widgets(screen).filterIsInstance<AbstractButton>().firstOrNull { it.message.string == "Mobium: ON" }
            check("settings have the Mobium switch", switch != null, texts.take(6).joinToString(" | "))
            switch?.onPress(MouseButtonInfo(0, 0))
            if (cancel) {
                val button = widgets(screen).filterIsInstance<Button>().firstOrNull {
                    (it.message.contents as? TranslatableContents)?.key == "gui.cancel"
                }
                check("settings have a Cancel button", button != null, texts.joinToString(" | "))
                button?.onPress(MouseButtonInfo(0, 0))
            } else {
                //? if >=26.4 {
                /*screen.keyPressed(KeyEvent(InputConstants.KEY_ESCAPE, 0, 0, false))
                *///?} else {
                screen.keyPressed(KeyEvent(InputConstants.KEY_ESCAPE, 0, 0))
                //?}
            }
            yield(ticks(5))
            val closed = minecraft.gui.screen() !is MobiumSettingsScreen
            if (cancel) {
                check("Cancel drops the change", closed && config == before && savedConfig() == before, "config: $config")
            } else {
                check(
                    "Escape saves the change",
                    closed && !config.enabled && !savedConfig().enabled &&
                        ModuleStates.status(Module.STATIC_CACHE).reason == OffReason.GLOBAL_SWITCH,
                    ModuleStates.status(Module.STATIC_CACHE).describe()
                )
                val message = AbToggle.toggle()
                check(
                    "A/B key says Mobium is off in the settings",
                    (message.contents as? TranslatableContents)?.key == "mobium.ab.global_off" && !AbToggle.mobiumOff,
                    message.string
                )
                applyConfig(before)
            }
        }
    }

    private suspend fun SequenceScope<Wait>.setLanguage(minecraft: Minecraft, code: String) {
        minecraft.languageManager.setSelected(code)
        minecraft.options.languageCode = code
        val reload = minecraft.reloadResourcePacks()
        yield(until("language $code loaded", 120) { reload.isDone && minecraft.gui.overlay() == null })
        yield(ticks(5))
    }

    private suspend fun SequenceScope<Wait>.sodiumPages(minecraft: Minecraft) {
        val pages = SodiumCheck.mobiumPages()
        check("Sodium lists Mobium's pages", pages.isNotEmpty(), SodiumCheck.describe())
        if (pages.isEmpty()) return
        val expected = listOf("mobium.settings.general", "mobium.module.static_cache", "mobium.module.vertex_offload")
            .map { Component.translatable(it).string }
        val names = pages.map(SodiumCheck::pageName)
        check("Sodium pages are the settings sections", names == expected, names.joinToString(" | "))
        for ((index, page) in pages.withIndex()) {
            minecraft.gui.setScreen(SodiumCheck.screen(TitleScreen(), page))
            yield(ticks(10))
            val shot = "sodium-page-${index + 1}"
            screenshot(minecraft, shot)
            yield(until("screenshot $shot", 10) { shotDone })
        }
        check("Sodium option names translated", SodiumCheck.optionNames().none { "mobium." in it }, SodiumCheck.optionNames().joinToString(" | "))

        // Apply through Sodium's own path, as its Apply button does: the binding writes the config, the storage
        // handler saves it and re-resolves the modules.
        SodiumCheck.setAndApply(Identifier.fromNamespaceAndPath(Mobium.MOD_ID, "enabled"), false)
        check(
            "Sodium Apply switches Mobium off",
            !config.enabled && ModuleStates.status(Module.STATIC_CACHE).reason == OffReason.GLOBAL_SWITCH && !savedConfig().enabled,
            ModuleStates.status(Module.STATIC_CACHE).describe()
        )
        SodiumCheck.setAndApply(Identifier.fromNamespaceAndPath(Mobium.MOD_ID, "enabled"), true)
        check("Sodium Apply switches Mobium on", config.enabled && ModuleStates.isActive(Module.STATIC_CACHE) && savedConfig().enabled)
    }

    /** What the settings screens saved is what the next start loads. */
    private fun persistence() {
        val changed = config.deepCopy().also {
            it.cache.memoryBudgetMb = 256
            it.cache.types.signs = false
        }
        applyConfig(changed)
        val loaded = savedConfig()
        check("settings are saved", loaded == changed, "loaded: $loaded")
        applyConfig(changed.deepCopy().also {
            it.cache.memoryBudgetMb = CacheConfig.DEFAULT_MEMORY_BUDGET_MB
            it.cache.types.signs = true
        })
    }

    private fun savedConfig(): Config = loadConfig<Config>()

    // endregion

    // region world

    private suspend fun SequenceScope<Wait>.inWorld(minecraft: Minecraft, galleryOnly: Boolean = false) {
        minecraft.createWorldOpenFlows().openWorld(WORLD) { }
        yield(until("world loaded", 180) { minecraft.level != null && minecraft.player != null && minecraft.gui.screen() == null })
        yield(ticks(40))
        // Drifting clouds move in every scene. Without them two pictures of the same frame state match. Restored with
        // the other options at the end.
        minecraft.options.cloudStatus().set(CloudStatus.OFF)
        // Particles (the ender chest's) move between two pictures. Restored at the end too.
        minecraft.options.particles().set(ParticleStatus.MINIMAL)
        // With vsync each swap waits for the compositor, which throttles a window behind others (Wayland: ~17 FPS), and
        // waits counted in frames (the cache's pauses, its sweep) and same-tick picture pairs need the frame rate.
        minecraft.options.enableVsync().set(false)
        val hud = minecraft.gui.hud
        if (!hud.isHidden) hud.toggle()

        if (!buildScene(minecraft, GALLERY)) return
        gallery(minecraft)
        if (galleryOnly) return

        if (!buildScene(minecraft, SCENE)) return
        minecraft.gui.hud.chat.clearMessages(false)
        yield(ticks(TICKS_PER_SECOND))

        check("static cache active", StaticCache.active && ModuleStates.isActive(Module.STATIC_CACHE), ModuleStates.status(Module.STATIC_CACHE).describe())
        check(
            "chests and signs cached",
            StaticCache.cachedCount(Lids.key) == CHESTS && StaticCache.cachedCount(Signs.key) == SIGNS,
            StaticCache.debugLine() + if (StaticCache.cachedCount(Lids.key) == CHESTS) "" else " | " + StaticCache.describeEntries(Pots.key, 2)
        )
        capture(minecraft)
        yield(until("capture Mobium picture", 10) { captured != null })
        val mobiumImage = takeCapture("capture-mobium")

        // A/B key: pressed through its key mapping, like the keyboard does.
        KeyMapping.click(MobiumKeys.AB_TOGGLE.defaultKey)
        yield(ticks(TICKS_PER_SECOND))
        check(
            "A/B key switches to vanilla",
            AbToggle.mobiumOff && !StaticCache.active && ModuleStates.status(Module.STATIC_CACHE).reason == OffReason.AB_TOGGLE,
            ModuleStates.status(Module.STATIC_CACHE).describe()
        )
        capture(minecraft)
        yield(until("capture vanilla picture", 10) { captured != null })
        val vanillaImage = takeCapture("capture-vanilla")
        compare("Mobium and vanilla pictures match", mobiumImage, vanillaImage)
        hud.toggle()
        yield(ticks(3))
        screenshot(minecraft, "ab-vanilla")
        yield(until("screenshot ab-vanilla", 10) { shotDone })
        hud.toggle()

        KeyMapping.click(MobiumKeys.AB_TOGGLE.defaultKey)
        yield(ticks(TICKS_PER_SECOND))
        check("A/B key switches back", !AbToggle.mobiumOff && StaticCache.active, ModuleStates.status(Module.STATIC_CACHE).describe())
        yield(ticks(2 * TICKS_PER_SECOND))
        capture(minecraft)
        yield(until("capture Mobium picture again", 10) { captured != null })
        compare("Mobium picture after A/B matches vanilla", takeCapture("capture-mobium-again"), vanillaImage)

        // Cached objects are drawn from camera-relative vertices: a moved camera rewrites every visible bucket, and at
        // render distance 2 the chest wall stands in the fog band at the end of the render distance, where fog taken
        // from section-local positions would be visibly off.
        val scenePlayer = checkNotNull(minecraft.player)
        val x = scenePlayer.x
        val y = scenePlayer.y
        val z = scenePlayer.z
        compareView(minecraft, "moved camera") { teleport(minecraft, x - 0.13, y + 1.25, z - 4.21, -12.5f, 14f) }
        compareView(minecraft, "render distance fog") {
            teleport(minecraft, x, y, z, 0f, 10f)
            minecraft.options.renderDistance().set(2)
        }
        minecraft.options.renderDistance().set(renderDistanceBefore)
        yield(until("world settled again", 120) { SceneBuilder.isQuiet(minecraft) })
        yield(ticks(TICKS_PER_SECOND))

        // The dev command for any still scene: the same frame pair, reported in chat. Sky and fog keep
        // easing for a few seconds after the render distance changed, so wait for that first.
        yield(ticks(5 * TICKS_PER_SECOND))
        serverCommand(minecraft, "tick freeze")
        yield(ticks(TICKS_PER_SECOND / 2))
        val before = Validation.lastResult
        checkNotNull(minecraft.player).connection.sendUnattendedCommand("mobium debug validate", null)
        yield(until("/mobium debug validate reports", 10) { Validation.lastResult !== before })
        val validated = Validation.lastResult
        check("/mobium debug validate: identical", validated?.identical == true, "$validated")
        serverCommand(minecraft, "tick unfreeze")
        yield(ticks(TICKS_PER_SECOND))

        minecraft.debugEntries.setStatus(ModuleLines.KEY, DebugScreenEntryStatus.ALWAYS_ON)
        hud.toggle()
        yield(ticks(TICKS_PER_SECOND))
        val lines = debugLines()
        check("F3 mobium:modules shows the state", lines.any { "static_cache active" in it }, lines.joinToString(" / "))
        results += "NOTE F3 mobium:modules: ${lines.joinToString(" / ")}"
        screenshot(minecraft, "f3-modules")
        yield(until("screenshot f3-modules", 10) { shotDone })

        // Forced failure through the dev command, twice: one toast only.
        val player = minecraft.player
        player?.connection?.sendUnattendedCommand("mobium debug fail static_cache", null)
        yield(ticks(5))
        player?.connection?.sendUnattendedCommand("mobium debug fail static_cache", null)
        yield(ticks(5))
        val status = ModuleStates.status(Module.STATIC_CACHE)
        check("debug fail switches the static cache off", status.reason == OffReason.FAILED && !StaticCache.active, status.describe())
        check("exactly one failure toast", failureToasts(minecraft.gui.toastManager()) == 1, "${failureToasts(minecraft.gui.toastManager())} toasts")
        yield(ticks(TICKS_PER_SECOND))
        val failedLines = debugLines()
        check("F3 shows the failure", failedLines.any { "static_cache vanilla (failed" in it }, failedLines.joinToString(" / "))
        screenshot(minecraft, "fail-toast")
        yield(until("screenshot fail-toast", 10) { shotDone })
        hud.toggle()
        yield(ticks(TICKS_PER_SECOND))
        capture(minecraft)
        yield(until("capture picture after the failure", 10) { captured != null })
        compare("chests still drawn after the failure (vanilla)", takeCapture("capture-after-failure"), vanillaImage)
        hud.toggle()

        minecraft.debugEntries.setStatus(ModuleLines.KEY, DebugScreenEntryStatus.NEVER)
        mobiumImage.close()
        vanillaImage.close()
    }

    /** Builds a scene of the benchmark datapack and waits until the world has settled. False if that failed. */
    private suspend fun SequenceScope<Wait>.buildScene(minecraft: Minecraft, scene: String): Boolean {
        val scenes = SceneBuilder()
        check("scene $scene build started", scenes.build(minecraft, scene))
        var nextPoll = 0
        yield(until("scene $scene ready", 120) {
            if (++nextPoll % 10 == 0) scenes.poll(minecraft)
            scenes.ready.get() || scenes.missingPack.get()
        })
        if (scenes.missingPack.get() || !scenes.ready.get()) {
            check("benchmark datapack has $scene", false, "copy benchmark/mobium-bench into the world (benchmark/self_check.py does)")
            return false
        }
        yield(ticks(10 * TICKS_PER_SECOND))
        yield(until("world settled ($scene)", 120) { SceneBuilder.isQuiet(minecraft) })
        return true
    }

    /**
     * The gallery: every type the cache handles and the variants its rules tell apart. Checks what is cached, then
     * compares vanilla and Mobium on the whole gallery and after each change the cache has to notice. For the changes
     * the cache stays warm while they happen (the A/B key alone would capture everything from scratch).
     */
    private suspend fun SequenceScope<Wait>.gallery(minecraft: Minecraft) {
        yield(ticks(TICKS_PER_SECOND))
        // 10 lid blocks, 7 skulls (the powered dragon head moves and stays vanilla), 2 pots, 12 signs of which the
        // obfuscated and the sprite one stay vanilla, 3 shelves, of which the compass one may pause while its needle
        // settles.
        val counts = "${StaticCache.cachedCount(Lids.key)} ${StaticCache.cachedCount(Skulls.key)} " +
            "${StaticCache.cachedCount(Pots.key)} ${StaticCache.cachedCount(Signs.key)}"
        check("gallery: chests, skulls, pots, signs cached", counts == "10 7 2 10", "$counts | ${StaticCache.debugLine()}")
        check("gallery: shelves cached", StaticCache.cachedCount(Shelves.key) >= 2, StaticCache.debugLine())
        // The compass in its frame settles for a moment and may pause on vanilla meanwhile.
        yield(upTo("gallery: entities cached", 30) { entityCounts() == GALLERY_ENTITIES })
        check(
            "gallery: item frames, armor stands, displays cached",
            entityCounts() == GALLERY_ENTITIES,
            "${entityCounts()} | ${StaticCache.debugLine()} | " + StaticCache.describeEntries(ItemFrames.key, 7) + " | " +
                StaticCache.describeEntries(ArmorStands.key, 5) + " | " + StaticCache.describeEntries(Displays.key, 6)
        )
        compareView(minecraft, "gallery") { }

        val singleChest = BlockPos(X0 - 8, GROUND, Z0 + 9)
        val enderChest = BlockPos(X0 - 1, GROUND, Z0 + 9)
        effect(minecraft, "gallery: chest opened", 2) { level -> level.blockEvent(singleChest, Blocks.CHEST, 1, 1) }
        effect(minecraft, "gallery: chest closed", 3) { level -> level.blockEvent(singleChest, Blocks.CHEST, 1, 0) }
        effect(minecraft, "gallery: breaking overlay", 1) { level -> level.destroyBlockProgress(BREAKER_ID, enderChest, 5) }
        effect(minecraft, "gallery: breaking overlay gone", 1) { level -> level.destroyBlockProgress(BREAKER_ID, enderChest, -1) }
        // A roof over the single and the double chest cuts their sky light. Block light would not do: vanilla's
        // lightmap flickers block light randomly every client tick (LightmapRenderStateExtractor), so two pictures
        // of block-lit surfaces never match.
        effect(minecraft, "gallery: light changed", 2) {
            serverCommand(minecraft, "fill ${X0 - 9} ${GROUND + 1} ${Z0 + 8} ${X0 - 4} ${GROUND + 1} ${Z0 + 10} minecraft:smooth_stone_slab")
        }
        effect(minecraft, "gallery: sign text changed", 1) {
            serverCommand(minecraft, "data merge block ${X0 - 8} ${GROUND + 1} ${Z0 + 12} {front_text:{messages:[\"Changed\",\"text\",\"\",\"\"]}}")
        }
        effect(minecraft, "gallery: chest turned", 1) {
            serverCommand(minecraft, "setblock ${X0 - 3} $GROUND ${Z0 + 9} minecraft:trapped_chest[facing=east]")
        }
        // Entities whose picture changes while the cache is warm: captured again from the next frame.
        effect(minecraft, "gallery: item frame turned", 1) {
            serverCommand(minecraft, "data merge entity @e[tag=mobium_gallery_frame_plain,limit=1] {ItemRotation:2b}")
        }
        effect(minecraft, "gallery: item frame item swapped", 1) {
            serverCommand(minecraft, "data merge entity @e[tag=mobium_gallery_frame_glow,limit=1] {Item:{id:\"minecraft:carrot\",count:1}}")
        }
        effect(minecraft, "gallery: display moved", 1) {
            serverCommand(minecraft, "execute as @e[tag=mobium_gallery_display_block,limit=1] at @s run tp @s ~0.5 ~ ~")
        }
        effect(minecraft, "gallery: armor stand pose changed", 1) {
            serverCommand(minecraft, "data merge entity @e[tag=mobium_gallery_stand_holding,limit=1] {Pose:{Head:[-20f,-30f,0f]}}")
        }
        yield(upTo("gallery: entities cached again", 30) { entityCounts() == GALLERY_ENTITIES })
        check("gallery: changed entities cached again", entityCounts() == GALLERY_ENTITIES, "${entityCounts()} | ${StaticCache.debugLine()}")
        lightElsewhere(minecraft)
        entityLinks(minecraft)

        if (ShaderPackCheck.vitrail) {
            shaderPack(minecraft)
        } else if (irisRuns()) {
            /*? if fabric {*/
            shaderPack(minecraft)
            /*?} else {*/
            /*// Iris 1.11.7 on NeoForge crashes with Complementary Reimagined r5.9.3 in CenterDepthSampler ("Missing
            // uniform InSampler"), with Mobium switched off as well (`--mode iris-without-mobium`).
            results += "NOTE the shader pack checks are skipped on NeoForge (Iris 1.11.7 crashes there with Complementary, Mobium off or on)"
            *//*?}*/
        }
        if (Compat.isLoaded(CompatMod.EMF)) freshAnimations(minecraft)
    }

    /**
     * Light updates in other sections leave the cached objects on the fast path: a glowstone block 56 blocks west of
     * the gallery (its light reaches no gallery section) switched on and off ten times. A light update anywhere
     * must not send every cached object through the full check: full checks per frame stay as before the toggles (the
     * shelves take it every frame). Then the 600-frame sweep forgets the sections all entries have seen.
     */
    private suspend fun SequenceScope<Wait>.lightElsewhere(minecraft: Minecraft) {
        yield(until("world settled (light elsewhere)", 60) { SceneBuilder.isQuiet(minecraft) })
        val baselineFrame = Sections.frame
        val baselineTotals = StaticCache.totals.copyOf()
        yield(ticks(2 * TICKS_PER_SECOND))
        val baselineFrames = Sections.frame - baselineFrame
        val baselineSlow = StaticCache.totals[1] - baselineTotals[1]
        results += "NOTE frame rate in the gallery: about ${baselineFrames / 2} FPS"

        val startFrame = Sections.frame
        val startTotals = StaticCache.totals.copyOf()
        val far = "${X0 - 56} ${GROUND + 2} ${Z0 + 9}"
        // The sections kept are read every tick: a sweep may already prune them before the toggling ends.
        var kept = 0
        for (i in 0 until 10) {
            serverCommand(minecraft, "setblock $far minecraft:${if (i % 2 == 0) "glowstone" else "air"}")
            yield(Wait("light toggle $i", 4, required = false) {
                kept = maxOf(kept, StaticCache.lightSectionsKept)
                false
            })
        }
        yield(Wait("light toggles settle", TICKS_PER_SECOND, required = false) {
            kept = maxOf(kept, StaticCache.lightSectionsKept)
            false
        })
        val frames = Sections.frame - startFrame
        val slow = StaticCache.totals[1] - startTotals[1]
        val lightUpdates = StaticCache.totals[2] - startTotals[2]
        val extraPerFrame = slow.toDouble() / frames.coerceAtLeast(1) - baselineSlow.toDouble() / baselineFrames.coerceAtLeast(1)
        check(
            "gallery: light updates elsewhere keep the fast path",
            lightUpdates > 0 && extraPerFrame < 0.5,
            String.format(
                Locale.ROOT, "%d light updates, %d full checks in %d frames (before: %d in %d), %+.2f per frame",
                lightUpdates, slow, frames, baselineSlow, baselineFrames, extraPerFrame
            )
        )
        yield(upTo("light sections pruned", 60) { StaticCache.lightSectionsKept < kept })
        check(
            "gallery: the sweep forgets light updates every entry has seen",
            kept > 0 && StaticCache.lightSectionsKept < kept,
            "at most $kept sections kept while toggling, ${StaticCache.lightSectionsKept} after the sweep"
        )
    }

    /** Render states keep a reference to their entity only for the types the cache takes (not the player's). */
    private fun entityLinks(minecraft: Minecraft) {
        val level = minecraft.level ?: return
        val dispatcher = minecraft.entityRenderDispatcher
        val player = checkNotNull(minecraft.player)
        val playerLink = (dispatcher.extractEntity(player, 1f) as EntityStateSource).`mobium$entity`()
        val frame = level.entitiesForRendering().firstOrNull { EntityPolicy.ruleFor(it) === ItemFrames }
        val frameLink = frame?.let { (dispatcher.extractEntity(it, 1f) as EntityStateSource).`mobium$entity`() }
        check(
            "gallery: only cached types' render states keep their entity",
            playerLink == null && frame != null && frameLink === frame,
            "player linked ${playerLink != null}, item frame ${if (frame == null) "missing" else "linked ${frameLink === frame}"}"
        )
    }

    private fun entityCounts(): String = "${StaticCache.cachedCount(ItemFrames.key)} " +
        "${StaticCache.cachedCount(ArmorStands.key)} ${StaticCache.cachedCount(Displays.key)}"

    /**
     * With a Fresh Animations zip in `resourcepacks/`: EMF replaces head models with the pack's, the cache captures
     * them through EMF (models EMF animates stay vanilla), and the picture matches vanilla's.
     */
    private suspend fun SequenceScope<Wait>.freshAnimations(minecraft: Minecraft) {
        val repository = minecraft.resourcePackRepository
        repository.reload()
        val pack = repository.availableIds.firstOrNull { "fresh" in it.lowercase(Locale.ROOT) }
        if (pack == null) {
            results += "NOTE no Fresh Animations zip in resourcepacks/, the Fresh Animations checks were skipped"
            return
        }
        repository.addPack(pack)
        minecraft.options.updateResourcePacks(repository)
        yield(ticks(10))
        yield(until("resource pack $pack loaded", 120) { minecraft.gui.overlay() == null })
        yield(ticks(3 * TICKS_PER_SECOND))
        yield(until("world settled (Fresh Animations)", 60) { SceneBuilder.isQuiet(minecraft) })
        val counts = "${StaticCache.cachedCount(Lids.key)} ${StaticCache.cachedCount(Skulls.key)} " +
            "${StaticCache.cachedCount(Pots.key)} ${StaticCache.cachedCount(Signs.key)}"
        check("Fresh Animations: cache active", StaticCache.active && StaticCache.lastDrawn > 0, "$pack | $counts | ${StaticCache.debugLine()}")
        comparePair(minecraft, "Fresh Animations: gallery", "fresh-gallery")
        repository.removePack(pack)
        minecraft.options.updateResourcePacks(repository)
        yield(ticks(10))
        yield(until("resource pack $pack removed", 120) { minecraft.gui.overlay() == null })
        yield(ticks(2 * TICKS_PER_SECOND))
    }

    /**
     * With the first shader pack in `shaderpacks/`, loaded through Iris or Vitrail ([ShaderPackCheck]): the cache
     * captures in the loader's extended vertex formats and its picture matches vanilla's. The pack's temporal anti-aliasing and cloud movement would make two frames differ on
     * their own, so they are switched off in the pack's options for the check (restored afterwards).
     */
    private suspend fun SequenceScope<Wait>.shaderPack(minecraft: Minecraft) {
        val pack = ShaderPackCheck.firstPack()
        if (pack == null) {
            results += "NOTE no shader pack in shaderpacks/, the shader pack checks were skipped"
            return
        }
        val restore = ShaderPackCheck.select(pack, mapOf("TAA_DEFINE" to "0", "CLOUD_SPEED_MULT" to "0"))
        yield(until("shader pack $pack in use", 120) { ShaderPackCheck.inUse() })
        yield(ticks(5 * TICKS_PER_SECOND))
        yield(until("world settled (shader pack)", 120) { SceneBuilder.isQuiet(minecraft) })
        yield(ticks(TICKS_PER_SECOND))
        val counts = "${StaticCache.cachedCount(Lids.key)} ${StaticCache.cachedCount(Skulls.key)} " +
            "${StaticCache.cachedCount(Pots.key)} ${StaticCache.cachedCount(Signs.key)}"
        check("shader pack: cache active", StaticCache.active && counts == "10 7 2 10", "$pack | $counts | ${StaticCache.debugLine()}")
        yield(upTo("shader pack: entities cached", 30) { entityCounts() == GALLERY_ENTITIES })
        check("shader pack: entities cached", entityCounts() == GALLERY_ENTITIES, "${entityCounts()} | ${StaticCache.debugLine()}")
        val sizes = StaticCache.vertexSizes()
        // Iris extends the entity and the text format (36 and 28 bytes), Vitrail the entity format only (§27).
        check(
            "shader pack: captures use ${ShaderPackCheck.loader}'s vertex formats",
            sizes.isNotEmpty() && 36 !in sizes && (ShaderPackCheck.vitrail || 28 !in sizes), "vertex sizes $sizes"
        )
        if (!ShaderPackCheck.vitrail) {
            // Iris's shadow pass has timers of its own. Its stages run inside it, so they add up to at most its total.
            Sections.forceTimers = true
            yield(ticks(3 * TICKS_PER_SECOND))
            val shadow = Sections.averageMillis(Sections.SHADOW)
            val parts = Sections.averageMillis(Sections.SHADOW_EXTRACT) + Sections.averageMillis(Sections.SHADOW_SUBMIT) +
                Sections.averageMillis(Sections.SHADOW_PREPARE) + Sections.averageMillis(Sections.SHADOW_DRAW)
            check(
                "shader pack: shadow pass timed",
                shadow > 0.0 && Sections.averageMillis(Sections.SHADOW_PREPARE) > 0.0 &&
                    Sections.averageMillis(Sections.SHADOW_DRAW) > 0.0 && parts <= shadow,
                shadowTimings()
            )
            results += "NOTE shadow pass in the gallery: ${shadowTimings()}"
            Sections.forceTimers = false
        }
        comparePair(minecraft, "shader pack: gallery", "shaderpack-gallery")
        // Shader packs add noise of their own from frame to frame (dithering). Two vanilla frames show how much.
        KeyMapping.click(MobiumKeys.AB_TOGGLE.defaultKey)
        yield(ticks(TICKS_PER_SECOND))
        val floor = Validation.capturePair(toggle = false)
        yield(until("noise pictures (shader pack)", 10) { floor.done })
        val first = floor.first
        val second = floor.second
        if (first != null && second != null) {
            results += "NOTE shader pack noise between two vanilla frames: ${Validation.compare(first, second)}"
            first.close()
            second.close()
        }
        KeyMapping.click(MobiumKeys.AB_TOGGLE.defaultKey)
        yield(ticks(TICKS_PER_SECOND))
        restore()
        yield(until("shader pack off", 120) { !ShaderPackCheck.inUse() })
        yield(ticks(2 * TICKS_PER_SECOND))
        check("cache back on vanilla formats", StaticCache.active && StaticCache.vertexSizes().all { it == 36 || it == 28 }, "vertex sizes ${StaticCache.vertexSizes()}")
        Sections.forceTimers = true
        yield(ticks(2 * TICKS_PER_SECOND))
        check("no shadow pass timed without a shader pack", Sections.averageMillis(Sections.SHADOW) == 0.0, shadowTimings())
        Sections.forceTimers = false
    }

    private fun shadowTimings(): String = Sections.NAMES.indices.filter { Sections.NAMES[it].startsWith("shadow") }
        .joinToString { String.format(Locale.ROOT, "%s %.3f ms", Sections.NAMES[it], Sections.averageMillis(it)) }

    /**
     * Applies a change on the server while the cache is warm, waits [seconds], then compares Mobium's picture with
     * vanilla's. Ticks are frozen for the two pictures, so that anything vanilla animates (the powered dragon head)
     * stands still between them.
     */
    private suspend fun SequenceScope<Wait>.effect(
        minecraft: Minecraft,
        name: String,
        seconds: Int,
        change: (ServerLevel) -> Unit
    ) {
        val server = minecraft.singleplayerServer ?: return
        server.execute { change(server.overworld()) }
        yield(ticks(seconds * TICKS_PER_SECOND))
        yield(until("world settled ($name)", 60) { SceneBuilder.isQuiet(minecraft) })
        comparePair(minecraft, name, "gallery-" + name.removePrefix("gallery: ").replace(' ', '-'))
    }

    /**
     * Compares Mobium's picture with vanilla's from two consecutive frames: at the start of one frame the last frame
     * (Mobium, cache warm) is captured and Mobium is switched to vanilla, at the start of the next that vanilla frame is
     * captured and Mobium is switched back. Both frames belong to one client tick (else it is tried again), because
     * vanilla's lightmap flickers block light randomly every tick (`LightmapRenderStateExtractor`). Ticks are frozen
     * as well, so that what vanilla animates (the powered dragon head) stands still.
     */
    private suspend fun SequenceScope<Wait>.comparePair(minecraft: Minecraft, name: String, file: String, cache: Boolean = true) {
        serverCommand(minecraft, "tick freeze")
        yield(ticks(TICKS_PER_SECOND / 2))
        if (cache) check("cache draws ($name)", StaticCache.active && StaticCache.lastDrawn > 0, StaticCache.debugLine())
        var attempt = 1
        while (true) {
            val pair = Validation.capturePair()
            yield(until("pictures ($name)", 10) { pair.done })
            val mobium = pair.first
            val vanilla = pair.second
            if (mobium == null || vanilla == null) {
                check("$name: pictures taken", false)
                break
            }
            if (!pair.sameTick && attempt < Validation.PAIR_ATTEMPTS) {
                mobium.close()
                vanilla.close()
                attempt++
                yield(ticks(TICKS_PER_SECOND))
                continue
            }
            mobium.writeToFile(directory.resolve("screenshots").resolve("$file-mobium.png"))
            vanilla.writeToFile(directory.resolve("screenshots").resolve("$file-vanilla.png"))
            val note = if (pair.sameTick) "" else " (a client tick between the frames)"
            compare("$name: Mobium and vanilla pictures match$note", mobium, vanilla)
            mobium.close()
            vanilla.close()
            break
        }
        serverCommand(minecraft, "tick unfreeze")
        yield(ticks(TICKS_PER_SECOND))
    }


    private fun serverCommand(minecraft: Minecraft, command: String) {
        val server = minecraft.singleplayerServer ?: return
        server.execute { SceneBuilder.silentSource(server)?.let { server.commands.performPrefixedCommand(it, command) } }
    }

    /** Sets up a view, lets it settle and compares Mobium's picture with vanilla's ([comparePair]). */
    private suspend fun SequenceScope<Wait>.compareView(minecraft: Minecraft, name: String, setUp: () -> Unit) {
        setUp()
        yield(ticks(2 * TICKS_PER_SECOND))
        yield(until("world settled ($name)", 120) { SceneBuilder.isQuiet(minecraft) })
        yield(ticks(TICKS_PER_SECOND))
        comparePair(minecraft, name, "capture-" + name.replace(' ', '-'))
    }

    /** Moves the player through the integrated server, as `/tp` does (the benchmark world needs no cheats). */
    private fun teleport(minecraft: Minecraft, x: Double, y: Double, z: Double, yaw: Float, pitch: Float) {
        val server = minecraft.singleplayerServer ?: return
        val uuid = checkNotNull(minecraft.player).uuid
        val command = String.format(Locale.ROOT, "execute as %s run tp @s %.4f %.4f %.4f %.2f %.2f", uuid, x, y, z, yaw, pitch)
        server.execute { SceneBuilder.silentSource(server)?.let { server.commands.performPrefixedCommand(it, command) } }
    }

    private fun debugLines(): List<String> {
        val lines = ArrayList<String>()
        val displayer = object : DebugScreenDisplayer {
            override fun addPriorityLine(line: String) {
                lines += line
            }

            //? if >=26.4 {
            /*override fun addToGroup(group: DebugGroup, lines: Collection<String>) {
                lines.forEach(::addPriorityLine)
            }

            override fun addToGroup(group: DebugGroup, lines: String) = addPriorityLine(lines)

            override fun addFactToGroup(group: DebugGroup, name: String, builder: Consumer<DebugFact>) {}

            override fun addToGroup(group: DebugGroup, customRenderer: DebugCustomRenderer) {}
            *///?} else {
            override fun addLine(line: String) {
                lines += line
            }

            override fun addToGroup(group: Identifier, lines: Collection<String>) {
                lines.forEach(::addLine)
            }

            override fun addToGroup(group: Identifier, lines: String) = addLine(lines)
            //?}
        }
        ModuleLines.display(displayer, null, null, null)
        return lines
    }

    /** Failure toasts shown or queued, read from the toast manager's private lists (dev check only). */
    private fun failureToasts(manager: ToastManager): Int {
        var count = 0
        for (name in listOf("visibleToasts", "queued")) {
            val field = ToastManager::class.java.getDeclaredField(name).apply { isAccessible = true }
            for (item in field.get(manager) as Collection<*>) {
                val toast = if (item is SystemToast) item else item?.javaClass?.getDeclaredMethod("getToast")?.apply { isAccessible = true }?.invoke(item)
                if (toast is SystemToast && toast.token == Fallback.TOAST_ID) count++
            }
        }
        return count
    }

    // endregion

    // region pictures

    private var shotDone = false
    private var captured: NativeImage? = null

    private fun screenshot(minecraft: Minecraft, name: String) {
        shotDone = false
        Screenshot.grab(directory.toFile(), "$name.png", minecraft.gameRenderer.mainRenderTarget(), 1) { shotDone = true }
    }

    private fun capture(minecraft: Minecraft) {
        captured = null
        Screenshot.takeScreenshot(minecraft.gameRenderer.mainRenderTarget()) { captured = it }
    }

    /** The last capture, also saved as `screenshots/<name>.png` for a look by eye. */
    private fun takeCapture(name: String): NativeImage {
        val image = checkNotNull(captured)
        captured = null
        image.writeToFile(directory.resolve("screenshots").resolve("$name.png"))
        return image
    }

    /** Pixel comparison by [Validation.FrameDiff.identical]: only isolated edge pixels may change at all. */
    private fun compare(name: String, a: NativeImage, b: NativeImage) {
        val diff = Validation.compare(a, b)
        check(name, diff.identical, "$diff")
    }

    // endregion

    private fun widgets(root: GuiEventListener?): List<GuiEventListener> {
        val result = ArrayList<GuiEventListener>()
        fun walk(node: GuiEventListener) {
            result += node
            if (node is ContainerEventHandler) node.children().forEach(::walk)
        }
        if (root is ContainerEventHandler) root.children().forEach(::walk)
        return result
    }

    private fun widgetTexts(screen: Screen?): List<String> =
        widgets(screen).filterIsInstance<AbstractWidget>().map { it.message.string }.filter(String::isNotBlank)

    private fun finish(minecraft: Minecraft) {
        restoreOptions?.invoke()
        restoreOptions = null
        validationMessages()
        val checks = results.count { !it.startsWith("NOTE") }
        val summary = if (failures == 0) "ALL $checks CHECKS PASSED" else "$failures OF $checks CHECKS FAILED"
        results += summary
        Files.write(directory.resolve("report.txt"), listOf("Mobium self-check, ${Compat.LOADER}") + results)
        Mobium.LOGGER.info("Mobium self-check finished: {}", summary)
        minecraft.stop()
    }
}
