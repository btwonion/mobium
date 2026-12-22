package dev.nyon.mobium.test

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions
import net.minecraft.client.CloudStatus
import net.minecraft.server.level.ParticleStatus
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan
import kotlin.random.Random

@Suppress("unused")
class BannerGameTest : FabricClientGameTest {
    private class Row(val label: String, val scene: String, val x: Double, val before: Int, val after: Int) {
        val gain = "+${((after.toDouble() / before - 1) * 100).roundToInt()} %"
    }

    private class Mob(val kind: String, val x: Double, val z: Double, val yaw: Int, val extra: String = "")

    override fun runTest(context: ClientGameTestContext) {
        val output = System.getProperty(OUTPUT_PROPERTY)?.let(Path::of) ?: return
        context.worldBuilder().adjustSettings { it.setGenerateStructures(false) }.create().use { singleplayer ->
            context.runOnClient<RuntimeException> {
                if (!it.gui.hud.isHidden) it.gui.hud.toggle()
                it.options.fov().set(FOV)
                it.options.fovEffectScale().set(0.0)
                it.options.entityDistanceScaling().set(5.0)
                it.options.cloudStatus().set(CloudStatus.OFF)
                it.options.particles().set(ParticleStatus.MINIMAL)
                it.options.gamma().set(1.0)
                it.options.ambientOcclusion().set(true)
            }
            run(singleplayer, settings() + camera(CAMERA_X, Y + CAMERA_Y, CAMERA_Z, 180.0, 7.5))
            run(singleplayer, room() + title() + labels() + roomItems() + roomChests() + mobs(ROOM_MOBS, Y))
            val stats = scaled(settledPhoto(context, singleplayer), WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
            ImageIO.write(stats, "png", output.resolve("mobium-banner-stats.png").toFile())

            run(singleplayer, sign())
            val banner = cutOut(settledPhoto(context, singleplayer))
            ImageIO.write(banner, "png", output.resolve("mobium-banner.png").toFile())

            val (x, y, z) = onScreen(WIDTH / 2.0, HEIGHT / 2.0, 0.0)
            run(singleplayer, camera(x, y, z, VIEW_YAW, VIEW_PITCH))
            context.waitTicks(SETTLE_TICKS)
            run(singleplayer, storage() + storageItems() + mobs(STORAGE_MOBS, STORAGE_FLOOR))
            run(singleplayer, stats { text -> context.computeOnClient<Int, RuntimeException> { it.font.width(text) } })
            val featured = scaled(settledPhoto(context, singleplayer), WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
            ImageIO.write(featured, "png", output.resolve("mobium-featured.png").toFile())
            ImageIO.write(featured, "gif", output.resolve("mobium-featured.gif").toFile())
        }
    }

    private fun run(singleplayer: TestSingleplayerContext, commands: List<String>) {
        singleplayer.server.runOnServer<RuntimeException> { server ->
            val source = checkNotNull(server.createCommandSourceStack())
            commands.forEach { server.commands.performPrefixedCommand(source, it) }
        }
    }

    private fun settledPhoto(context: ClientGameTestContext, singleplayer: TestSingleplayerContext): BufferedImage {
        context.waitTicks(SETTLE_TICKS)
        singleplayer.connection.waitForChunksRender()
        context.waitTicks(SETTLE_TICKS)
        return photo(context)
    }

    private fun photo(context: ClientGameTestContext): BufferedImage =
        ImageIO.read(context.takeScreenshot(TestScreenshotOptions.of("banner").withSize(2 * WIDTH, 2 * HEIGHT)).toFile())

    private fun scaled(image: BufferedImage, width: Int, height: Int, type: Int): BufferedImage {
        val scaled = BufferedImage(width, height, type)
        scaled.createGraphics().run {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(image, 0, 0, width, height, null)
            dispose()
        }
        return scaled
    }

    private fun cutOut(photo: BufferedImage): BufferedImage {
        val background = photo.getRGB(0, 0)
        val cutOut = BufferedImage(photo.width, SIGN_HEIGHT, BufferedImage.TYPE_INT_ARGB_PRE)
        var left = photo.width
        var right = 0
        var top = SIGN_HEIGHT
        var bottom = 0
        for (y in 0 until SIGN_HEIGHT) for (x in 0 until photo.width) {
            val color = photo.getRGB(x, y)
            if (color == background) continue
            cutOut.setRGB(x, y, color)
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = maxOf(bottom, y)
        }
        val sign = cutOut.getSubimage(left, top, right - left + 1, bottom - top + 1)
        return scaled(sign, sign.width / 2, sign.height / 2, BufferedImage.TYPE_INT_ARGB)
    }

    private fun sign() = listOf(
        "kill @e[type=minecraft:text_display]",
        fill(-16, 6, 0, 16, 7, 0, "spruce_planks"),
        fill(-17, 6, 1, 17, 7, 1, "light[level=15]"),
        text(CAMERA_X, 6.38, 5.3, TAGLINE to "white", z = 1.05),
        "summon minecraft:text_display $CAMERA_X ${Y + 4} 0.02 {text:\"MMMMMM\",text_opacity:4b,background:-65281,view_range:8f," +
            "brightness:{sky:15,block:15},transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f]," +
            "translation:[0f,0f,0f],scale:[52f,52f,1f]}}"
    )

    private fun settings() = listOf(
        "gamerule max_block_modifications 1000000", "gamerule spawn_mobs false", "gamerule random_tick_speed 0",
        "gamerule advance_time false", "time set noon"
    )

    private fun camera(x: Double, y: Double, z: Double, yaw: Double, pitch: Double) = listOf(
        "gamemode spectator @a", "tp @a $x ${y - EYE_HEIGHT} $z $yaw $pitch"
    )

    private fun onScreen(x: Double, y: Double, depth: Double): Triple<Double, Double, Double> {
        val (sinYaw, cosYaw) = Math.toRadians(VIEW_YAW).let { sin(it) to cos(it) }
        val (sinPitch, cosPitch) = Math.toRadians(VIEW_PITCH).let { sin(it) to cos(it) }
        val forward = depth - VIEW_DISTANCE
        val right = (x - WIDTH / 2.0) * pixelSize(depth) + (WIDTH / 2.0 - STORAGE_X) * pixelSize(VIEW_DISTANCE)
        val up = (HEIGHT / 2.0 - y) * pixelSize(depth) + (STORAGE_Y - HEIGHT / 2.0) * pixelSize(VIEW_DISTANCE)
        return Triple(
            SIZE_X / 2.0 - sinYaw * cosPitch * forward - cosYaw * right - sinYaw * sinPitch * up,
            STORAGE_FLOOR - sinPitch * forward + cosPitch * up,
            SIZE_Z / 2.0 + cosYaw * cosPitch * forward - sinYaw * right + cosYaw * sinPitch * up
        )
    }

    private fun pixelSize(depth: Double) = 2 * depth * tan(Math.toRadians(FOV / 2.0)) / HEIGHT

    private fun block(x: Int, y: Int, z: Int, state: String) = "setblock $x ${Y + y} $z minecraft:$state strict"

    private fun fill(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int, state: String) =
        "fill $x0 ${Y + y0} $z0 $x1 ${Y + y1} $z1 minecraft:$state strict"

    private fun room() = buildList {
        add(fill(-21, -1, -1, 21, 16, 46, "warped_planks"))
        add(fill(-20, 0, 0, 20, 15, 45, "air"))
        add(fill(-20, -1, 0, 20, -1, 45, "spruce_planks"))
        add(fill(-17, TITLE_Y, 1, 17, TITLE_Y + 4, 1, "light[level=15]"))
        for (x in -17..17 step 2) {
            for (z in 5..17 step 3) add(block(x, 2, z, "light[level=15]"))
        }
    }

    private fun title() = buildList {
        val glyphs = TITLE.map(GLYPHS::getValue)
        var x = -(glyphs.sumOf { it[0].length + 1 } - 1) / 2
        for (glyph in glyphs) {
            glyph.forEachIndexed { row, cells ->
                cells.forEachIndexed { column, cell -> if (cell == 'X') add(block(x + column, TITLE_Y + 4 - row, 0, TITLE_BLOCK)) }
            }
            x += glyph[0].length + 1
        }
    }

    private fun text(x: Double, y: Double, scale: Double, vararg runs: Pair<String, String>, z: Double = 0.05): String {
        val text = runs.joinToString(",", "[", "]") { (text, color) -> "{text:\"$text\",color:\"$color\"}" }
        return "summon minecraft:text_display $x ${Y + y} $z {text:$text,background:0,shadow:1b,line_width:1000," +
            "view_range:8f,brightness:{sky:15,block:15},transformation:{left_rotation:[0f,0f,0f,1f]," +
            "right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[${scale}f,${scale}f,${scale}f]}}"
    }

    private fun labels() = buildList {
        add(text(CAMERA_X, 7.45, 4.4, TAGLINE to "white"))
        for (row in ROWS) {
            add(text(row.x, 4.0, 10.0, row.gain to "green"))
            add(text(row.x, 3.05, 3.0, row.scene to "white"))
            add(text(row.x, 2.2, 3.0, "${row.before} → " to "white", "${row.after} FPS" to "green"))
        }
    }

    private fun roomItems(): List<String> {
        val random = Random(7)
        return List(400) {
            val z = random.nextDouble(6.5, 15.0)
            item(ROOM_ITEMS[it % ROOM_ITEMS.size], CAMERA_X + random.nextDouble(-18.6, -8.0) * (CAMERA_Z - z) / CAMERA_Z, Y, z)
        }
    }

    private fun roomChests() = buildList {
        add(fill(-4, 0, 11, 4, 2, 11, "chest[facing=south]"))
        listOf("Ores", "Stone", "Wood", "Food").forEachIndexed { i, name ->
            add(block(-3 + 2 * i, 1, 12, "oak_wall_sign[facing=south]${front(name)}"))
        }
        listOf("diamond", "iron_ingot", "apple", "redstone", "book").forEachIndexed { i, item ->
            add(frame(-4 + 2 * i, Y + 2, 12, 3, item))
        }
    }

    private fun stats(widthOf: (String) -> Int) = buildList {
        add(stat(STATS_Y, 7.0, widthOf("FPS with Mobium"), "FPS " to "white", "with Mobium" to "green"))
        ROWS.forEachIndexed { i, row ->
            val y = STATS_Y + 187.0 + i * 255.0
            add(stat(y, 20.0, widthOf(row.gain), row.gain to "green"))
            add(stat(y + 61.0, 5.5, widthOf(row.label), row.label to "white"))
        }
    }

    private fun stat(y: Double, size: Double, width: Int, vararg runs: Pair<String, String>): String {
        val (worldX, worldY, worldZ) = onScreen(STATS_X + (width / 2.0 - 1) * size, y + 2 * size, STATS_DEPTH)
        val text = runs.joinToString(",", "[", "]") { (text, color) -> "{text:\"$text\",color:\"$color\"}" }
        val scale = size * pixelSize(STATS_DEPTH) / 0.025
        return "summon minecraft:text_display $worldX $worldY $worldZ {text:$text,billboard:\"center\",background:0,shadow:1b," +
            "line_width:1000,brightness:{sky:15,block:15},transformation:{left_rotation:[0f,0f,0f,1f]," +
            "right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[${scale}f,${scale}f,${scale}f]}}"
    }

    private fun storageBlock(x: Int, y: Int, z: Int, state: String) = "setblock $x ${STORAGE_FLOOR + y} $z minecraft:$state strict"

    private fun storage() = buildList {
        add("fill -55 ${STORAGE_FLOOR - 2} -55 40 ${STORAGE_FLOOR - 2} 40 minecraft:cyan_concrete strict")
        add("fill 0 ${STORAGE_FLOOR - 1} 0 ${SIZE_X - 1} ${STORAGE_FLOOR - 1} ${SIZE_Z - 1} minecraft:stone_bricks strict")
        add("fill 0 ${STORAGE_FLOOR + 30} 0 ${SIZE_X - 1} ${STORAGE_FLOOR + 30} ${SIZE_Z - 1} minecraft:oak_leaves[persistent=true]")
        for (y in 0..1) {
            for (x in 0 until SIZE_X) add(storageBlock(x, y, 0, "chest[facing=south]"))
            for (z in 1 until SIZE_Z) add(storageBlock(0, y, z, "chest[facing=east]"))
        }
        SOUTH_SIGNS.forEachIndexed { i, name -> add(storageBlock(2 + 2 * i, 0, 1, "oak_wall_sign[facing=south]${front(name)}")) }
        EAST_SIGNS.forEachIndexed { i, name -> add(storageBlock(1, 0, 2 + 2 * i, "oak_wall_sign[facing=east]${front(name)}")) }
        SOUTH_FRAMES.forEachIndexed { i, item -> add(frame(1 + 2 * i, STORAGE_FLOOR + 1, 1, 3, item)) }
        EAST_FRAMES.forEachIndexed { i, item -> add(frame(1, STORAGE_FLOOR + 1, 1 + 2 * i, 5, item)) }
    }

    private fun front(name: String) = "{front_text:{messages:[\"\",\"$name\",\"\",\"\"]}}"

    private fun frame(x: Int, y: Int, z: Int, facing: Int, item: String) =
        "summon minecraft:item_frame $x $y $z {Facing:${facing}b,Fixed:1b," +
            "block_pos:[I;$x,$y,$z],Item:{id:\"minecraft:$item\",count:1}}"

    private fun storageItems(): List<String> {
        val random = Random(7)
        return STORAGE_ITEMS.mapIndexed { i, item ->
            val x = 2.3 + (i % 9 + random.nextDouble(-0.3, 0.3)) * 0.63
            val z = 3.5 + (i / 9 + random.nextDouble(-0.3, 0.3)) * 0.68
            item(item, x, STORAGE_FLOOR, z)
        }
    }

    private fun item(id: String, x: Double, y: Int, z: Double) =
        "summon minecraft:item %.2f $y %.2f {Item:{id:\"minecraft:$id\",count:1},PickupDelay:32767,Age:-32768}".format(Locale.ROOT, x, z)

    private fun mobs(mobs: List<Mob>, y: Int) = mobs.map {
        "summon minecraft:${it.kind} ${it.x} $y ${it.z} " +
            "{NoAI:1b,Silent:1b,PersistenceRequired:1b,Rotation:[${it.yaw}f,0f]${it.extra}}"
    }

    companion object {
        const val OUTPUT_PROPERTY = "mobium.banner"
        private const val WIDTH = 1920
        private const val HEIGHT = 1080
        private const val SIGN_HEIGHT = 1100
        private const val SETTLE_TICKS = 60

        private const val Y = 100
        private const val CAMERA_X = 0.5
        private const val CAMERA_Y = 10.0
        private const val CAMERA_Z = 42.0
        private const val EYE_HEIGHT = 1.62
        private const val FOV = 30

        private const val STORAGE_FLOOR = 150
        private const val SIZE_X = 8
        private const val SIZE_Z = 6
        private const val STORAGE_X = 555.0
        private const val STORAGE_Y = 545.0
        private const val VIEW_YAW = 135.0
        private const val VIEW_PITCH = 32.0
        private const val VIEW_DISTANCE = 20.0
        private const val STATS_X = 1130.0
        private const val STATS_Y = 178.0
        private const val STATS_DEPTH = 6.0

        private const val TITLE = "MOBIUM"
        private const val TAGLINE = "Faster chests, signs, mobs and dropped items"
        private const val TITLE_Y = 9
        private const val TITLE_BLOCK = "yellow_shulker_box[facing=south]"
        private val GLYPHS = mapOf(
            'M' to listOf("X...X", "XX.XX", "X.X.X", "X...X", "X...X"),
            'O' to listOf(".XXX.", "X...X", "X...X", "X...X", ".XXX."),
            'B' to listOf("XXXX.", "X...X", "XXXX.", "X...X", "XXXX."),
            'I' to listOf("XXX", ".X.", ".X.", ".X.", "XXX"),
            'U' to listOf("X...X", "X...X", "X...X", "X...X", ".XXX.")
        )

        private val ROWS = listOf(
            Row("dropped items", "1,000 dropped items", -12.8, 83, 239),
            Row("chests and signs", "1,000 chests and 300 signs", CAMERA_X, 300, 586),
            Row("mobs with Fresh Animations", "500 mobs with Fresh Animations", 13.8, 101, 136)
        )

        private val SOUTH_SIGNS = listOf("Diamonds", "Iron", "Gold")
        private val EAST_SIGNS = listOf("Ores", "Stone")
        private val SOUTH_FRAMES = listOf("diamond", "iron_ingot", "gold_ingot", "redstone")
        private val EAST_FRAMES = listOf("apple", "raw_iron", "bone")

        private val ROOM_MOBS = listOf(
            Mob("iron_golem", 8.5, 7.5, 8), Mob("villager", 10.8, 7.5, -5), Mob("cow", 13.2, 7.5, 40),
            Mob("enderman", 15.5, 7.0, 12), Mob("zombie", 7.3, 10.5, -10), Mob("creeper", 9.2, 10.8, 5),
            Mob("skeleton", 11.0, 10.5, 12), Mob("sheep", 13.2, 11.0, 30, ",Color:6b"), Mob("pig", 7.8, 14.0, -30),
            Mob("wolf", 9.8, 14.2, 10), Mob("cat", 11.3, 14.4, 25, ",variant:\"minecraft:red\""), Mob("fox", 12.7, 14.2, 35)
        )

        private val STORAGE_MOBS = listOf(
            Mob("creeper", 2.6, 2.6, -45), Mob("villager", 4.6, 2.2, -30), Mob("zombie", 6.6, 2.4, -20),
            Mob("pig", 1.9, 4.6, -60)
        )

        private val ROOM_ITEMS = """
            diamond emerald gold_ingot iron_ingot copper_ingot redstone lapis_lazuli amethyst_shard raw_gold raw_iron
            raw_copper netherite_ingot quartz coal apple golden_apple bread carrot baked_potato melon_slice sweet_berries
            cookie cooked_beef bone string feather leather slime_ball ender_pearl blaze_rod gunpowder arrow stick book paper
            egg bucket water_bucket lava_bucket diamond_pickaxe diamond_sword golden_axe iron_shovel bow compass clock
            name_tag red_dye blue_dye lime_dye yellow_dye oak_log cobblestone bricks tnt pumpkin melon hay_block glowstone
            sea_lantern bookshelf crafting_table red_wool light_blue_wool yellow_wool lime_wool oak_sapling poppy dandelion
        """.split(Regex("\\s+")).filter(String::isNotEmpty)

        private val STORAGE_ITEMS = """
            diamond carrot raw_gold ender_pearl bone emerald redstone golden_axe apple
            lapis_lazuli gold_ingot arrow iron_ingot melon_slice amethyst_shard bread diamond copper_ingot
            slime_ball raw_iron diamond_pickaxe emerald feather gold_ingot tnt coal cookie
            raw_copper compass diamond sweet_berries iron_ingot pumpkin emerald golden_apple redstone
        """.split(Regex("\\s+")).filter(String::isNotEmpty)
    }
}
