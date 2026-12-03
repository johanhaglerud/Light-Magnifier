package se.lightmagnifier.tool

import android.graphics.Rect
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

// PP-DocLayoutV4 produces both local successor and global precedence logits.
// The two scores let a column stay together even when another starts higher.
internal object ReadingOrder {
    private const val QueryCount = 300

    fun sort(queries: List<Int>, relations: FloatBuffer, successors: FloatBuffer): List<Int> {
        val n = queries.size
        val score = Array(n) { from ->
            DoubleArray(n) { to ->
                if (from == to) 0.0 else {
                    val logit = relations[queries[from] * QueryCount + queries[to]].toDouble()
                    1 / (1 + exp(-logit))
                }
            }
        }
        val candidates = buildList {
            for (from in queries.indices) for (to in queries.indices) {
                val weight = successors[queries[from] * QueryCount + queries[to]]
                if (from != to && weight > 0) add(Link(from, to, weight))
            }
        }.sortedByDescending { it.weight }
        val graph = Array(n) { mutableListOf<Int>() }
        val incoming = IntArray(n)
        val component = IntArray(n) { it }
        fun root(node: Int): Int {
            var current = node
            while (current != component[current]) current = component[current]
            return current
        }
        for ((from, to) in candidates) {
            if (reachable(graph, to, from)) continue
            graph[from].add(to)
            incoming[to]++
            component[root(from)] = root(to)
        }
        val votes = DoubleArray(n) { to -> queries.indices.sumOf { from -> score[from][to] } }
        return queries.indices.groupBy(::root).values.sortedBy { nodes ->
            nodes.map { votes[it] }.average()
        }.flatMap { nodes ->
            val ready = nodes.filter { incoming[it] == 0 }.toMutableList()
            buildList {
                while (ready.isNotEmpty()) {
                    val best = ready.maxWith(compareBy<Int> { from -> ready.sumOf { to -> score[from][to] } }
                        .thenBy { -it })
                    add(best)
                    ready.remove(best)
                    for (to in graph[best]) {
                        incoming[to]--
                        if (incoming[to] == 0) ready.add(to)
                    }
                }
            }
        }
    }

    private data class Link(val from: Int, val to: Int, val weight: Float)

    private fun reachable(graph: Array<MutableList<Int>>, start: Int, target: Int): Boolean {
        val seen = BooleanArray(graph.size)
        val pending = ArrayDeque<Int>()
        pending.add(start)
        seen[start] = true
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            if (node == target) return true
            for (next in graph[node]) {
                if (!seen[next]) {
                    seen[next] = true
                    pending.add(next)
                }
            }
        }
        return false
    }
}

// Decode the DB text map into connected regions, including a margin for the
// character strokes that sit outside its high-confidence centre.
internal fun textBoxes(mask: FloatBuffer, width: Int, height: Int, imageWidth: Int, imageHeight: Int): List<Rect> {
    val size = width * height
    val seen = BooleanArray(size)
    val queue = IntArray(size)
    val dx = imageWidth.toFloat() / width
    val dy = imageHeight.toFloat() / height
    return buildList {
        for (start in 0 until size) {
            if (seen[start] || mask[start] < .2f) continue
            var head = 0
            var tail = 1
            var score = 0f
            queue[0] = start
            seen[start] = true
            var left = start % width
            var right = left
            var top = start / width
            var bottom = top
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                val y = index / width
                score += mask[index]
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
                for (offsetY in -1..1) for (offsetX in -1..1) {
                    val nextX = x + offsetX
                    val nextY = y + offsetY
                    if (nextX !in 0 until width || nextY !in 0 until height) continue
                    val next = nextY * width + nextX
                    if (!seen[next] && mask[next] >= .2f) {
                        seen[next] = true
                        queue[tail++] = next
                    }
                }
            }
            val w = right - left + 1
            val h = bottom - top + 1
            if (tail < 8 || w < 3 || h < 3 || score / tail < .45f) continue
            val pad = (1.4f * w * h / (2 * (w + h))).coerceAtLeast(2f)
            add(Rect(
                ((left - pad) * dx).roundToInt().coerceIn(0, imageWidth - 1),
                ((top - pad) * dy).roundToInt().coerceIn(0, imageHeight - 1),
                ((right + 1 + pad) * dx).roundToInt().coerceIn(1, imageWidth),
                ((bottom + 1 + pad) * dy).roundToInt().coerceIn(1, imageHeight),
            ))
        }
    }
}

internal fun textRows(boxes: List<Rect>): List<List<Rect>> {
    val rows = mutableListOf<MutableList<Rect>>()
    for (box in boxes.sortedBy { it.exactCenterY() }) {
        val row = rows.lastOrNull()
        val previous = row?.firstOrNull()
        if (previous != null && abs(previous.exactCenterY() - box.exactCenterY()) <
            .45f * maxOf(previous.height(), box.height())) {
            row.add(box)
        } else {
            rows.add(mutableListOf(box))
        }
    }
    return rows.map { row -> row.sortedBy { it.left } }
}
