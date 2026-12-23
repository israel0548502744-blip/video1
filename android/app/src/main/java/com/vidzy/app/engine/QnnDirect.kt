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
    @JvmStatic external fun load(binPath: String): Long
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
        val dir = ctx.applicationInfo.nativeLibraryDir
        if (!File(dir, "libQnnHtp.so").exists() || !File(dir, "libQnnSystem.so").exists())
            return "ספריות ה-NPU של Qualcomm חסרות בגרסה הזאת של האפליקציה"
        return if (init("$dir/libQnnHtp.so", "$dir/libQnnSystem.so", dir)) null
        else "ה-NPU לא עלה (${lastError().take(160)}). אפשר לנסות שוב אחרי הפעלה מחדש של האפליקציה"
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
    val loads = HashMap<String, Int>()
    @Volatile override var cycle: List<String> = emptyList()

    private fun file(name: String) = File(dir, nameOf(name))
    override fun has(name: String) = file(name).length() > 0

    private fun openMb() = open.values.sumOf { it.mb }
    private fun memFields(extra: Map<String, Any?> = emptyMap()) = mapOf("avail_mb" to Mem.availMb(), "low" to Mem.lowMemory(),
        "margin_mb" to GraphKeep.MARGIN_MB, "open" to open.keys.joinToString(","), "open_mb" to openMb(), "rss_mb" to Mem.rssMb()) + extra

    @Synchronized
    private fun get(name: String, run: Run?): Open {
        open[name]?.let { return it }
        QnnNative.check(ctx)?.let { throw IllegalStateException(it) }
        val f = file(name)
        if (!f.exists()) throw IllegalStateException("חסר הקובץ ${f.name}. אפשר להשלים את ההורדה במסך המודלים")
        val binMb = f.length() shr 20
        val needMb = GraphKeep.needMb(binMb, measured[name])
        makeRoom(name, needMb, run)
        val load = {
            val av0 = Mem.availMb()
            val t0 = System.nanoTime()
            val h = QnnNative.load(f.absolutePath)
            if (h == 0L) throw IllegalStateException("טעינת $name ל-NPU נכשלה: ${QnnNative.lastError().take(200)}")
            val ms = (System.nanoTime() - t0) / 1_000_000
            val av1 = Mem.availMb()
            val took = (av0 - av1).coerceAtLeast(0)
            measured[name] = took
            L.i("qnn", "loaded $name on NPU in $ms ms", run?.id, memFields(mapOf("bin_mb" to binMb, "took_mb" to took)))
            Open(h, QnnNative.parseDescribe(name, f.name, QnnNative.describe(h)), maxOf(binMb, took))
        }
        val n = (loads[name] ?: 0) + 1
        loads[name] = n
        val g = run?.stage("טעינת $name" + if (n > 1) " (#$n)" else "") { load() } ?: load()
        open[name] = g
        return g
    }

    /** Closes kept graphs until [needMb] fits above the margin (or nothing is left to close). */
    private fun makeRoom(name: String, needMb: Long, run: Run?) {
        if (open.isEmpty()) return
        if (GraphKeep.fits(Mem.availMb(), Mem.lowMemory(), needMb)) {
            L.i("qnn", "keep: ${open.keys} stay loaded, $name ($needMb MB) fits", run?.id, memFields(mapOf("need_mb" to needMb)))
            return
        }
        for (victim in GraphKeep.victims(open.keys.toList(), name, cycle)) {
            if (victim in inUse) continue
            val avail = Mem.availMb(); val low = Mem.lowMemory()
            if (GraphKeep.fits(avail, low, needMb)) break
            val g = open.remove(victim) ?: continue
            QnnNative.free(g.handle)
            L.i("qnn", "free: closing $victim (${g.mb} MB) to load $name ($needMb MB)", run?.id,
                memFields(mapOf("need_mb" to needMb, "avail_before_mb" to avail, "freed" to victim, "freed_mb" to g.mb)))
        }
        if (!GraphKeep.fits(Mem.availMb(), Mem.lowMemory(), needMb))
            L.w("qnn", "loading $name ($needMb MB) below the margin: nothing left to close", run?.id, memFields(mapOf("need_mb" to needMb)))
    }

    override fun spec(name: String, run: Run?) = get(name, run).spec

    override fun run(name: String, inputs: Map<String, FloatArray>, run: Run?): Map<String, FloatArray> {
        val g = synchronized(this) { get(name, run).also { inUse += name } }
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
        val avail = Mem.availMb(); val low = Mem.lowMemory()
        if (keepIfRoom && GraphKeep.keepAfterUse(avail, low)) {
            L.d("qnn", "keep: $name (${g.mb} MB) stays loaded after use", extra = memFields())
            return
        }
        if (name in inUse) return
        open.remove(name)
        QnnNative.free(g.handle)
        L.i("qnn", "free: closed $name (${g.mb} MB) after use" + if (keepIfRoom) " (not enough free RAM to keep it)" else "",
            extra = memFields(mapOf("avail_before_mb" to avail)))
    }

    @Synchronized
    override fun trim(why: String): Int {
        val victims = open.keys.filter { it !in inUse }
        if (victims.isEmpty()) return 0
        val mb = victims.sumOf { open.getValue(it).mb }
        for (v in victims) open.remove(v)?.let { runCatching { QnnNative.free(it.handle) } }
        L.i("qnn", "free: $why, closed ${victims.size} kept graphs ($mb MB): $victims", extra = memFields())
        return victims.size
    }

    @Synchronized
    override fun close() {
        open.values.forEach { runCatching { QnnNative.free(it.handle) } }
        open.clear()
    }
}
