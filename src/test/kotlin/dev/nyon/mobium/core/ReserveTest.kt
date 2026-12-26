package dev.nyon.mobium.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readLines

class ReserveTest {
    @Test
    fun `tiny reserves start at one`() {
        assertEquals(64, Reserve.start(64, tiny = false))
        assertEquals(1, Reserve.start(64, tiny = true))
    }

    @Test
    fun `growing doubles until the needed size fits`() {
        assertEquals(64, Reserve.grown(64, 64))
        assertEquals(128, Reserve.grown(64, 65))
        assertEquals(1024L, Reserve.grown(1L, 1000L))
        assertEquals(1L, Reserve.grown(0L, 0L))
    }

    @Test
    fun `growing past the int range fails instead of looping`() {
        assertEquals(Int.MAX_VALUE, Reserve.grown(1 shl 30, (1 shl 30) + 1))
        assertThrows(OutOfMemoryError::class.java) { Reserve.grown(1 shl 30, Int.MIN_VALUE) }
    }

    @Test
    fun `every fixed starting size goes through Reserve`() {
        val fixed = Regex("""const val (INITIAL|GROWTH|SETS)_\w+|\bnmem(Re)?[aA]lloc\((?!4\)|64\))|ByteBufferBuilder\(\d""")
        val found = ArrayList<String>()
        for (module in listOf("cache", "offload", "gpu")) {
            Files.walk(sources().resolve(module)).use { files ->
                files.filter { it.extension == "kt" }.forEach { file ->
                    file.readLines().forEachIndexed { i, line -> if (fixed.containsMatchIn(line)) found += "${file.fileName}:${i + 1} ${line.trim()}" }
                }
            }
        }
        assertTrue(found.isEmpty()) { found.joinToString("\n") }
    }

    private fun sources(): Path {
        var directory: Path? = Path.of("").toAbsolutePath()
        while (directory != null) {
            val sources = directory.resolve("src/main/kotlin/dev/nyon/mobium")
            if (Files.isDirectory(sources)) return sources
            directory = directory.parent
        }
        throw IllegalStateException("no sources above ${Path.of("").toAbsolutePath()}")
    }
}
