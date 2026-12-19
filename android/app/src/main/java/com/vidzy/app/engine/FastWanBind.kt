package com.vidzy.app.engine

/**
 * Wires the converted model's parts together without knowing their tensor names in advance.
 *
 * Latent Divergence published the compiled parts (dit/p0, dit/c0..c9, text/, tae/) but not the
 * runtime that chains them, and an EPContext wrapper only shows its inputs and outputs once ONNX
 * Runtime opens it on the phone. So every input of a part is matched, in this order, to:
 *   1. an explicit binding from fastwan_spec.json ("c3.x": "c2.x_out"), when the pack has one;
 *   2. an output of an earlier part with the same name;
 *   3. an output with the same name once "_in"/"_out"-style affixes are dropped ("hidden_in" <- "hidden");
 *   4. a value the app makes itself, recognised by name and size (latent, timestep, text, rope);
 *   5. the single earlier output with the same number of values (the newest one first).
 * The chosen plan is written to the log, so the first run on the phone shows exactly what was wired.
 */
object FastWanBind {
    /** What can feed an input. */
    sealed class Source {
        data class Pool(val key: String) : Source()
        data class Made(val role: Role) : Source()
    }

    enum class Role { LATENT, LATENT_PATCHES, TIMESTEP, TIME_SINUSOID, TEXT, ROPE_COS, ROPE_SIN, ROPE_COS_HALF, ROPE_SIN_HALF }

    data class Input(val name: String, val shape: LongArray) {
        val count: Long get() = shape.fold(1L) { a, d -> a * (if (d < 0) 1 else d) }
    }

    /** An earlier output, newest last. */
    data class Avail(val part: String, val name: String, val count: Long)

    fun norm(n: String): String {
        var s = n.lowercase().substringBefore(':').replace('.', '_').replace('/', '_')
        for (p in listOf("input_", "output_", "in_", "out_")) if (s.startsWith(p)) s = s.removePrefix(p)
        for (x in listOf("_input", "_output", "_in", "_out", "_new", "_next")) if (s.endsWith(x)) s = s.removeSuffix(x)
        return s
    }

    private val TEXT_NAMES = listOf("context", "text", "encoder_hidden", "ctx", "prompt", "umt5", "t5")
    private val TIME_NAMES = listOf("timestep", "time", "sigma")

    /** A value the app can make for this input, if its name and size say what it is. */
    fun role(i: Input): Role? {
        val n = i.name.lowercase()
        val c = i.count
        val rank = i.shape.size
        if (c == FastWanMath.LATENT_SIZE.toLong()) {
            if (rank == 5) return Role.LATENT
            if (n.contains("patch") || i.shape.lastOrNull() == FastWanMath.PATCH_DIM.toLong()) return Role.LATENT_PATCHES
        }
        if (TIME_NAMES.any { n.contains(it) } || n == "t") {
            if (c == 1L || c == FastWanMath.LAT_T.toLong() || c == FastWanMath.TOKENS.toLong()) return Role.TIMESTEP
            if (c == 256L || c == 512L) return Role.TIME_SINUSOID
        }
        // The real pack's p0 names it "tsin" [2, 256] (image frame and made frames): not a RoPE table.
        if ((n == "tsin" || n.contains("sinus") || n.contains("t_sin")) && i.shape.lastOrNull() == 256L && (c == 256L || c == 512L))
            return Role.TIME_SINUSOID
        if (TEXT_NAMES.any { n.contains(it) } && c == (FastWanMath.TEXT_MAX * FastWanMath.TEXT_HIDDEN).toLong()) return Role.TEXT
        val ropeFull = (FastWanMath.TOKENS * FastWanMath.HEAD_DIM).toLong()
        val ropeHalf = ropeFull / 2
        if (n.contains("cos")) return if (c == ropeFull) Role.ROPE_COS else if (c == ropeHalf) Role.ROPE_COS_HALF else null
        if (n.contains("sin") && !n.contains("sinus")) return if (c == ropeFull) Role.ROPE_SIN else if (c == ropeHalf) Role.ROPE_SIN_HALF else null
        return null
    }

    /**
     * Chooses a source for every input of [part]. [avail]: earlier outputs, newest last.
     * [explicit]: bindings from fastwan_spec.json ("part.input" -> "part.output" or "role:TEXT").
     */
    fun plan(part: String, inputs: List<Input>, avail: List<Avail>, explicit: Map<String, String> = emptyMap()): Map<String, Source> {
        val out = LinkedHashMap<String, Source>()
        val newestFirst = avail.asReversed()
        for (i in inputs) {
            explicit["$part.${i.name}"]?.let { e ->
                out[i.name] = if (e.startsWith("role:")) Source.Made(Role.valueOf(e.removePrefix("role:"))) else Source.Pool(e)
            }
            if (i.name in out) continue
            // (No `continue` inside lambdas: the project builds with Kotlin 2.0.)
            val exact = newestFirst.firstOrNull { it.name == i.name }
            if (exact != null) { out[i.name] = Source.Pool("${exact.part}.${exact.name}"); continue }
            val nn = norm(i.name)
            val renamed = newestFirst.firstOrNull { norm(it.name) == nn && it.count == i.count }
            if (renamed != null) { out[i.name] = Source.Pool("${renamed.part}.${renamed.name}"); continue }
            val made = role(i)
            if (made != null) { out[i.name] = Source.Made(made); continue }
            val same = newestFirst.filter { it.count == i.count }
            // The newest part's outputs come first; among them a single match is clear.
            val newestPart = same.firstOrNull()?.part
            val cands = same.filter { it.part == newestPart }
            if (cands.size == 1) { out[i.name] = Source.Pool("${cands[0].part}.${cands[0].name}"); continue }
            val older = same.distinctBy { it.name }
            if (cands.isEmpty() && older.size == 1) { out[i.name] = Source.Pool("${older[0].part}.${older[0].name}"); continue }
            throw IllegalStateException("$part: לא ברור מאיפה מגיע הקלט '${i.name}' (${i.shape.joinToString("×")}). " +
                "צריך קובץ fastwan_spec.json מהסקריפט convert/fastwan_inspect.py")
        }
        return out
    }

    /** The final noise prediction among a part's outputs: a full latent (5-D) or patch tokens. */
    fun finalOutput(outputs: List<Input>): Pair<String, Boolean>? {
        val hit = outputs.filter { it.count == FastWanMath.LATENT_SIZE.toLong() }
        val five = hit.firstOrNull { it.shape.size == 5 }
        if (five != null) return five.name to false
        val p = hit.firstOrNull { it.shape.lastOrNull() == FastWanMath.PATCH_DIM.toLong() } ?: return null
        return p.name to true
    }

    /** Where the 48 latent channels sit in a 5-D latent shape: 1 (N C T H W) or 2 (N T C H W). */
    fun channelAxis(shape: LongArray, channels: Int = FastWanMath.LAT_C): Int {
        require(shape.size == 5) { "expected 5-D, got ${shape.joinToString("×")}" }
        return when {
            shape[1] == channels.toLong() -> 1
            shape[2] == channels.toLong() -> 2
            else -> throw IllegalArgumentException("no $channels-channel axis in ${shape.joinToString("×")}")
        }
    }
}
