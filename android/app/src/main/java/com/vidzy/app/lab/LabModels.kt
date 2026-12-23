package com.vidzy.app.lab

import android.content.Context
import android.graphics.Bitmap
import com.vidzy.app.Jobs
import com.vidzy.app.engine.Availability
import com.vidzy.app.engine.ModelSpec
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.Quality
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Status

/** What a model makes from what. The lab groups the models by this. */
enum class LabKind(val he: String) {
    TEXT_TO_VIDEO("מטקסט לסרטון"), IMAGE_TO_VIDEO("מתמונה לסרטון"), IMAGE("מטקסט לתמונה"), EDIT("עריכת תמונה")
}

/** Whether a model looks at the picked image. */
enum class ImageUse { NO, OPTIONAL, REQUIRED }

/** One request, the same for every model in a comparison. */
class LabInput(val prompt: String, val seed: Long, val fast: Boolean, val image: Bitmap?)

/** The quality level a run used, as its report has it (params[[key]] == [value]), and its Hebrew name. */
data class LabSetting(val key: String, val value: String, val he: String)

/**
 * How the lab runs one kind of output of a model. [start] calls one of the Jobs.generate...
 * functions, so a lab run has the same reports, heat guard and memory handling as any other run.
 */
class LabRunner(
    /** "" for a model's main output; otherwise part of the key ("neodragon:image"). */
    val mode: String,
    /** Added to the model's name when it has more than one output. */
    val label: String?,
    val kind: LabKind,
    val image: ImageUse,
    /** Tells this output's runs from the model's other runs in the reports. */
    val owns: (RunRec) -> Boolean = { true },
    val setting: (ModelSpec, fast: Boolean) -> LabSetting? = { _, _ -> null },
    val start: (Context, ModelSpec, LabInput) -> Unit,
)

/** A row in the lab: a model and one thing it can make. */
class LabEntry(val spec: ModelSpec, val runner: LabRunner) {
    val key = if (runner.mode.isEmpty()) spec.id else "${spec.id}:${runner.mode}"
    val name = spec.short + (runner.label?.let { " $it" } ?: "")
}

/**
 * The models the lab can run. The list comes from [Models.all]; nothing on the lab's screens names
 * a model.
 *
 * ADDING A MODEL
 * - A model with presets (every Wan through stable-diffusion.cpp, distilled ones too): nothing to
 *   do, [forModel] picks [wan] by itself.
 * - A model with its own engine (LTX-Video, InstructPix2Pix, standalone SSD-1B): one line in
 *   [own], with the Jobs function that starts it.
 * - Optionally a sentence in [about].
 */
object LabModels {
    private val wan = LabRunner("", null, LabKind.TEXT_TO_VIDEO, ImageUse.NO,
        setting = { spec, fast -> (if (fast) spec.presets.first() else spec.presets.last()).let { LabSetting("preset", it.id, it.he) } },
        start = { ctx, spec, i -> Jobs.generateWan(ctx, spec, i.prompt, i.seed, if (i.fast) spec.presets.first() else spec.presets.last()) })

    private fun quality(fast: Boolean) = if (fast) Quality.DRAFT else Quality.NORMAL
    private val qualitySetting = { _: ModelSpec, fast: Boolean -> LabSetting("quality", quality(fast).name, quality(fast).he) }

    /** Image mode and "video from an image" both report mode=image; only the video run reports resumed_from. */
    internal fun isImageRun(r: RunRec) = r.params["mode"] == "image" && "resumed_from" !in r.params

    /** Models with an engine of their own, by model id. */
    private val own: Map<String, List<LabRunner>> = mapOf(
        Models.NEODRAGON.id to listOf(
            LabRunner("", "סרטון", LabKind.TEXT_TO_VIDEO, ImageUse.OPTIONAL, { !isImageRun(it) }, qualitySetting) { ctx, _, i ->
                Jobs.generate(ctx, i.prompt, i.seed, quality(i.fast), i.image) },
            LabRunner("image", "תמונה", LabKind.IMAGE, ImageUse.NO, ::isImageRun, qualitySetting) { ctx, _, i ->
                Jobs.generateImage(ctx, i.prompt, i.seed, quality(i.fast)) },
        ),
        Models.FASTWAN.id to listOf(
            LabRunner("", null, LabKind.IMAGE_TO_VIDEO, ImageUse.REQUIRED) { ctx, _, i ->
                Jobs.generateFastWan(ctx, i.prompt, i.seed, requireNotNull(i.image) { "צריך תמונה" }) },
        ),
    )

