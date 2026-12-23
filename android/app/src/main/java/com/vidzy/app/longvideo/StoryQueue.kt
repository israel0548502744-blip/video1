package com.vidzy.app.longvideo

import kotlin.coroutines.cancellation.CancellationException

/** How making one part ended. */
sealed interface Outcome {
    data class Made(val ms: Long, val frames: Int) : Outcome
    /** The phone is too hot to go on now. */
    data class Hot(val why: String) : Outcome
    /** The phone ran out of memory; the models were closed. */
    data class NoMemory(val why: String) : Outcome
    data class Failed(val why: String) : Outcome
    data object Cancelled : Outcome
}

/** What the queue needs from the app; a fake in the tests. */
interface PartMaker {
    suspend fun make(s: Story, i: Int): Outcome
    /** Waits until the phone is cool. False: it stayed hot for too long. */
    suspend fun cool(): Boolean
}

/**
 * Makes the missing parts of a long video one after another, in order, because each one starts from
 * the last picture of the one before. [onChange] gets the story after every part and saves it; the
 * end ([Step.DONE] or [Step.STOPPED]) is only returned, because the parts must still be joined.
 * Heat: waits and tries the same part again. Memory: tries once more. Anything else stops here, with
 * every finished part kept, and the next start goes on from the same part.
 */
class StoryQueue(private val maker: PartMaker, private val onChange: (Story) -> Unit) {
    companion object {
        const val HOT_TRIES = 3
        const val STOPPED = "עצרת את היצירה."
    }

    suspend fun run(start: Story): Story {
        var s = start.copy(step = Step.MAKING, note = null)
        fun set(n: Story) { s = n; onChange(n) }
        fun stop(why: String) = s.copy(step = Step.STOPPED, note = why)
        set(s)
        while (true) {
            val i = s.next ?: break
            var hot = 0; var memory = 0
            while (true) {
                val out = try { maker.make(s, i) } catch (e: CancellationException) { Outcome.Cancelled }
                    catch (e: Throwable) { Outcome.Failed(e.message ?: e.javaClass.simpleName) }
                when (out) {
                    is Outcome.Made -> { set(s.with(i, s.parts[i].copy(made = true, ms = out.ms, frames = out.frames))); break }
                    is Outcome.Hot -> {
                        val cooled = ++hot <= HOT_TRIES && try { maker.cool() } catch (e: CancellationException) { return stop(STOPPED) }
                        if (!cooled) return stop(out.why)
                    }
                    is Outcome.NoMemory -> if (++memory > 1) return stop(out.why)
                    is Outcome.Failed -> return stop(out.why)
                    Outcome.Cancelled -> return stop(STOPPED)
                }
            }
        }
        return s.copy(step = Step.DONE, note = null)
    }
}

/** Time estimates, always from real runs when there are any. */
object Eta {
    /** One Neodragon run on the S25, from the user's own phone (2:09). */
    const val DEFAULT_PART_MS = 130_000L

    /** What one part takes: from this video's finished parts, else from [past] runs, else the default. */
    fun partMs(s: Story?, past: List<Long>): Long {
        fun mid(l: List<Long>) = l.filter { it > 0 }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
        return mid(s?.parts.orEmpty().filter { it.made }.map { it.ms }) ?: mid(past.takeLast(5)) ?: DEFAULT_PART_MS
    }

    /** "בערך 11 דקות". */
    fun he(ms: Long): String {
        val min = Math.round(ms / 60_000.0).toInt()
        return when { min <= 1 -> "בערך דקה"; min == 2 -> "בערך 2 דקות"; else -> "בערך $min דקות" }
    }
}
