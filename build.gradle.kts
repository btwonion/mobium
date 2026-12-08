@file:Suppress("SpellCheckingInspection", "UnstableApiUsage", "RedundantNullableReturnType")

import me.modmuss50.mpp.platforms.modrinth.ModrinthEnvironment
import net.fabricmc.loom.api.LoomGradleExtensionAPI
import net.fabricmc.loom.api.fabricapi.FabricApiExtension
import net.fabricmc.loom.task.AbstractRunTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

// Modstitch 0.8.5 brings Loom 1.15.5, which cannot read the library versions of 26.4 (LWJGL 3.4.3-mojang)
buildscript {
    repositories { maven("https://maven.fabricmc.net/") }
    dependencies { classpath("net.fabricmc:fabric-loom:1.19.7") }
}

plugins {
    alias(libs.plugins.kotlin)
    alias(libs.plugins.kotlinx.serialization)

    alias(libs.plugins.moddev) apply false
    alias(libs.plugins.modstitch)

    alias(libs.plugins.mod.publish)

    `maven-publish`
}

val isFabric = modstitch.isLoom
val loader = if (isFabric) "fabric" else "neoforge"

val beta: Int = property("mod.beta").toString().toInt()
val majorVersion: String = property("mod.major-version").toString()
val mcVersion = property("vers.mcVersion").toString()
// Versions name the Minecraft version without its snapshot, pre-release or release-candidate suffix
val mcVersionName = mcVersion.substringBefore('-')
version = "$majorVersion${if (beta != 0) "-beta$beta" else ""}-$mcVersionName+$loader" // Pattern is '1.0.0-beta1-26.4+fabric'

// Dev clients and gametests on a chosen graphics API: -Pmobium.graphicsBackend=vulkan (or opengl), plus
// -Pmobium.vulkanValidation for Khronos' validation layer (docs/vanilla-notes.md §21). Both also go in as system
// properties, so that the self-check and the gametests can check what the game runs on: Minecraft falls back to the
// other API when the chosen one fails to start.
// -Pmobium.graphicsBackendFrom=options leaves out the launch argument: the game then takes the API from the run folder's
// options.txt (preferredGraphicsBackend), as a player's game does (self_check.py --from-options writes it there).
val graphicsBackend: String? = findProperty("mobium.graphicsBackend")?.toString()
val backendFromOptions = findProperty("mobium.graphicsBackendFrom")?.toString() == "options"
val vulkanValidation = findProperty("mobium.vulkanValidation")?.toString()?.let { it != "false" } ?: false
// Vitrail (OptiFine-format shader packs on the Vulkan renderer) on the dev runtime classpath: -Pmobium.vitrail. It
// draws on Vulkan only and needs Sodium (docs/vanilla-notes.md §27). -Pmobium.vitrailCache lets the static cache run
// beside it in the dev clients (core/Compat.kt), which is how the check of §27 is repeated with a newer Vitrail.
val vitrail = findProperty("mobium.vitrail")?.toString()?.let { it != "false" } ?: false
val vitrailCache = findProperty("mobium.vitrailCache")?.toString()?.let { it != "false" } ?: false
// -Pmobium.offloadArithmetic=integer: vertex offload's expand pass as on a GPU without 64-bit floats in shaders (on
// Vulkan the device is created without shaderFloat64, docs/vanilla-notes.md §26).
val offloadArithmetic: String? = findProperty("mobium.offloadArithmetic")?.toString()
// -Pmobium.vulkanCpuDevice: 26.4 skips CPU Vulkan devices such as Mesa's lavapipe (CI's Vulkan gametests) unless the
// system property renderpearl.vulkan.allowcpudevice is set (docs/vanilla-notes.md §20). Not by default: with it, a
// machine that lists lavapipe before an integrated GPU would draw on lavapipe.
val vulkanCpuDevice = findProperty("mobium.vulkanCpuDevice")?.toString()?.let { it != "false" } ?: false
val launchArguments = buildList {
    if (graphicsBackend != null && !backendFromOptions) addAll(listOf("--graphicsBackend", graphicsBackend))
    if (vulkanValidation) add("--vulkanValidation")
}
val launchProperties = buildMap {
    if (graphicsBackend != null) put("mobium.graphicsBackend", graphicsBackend)
    if (vulkanValidation) put("mobium.vulkanValidation", "true")
    if (vitrailCache) put("mobium.vitrailCache", "true")
    if (offloadArithmetic != null) put("mobium.offload.arithmetic", offloadArithmetic)
    if (vulkanCpuDevice) put("renderpearl.vulkan.allowcpudevice", "true")
}
// The layer stops reporting a message after 10 repeats by default, so vanilla's could hide Mobium's of the same kind.
val launchEnvironment = if (vulkanValidation) mapOf("VK_LAYER_DUPLICATE_MESSAGE_LIMIT" to "1000000") else mapOf()