    /** What the lab can run on [spec]; empty when the app has no engine for it yet. */
    fun forModel(spec: ModelSpec): List<LabEntry> = when {
        spec.availability != Availability.DOWNLOAD -> emptyList()
        spec.id in own -> own.getValue(spec.id)
        spec.presets.isNotEmpty() -> listOf(wan)
        else -> emptyList()
    }.map { LabEntry(spec, it) }

    fun entries(models: List<ModelSpec> = Models.all): List<LabEntry> = models.flatMap { forModel(it) }
    fun entry(key: String): LabEntry? = entries().firstOrNull { it.key == key }

    /** What the model does, in words for someone who never heard of it. */
    private val about: Map<String, String> = mapOf(
        Models.WAN21.id to "כותבים מה רוצים לראות, והוא מצייר סרטון של שנייה. קטן יחסית, אבל עובד על המעבד הראשי ולכן לאט.",
        Models.WAN22_5B.id to "האח הגדול של Wan 2.1. מצייר סרטון לאורך, גדול וחד יותר, וצריך יותר זמן וזיכרון.",
        Models.WAN21_RCM.id to "Wan 2.1 שלמד לקצר תהליכים: מצייר בכמה צעדים בודדים במקום בעשרים.",
        Models.NEODRAGON.id to "קודם מצייר תמונה אחת, ואז גורם לה לזוז שתי שניות. רץ על שבב הבינה המלאכותית של הטלפון, ולכן מהיר.",
        Models.FASTWAN.id to "נותנים לו תמונה, והוא מחיה אותה לשתי שניות. רץ על שבב הבינה המלאכותית של הטלפון.",
        Models.MOBILEWAN.id to "גרסה של Wan שהוקטנה במיוחד לטלפונים. עוד צריך להמיר אותה לפני שתרוץ כאן.",
    )
    fun about(spec: ModelSpec): String = about[spec.id] ?: spec.subtitle
}

/** What really happened with a model on this phone, from the run reports. */
data class LabStats(
    val ok: Int, val failed: Int,
    /** The newest run ended well (null = never ran). */
    val lastOk: Boolean?,
    /** Typical time of a finished run (median), null before the first one. */
    val typicalMs: Long?,
    val lastError: String?,
) {
    /** Said as it is. A finished run says nothing about how the picture looks: that is the user's rating. */
    val state: LabState get() = when {
        lastOk == null -> LabState.NOT_TRIED
        lastOk -> LabState.WORKED
        ok > 0 -> LabState.MIXED
        else -> LabState.FAILED
    }

    companion object {
        private val ENDED = setOf(Status.OK, Status.FAILED, Status.THERMAL, Status.KILLED)

        /** [setting]: only runs at this quality level (for a time estimate); null = all of them. */
        fun of(e: LabEntry, runs: List<RunRec>, setting: LabSetting? = null): LabStats {
            val mine = runs.filter { r ->
                r.model == e.spec.id && r.status in ENDED && e.runner.owns(r) &&
                    (setting == null || r.params[setting.key]?.toString() == setting.value)
            }.sortedBy { it.start }
            val good = mine.filter { it.status == Status.OK }
            val last = mine.lastOrNull()
            return LabStats(good.size, mine.size - good.size, last?.let { it.status == Status.OK },
                good.map { it.totalMs }.takeIf { it.isNotEmpty() }?.let { com.vidzy.app.log.Bench.median(it) },
                last?.takeIf { it.status != Status.OK }?.let { reason(it) })
        }

        internal fun reason(r: RunRec): String = when (r.status) {
            Status.THERMAL, Status.KILLED -> r.status.he
            else -> "נכשל" + (r.failedStage?.let { " בשלב \"$it\"" } ?: "")
        }
    }
}

enum class LabState(val he: String) {
    NOT_TRIED("עוד לא נוסה בטלפון הזה"),
    WORKED("רץ עד הסוף בטלפון הזה"),
    MIXED("רץ בעבר, אבל נכשל בפעם האחרונה"),
    FAILED("נכשל בטלפון הזה"),
}
