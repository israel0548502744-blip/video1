package com.vidzy.app.engine

/**
 * Connects the LTX-Video graphs without knowing their tensor names in advance: the names and shapes
 * come from the files when they load (QnnNative.describe), and every input is matched, in this order:
 *  1. ltx_spec.json ("bind": {"ltxv_chunk1.x": "ltxv_chunk0.y" or "role:TEXT"});
 *  2. an earlier graph's output with the same name (or the same name without _in/_out) and size;
 *  3. a value the app makes, when the name and the size say which one;
 *  4. the only output of that size in the newest graph that has one.
 * Anything unclear is an error that names the tensor, never a guess.
 */
object LtxBind {
    enum class Role { LATENT_TOKENS, LATENT_CHANNELS_FIRST, TIMESTEP, TEXT, MASK_ONES, MASK_BIAS, ROPE_COS, ROPE_SIN, ROPE_COS_HALF, ROPE_SIN_HALF, COORDS }

    sealed class Source {
        data class Pool(val key: String) : Source()
        data class Made(val role: Role) : Source()
    }

    /** An earlier output, newest last. */
    data class Avail(val part: String, val name: String, val count: Int)

    private val TIME = listOf("timestep", "time", "sigma")
    private val TEXT = listOf("text", "caption", "encoder_hidden", "context", "prompt", "t5")

    private fun norm(n: String): String {
        var s = n.lowercase().replace('.', '_').replace('/', '_')
        for (p in listOf("input_", "output_", "in_", "out_")) s = s.removePrefix(p)
        for (x in listOf("_input", "_output", "_in", "_out", "_new", "_next")) s = s.removeSuffix(x)
        return s
    }

    /** The text length the transformer was compiled for: the input with 4096 values per token. */
    fun textLen(inputs: List<IoSpec>): Int? = inputs.firstOrNull { it.shape.lastOrNull() == LtxMath.TEXT_DIM.toLong() && it.count > LtxMath.TEXT_DIM }
        ?.let { it.count / LtxMath.TEXT_DIM }

    fun role(i: IoSpec, s: LtxShape, textLen: Int?): Role? {
        val n = i.name.lowercase()
        val c = i.count
        val last = i.shape.lastOrNull()
        if (n.contains("mask") && textLen != null && c == textLen) return if (i.shape.size <= 2) Role.MASK_ONES else Role.MASK_BIAS
        if (TIME.any { n.contains(it) } || n == "t" || n == "ts") {
            if (c == 1 || c == s.latT || c == s.tokens) return Role.TIMESTEP
        }
        if (textLen != null && last == LtxMath.TEXT_DIM.toLong() && c == textLen * LtxMath.TEXT_DIM) return Role.TEXT
        val full = s.tokens * LtxMath.HIDDEN
        if (n.contains("cos")) return if (c == full) Role.ROPE_COS else if (c == full / 2) Role.ROPE_COS_HALF else null
        if (n.contains("sin") && !n.contains("sinus")) return if (c == full) Role.ROPE_SIN else if (c == full / 2) Role.ROPE_SIN_HALF else null
        if (c == 3 * s.tokens && (n.contains("coord") || n.contains("grid") || n.contains("indices") || n.contains("ids"))) return Role.COORDS
        if (c == s.tokens * LtxMath.CHANNELS) return latentRole(i)
        return null
    }

    /** 128 last: tokens (also frames-first, channels-last pictures). 128 on axis 1: channels first. */
    fun latentRole(i: IoSpec): Role = when {
        i.shape.last() == LtxMath.CHANNELS.toLong() -> Role.LATENT_TOKENS
        i.shape.size > 1 && i.shape[1] == LtxMath.CHANNELS.toLong() -> Role.LATENT_CHANNELS_FIRST
        else -> throw IllegalStateException("${i.name}: אין ציר של 128 ערוצים (${i.shape.joinToString("×")})")
    }

    fun plan(part: String, inputs: List<IoSpec>, avail: List<Avail>, s: LtxShape, textLen: Int?,
             explicit: Map<String, String> = emptyMap()): Map<String, Source> {
        val newest = avail.asReversed()
        val out = LinkedHashMap<String, Source>()
        for (i in inputs) out[i.name] = source(part, i, newest, s, textLen, explicit)
        return out
    }

    private fun source(part: String, i: IoSpec, newest: List<Avail>, s: LtxShape, textLen: Int?, explicit: Map<String, String>): Source {
        fun pool(a: Avail) = Source.Pool("${a.part}.${a.name}")
        explicit["$part.${i.name}"]?.let { return if (it.startsWith("role:")) Source.Made(Role.valueOf(it.removePrefix("role:"))) else Source.Pool(it) }
        newest.firstOrNull { it.name == i.name && it.count == i.count }?.let { return pool(it) }
        val nn = norm(i.name)
        newest.firstOrNull { norm(it.name) == nn && it.count == i.count }?.let { return pool(it) }
        role(i, s, textLen)?.let { return Source.Made(it) }
        val same = newest.filter { it.count == i.count }
        val top = same.filter { it.part == same.first().part }
        if (top.size == 1) return pool(top[0])
        throw IllegalStateException("$part: לא ברור מאיפה מגיע הקלט '${i.name}' (${i.shape.joinToString("×")}). צריך להוסיף אותו ל-ltx_spec.json")
    }

    /** The transformer's answer among the last part's outputs: a value per token and channel. */
    fun finalOutput(outputs: List<IoSpec>, s: LtxShape): IoSpec =
        outputs.filter { it.count == s.tokens * LtxMath.CHANNELS }.let { hit ->
            hit.singleOrNull() ?: throw IllegalStateException("לא נמצא פלט יחיד בגודל הסרטון בחלק האחרון (${hit.size} מועמדים). צריך final ב-ltx_spec.json")
        }
}
