import groovy.json.JsonOutput
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant

plugins {
    id("dev.kikugie.stonecutter")
    alias(libs.plugins.mod.publish)
}
stonecutter active "26.3-fabric" /* [SC] DO NOT EDIT */

fun prop(name: String): String = property(name).toString()

val beta = prop("mod.beta").toInt()
val modVersion = prop("mod.major-version") + if (beta != 0) "-beta$beta" else ""
val repo = prop("mod.repo")
val changelogFile = layout.projectDirectory.file("changelog.md")

tasks.register("postUpdate") {
    group = "publishing"
    description = "Announces the release on Discord"

    val webhookUrl = providers.environmentVariable("DISCORD_WEBHOOK")
    val roleId = providers.environmentVariable("DISCORD_ROLE_ID")
    val changelog = providers.fileContents(changelogFile).asText
    val modName = rootProject.name
    val title = "v$modVersion of $modName released!"
    val avatar = prop("mod.icon-url")
    val color = prop("mod.color").toInt()
    val slug = prop("mod.slug")
    val curseforgeSlug = prop("mod.curseforge-slug")
    val github = "https://github.com/$repo"
    val loaderNames = mapOf("fabric" to "Fabric", "quilt" to "Quilt", "neoforge" to "NeoForge")
    val loaders = prop("mod.supported-loaders").split(',').map(String::trim).map { loaderNames[it] ?: it }
    val minecraftVersions = stonecutter.tree.nodes
        .flatMap { it.project.property("vers.supportedMcVersions").toString().split(',') }
        .map(String::trim).filter(String::isNotEmpty).distinct()

    doLast {
        fun field(name: String, value: String, inline: Boolean) =
            mapOf("name" to name, "value" to value, "inline" to inline)

        val payload = mapOf(
            "username" to "$modName Release Notifier",
            "avatar_url" to avatar,
            "content" to "<@&${roleId.get()}>",
            "embeds" to listOf(
                mapOf(
                    "title" to title,
                    "description" to "# Changelog\n${changelog.get()}",
                    "timestamp" to Instant.now().toString(),
                    "color" to color,
                    "fields" to listOf(
                        field("Supported versions", minecraftVersions.joinToString(), false),
                        field("Supported loaders", loaders.joinToString(), false),
                        field("Modrinth", "https://modrinth.com/mod/$slug", true),
                        field("CurseForge", "https://www.curseforge.com/minecraft/mc-mods/$curseforgeSlug", true),
                        field("GitHub", github, true)
                    )
                )
            )
        )

        val request = HttpRequest.newBuilder(URI.create(webhookUrl.get()))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JsonOutput.toJson(payload)))
            .build()
        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in 200..299) {
            "Discord webhook answered ${response.statusCode()}: ${response.body()}"
        }
    }
}

publishMods {
    val betaNote = if (beta == 0) "" else "### As this is still a beta version, this version can contain bugs. " +
        "Feel free to report ANY misbehaviours and errors!\n"
    val versionName = "v$modVersion"
    version = modVersion
    displayName = versionName
    changelog = providers.fileContents(changelogFile).asText.map { notes -> "# $versionName\n$betaNote$notes" }
    type = if (beta != 0) BETA else STABLE

    github {
        repository = repo
        accessToken = providers.environmentVariable("GITHUB_TOKEN")
        commitish = prop("mod.main-branch")
        allowEmptyFiles = true
    }
}
