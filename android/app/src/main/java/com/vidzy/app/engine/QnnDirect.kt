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
 * demand and stay resident while memory allows, like [GraphCache]; every load is a timed stage.
 */
class QnnDirectCache(private val ctx: Context, private val dir: File) : NpuGraphs {
    companion object {
        const val SUFFIX = "_v79.bin"
        fun binName(graph: String) = graph + SUFFIX
    }

    private class Open(val handle: Long, val spec: GraphSpec)
    private val open = LinkedHashMap<String, Open>()
    val loads = HashMap<String, Int>()

    private fun file(name: String) = File(dir, binName(name))
    override fun has(name: String) = file(name).length() > 0

    @Synchronized
    private fun get(name: String, run: Run?): Open {
        open[name]?.let { return it }
        QnnNative.check(ctx)?.let { throw IllegalStateException(it) }
        val f = file(name)
        if (!f.exists()) throw IllegalStateException("חסר הקובץ ${f.name}. אפשר להשלים את ההורדה במסך המודלים")
        val binMb = f.length() shr 20
        // Close the least recently used graphs first. The binary is mmapped and copied into the
        // NPU's memory, so a load needs about its own size free.
        while (open.isNotEmpty() && Mem.availMb() - binMb < GraphCache.MIN_FREE_MB) {
            val (victim, g) = open.entries.first()
            L.i("qnn", "closing $victim to make room for $name (${binMb} MB, ${Mem.availMb()} MB free)")
            QnnNative.free(g.handle); open.remove(victim)
        }
        val load = {
            val t0 = System.nanoTime()
            val h = QnnNative.load(f.absolutePath)
            if (h == 0L) throw IllegalStateException("טעינת $name ל-NPU נכשלה: ${QnnNative.lastError().take(200)}")
            val ms = (System.nanoTime() - t0) / 1_000_000
            L.i("qnn", "loaded $name on NPU in $ms ms", run?.id, mapOf("bin_mb" to binMb, "avail_mb" to Mem.availMb(), "rss_mb" to Mem.rssMb()))
            Open(h, QnnNative.parseDescribe(name, f.name, QnnNative.describe(h)))
        }
        val n = (loads[name] ?: 0) + 1
        loads[name] = n
        val g = run?.stage("טעינת $name" + if (n > 1) " (#$n)" else "") { load() } ?: load()
        open[name] = g
        return g
    }

    override fun spec(name: String, run: Run?) = get(name, run).spec

    override fun run(name: String, inputs: Map<String, FloatArray>, run: Run?): Map<String, FloatArray> {
        val g = get(name, run)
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
        synchronized(this) { open.remove(name)?.let { open[name] = it } }
        return LinkedHashMap<String, FloatArray>().apply { names.forEachIndexed { i, n -> put(n, out[i]) } }
    }

    @Synchronized
    override fun release(name: String, keepIfRoom: Boolean) {
        if (keepIfRoom && Mem.availMb() > GraphCache.KEEP_FREE_MB) return
        open.remove(name)?.let { QnnNative.free(it.handle); L.d("qnn", "closed $name") }
    }

    @Synchronized
    override fun close() {
        open.values.forEach { runCatching { QnnNative.free(it.handle) } }
        open.clear()
    }
}
