package com.vidzy.app.engine

/**
 * Which loaded NPU graphs to keep and which to close. Pure, so it is unit-tested.
 *
 * Every loaded context binary holds about its own size of RAM (the HTP copies the weights out of
 * the file). Neodragon's three MMDiT stages are ~1.5 GB each and run in a fixed cycle, six times
 * per video; reloading each one costs 4-6 s against <1 s of work. So graphs stay loaded while RAM
 * allows, and the rule that keeps the phone safe is checked BEFORE every load:
 *
 *     free RAM - size of the graph about to load >= margin, and Android does not report low memory
 *
 * If that fails, open graphs are closed (in [victims] order, one at a time, measuring again after
 * each) until it holds or nothing is left. A load therefore never takes free RAM below the margin
 * because of a graph kept for later.
 *
 * The MMDiT loop is the exception that pays for itself: the three stages are loaded once before
 * unit 1 and PINNED until the last unit ([LOOP_MARGIN_MB], never evicted). If the phone can't hold
 * all three above that lower margin, the cache falls back to the cycle-aware behaviour above.
 */
object GraphKeep {
    /** RAM that must stay free after a load, for the raw QNN runner (below this Android may kill the app). */
    const val MARGIN_MB = 1536L

    /**
     * RAM that must stay free while the three MMDiT stages are pinned for the loop. Lower than
     * [MARGIN_MB] on purpose: during the loop nothing else loads (the first-frame and text graphs are
     * closed first), the app's own heap is small and steady, and reloading a 1.5 GB stage 12 extra
     * times per video was most of apk-14's 2:09. The reference app (neodragon-demo, same S25 Ultra,
     * same binaries) measured 1541 MB free with all three stages resident and ran 49 frames in
     * 23.5-26.9 s; 900 MB leaves room for the per-call working set (latents, attention mask, rope
     * tables, outputs: tens of MB) and for Android itself. Below it, or when Android reports low
     * memory, the pin is dropped (see [pinHolds]).
     */
    const val LOOP_MARGIN_MB = 900L

    /** The MMDiT stage graphs, in the order the loop calls them. */
    val STAGES = listOf("mmdit_s0fs", "mmdit_s1fs", "mmdit_s2fs")

    /**
     * Graphs that run once per video before the MMDiT loop (text encoders, the SSD-1B first frame,
     * the VAE encoder). All are closed before the stages are pinned.
     */
    val ONCE_PER_RUN = listOf("cliplp", "clipl", "clipg", "distilt5f", "ctxadaptfp16", "ssd1bunet", "ssd1bvaedec", "vaeenc")

    /** The margin in force: the lower one only while the MMDiT stages are pinned. */
    fun margin(pinned: Boolean): Long = if (pinned) LOOP_MARGIN_MB else MARGIN_MB

    /** Whether [needMb] can be loaded now without closing anything. */
    fun fits(availMb: Long, lowMemory: Boolean, needMb: Long, marginMb: Long = MARGIN_MB): Boolean =
        !lowMemory && availMb - needMb >= marginMb

    /** Whether a graph may stay loaded after use (the next load re-checks with its own size). */
    fun keepAfterUse(availMb: Long, lowMemory: Boolean, marginMb: Long = MARGIN_MB): Boolean =
        !lowMemory && availMb >= marginMb

    /** Whether the next stage may be loaded for the pin: it must leave [LOOP_MARGIN_MB] free. */
    fun canPin(availMb: Long, lowMemory: Boolean, needMb: Long): Boolean = fits(availMb, lowMemory, needMb, LOOP_MARGIN_MB)

    /** Whether pinned stages may stay (after each pinned load, and before each pinned call). */
    fun pinHolds(availMb: Long, lowMemory: Boolean): Boolean = keepAfterUse(availMb, lowMemory, LOOP_MARGIN_MB)

    /**
     * The order to close [open] graphs (least recently used first) to make room for [loading].
     * Graphs outside [cycle] go first, oldest first: they are not needed again soon. Then graphs in
     * the cycle, the one whose next use is farthest away first. Plain LRU would close the very
     * graph the cycle needs next (s0, s1, s2 with room for two misses every time). [pinned] graphs
     * are never closed.
     */
    fun victims(open: List<String>, loading: String, cycle: List<String>, pinned: Set<String> = emptySet()): List<String> {
        val others = open.filter { it != loading && it !in cycle && it !in pinned }
        val at = cycle.indexOf(loading)
        val inCycle = open.filter { it != loading && it in cycle && it !in pinned }
            .sortedByDescending { if (at < 0) 0 else (cycle.indexOf(it) - at + cycle.size) % cycle.size }
        return others + inCycle
    }

    /**
     * The RAM a graph is counted at when it is about to load: its file size, or what its last load
     * actually took from free RAM if that was more (measured, so a graph that costs more than its
     * file can't slip past the margin twice).
     */
    fun needMb(fileMb: Long, measuredMb: Long?): Long = maxOf(fileMb, measuredMb ?: 0L)

    /**
     * Whether the native loader drops the binary's page cache after the context exists
     * (posix_fadvise DONTNEED). Only for graphs read once per run: the MMDiT stages keep their
     * file pages cached, so the next video's pin reads them from RAM instead of flash (the
     * reference app never drops the cache and loads warm). The cache is clean and reclaimable, so
     * Android takes it back under pressure without killing anything.
     */
    fun dropPageCache(graph: String): Boolean = graph !in STAGES
}
