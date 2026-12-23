package com.vidzy.app

import android.content.Context
import com.vidzy.app.engine.Latent
import com.vidzy.app.longvideo.Chain
import com.vidzy.app.longvideo.Eta
import com.vidzy.app.longvideo.LongVideo
import com.vidzy.app.longvideo.Outcome
import com.vidzy.app.longvideo.Part
import com.vidzy.app.longvideo.PartColors
import com.vidzy.app.longvideo.PartMaker
import com.vidzy.app.longvideo.Plan
import com.vidzy.app.longvideo.Step
import com.vidzy.app.longvideo.Story
import com.vidzy.app.longvideo.StoryAi
import com.vidzy.app.longvideo.StoryQueue
import com.vidzy.app.longvideo.StoryStore
import com.vidzy.app.post.ColorStats
import com.vidzy.app.post.Frame
import com.vidzy.app.post.clamp255
import com.vidzy.app.post.rgb
import com.vidzy.app.post.toBitmap
import com.vidzy.app.post.toFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/** Long videos: the plan, the AI's answer, the chain's colours, and going on after a stop. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LongVideoTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private fun story(seconds: Int = 10, smooth: Boolean = false) = Story.new("s1", 1, " שועל ובלון ", seconds, false, smooth, 7)
    private fun full(s: Story) = s.copy(scene = "a small red fox, snowy forest", parts = s.parts.mapIndexed { i, p -> p.copy(he = "חלק $i", en = "the fox does thing $i") })
    private fun answer(n: Int) = "SCENE: a small red fox, snowy forest, soft light\n" + (1..n).joinToString("\n") { "PART $it: the fox walks $it steps\nHEBREW $it: השועל הולך $it" }

    // ---- the plan ------------------------------------------------------------------------------

    @Test fun partsReachTheAskedLength() {
        assertEquals(5, Plan.parts(10, false)); assertEquals(10, Plan.parts(20, false))
        for (sec in listOf(10, 20)) for (smooth in listOf(false, true)) {
            val n = Plan.parts(sec, smooth)
            val frames = (0 until n).sumOf { Plan.adds(it, smooth) }
            assertTrue("$sec $smooth: $frames", frames >= sec * 24 && frames - Plan.adds(n - 1, smooth) < sec * 24)
        }
        assertEquals(48, Plan.adds(3, false)); assertEquals(32, Plan.adds(3, true))
    }

    // ---- the AI's answer -----------------------------------------------------------------------

    @Test fun theMessageAsksForEveryPart() {
        val m = StoryAi.message(" שועל ", 5, 10)
        assertTrue("הרעיון שלי: שועל\n" in m)
        for (i in 1..5) assertTrue("PART $i: ..." in m && "HEBREW $i: ..." in m)
        assertFalse("PART 6" in m)
        assertFalse(m.lines().any { it.startsWith(" ") || it.startsWith("|") })
    }

    @Test fun aPlainAnswerIsRead() {
        val a = StoryAi.read(answer(5), 5)
        assertNull(a.problem)
        assertEquals("a small red fox, snowy forest, soft light", a.scene)
        assertEquals("השועל הולך 3" to "the fox walks 3 steps", a.parts[2])
    }

    @Test fun aDecoratedAnswerIsRead() {
        val a = StoryAi.read("""
            בשמחה! הנה הסיפור:

            ```
            **SCENE:** "A small red fox, snowy forest"

            **Part 1:** The fox looks up.
            - Hebrew 1: ${"\u200F"}השועל מסתכל למעלה
            ### PART 2 –
            The fox walks
            * HEBREW: השועל הולך
            > part #3 (2s): The fox jumps
              over a log
            HEBREW 3: השועל קופץ
            ```

            בהצלחה! רוצה שאכתוב גם המשך?
        """.trimIndent(), 3)
        assertNull(a.problem)
        assertEquals("A small red fox, snowy forest", a.scene)
        assertEquals(listOf("השועל מסתכל למעלה" to "The fox looks up.", "השועל הולך" to "The fox walks", "השועל קופץ" to "The fox jumps over a log"), a.parts)
    }

    @Test fun chatterAfterTheAnswerIsNotTakenAsPartOfIt() {
        val a = StoryAi.read(answer(2) + "\n\nLet me know if you want changes!", 2)
        assertEquals("השועל הולך 2", a.parts[1].first)
    }

    @Test fun aHebrewWordThatStartsLikeALabelIsText() {
        val a = StoryAi.read("SCENE: a fox\nPART 1: it runs\nHEBREW 1: השועל\nPART 2: Part of the ice breaks\nHEBREW 2: חלק מהקרח נשבר", 2)
        assertNull(a.problem)
        assertEquals("חלק מהקרח נשבר" to "Part of the ice breaks", a.parts[1])
    }

    @Test fun problemsAreSaidPlainly() {
        assertTrue("אין שום דבר" in StoryAi.read("", 5).problem!!)
        assertTrue("לא מצאתי" in StoryAi.read("סתם טקסט שהועתק", 5).problem!!)
        assertTrue("חלק 5" in StoryAi.read(answer(4), 5).problem!!)
        assertTrue("חלקים 3, 4 ו-5" in StoryAi.read(answer(2), 5).problem!!)
        assertTrue("באנגלית" in StoryAi.read(answer(5).replace("the fox walks 2 steps", "השועל הולך"), 5).problem!!)
        assertTrue("SCENE" in StoryAi.read(answer(5).substringAfter("\n"), 5).problem!!)
        assertTrue("ההודעה שלנו" in StoryAi.read(StoryAi.message("שועל", 5, 10), 5).problem!!)
        assertNull(StoryAi.read(answer(7), 5).problem)   // more than asked: the first five are used
    }

    @Test fun aLongTextLosesItsDescriptionAndNotItsAction() {
        val scene = (1..60).joinToString(" ") { "s$it" }
        val p = StoryAi.prompt(scene, "the fox jumps over the log.")
        assertTrue(p.endsWith("the fox jumps over the log")); assertTrue(p.split(" ").size <= 50)
        assertEquals("a fox. it runs", StoryAi.prompt("a fox.", "it runs"))
        assertEquals("it runs", StoryAi.prompt("", "it runs"))
    }

    // ---- colours -------------------------------------------------------------------------------

    private fun scene(shift: Int = 0, w: Int = 96, h: Int = 60) = Frame(w, h, IntArray(w * h) { i ->
        val x = i % w + shift; val y = i / w
        val t = if ((x / 4 + y / 4) % 2 == 0) 30 else 0
        rgb(clamp255(60f + x + t), clamp255(90f + y + t), clamp255(120f - x / 2 + t))
    })

    /** A stand-in for one trip through the model: a little darker, warmer, flatter and softer. */
    private fun trip(f: Frame): Frame {
        fun p(x: Int, y: Int) = f.px[y.coerceIn(0, f.h - 1) * f.w + x.coerceIn(0, f.w - 1)]
        return Frame(f.w, f.h, IntArray(f.px.size) { i ->
            val x = i % f.w; val y = i / f.w
            fun ch(s: Int, add: Float): Int {
                val c = p(x, y) shr s and 255
                val n = ((p(x - 1, y) shr s and 255) + (p(x + 1, y) shr s and 255) + (p(x, y - 1) shr s and 255) + (p(x, y + 1) shr s and 255)) / 4f
                return clamp255((c * 0.8f + n * 0.2f - 128) * 0.97f + 128 + add)
            }
            rgb(ch(16, 1f), ch(8, -4f), ch(0, -5f))
        })
    }

    private fun apart(a: Frame, b: Frame): Float { val x = ColorStats.of(listOf(a)); val y = ColorStats.of(listOf(b)); return (0..2).maxOf { abs(x.mean[it] - y.mean[it]) } }

    @Test fun tenPartsStayCloseToTheFirst() {
        val first = scene()
        var plain = first; var kept = first
        repeat(9) {
            plain = trip(plain)
            val joint = trip(Chain.start(kept, first))
            val c = PartColors(joint, kept, first)
            // The join: the first new picture has the colours of the last one shown.
            assertTrue(apart(c.at(1, 48).apply(joint), kept) < 1.5f)
            kept = c.at(48, 48).apply(joint)
        }
        assertTrue("without: ${apart(plain, first)}", apart(plain, first) > 25)
        assertTrue("with: ${apart(kept, first)}", apart(kept, first) < 4)
        val d0 = Chain.detail(first)
        assertTrue("detail ${Chain.detail(plain)} / ${Chain.detail(kept)} / $d0", Chain.detail(kept) > Chain.detail(plain) * 1.3f && Chain.detail(kept) < d0 * 1.15f)
    }

    @Test fun nothingToFixChangesNothing() {
        val f = scene()
        assertEquals(0f, Chain.sharpenBy(Chain.detail(f), Chain.detail(f)))
        val g = PartColors(f, f, f).at(20, 48).apply(f)
        assertTrue(f.px.indices.all { i -> listOf(0, 8, 16).all { abs((f.px[i] shr it and 255) - (g.px[i] shr it and 255)) <= 1 } })
    }

    @Test fun aRealChangeIsNotForcedBack() {
        val dark = Frame(60, 40, IntArray(2400) { rgb(8, 8, 10) }); val bright = scene(w = 60, h = 40)
        val out = PartColors(dark, bright, bright).at(1, 48).apply(dark)
        assertTrue(ColorStats.of(listOf(out)).mean[0] < 60)   // was 8, the target is about 100
    }

    // ---- one part's frames ---------------------------------------------------------------------

    private fun make(s: Story, i: Int, st: StoryStore, look: (Int) -> Frame): List<Frame> {
        st.dir(s.id).mkdirs()
        val tap = LongVideo.Tap(st, s, i)
        val shown = ArrayList<Frame>()
        tap.units(List(7) { u -> Latent(1, 1, 2, 2, FloatArray(4) { u * 10f + it }) })
        for (k in 0 until Plan.MADE) {
            if (tap.wants(k)) tap.raw(k, look(k).toBitmap())
            tap.show(k, look(k).toBitmap())?.let { shown += it.toFrame() }
        }
        tap.save()
        return shown
    }

    @Test fun partsShareNoPictureAndGoOnFromTheLastOne() {
        val st = StoryStore(File(ctx.cacheDir, "long-a").apply { deleteRecursively() })
        val s = full(story())
        val a = make(s, 0, st) { scene(it) }
        assertEquals(49, a.size)
        assertTrue(st.first(s.id).exists())
        val kept = st.last(s.id, 0)
        assertTrue(a.last().px.contentEquals(android.graphics.BitmapFactory.decodeFile(kept.path).toFrame().px))   // saved without loss
        assertNotNull(LongVideo.Tap(st, s, 1).start)
        assertNull(LongVideo.Tap(st, s, 0).start)
        val b = make(s, 1, st) { trip(scene(48 + it)) }
        assertEquals(48, b.size)                       // its first picture was already seen
        assertTrue("jump ${apart(a.last(), b.first())}", apart(a.last(), b.first()) < 2.5f)
        assertTrue(apart(trip(scene(49)), a.last()) > 3)   // without the match it would jump
    }

    @Test fun aSmoothJoinTakesTheLastUnitsAndSkipsWhatWasSeen() {
        val st = StoryStore(File(ctx.cacheDir, "long-b").apply { deleteRecursively() })
        val s = full(story(smooth = true))
        make(s, 0, st) { scene(it) }
        val tap = LongVideo.Tap(st, s, 1)
        assertEquals(listOf(50f, 60f), tap.prior.map { it.d[0] })
        // Starts from the picture 16 before the end, which the two units continue.
        assertTrue(scene(32).px.contentEquals(tap.start!!.px))
        val b = make(s, 1, st) { scene(32 + it) }
        assertEquals(32, b.size)
        // Without the saved state it still works, from the last picture alone.
        st.tailState(s.id, 1).delete()
        assertEquals(0, LongVideo.Tap(st, s, 2).prior.size)
        assertEquals(48, make(s, 2, st) { scene(64 + it) }.size)
    }

    // ---- going on after a stop -----------------------------------------------------------------

    private class Fake(val plan: MutableList<Outcome>, val cools: Boolean = true) : PartMaker {
        val made = ArrayList<Int>(); var cooled = 0
        override suspend fun make(s: Story, i: Int): Outcome { made += i; return plan.removeFirstOrNull() ?: Outcome.Made(1000L * (i + 1), 48) }
        override suspend fun cool(): Boolean { cooled++; return cools }
    }

    private fun run(s: Story, f: Fake): Pair<Story, List<Story>> { val seen = ArrayList<Story>(); return runBlocking { StoryQueue(f) { seen += it }.run(s) } to seen }

    @Test fun allPartsInOrder() {
        val f = Fake(mutableListOf()); val (s, seen) = run(full(story()), f)
        assertEquals(listOf(0, 1, 2, 3, 4), f.made); assertEquals(Step.DONE, s.step); assertTrue(s.complete)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), seen.map { it.ready })   // saved after every part
        assertTrue(seen.all { it.step == Step.MAKING })                 // done only once joined
    }

    @Test fun aStopKeepsWhatIsReadyAndGoesOnFromThere() {
        val ok = Outcome.Made(5, 48)
        val (s, _) = run(full(story()), Fake(mutableListOf(ok, ok, Outcome.Cancelled)))
        assertEquals(Step.STOPPED, s.step); assertEquals(2, s.ready); assertEquals(4.0, s.readySeconds, 0.01)
        val f = Fake(mutableListOf()); assertTrue(run(s, f).first.complete)
        assertEquals(listOf(2, 3, 4), f.made)
    }

    @Test fun heatWaitsAndTriesTheSamePartAgain() {
        val f = Fake(mutableListOf(Outcome.Hot("חם"), Outcome.Hot("חם"))); val (s, _) = run(full(story()), f)
        assertTrue(s.complete); assertEquals(listOf(0, 0, 0, 1, 2, 3, 4), f.made); assertEquals(2, f.cooled)
        val g = Fake(mutableListOf(Outcome.Made(1, 49), Outcome.Hot("חם מדי")), cools = false); val (t, _) = run(full(story()), g)
        assertEquals("חם מדי", t.note); assertEquals(1, t.ready)
        val h = Fake(MutableList(9) { Outcome.Hot("חם") }); assertEquals(Step.STOPPED, run(full(story()), h).first.step); assertEquals(4, h.made.size)
    }

    @Test fun memoryIsTriedOnceMoreAndAnErrorStops() {
        assertTrue(run(full(story()), Fake(mutableListOf(Outcome.NoMemory("זיכרון")))).first.complete)
        assertEquals("זיכרון", run(full(story()), Fake(mutableListOf(Outcome.NoMemory("זיכרון"), Outcome.NoMemory("זיכרון")))).first.note)
        assertEquals("תקלה", run(full(story()), Fake(mutableListOf(Outcome.Failed("תקלה")))).first.note)
        val thrown = object : PartMaker { override suspend fun make(s: Story, i: Int): Outcome = throw CancellationException("x"); override suspend fun cool() = true }
        assertEquals(StoryQueue.STOPPED, runBlocking { StoryQueue(thrown) {}.run(full(story())) }.note)
    }

    @Test fun onePartAgainOrFromThereOn() {
        val all = run(full(story()), Fake(mutableListOf())).first
        val one = all.redo(2, "the fox sits", onward = false)
        assertEquals(2, one.next); assertEquals("the fox sits", one.parts[2].en); assertEquals("", one.parts[2].he); assertTrue(one.parts[2].seed != all.parts[2].seed)
        val f = Fake(mutableListOf()); assertTrue(run(one, f).first.complete); assertEquals(listOf(2), f.made)
        val g = Fake(mutableListOf()); run(all.redo(2, all.parts[2].en, onward = true), g); assertEquals(listOf(2, 3, 4), g.made)
        assertEquals("חלק 2", all.redo(2, all.parts[2].en, onward = true).parts[2].he)
    }

    // ---- saving --------------------------------------------------------------------------------

    @Test fun aClosedAppLosesNothingThatWasMade() {
        val st = StoryStore(File(ctx.cacheDir, "long-c").apply { deleteRecursively() })
        val s = full(story()).let { it.with(0, it.parts[0].copy(made = true, ms = 9, frames = 49)).with(1, it.parts[1].copy(made = true)) }.copy(step = Step.MAKING)
        st.save(s)
        for (i in 0..1) { st.video(s.id, i).writeBytes(ByteArray(9)); st.last(s.id, i).writeBytes(ByteArray(9)) }
        val back = st.load().single()
        assertEquals(Step.STOPPED, back.step); assertEquals(2, back.ready); assertNotNull(back.note); assertEquals(s.parts, back.parts); assertEquals(s.scene, back.scene)
        st.last(s.id, 1).delete()                                  // a lost file: that part is made again
        assertEquals(1, st.load().single().next)
        File(st.dir("junk").apply { mkdirs() }, "story.json").writeText("{")
        assertEquals(1, st.load().size)
        assertEquals(s, Story.parse(JSONObject(s.json().toString())))
    }

    @Test fun whatIsMissingBeforeStarting() {
        assertNull(full(story()).missing())
        assertNotNull(full(story()).copy(scene = "").missing()); assertNotNull(full(story()).copy(scene = "שועל").missing())
        assertTrue("חלק 2" in full(story()).let { it.with(1, Part(en = " ", seed = 1)) }.missing()!!)
        assertTrue("באנגלית" in full(story()).let { it.with(1, Part(en = "שועל", seed = 1)) }.missing()!!)
    }

    @Test fun theEstimateComesFromRealRuns() {
        assertEquals(Eta.DEFAULT_PART_MS, Eta.partMs(null, emptyList()))
        assertEquals(60_000, Eta.partMs(story(), listOf(1, 1, 1, 1, 50_000, 60_000, 60_000, 70_000)))
        assertEquals(5, Eta.partMs(story().let { it.with(0, it.parts[0].copy(made = true, ms = 5)) }, listOf(60_000)))
        assertEquals("בערך 11 דקות", Eta.he(5 * Eta.DEFAULT_PART_MS)); assertEquals("בערך דקה", Eta.he(20_000))
    }
}