val flk: String = "${libs.versions.fabric.language.kotlin.orNull}${libs.versions.kotlin.orNull}"
val fabricLoader = libs.versions.fabric.loader.get()
modstitch {
    minecraftVersion = mcVersion

    metadata {
        fun prop(property: String, block: (String) -> Unit) {
            prop(property, ifNull = {""}) { block(it) }
        }

        prop("mod.id") { modId = it }
        prop("mod.name") { modName = it }
        prop("mod.description") { modDescription = it }
        prop("mod.group") { modGroup = it }

        modVersion = project.version.toString()
        modLicense = "GNU General Public License v3.0"
        modAuthor = "btwonion"

        prop("mod.repo") { replacementProperties.put("repo", it) }
        prop("mod.icon") { replacementProperties.put("icon", it) }
        prop("vers.mcVersionRange") { replacementProperties.put("mc", it) }
        replacementProperties.put("fabric_loader", fabricLoader)
        replacementProperties.put("flk", flk)
        prop("vers.deps.fapi") { replacementProperties.put("fapi", it) }
        prop("vers.deps.modMenu") { replacementProperties.put("modmenu", it) }
    }

    loom {
        fabricLoaderVersion = fabricLoader

        configureLoom {
            runConfigs.all {
                ideConfigGenerated(false)
                programArgs(launchArguments)
                launchProperties.forEach { (key, value) -> property(key, value) }
                launchEnvironment.forEach { (key, value) -> environmentVariable(key, value) }
            }
        }
    }

    moddevgradle {
        prop("vers.deps.fml") { neoForgeVersion = it }

        configureNeoForge {
            runs {
                register("mainClient") {
                    client()
                    sourceSet = sourceSets.main.get()
                    // 26.3's is the repository's run/. Newer versions keep their own: a world a newer version opened
                    // no longer opens on an older one.
                    gameDirectory = layout.projectDirectory.dir(if (mcVersion == "26.3") "../../run" else "run")
                    environment("WAYLAND_DISPLAY", "")
                    environment("XDG_SESSION_TYPE", "x11")
                    programArguments.addAll(launchArguments)
                    launchProperties.forEach { (key, value) -> systemProperty(key, value) }
                    launchEnvironment.forEach { (key, value) -> environment(key, value) }
                }
            }

            mods {
                register("main") {
                    sourceSet(sourceSets.main.get())
                }
            }
        }
    }

    mixin {
        addMixinsToModManifest = true

        configs.register("mobium")
    }
}

