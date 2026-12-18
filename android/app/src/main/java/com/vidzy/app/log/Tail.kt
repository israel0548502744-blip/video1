package com.vidzy.app.log

/** The last lines of long files without holding all of them in memory. Pure, so it is unit-tested. */
object Tail {
    /** The last [n] items of [items], in order; keeps at most [n] in memory at a time. */
    fun <T> last(items: Sequence<T>, n: Int): List<T> {
        if (n <= 0) return emptyList()
        val q = ArrayDeque<T>(minOf(n, 4096))
        for (x in items) { if (q.size == n) q.removeFirst(); q.addLast(x) }
        return q.toList()
    }
}
