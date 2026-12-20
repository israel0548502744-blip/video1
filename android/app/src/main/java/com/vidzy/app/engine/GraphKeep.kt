package com.vidzy.app.engine

/**
 * Which loaded NPU graphs to keep and which to close. Pure, so it is unit-tested.
 *
 * Every loaded context binary holds about its own size of RAM (the HTP copies the weights out of
 * the file). Neodragon's three MMDiT stages are ~1.5 GB each and run in a fixed cycle, six times
 * per video; reloading each one costs 4-6 s against <1 s of work. So graphs stay loaded while RAM
 * allows, and the rule that keeps the phone safe is checked BEFORE every load:
 *
 *     free RAM - size of the graph about to load >= [MARGIN_MB], and Android does not report low memory
 *
 * If that fails, open graphs are closed (in [victims] order, one at a time, measuring again after
 * each) until it holds or nothing is left. A load therefore never takes free RAM below the margin
 * because of a graph kept for later.
 */
object GraphKeep {
    /** RAM that must stay free after a load, for the raw QNN runner (below this Android may kill the app). */
    const val MARGIN_MB = 1536L

    /** Whether [needMb] can be loaded now without closing anything. */
    fun fits(availMb: Long, lowMemory: Boolean, needMb: Long, marginMb: Long = MARGIN_MB): Boolean =
        !lowMemory && availMb - needMb >= marginMb

    /** Whether a graph may stay loaded after use (the next load re-checks with its own size). */
    fun keepAfterUse(availMb: Long, lowMemory: Boolean, marginMb: Long = MARGIN_MB): Boolean =
        !lowMemory && availMb >= marginMb

    /**
     * The order to close [open] graphs (least recently used first) to make room for [loading].
     * Graphs outside [cycle] go first, oldest first: they are not needed again soon. Then graphs in
     * the cycle, the one whose next use is farthest away first. Plain LRU would close the very
     * graph the cycle needs next (s0, s1, s2 with room for two misses every time).
     */
    fun victims(open: List<String>, loading: String, cycle: List<String>): List<String> {
        val others = open.filter { it != loading && it !in cycle }
        val at = cycle.indexOf(loading)
        val inCycle = open.filter { it != loading && it in cycle }
            .sortedByDescending { if (at < 0) 0 else (cycle.indexOf(it) - at + cycle.size) % cycle.size }
        return others + inCycle
    }

    /**
     * The RAM a graph is counted at when it is about to load: its file size, or what its last load
     * actually took from free RAM if that was more (measured, so a graph that costs more than its
     * file can't slip past the margin twice).
     */
    fun needMb(fileMb: Long, measuredMb: Long?): Long = maxOf(fileMb, measuredMb ?: 0L)
}