// Fabric client gametests (scene smoke tests and screenshots) live in src/gametest and run as part of `check`.
if (isFabric) {
    extensions.configure<FabricApiExtension>("fabricApi") {
        configureTests {
            createSourceSet = true
            modId = "mobium-test"
            eula = true
            enableGameTests = false
        }
    }

    // BenchmarkScenesGameTest installs the benchmark datapack straight from the repository. runBenchWorld runs the
    // gametest client once more to save a ready benchmark world (BenchWorldGameTest) instead of testing.
    extensions.configure<LoomGradleExtensionAPI>("loom") {
        runConfigs.named("clientGameTest") {
            property("mobium.benchmarkPack", rootDir.resolve("benchmark/mobium-bench").absolutePath)
        }
        runConfigs.create("benchWorld") {
            inherit(runConfigs.getByName("clientGameTest"))
            runDir("build/run/benchWorld")
            property("mobium.benchWorld", layout.buildDirectory.dir("bench-world").get().asFile.absolutePath)
        }
    }

    tasks.named("check") {
        dependsOn("runClientGameTest")
    }

    // CI runs Gradle inside its own 24-bit xvfb-run (build-commit.yml). Loom would otherwise wrap client runs in another
    // xvfb-run with an 8-bit screen, where Minecraft finds no GLX visual.
    tasks.withType<AbstractRunTask>().configureEach {
        useXvfb = false
    }

    // Mods for the four benchmark setups of docs/benchmarks.md, for a normal launcher instance
    // (benchmark/prism_instances.py installs them into Prism Launcher).
    val benchKitBase by configurations.creating { isTransitive = false }
    val benchKitIris by configurations.creating { isTransitive = false }
    val benchKitEmf by configurations.creating { isTransitive = false }
    dependencies {
        prop("vers.deps.fapi") { benchKitBase("net.fabricmc.fabric-api:fabric-api:$it") }
        benchKitBase("net.fabricmc:fabric-language-kotlin:$flk")
        prop("vers.deps.sodium") { benchKitBase("maven.modrinth:sodium:$it") }
        prop("vers.deps.iris") { benchKitIris("maven.modrinth:iris:$it") }
        prop("vers.deps.emf") { benchKitEmf("maven.modrinth:entity-model-features:$it") }
        prop("vers.deps.etf") { benchKitEmf("maven.modrinth:entitytexturefeatures:$it") }
    }
    tasks.register<Sync>("benchKit") {
        group = "mobium"
        description = "Collects the mods of the four benchmark setups and the benchmark datapack in build/bench-kit"
        val mobiumJar = modstitch.finalJarTask.flatMap { it.archiveFile }
        val setups = mapOf(
            "A-sodium" to listOf(),
            "B-iris" to listOf(benchKitIris),
            "C-emf-etf" to listOf(benchKitEmf),
            "D-all" to listOf(benchKitIris, benchKitEmf)
        )
        for ((setup, extras) in setups) {
            into("$setup/mods") {
                from(benchKitBase)
                extras.forEach { from(it) }
                from(mobiumJar)
            }
        }
        into("datapacks/mobium-bench") { from(rootDir.resolve("benchmark/mobium-bench")) }
        into(layout.buildDirectory.dir("bench-kit"))
    }
}

// The commit a jar was built from (`git describe`, "-dirty" with local changes), so a benchmark result names the build
// it measured (summary.csv's `build` column) and benchmark/prism_instances.py can refuse a kit older than the checkout.
val gitDescribe: Provider<String> = providers.exec {
    commandLine("git", "describe", "--always", "--dirty", "--abbrev=7")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim().ifEmpty { "unknown" } }
val buildInfoDir = layout.buildDirectory.dir("generated/mobium-build")
val buildInfo by tasks.registering(WriteProperties::class) {
    destinationFile = buildInfoDir.map { it.file("mobium-build.properties") }
    property("commit", gitDescribe)
}
// The benchmark datapack ships inside the jar as a built-in data pack that players switch on under Create New World →
// Data Packs (bench/BenchPack.kt). benchmark/mobium-bench stays the only copy.
val benchPackDir = layout.buildDirectory.dir("generated/mobium-bench-pack")
val benchPack by tasks.registering(Sync::class) {
    from(rootDir.resolve("benchmark/mobium-bench"))
    into(benchPackDir.map { it.dir("resourcepacks/mobium-bench") })
}
sourceSets.main {
    resources.srcDir(files(buildInfoDir).builtBy(buildInfo))
    resources.srcDir(files(benchPackDir).builtBy(benchPack))
}

base {
    archivesName.set(rootProject.name)
}

