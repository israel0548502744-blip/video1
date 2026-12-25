package com.vidzy.app.engine

import android.content.Context
import com.vidzy.app.log.Device
import com.vidzy.app.log.L
import com.vidzy.app.log.Mem
import com.vidzy.app.log.Run
import java.io.File

/**
 * JNI surface onto libvidzy_qnn.so (cpp/vidzy_qnn.cpp, ported from neodragon-demo's NativeQnn,
 * Clear BSD). Every call is by tensor name, matched against the context binary's own metadata.
 * Quantization to and from the binary's integer tensors happens in native code.
 */
object QnnNative {
    @JvmStatic external fun init(backendLib: String, systemLib: String, skelDir: String): Boolean
    /** [dropPageCache]: see [GraphKeep.dropPageCache]. */
    @JvmStatic external fun load(binPath: String, dropPageCache: Boolean): Long
    /** dlopen()s a library by absolute path for the life of the process (a runtime's stub, see [QnnRuntime]). */
    @JvmStatic external fun preload(path: String): Boolean
    /** The backend's own build id ("" before init). */
    @JvmStatic external fun backendBuildId(): String
    /** contextCreateFromBinary time of the last [load], ms. */
    @JvmStatic external fun lastContextMs(): Long
    @JvmStatic external fun describe(handle: Long): String
    @JvmStatic external fun outputNames(handle: Long): Array<String>
    @JvmStatic external fun execute(handle: Long, names: Array<String>, data: Array<FloatArray>): Array<FloatArray>?
    @JvmStatic external fun free(handle: Long)
    @JvmStatic external fun lastError(): String

    /** Why the NPU runner can't start on this phone or build, in Hebrew; null when it is ready. */
    @Volatile private var ready: Boolean? = null
    @Volatile private var whyNot: String? = null

    /** Checks once per process: the chip, the native library, the QNN backend. */
    @Synchronized
    fun check(ctx: Context): String? {
        ready?.let { return whyNot }
        whyNot = probe(ctx)
        ready = whyNot == null
        if (whyNot != null) L.w("qnn", "NPU runner unavailable: $whyNot") else L.i("qnn", "NPU runner ready")
        return whyNot
    }

    private fun probe(ctx: Context): String? {
        unsupportedChip(Device.chip(), android.os.Build.SOC_MODEL)?.let { return it }
        try {
            System.loadLibrary("vidzy_qnn")
        } catch (e: UnsatisfiedLinkError) {
            return NO_RUNNER
        }
        val appDir = ctx.applicationInfo.nativeLibraryDir
        if (!File(appDir, "libQnnHtp.so").exists() || !File(appDir, "libQnnSystem.so").exists())
            return "ספריות ה-NPU של Qualcomm חסרות בגרסה הזאת של האפליקציה"
        return QnnRuntime.open(ctx, appDir)
    }

    const val NO_RUNNER = "הגרסה הזאת של האפליקציה נבנתה בלי המריץ של Neodragon ל-NPU. צריך גרסה חדשה יותר של Vidzy"

    /** Neodragon's binaries are compiled for the Snapdragon 8 Elite (SM8750, Hexagon V79) only. */
    fun unsupportedChip(chip: String?, socModel: String): String? =
        if (chip == "sm8750") null
        else "Neodragon רץ רק על Snapdragon 8 Elite (כמו ב-Galaxy S25). בטלפון הזה השבב הוא $socModel, אז אפשר להשתמש ב-Wan על המעבד הראשי"

