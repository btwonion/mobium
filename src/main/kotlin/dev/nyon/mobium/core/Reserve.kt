package dev.nyon.mobium.core

object Reserve {
    const val TINY_PROPERTY = "mobium.tinyReserves"

    @JvmField
    val tiny = System.getProperty(TINY_PROPERTY) == "true"

    fun start(size: Int): Int = start(size, tiny)

    fun start(size: Long): Long = if (tiny) 1L else size

    internal fun start(size: Int, tiny: Boolean): Int = if (tiny) 1 else size

    fun grown(capacity: Int, needed: Int): Int {
        if (needed < 0) throw OutOfMemoryError("more than ${Int.MAX_VALUE} entries needed")
        return grown(capacity.toLong(), needed.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun grown(capacity: Long, needed: Long): Long {
        var size = maxOf(1L, capacity)
        while (size < needed) size *= 2
        return size
    }
}