stonecutter {
    listOf("neoforge", "fabric").map { it to (loader == it) }
        .forEach { (name, isCurrent) -> constants[name] = isCurrent }

    // Classes that moved package. src/ names them as the active version does (docs/vanilla-notes.md §28).
    replacements.string(current.parsed >= "26.4") {
        replace("com.mojang.renderpearl.api.vertex.VertexFormat", "com.mojang.blaze3d.vertex.VertexFormat")
    }
}

repositories {
    mavenCentral()
    maven("https://maven.terraformersmc.com")
    maven("https://repo.nyon.dev/releases")
    maven("https://maven.neoforged.net/releases/")
    maven("https://maven.caffeinemc.net/releases") {
        content {
            includeGroup("net.caffeinemc")
        }
    }
    maven("https://api.modrinth.com/maven") {
        content {
            includeGroup("maven.modrinth")
        }
    }
}

val fabricLanguageKotlin: String = "${libs.versions.fabric.language.kotlin.orNull}${libs.versions.kotlin.orNull}"
val kotlinLangForge: String = "${libs.versions.klf.orNull}-k${libs.versions.kotlin.orNull}"
dependencies {
    fun modDependency(
        artifact: String,
        compileOnly: Boolean = false,
        api: Boolean = false
    ) {
        val configuration = if (api) {
            if (compileOnly) "modstitchModCompileOnly" else "modstitchModApi"
        } else {
            if (compileOnly) "modstitchModCompileOnlyApi" else "modstitchModImplementation"
        }

        configuration(artifact)
    }

    fun propModDependency(
        id: String,
        artifactGetter: (String) -> String,
        compileOnly: Boolean = false,
        api: Boolean = false
    ) {
        prop("vers.deps.$id") { modVersion ->
            modDependency(
                artifactGetter(modVersion),
                compileOnly,
                api
            )
        }
    }

    // Mobium must load without these. They are compiled against and put on the dev runtime classpath only. A target
    // whose Minecraft version some of them have no builds for yet compiles against older ones and puts only those
    // named in vers.compatRuntime on the runtime classpath.
    val compatRuntime: Set<String>? = prop("vers.compatRuntime") { it.split(',').map(String::trim).toSet() }
    fun compatDependency(id: String, runtime: Boolean = true, artifactGetter: (String) -> String) {
        prop("vers.deps.$id") { modVersion ->
            "modstitchModCompileOnly"(artifactGetter(modVersion))
            if (runtime && compatRuntime?.contains(id) != false) "modstitchModLocalRuntime"(artifactGetter(modVersion))
        }
    }

    if (isFabric) {
        propModDependency("fapi", { "net.fabricmc.fabric-api:fabric-api:$it" }, api = true)
        modDependency("net.fabricmc:fabric-language-kotlin:$fabricLanguageKotlin")
        propModDependency("modMenu", { "com.terraformersmc:modmenu:$it" })
    } else {
        propModDependency("klf", { "dev.nyon:KotlinLangForge:$kotlinLangForge-$it+neoforge" }, api = true)
    }

    prop("vers.deps.sodiumApi") { "modstitchModCompileOnly"("net.caffeinemc:sodium-$loader-api:$it") }
    compatDependency("sodium") { "maven.modrinth:sodium:$it" }
    // Iris 1.11.7 calls OpenGL while Minecraft starts its renderer and so stops the game on Vulkan chosen by launch
    // argument. With Vulkan in options.txt it switches its own mixins off (docs/vanilla-notes.md §21). Dev runs on
    // Vulkan go without it unless the API comes from options.txt.
    compatDependency("iris", runtime = graphicsBackend != "vulkan" || backendFromOptions) { "maven.modrinth:iris:$it" }
    compatDependency("etf") { "maven.modrinth:entitytexturefeatures:$it" }
    compatDependency("emf") { "maven.modrinth:entity-model-features:$it" }
    compatDependency("vitrail", runtime = vitrail) { "maven.modrinth:vitrail-shaders:$it" }

    modstitchApi(libs.konfig)
    modstitchJiJ(libs.konfig)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    // Loom puts Minecraft's libraries on the unit tests' runtime classpath, ModDevGradle does not. The classes under test
    // use fastutil (LightStamps, MemoryBudget), so the NeoForge targets add it at Minecraft's version.
    prop("vers.deps.fastutil") { testRuntimeOnly("it.unimi.dsi:fastutil:$it") }
}

