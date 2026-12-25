package com.vidzy.app.engine

/**
 * Prewarm: Neodragon's first-frame graphs are loaded in the background while the create screen
 * is open, so the first video does not start with ~5 s of loading (CLIP-G alone is 1.4 GB). The
 * reference app (neodragon-demo) measured its first frame at 7.5 s cold against 2.2 s warm.
 * Pure decisions here (unit-tested); the loading itself is Jobs.startPrewarm.
 */
object Prewarm {
    enum class State { IDLE, LOADING, READY, PARTIAL, STOPPED }

    /** Biggest first: CLIP-G is the slowest single load. Image mode uses the same graphs. */
    val FIRST_FRAME = listOf("clipg", "ssd1bunet", "clipl", "ssd1bvaedec")

    /**
     * What to load now, or nothing. [startImage]: the user picked a picture for a video, so the
     * SSD-1B first frame is skipped and only CLIP-G (the pooled text embedding) is worth loading.
     */
    fun graphs(neodragon: Boolean, packReady: Boolean, busy: Boolean, chipOk: Boolean, startImage: Boolean): List<String> = when {
        !neodragon || !packReady || busy || !chipOk -> emptyList()
        startImage -> listOf("clipg")
        else -> FIRST_FRAME
    }

    /** The state after a prewarm pass loaded [done] of [total] graphs. */
    fun after(done: Int, total: Int, stopped: Boolean): State = when {
        done >= total -> State.READY
        stopped -> State.STOPPED
        done > 0 -> State.PARTIAL
        else -> State.IDLE
    }
}