    /** Parses [describe]'s "in name:d0,d1:type;out name:...;" into a [GraphSpec]. Types are left to
     *  native code (it quantizes), so every tensor is FLOAT32 here. */
    fun parseDescribe(graph: String, bin: String, s: String): GraphSpec {
        val ins = ArrayList<IoSpec>(); val outs = ArrayList<IoSpec>()
        for (part in s.split(';')) {
            val p = part.trim()
            if (p.isEmpty()) continue
            val (dir, rest) = p.split(' ', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            // The name may itself hold ':' only in theory; the last two fields are dims and type.
            val lastColon = rest.lastIndexOf(':')
            val midColon = rest.lastIndexOf(':', lastColon - 1)
            require(lastColon > 0 && midColon >= 0) { "bad tensor description: $p" }
            val name = rest.substring(0, midColon)
            val dims = rest.substring(midColon + 1, lastColon).split(',').filter { it.isNotBlank() }.map { it.trim().toLong() }
            val io = IoSpec(name, DType.FLOAT32, dims.toLongArray(), null, null)
            when (dir) { "in" -> ins += io; "out" -> outs += io; else -> throw IllegalArgumentException("bad direction in: $p") }
        }
        return GraphSpec(graph, "", bin, ins, outs)
    }
}

/**
 * Runs raw QNN context binaries (`<graph>_v79.bin`, as published at
 * huggingface.co/AbrahamPJ/neodragon-npu-s25u) in-process, with no converted pack. Graphs open on
 * demand and stay loaded while [GraphKeep] allows; every load is a timed stage, and every keep or
 * close decision is logged with the sizes it was based on.
 */
class QnnDirectCache(private val ctx: Context, private val dir: File,
                     /** File of a graph, relative to [dir] (LTX-Video names its files differently). */
                     private val nameOf: (String) -> String = { binName(it) }) : NpuGraphs {
    companion object {
        const val SUFFIX = "_v79.bin"
        fun binName(graph: String) = graph + SUFFIX
    }

    private class Open(val handle: Long, val spec: GraphSpec, val mb: Long)
    /** Least recently used first. */
    private val open = LinkedHashMap<String, Open>()
    /** Graphs executing right now: never closed under the caller (onTrimMemory comes from another thread). */
    private val inUse = HashSet<String>()
    /** What each graph's last load took from free RAM (MB). */
    private val measured = HashMap<String, Long>()
    /** The MMDiT stages while they are pinned for the loop: never evicted, lower margin (see [GraphKeep]). */
    private val pinned = LinkedHashSet<String>()
    /** Set by [close]: a prewarm still running must not load into a closed cache. */
    private var closed = false
    val loads = HashMap<String, Int>()
    @Volatile override var cycle: List<String> = emptyList()

    private fun file(name: String) = File(dir, nameOf(name))
    override fun has(name: String) = file(name).length() > 0
    @Synchronized fun isOpen(name: String) = name in open

    private fun margin() = GraphKeep.margin(pinned.isNotEmpty())
    private fun openMb() = open.values.sumOf { it.mb }
    private fun memFields(extra: Map<String, Any?> = emptyMap()) = mapOf("avail_mb" to Mem.availMb(), "low" to Mem.lowMemory(),
        "margin_mb" to margin(), "open" to open.keys.joinToString(","), "open_mb" to openMb(),
        "pinned" to pinned.joinToString(","), "rss_mb" to Mem.rssMb()) + extra

    @Synchronized
    private fun get(name: String, run: Run?): Open {
        open[name]?.let { return it }
        val f = checkedFile(name)
        makeRoom(name, GraphKeep.needMb(f.length() shr 20, measured[name]), run)
        return load(name, f, run)
    }

    private fun checkedFile(name: String): File {
        check(!closed) { "NPU cache closed" }
        QnnNative.check(ctx)?.let { throw IllegalStateException(it) }
        val f = file(name)
        if (!f.exists()) throw IllegalStateException("חסר הקובץ ${f.name}. אפשר להשלים את ההורדה במסך המודלים")
        return f
    }

    /** Loads [name] now (no room is made here), as a timed stage of [run] when there is one. */
    private fun load(name: String, f: File, run: Run?, label: String = "טעינת $name"): Open {
        val binMb = f.length() shr 20
        val doLoad = {
            val av0 = Mem.availMb()
            val t0 = System.nanoTime()
            val drop = GraphKeep.dropPageCache(name)
            val h = QnnNative.load(f.absolutePath, drop)
            if (h == 0L) throw IllegalStateException("טעינת $name ל-NPU נכשלה: ${QnnNative.lastError().take(200)}")
            val ms = (System.nanoTime() - t0) / 1_000_000
            val av1 = Mem.availMb()
            val took = (av0 - av1).coerceAtLeast(0)
            measured[name] = took
            L.i("qnn", "loaded $name on NPU in $ms ms", run?.id, memFields(mapOf("bin_mb" to binMb, "took_mb" to took,
                "context_ms" to QnnNative.lastContextMs(), "page_cache" to if (drop) "dropped" else "kept",
                "runtime" to QnnRuntime.active)))
            Open(h, QnnNative.parseDescribe(name, f.name, QnnNative.describe(h)), maxOf(binMb, took))
        }
        val n = (loads[name] ?: 0) + 1
        loads[name] = n
        val g = run?.stage(label + if (n > 1) " (#$n)" else "") { doLoad() } ?: doLoad()
        open[name] = g
        return g
    }

    /** Closes kept graphs until [needMb] fits above the margin (or nothing is left to close). Pinned stages stay. */
    private fun makeRoom(name: String, needMb: Long, run: Run?) {
        if (open.isEmpty()) return
        val margin = margin()
        if (GraphKeep.fits(Mem.availMb(), Mem.lowMemory(), needMb, margin)) {
            L.i("qnn", "keep: ${open.keys} stay loaded, $name ($needMb MB) fits", run?.id, memFields(mapOf("need_mb" to needMb)))
            return
        }
        for (victim in GraphKeep.victims(open.keys.toList(), name, cycle, pinned)) {
            if (victim in inUse) continue
            val avail = Mem.availMb(); val low = Mem.lowMemory()
            if (GraphKeep.fits(avail, low, needMb, margin)) break
            val g = open.remove(victim) ?: continue
            QnnNative.free(g.handle)
            L.i("qnn", "free: closing $victim (${g.mb} MB) to load $name ($needMb MB)", run?.id,
                memFields(mapOf("need_mb" to needMb, "avail_before_mb" to avail, "freed" to victim, "freed_mb" to g.mb)))
        }
        if (!GraphKeep.fits(Mem.availMb(), Mem.lowMemory(), needMb, margin))
            L.w("qnn", "loading $name ($needMb MB) below the margin: nothing left to close", run?.id, memFields(mapOf("need_mb" to needMb)))
    }

    /**
     * Loads every graph in [names] (the MMDiT stages) and pins them until [unpin]: never evicted,
     * and the margin drops to [GraphKeep.LOOP_MARGIN_MB]. Everything else open is closed first.
     * Each stage must leave LOOP_MARGIN_MB free (checked before with its size, and after with
     * what really is free); if one does not, or a load fails, nothing is pinned and the cache goes
     * on with the cycle-aware behaviour (the stages already loaded stay as ordinary kept graphs).
     */
    @Synchronized
    override fun pin(names: List<String>, run: Run?): Boolean {
        pinned.clear()
        for (other in open.keys.filter { it !in names && it !in inUse }) {
            val g = open.remove(other) ?: continue
            QnnNative.free(g.handle)
            L.i("qnn", "free: closing $other (${g.mb} MB) before pinning the MMDiT stages", run?.id, memFields())
        }
        for (name in names) {
            if (name !in open) {
                val f = try { checkedFile(name) } catch (e: Exception) { return pinFailed("${e.message}", run) }
                val need = GraphKeep.needMb(f.length() shr 20, measured[name])
                val avail = Mem.availMb(); val low = Mem.lowMemory()
                if (!GraphKeep.canPin(avail, low, need))
                    return pinFailed("$name needs $need MB, $avail MB free${if (low) ", Android reports low memory" else ""}: " +
                        "would leave less than ${GraphKeep.LOOP_MARGIN_MB} MB", run)
                try { load(name, f, run, "טעינת $name (נשאר לכל הלולאה)") }
                catch (e: Exception) { return pinFailed("loading $name failed: ${e.message}", run) }
            }
            val avail = Mem.availMb(); val low = Mem.lowMemory()
            if (!GraphKeep.pinHolds(avail, low))
                return pinFailed("after loading $name only $avail MB free${if (low) ", Android reports low memory" else ""}", run)
        }
        pinned.addAll(names)
        for (n in names) L.i("qnn", "keep: $n (${open.getValue(n).mb} MB) pinned for the whole MMDiT loop", run?.id,
            memFields(mapOf("graph" to n, "graph_mb" to open.getValue(n).mb, "loop_margin_mb" to GraphKeep.LOOP_MARGIN_MB)))
        run?.note("mmdit_pinned_mb", names.sumOf { open.getValue(it).mb })
        return true
    }

    private fun pinFailed(why: String, run: Run?): Boolean {
        pinned.clear()
        L.w("qnn", "pin: not all MMDiT stages fit ($why); falling back to cycle-aware loading (stages may reload per unit)", run?.id, memFields())
        run?.note("mmdit_pin_failed", 0, mapOf("why" to why))
        return false
    }

    @Synchronized
    override fun unpin(why: String) {
        if (pinned.isEmpty()) return
        L.i("qnn", "unpin: ${pinned.toList()} ($why)", extra = memFields())
        pinned.clear()
    }

    /**
     * Loads [name] ahead of a run (prewarm) only if it fits under the normal margin WITHOUT
     * closing anything. Returns the load time in ms, 0 if it was already open, null if skipped.
     */
    @Synchronized
    override fun preload(name: String): Long? {
        if (closed) return null
        if (name in open) return 0L
        val f = file(name)
        if (!f.exists()) return null
        val need = GraphKeep.needMb(f.length() shr 20, measured[name])
        val avail = Mem.availMb(); val low = Mem.lowMemory()
        if (!GraphKeep.fits(avail, low, need)) {
            L.i("qnn", "prewarm: skipping $name ($need MB): $avail MB free, margin ${GraphKeep.MARGIN_MB} MB", extra = memFields())
            return null
        }
        QnnNative.check(ctx)?.let { L.w("qnn", "prewarm: NPU runner unavailable: $it"); return null }
        val t0 = System.nanoTime()
        load(name, f, null)
        return (System.nanoTime() - t0) / 1_000_000
    }

    override fun spec(name: String, run: Run?) = get(name, run).spec

    override fun run(name: String, inputs: Map<String, FloatArray>, run: Run?): Map<String, FloatArray> {
        val g = synchronized(this) {
            // A pinned stage whose memory no longer holds (other apps grew): drop the pin, so the
            // next load may close stages again under the normal margin.
            if (name in pinned) {
                val avail = Mem.availMb(); val low = Mem.lowMemory()
                if (!GraphKeep.pinHolds(avail, low)) unpin("free RAM $avail MB${if (low) ", low memory" else ""} below ${GraphKeep.LOOP_MARGIN_MB} MB")
            }
            get(name, run).also { inUse += name }
        }
        try {
            // The runner wants exactly the graph's inputs: extra ones are dropped (and logged), a
            // missing one is an error before anything reaches the NPU.
            val want = g.spec.inputs.map { it.name }
            val missing = want - inputs.keys
            if (missing.isNotEmpty()) throw IllegalStateException("$name: חסרים קלטים $missing")
            val extra = inputs.keys - want.toSet()
            if (extra.isNotEmpty()) L.w("qnn", "$name: ignored inputs $extra")
            val t0 = System.nanoTime()
            val out = QnnNative.execute(g.handle, want.toTypedArray(), Array(want.size) { inputs.getValue(want[it]) })
                ?: throw IllegalStateException("הרצת $name ב-NPU נכשלה: ${QnnNative.lastError().take(200)}")
            L.t("qnn", "exec $name ${(System.nanoTime() - t0) / 1_000_000} ms", run?.id)
            val names = g.spec.outputs.map { it.name }
            return LinkedHashMap<String, FloatArray>().apply { names.forEachIndexed { i, n -> put(n, out[i]) } }
        } finally {
            synchronized(this) { inUse -= name; open.remove(name)?.let { open[name] = it } }
        }
    }

    @Synchronized
    override fun release(name: String, keepIfRoom: Boolean) {
        val g = open[name] ?: return
        if (name in pinned) { L.d("qnn", "keep: $name is pinned for the MMDiT loop", extra = memFields()); return }
        val avail = Mem.availMb(); val low = Mem.lowMemory()
        if (keepIfRoom && GraphKeep.keepAfterUse(avail, low, margin())) {
            L.d("qnn", "keep: $name (${g.mb} MB) stays loaded after use", extra = memFields())
            return
        }
        if (name in inUse) return
        open.remove(name)
        QnnNative.free(g.handle)
        L.i("qnn", "free: closed $name (${g.mb} MB) after use" + if (keepIfRoom) " (not enough free RAM to keep it)" else "",
            extra = memFields(mapOf("avail_before_mb" to avail)))
    }

    /** Android asked for memory: drop the pin too (a safety net beats speed) and close all but the running graph. */
    @Synchronized
    override fun trim(why: String): Int {
        unpin(why)
        val victims = open.keys.filter { it !in inUse }
        if (victims.isEmpty()) return 0
        val mb = victims.sumOf { open.getValue(it).mb }
        for (v in victims) open.remove(v)?.let { runCatching { QnnNative.free(it.handle) } }
        L.i("qnn", "free: $why, closed ${victims.size} kept graphs ($mb MB): $victims", extra = memFields())
        return victims.size
    }

    @Synchronized
    override fun close() {
        closed = true
        pinned.clear()
        open.values.forEach { runCatching { QnnNative.free(it.handle) } }
        open.clear()
    }
}
