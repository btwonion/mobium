@file:Suppress("UnstableApiUsage")

import me.modmuss50.mpp.platforms.modrinth.ModrinthEnvironment
import net.fabricmc.loom.api.LoomGradleExtensionAPI
import net.fabricmc.loom.api.fabricapi.FabricApiExtension
import net.fabricmc.loom.task.AbstractRunTask
import net.neoforged.moddevgradle.dsl.ModDevExtension

plugins {
    alias(libs.plugins.kotlin)
    alias(libs.plugins.kotlinx.serialization)

    alias(libs.plugins.loom) apply false
    alias(libs.plugins.moddev) apply false
    alias(libs.plugins.mtk.propapply)
    alias(libs.plugins.mtk.commonconf)

    alias(libs.plugins.mod.publish)
    `maven-publish`
}

fun prop(name: String): String = property(name).toString()
fun optionalProp(name: String): String? = findProperty(name)?.toString()?.takeUnless(String::isBlank)
fun flag(name: String): Boolean = findProperty(name)?.toString()?.let { it != "false" } ?: false

val isFabric = prop("modstitch.platform") == "fabric-loom"
val loader = if (isFabric) "fabric" else "neoforge"

val beta = prop("mod.beta").toInt()
val mcVersion = prop("vers.mcVersion")
version = "${prop("mod.major-version")}${if (beta != 0) "-beta$beta" else ""}-${mcVersion.substringBefore('-')}+$loader"
group = prop("mod.group")

val graphicsBackend = optionalProp("mobium.graphicsBackend")
val backendFromOptions = optionalProp("mobium.graphicsBackendFrom") == "options"
val vulkanValidation = flag("mobium.vulkanValidation")
val launchArguments = buildList {
    if (graphicsBackend != null && !backendFromOptions) addAll(listOf("--graphicsBackend", graphicsBackend))
    if (vulkanValidation) add("--vulkanValidation")
}
val launchProperties = buildMap {
    if (graphicsBackend != null) put("mobium.graphicsBackend", graphicsBackend)
    if (vulkanValidation) put("mobium.vulkanValidation", "true")
    if (flag("mobium.vitrailCache")) put("mobium.vitrailCache", "true")
    optionalProp("mobium.offloadArithmetic")?.let { put("mobium.offload.arithmetic", it) }
    if (flag("mobium.tinyReserves")) put("mobium.tinyReserves", "true")
    if (flag("mobium.vulkanCpuDevice")) put("renderpearl.vulkan.allowcpudevice", "true")
}
val launchEnvironment = if (vulkanValidation) mapOf("VK_LAYER_DUPLICATE_MESSAGE_LIMIT" to "1000000") else mapOf()

val flk = "${libs.versions.fabric.language.kotlin.get()}${libs.versions.kotlin.get()}"
val fabricLoader = libs.versions.fabric.loader.get()
val benchPack = rootDir.resolve("benchmark/mobium-bench")

commonconf {
    minecraftVersion = mcVersion
    loaderVersion = if (isFabric) fabricLoader else prop("vers.deps.fml")
}

kotlin {
    jvmToolchain(25)
}

java {
    withSourcesJar()
}

base {
    archivesName = rootProject.name
}

if (isFabric) {
    extensions.configure<FabricApiExtension> {
        configureTests {
            createSourceSet = true
            modId = "mobium-test"
            eula = true
            enableGameTests = false
        }
    }

    extensions.configure<LoomGradleExtensionAPI> {
        runConfigs.configureEach { generateRunConfig = false }
        runConfigs.matching { it.name != "benchWorld" && it.name != "banner" }.configureEach {
            programArguments.addAll(launchArguments)
            systemProperties.putAll(launchProperties)
            environmentVars.putAll(launchEnvironment)
        }

        val clientGameTest = runConfigs.named("clientGameTest") {
            systemProperties.put("mobium.benchmarkPack", benchPack.absolutePath)
        }
        runConfigs.register("benchWorld") {
            inherit(clientGameTest.get())
            runDirectory = layout.buildDirectory.dir("run/benchWorld")
            val benchWorld = layout.buildDirectory.dir("bench-world").map { it.asFile.absolutePath }
            systemProperties.put("mobium.benchWorld", benchWorld)
        }
        runConfigs.register("banner") {
            inherit(clientGameTest.get())
            runDirectory = layout.buildDirectory.dir("run/banner")
            systemProperties.put("mobium.banner", rootDir.resolve("media").absolutePath)
        }
    }

    tasks.named("check") {
        dependsOn("runClientGameTest")
    }

    tasks.withType<AbstractRunTask>().configureEach {
        useXvfb = false
    }

    val benchKitBase = configurations.create("benchKitBase") { isTransitive = false }
    val benchKitIris = configurations.create("benchKitIris") { isTransitive = false }
    val benchKitEmf = configurations.create("benchKitEmf") { isTransitive = false }
    dependencies {
        benchKitBase("net.fabricmc.fabric-api:fabric-api:${prop("vers.deps.fapi")}")
        benchKitBase("net.fabricmc:fabric-language-kotlin:$flk")
        benchKitBase("maven.modrinth:sodium:${prop("vers.deps.sodium")}")
        benchKitIris("maven.modrinth:iris:${prop("vers.deps.iris")}")
        benchKitEmf("maven.modrinth:entity-model-features:${prop("vers.deps.emf")}")
        benchKitEmf("maven.modrinth:entitytexturefeatures:${prop("vers.deps.etf")}")
    }
    tasks.register<Sync>("benchKit") {
        group = "mobium"
        description = "Collects the mods of the four benchmark setups and the benchmark datapack in build/bench-kit"
        val mobiumJar = tasks.jar.flatMap { it.archiveFile }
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
        into("datapacks/mobium-bench") { from(benchPack) }
        into(layout.buildDirectory.dir("bench-kit"))
    }
} else {
    extensions.configure<ModDevExtension> {
        mods.register(prop("mod.id")) { sourceSet(sourceSets.main.get()) }
        runs.register("client") {
            client()
            programArguments.addAll(launchArguments)
            systemProperties.putAll(launchProperties)
            environment.putAll(launchEnvironment)
        }
    }

    val localRuntime = configurations.create("localRuntime")
    configurations.runtimeClasspath { extendsFrom(localRuntime) }
}

