package se.lightmagnifier.tool

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SharpFramesTest {
    private val width = 64
    private val height = 64

    @Test
    fun sharpCenterBeatsNewerFlatFrame() {
        val frames = SharpFrames(width, height)
        val sharp = pixels(1) { x, y -> if ((x + y) % 2 == 0) 230 else 25 }
        frames.add(sharp, 100)
        frames.add(pixels(2) { _, _ -> 100 }, 160)

        assertEquals(1, frames.best(170, 2f)?.last()?.toInt())
        assertNull(frames.best(561, 2f))
    }

    @Test
    fun newestWinsWhenEquallySharp() {
        val frames = SharpFrames(width, height)
        repeat(5) { frames.add(pixels(it) { _, _ -> 100 }, it * 75L) }

        assertEquals(4, frames.best(301, 1f)?.last()?.toInt())
    }

    private fun pixels(id: Int, luma: (Int, Int) -> Int) = ByteArray(width * height * 3 / 2).apply {
        repeat(width * height) { index -> this[index] = luma(index % width, index / width).toByte() }
        this[lastIndex] = id.toByte()
    }
}
