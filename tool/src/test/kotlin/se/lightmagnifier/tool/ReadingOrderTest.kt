package se.lightmagnifier.tool

import java.nio.FloatBuffer
import kotlin.test.Test
import kotlin.test.assertEquals

class ReadingOrderTest {
    @Test fun keepsColumnsTogetherWhenTheirRowsInterleave() {
        val queries = listOf(11, 6, 8, 3)
        val expected = listOf(1, 3, 0, 2)
        val precedence = FloatBuffer.allocate(300 * 300)
        for ((position, first) in expected.withIndex()) {
            for (second in expected.drop(position + 1)) {
                precedence.put(queries[first] * 300 + queries[second], 8f)
                precedence.put(queries[second] * 300 + queries[first], -8f)
            }
        }
        val successors = FloatBuffer.allocate(300 * 300)
        successors.put(6 * 300 + 3, 8f)
        successors.put(11 * 300 + 8, 8f)
        successors.put(3 * 300 + 6, 1f)
        assertEquals(expected, ReadingOrder.sort(queries, precedence, successors))
    }
}