val buildInfo = tasks.register<WriteProperties>("buildInfo") {
    destinationFile = layout.buildDirectory.file("generated/mobium-build.properties")
    property("commit", providers.exec {
        commandLine("git", "describe", "--always", "--dirty", "--abbrev=7")
        isIgnoreExitValue = true
    }.standardOutput.asText.map { it.trim().ifEmpty { "unknown" } })
}

tasks.processResources {
    val properties = buildMap {
        put("mod_id", prop("mod.id"))
        put("mod_name", prop("mod.name"))
        put("mod_description", prop("mod.description"))
        put("mod_version", project.version.toString())
        put("mod_author", "btwonion")
        put("mod_license", "GNU General Public License v3.0")
        put("repo", prop("mod.repo"))
        put("icon", prop("mod.icon"))
        put("mc", prop("vers.mcVersionRange"))
        if (isFabric) {
            put("fabric_loader", fabricLoader)
            put("flk", flk)
            put("fapi", prop("vers.deps.fapi"))
            put("modmenu", prop("vers.deps.modMenu"))
        }
    }
    inputs.properties(properties)
    exclude(if (isFabric) "META-INF/neoforge.mods.toml" else "fabric.mod.json")
    filesMatching(listOf("fabric.mod.json", "META-INF/neoforge.mods.toml")) { expand(properties) }

    from(buildInfo)
    from(benchPack) { into("resourcepacks/mobium-bench") }
}

stonecutter {
    constants.match(loader, "fabric", "neoforge")

    replacements.string(current.parsed >= "26.4") {
        replace("com.mojang.renderpearl.api.vertex.VertexFormat", "com.mojang.blaze3d.vertex.VertexFormat")
    }
}

repositories {
    mavenCentral()
    maven("https://maven.terraformersmc.com")
    maven("https://repo.nyon.dev/releases")
    exclusiveContent {
        forRepository { maven("https://maven.caffeinemc.net/releases") }
        filter { includeGroup("net.caffeinemc") }
    }
    exclusiveContent {
        forRepository { maven("https://api.modrinth.com/maven") }
        filter { includeGroup("maven.modrinth") }
    }
}

dependencies {
    fun dep(id: String) = prop("vers.deps.$id")

    if (isFabric) {
        api("net.fabricmc.fabric-api:fabric-api:${dep("fapi")}")
        implementation("net.fabricmc:fabric-language-kotlin:$flk")
        "com.terraformersmc:modmenu:${dep("modMenu")}".let {
            compileOnly(it)
            "localRuntime"(it)
        }
    } else {
        api("dev.nyon:KotlinLangForge:${libs.versions.klf.get()}-k${libs.versions.kotlin.get()}-${dep("klf")}+neoforge")
    }

    val compatRuntime = optionalProp("vers.compatRuntime")?.split(',')?.map(String::trim)?.toSet()
    fun compatDependency(id: String, artifact: String, runtime: Boolean = true) {
        val notation = "$artifact:${dep(id)}"
        compileOnly(notation)
        if (runtime && compatRuntime?.contains(id) != false) "localRuntime"(notation)
    }

    compileOnly("net.caffeinemc:sodium-$loader-api:${dep("sodiumApi")}")
    compatDependency("sodium", "maven.modrinth:sodium")
    compatDependency("iris", "maven.modrinth:iris", runtime = graphicsBackend != "vulkan" || backendFromOptions)
    compatDependency("etf", "maven.modrinth:entitytexturefeatures")
    compatDependency("emf", "maven.modrinth:entity-model-features")
    compatDependency("vitrail", "maven.modrinth:vitrail-shaders", runtime = flag("mobium.vitrail"))

    api(libs.konfig)
    ccJarInJar(libs.konfig)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    optionalProp("vers.deps.fastutil")?.let { testRuntimeOnly("it.unimi.dsi:fastutil:$it") }
}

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

    test {
        useJUnitPlatform()
    }
}

val supportedMcVersions = prop("vers.supportedMcVersions").split(',').map(String::trim).filter(String::isNotEmpty)

publishMods {
    val versionName = "v${project.version}"
    val betaNote = if (beta == 0) "" else "### As this is still a beta version, this version can contain bugs. " +
        "Feel free to report ANY misbehaviours and errors!\n"
    displayName = versionName
    file = tasks.jar.flatMap { it.archiveFile }
    changelog = providers.fileContents(layout.settingsDirectory.file("changelog.md")).asText.map { notes ->
        "# $versionName\n$betaNote$notes"
    }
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
        accessToken = providers.environmentVariable("GITHUB_TOKEN")
        parent(rootProject.tasks.named("publishGithub"))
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
            artifactId = prop("mod.name")
            from(components["java"])
        }
    }
}