// The same holds for LWJGL: the test that compiles the expand shader with LWJGL's shaderc (gpu/vk) runs on Fabric only.
if (!isFabric) {
    kotlin.sourceSets.named("test") { kotlin.exclude("dev/nyon/mobium/gpu/vk/**") }
}

tasks {
    register("releaseMod") {
        description = "Release mod to GitHub, Modrinth, CurseForge and Maven"
        group = "publishing"

        dependsOn("publishMods")
        dependsOn("publish")
    }

    withType<KotlinCompile> {
        compilerOptions {
            jvmTarget = modstitch.javaVersion.map { JvmTarget.fromTarget(it.toString()) }
        }

        dependsOn("stonecutterGenerate")
    }

    test {
        useJUnitPlatform()
    }
}

val changelogText = buildString {
    append("# v${project.version}\n")
    if (beta != 0) appendLine("### As this is still a beta version, this version can contain bugs. Feel free to report ANY misbehaviours and errors!")
    rootDir.resolve("changelog.md").readText().also(::append)
}

val supportedMcVersions: List<String> =
    property("vers.supportedMcVersions")!!.toString().split(',').map(String::trim).filter(String::isNotEmpty)

publishMods {
    displayName = "v${project.version}"
    file = modstitch.finalJarTask.flatMap { it.archiveFile }
    changelog = changelogText
    type = if (beta != 0) BETA else STABLE
    if (isFabric) modLoaders.addAll("fabric", "quilt") else modLoaders.add("neoforge")

    modrinth {
        projectId = "8i5oedw8"
        accessToken = providers.environmentVariable("MODRINTH_API_KEY")
        minecraftVersions.addAll(supportedMcVersions)
        environment = ModrinthEnvironment.CLIENT_ONLY

        if (isFabric) {
            requires { slug = "fabric-api" }
            requires { slug = "fabric-language-kotlin" }
            optional { slug = "modmenu" }
        } else {
            requires { slug = "kotlin-lang-forge" }
        }
        optional { slug = "sodium" }
    }

    curseforge {
        projectId = "1759818"
        accessToken = providers.environmentVariable("CURSEFORGE_API_KEY")
        // CurseForge has one game version for a version's snapshots, pre-releases and release candidates together:
        // 26.5-pre-1 would go up as 26.5-snapshot (docs/vanilla-notes.md §28)
        minecraftVersions.addAll(supportedMcVersions.map { it.replace(Regex("-(snapshot|pre|rc)-\\d+$"), "-snapshot") })
        client = true
        server = false

        if (isFabric) {
            requires { slug = "fabric-api" }
            requires { slug = "fabric-language-kotlin" }
            optional { slug = "modmenu" }
        } else {
            requires { slug = "kotlinlangforge" }
        }
        optional { slug = "sodium" }
    }

    github {
        repository = property("mod.repo").toString()
        accessToken = providers.environmentVariable("GITHUB_TOKEN")
        commitish = property("mod.main-branch").toString()
    }
}

publishing {
    repositories {
        maven {
            name = "nyon"
            url = uri("https://repo.nyon.dev/releases")
            credentials {
                username = providers.environmentVariable("NYON_USERNAME").orNull
                password = providers.environmentVariable("NYON_PASSWORD").orNull
            }
        }
    }
    publications {
        create<MavenPublication>("maven") {
            groupId = "dev.nyon"
            artifactId = property("mod.name").toString()
            version = project.version.toString()
            from(components["java"])
        }
    }
}

java {
    withSourcesJar()
}

fun <T> prop(property: String, required: Boolean = false, ifNull: () -> String? = { null }, block: (String) -> T?): T? {
    return ((System.getenv(property) ?: findProperty(property)?.toString())
        ?.takeUnless { it.isBlank() }
        ?: ifNull())
        .let { if (required && it == null) error("Property $property is required") else it }
        ?.let(block)
}
