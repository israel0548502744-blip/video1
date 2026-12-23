package com.vidzy.app.lab

import kotlin.coroutines.cancellation.CancellationException

/** What the queue needs from the app; a fake in the tests. */
interface LabHost {
    /** Closes every loaded model, so the next one starts with the memory free. */
    suspend fun freeModels()
    /** Waits until the phone is cool enough. False: too hot to go on at all. */
    suspend fun coolDown(giveUp: () -> Boolean): Boolean
    /** Runs one model to its end and returns what came out, whatever the outcome. */
    suspend fun run(c: Comparison, item: LabItem): LabItem
}

/**
 * Runs the waiting models of a comparison one after another. Never two at once: the models are
 * closed before each run, and the next run starts only after the last one returned. A model that
 * fails is recorded and the next one runs. [onChange] gets the comparison after every step.
 */
class LabQueue(private val host: LabHost, private val onChange: (Comparison) -> Unit) {
    @Volatile var stopped = false; private set
    @Volatile private var skip = false

    /** Ends the comparison after the current model stops; the caller cancels that model. */
    fun stop() { stopped = true }
    /** Leaves the current model and goes on to the next; the caller cancels the model. */
    fun skip() { skip = true }

    suspend fun run(start: Comparison): Comparison {
        var c = start
        fun set(i: Int, item: LabItem) { c = c.with(i, item); onChange(c) }
        try {
            for (i in start.items.indices) {
                val item = c.items[i]
                if (item.status != LabStatus.WAITING) continue
                if (stopped) { set(i, item.copy(status = LabStatus.SKIPPED)); continue }
                skip = false
                set(i, item.copy(status = LabStatus.RUNNING))
                val out = try {
                    host.freeModels()
                    when {
                        !host.coolDown { stopped || skip } -> { stopped = true; item.copy(status = LabStatus.THERMAL, note = "הטלפון חם מדי, אז ההשוואה נעצרה") }
                        stopped || skip -> item.copy(status = LabStatus.CANCELLED)
                        else -> host.run(c, item)
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Throwable) { item.copy(status = LabStatus.FAILED, note = e.message ?: e.javaClass.simpleName) }
                if (out.status == LabStatus.CANCELLED) {
                    // Cancelled by "skip": go on. Cancelled any other way (stop, the create screen's
                    // cancel button, Android's 6-hour limit): the user wants quiet, so all of it stops.
                    if (skip) set(i, out.copy(status = LabStatus.SKIPPED, note = "דילגת על המודל הזה"))
                    else { stopped = true; set(i, out) }
                } else set(i, out)
            }
        } finally { host.freeModels() }
        return c
    }
}
