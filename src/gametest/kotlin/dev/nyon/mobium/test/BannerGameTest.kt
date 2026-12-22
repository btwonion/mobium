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
import kotlin.math.roundToInt
import kotlin.random.Random

@Suppress("unused")
class BannerGameTest : FabricClientGameTest {
    private class Row(val label: String, val before: Int, val after: Int, val x: Double)
    private class Mob(val kind: String, val x: Double, val z: Double, val yaw: Int, val extra: String = "")

    override fun runTest(context: ClientGameTestContext) {
        val output = System.getProperty(OUTPUT_PROPERTY)?.let(Path::of) ?: return
        context.worldBuilder().adjustSettings { it.setGenerateStructures(false) }.create().use { singleplayer ->
            context.runOnClient<RuntimeException> {
                if (!it.gui.hud.isHidden) it.gui.hud.toggle()
                it.options.fov().set(30)
                it.options.fovEffectScale().set(0.0)
                it.options.entityDistanceScaling().set(5.0)
                it.options.cloudStatus().set(CloudStatus.OFF)
                it.options.particles().set(ParticleStatus.MINIMAL)
                it.options.gamma().set(1.0)
                it.options.ambientOcclusion().set(true)
            }
            val commands = settings() + room() + title() + labels() + droppedItems() + storage() + mobs() + camera()
            run(singleplayer, commands)
            context.waitTicks(SETTLE_TICKS)
            singleplayer.connection.waitForChunksRender()
            context.waitTicks(SETTLE_TICKS)
            val featured = scaled(photo(context), WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
            ImageIO.write(featured, "png", output.resolve("mobium-featured.png").toFile())
            ImageIO.write(featured, "gif", output.resolve("mobium-featured.gif").toFile())

            run(singleplayer, sign())
            context.waitTicks(SETTLE_TICKS)
            singleplayer.connection.waitForChunksRender()
            ImageIO.write(cutOut(photo(context)), "png", output.resolve("mobium-banner.png").toFile())
        }
    }

    private fun run(singleplayer: TestSingleplayerContext, commands: List<String>) {
        singleplayer.server.runOnServer<RuntimeException> { server ->
            val source = checkNotNull(server.createCommandSourceStack())
            commands.forEach { server.commands.performPrefixedCommand(source, it) }
        }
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
        "gamerule max_block_modifications 1000000", "gamerule spawn_mobs false", "gamerule random_tick_speed 0"
    )

    private fun camera() = listOf(
        "gamemode spectator @a", "tp @a $CAMERA_X ${Y + CAMERA_Y - EYE_HEIGHT} $CAMERA_Z 180 7.5"
    )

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
            add(text(row.x, 4.0, 10.0, "+${((row.after.toDouble() / row.before - 1) * 100).roundToInt()} %" to "green"))
            add(text(row.x, 3.05, 3.0, row.label to "white"))
            add(text(row.x, 2.2, 3.0, "${row.before} → " to "white", "${row.after} FPS" to "green"))
        }
    }

    private fun droppedItems(): List<String> {
        val random = Random(7)
        return List(400) {
            val z = random.nextDouble(6.5, 15.0)
            val x = CAMERA_X + random.nextDouble(-18.6, -8.0) * (CAMERA_Z - z) / CAMERA_Z
            "summon minecraft:item %.2f $Y %.2f {Item:{id:\"minecraft:${ITEMS[it % ITEMS.size]}\",count:1},PickupDelay:32767,Age:-32768}"
                .format(Locale.ROOT, x, z)
        }
    }

    private fun storage() = buildList {
        add(fill(-4, 0, 11, 4, 2, 11, "chest[facing=south]"))
        listOf("Ores", "Stone", "Wood", "Food").forEachIndexed { i, name ->
            add("setblock ${-3 + 2 * i} ${Y + 1} 12 minecraft:oak_wall_sign[facing=south]{front_text:{messages:[\"\",\"$name\",\"\",\"\"]}} strict")
        }
        listOf("diamond", "iron_ingot", "apple", "redstone", "book").forEachIndexed { i, item ->
            val x = -4 + 2 * i
            add("summon minecraft:item_frame ${x + 0.5} ${Y + 2.5} 12.03 {Facing:3b,Fixed:1b,block_pos:[I;$x,${Y + 2},12],Item:{id:\"minecraft:$item\",count:1}}")
        }
    }

    private fun mobs() = MOBS.map {
        "summon minecraft:${it.kind} ${it.x} $Y ${it.z} {NoAI:1b,Silent:1b,PersistenceRequired:1b,Rotation:[${it.yaw}f,0f]${it.extra}}"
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
            Row("1,000 dropped items", 83, 239, -12.8),
            Row("1,000 chests and 300 signs", 300, 586, CAMERA_X),
            Row("500 mobs with Fresh Animations", 101, 136, 13.8)
        )

        private val MOBS = listOf(
            Mob("iron_golem", 8.5, 7.5, 8), Mob("villager", 10.8, 7.5, -5), Mob("cow", 13.2, 7.5, 40),
            Mob("enderman", 15.5, 7.0, 12), Mob("zombie", 7.3, 10.5, -10), Mob("creeper", 9.2, 10.8, 5),
            Mob("skeleton", 11.0, 10.5, 12), Mob("sheep", 13.2, 11.0, 30, ",Color:6b"), Mob("pig", 7.8, 14.0, -30),
            Mob("wolf", 9.8, 14.2, 10), Mob("cat", 11.3, 14.4, 25, ",variant:\"minecraft:red\""), Mob("fox", 12.7, 14.2, 35)
        )

        private val ITEMS = """
            diamond emerald gold_ingot iron_ingot copper_ingot redstone lapis_lazuli amethyst_shard raw_gold raw_iron
            raw_copper netherite_ingot quartz coal apple golden_apple bread carrot baked_potato melon_slice sweet_berries
            cookie cooked_beef bone string feather leather slime_ball ender_pearl blaze_rod gunpowder arrow stick book paper
            egg bucket water_bucket lava_bucket diamond_pickaxe diamond_sword golden_axe iron_shovel bow compass clock
            name_tag red_dye blue_dye lime_dye yellow_dye oak_log cobblestone bricks tnt pumpkin melon hay_block glowstone
            sea_lantern bookshelf crafting_table red_wool light_blue_wool yellow_wool lime_wool oak_sapling poppy dandelion
        """.split(Regex("\\s+")).filter(String::isNotEmpty)
    }
}
