package com.vidzy.app.engine

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.vidzy.app.log.L
import com.vidzy.app.log.Mem
import com.vidzy.app.log.Run
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/**
 * Runs graphs compiled ahead of time for the Snapdragon NPU, through ONNX Runtime's QNN
 * execution provider, the way Sculpzy runs TripoSG: each part is an EPContext .onnx wrapper next
 * to a QNN context binary (.bin) for SM8750, so the phone only loads it, never compiles it.
 *
 * A compiled graph holds a single EPContext node, so it runs on the NPU entirely or fails to load:
 * a part can never slip onto the CPU unnoticed.
 */
object Npu {
    val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    /** Same options Sculpzy uses for its NPU packs. */
    val qnnOptions = mapOf(
        "backend_path" to "libQnnHtp.so",
        "htp_performance_mode" to "burst",
        "enable_htp_fp16_precision" to "1",
    )

    fun options(): OrtSession.SessionOptions {
        // ORT opens "libQnnHtp.so" by bare name: once Neodragon's 2.49 runtime is loaded in this
        // process, that name resolves to it, and FastWan's 2.51 binaries would not load.
        QnnRuntime.beforeOrtQnn()
        return OrtSession.SessionOptions().apply { addQnn(qnnOptions) }
    }
}

/**
 * Converts between the app's float arrays and a graph's real tensor types. Some compiled graphs
 * keep float inputs, others take quantized uint16/uint8 or fp16 tensors; the manifest says which,
 * with QNN's encoding real = (q + offset) · scale.
 */
object Codec {
    fun encode(spec: IoSpec, v: FloatArray): ByteBuffer {
        require(v.size == spec.count) { "${spec.name}: expected ${spec.count} values, got ${v.size}" }
        val b = ByteBuffer.allocateDirect(spec.count * spec.dtype.bytes).order(ByteOrder.nativeOrder())
        when (spec.dtype) {
            DType.FLOAT32 -> b.asFloatBuffer().put(v)
            DType.FLOAT16 -> { val s = b.asShortBuffer(); for (x in v) s.put(Half.fromFloat(x)) }
            DType.INT32 -> { val s = b.asIntBuffer(); for (x in v) s.put(x.roundToLong().toInt()) }
            DType.INT64 -> { val s = b.asLongBuffer(); for (x in v) s.put(x.roundToLong()) }
            DType.UINT16, DType.INT16 -> { val s = b.asShortBuffer(); for (x in v) s.put(quant(spec, x).toShort()) }
            DType.UINT8, DType.INT8 -> { for (x in v) b.put(quant(spec, x).toByte()) }
        }
        b.rewind()
        return b
    }

    fun decode(spec: IoSpec, b: ByteBuffer): FloatArray {
        b.order(ByteOrder.nativeOrder()).rewind()
        val n = spec.count
        return when (spec.dtype) {
            DType.FLOAT32 -> FloatArray(n).also { b.asFloatBuffer().get(it) }
            DType.FLOAT16 -> b.asShortBuffer().let { s -> FloatArray(n) { Half.toFloat(s.get(it)) } }
            DType.INT32 -> b.asIntBuffer().let { s -> FloatArray(n) { s.get(it).toFloat() } }
            DType.INT64 -> b.asLongBuffer().let { s -> FloatArray(n) { s.get(it).toFloat() } }
            DType.UINT16 -> b.asShortBuffer().let { s -> FloatArray(n) { deq(spec, s.get(it).toInt() and 0xFFFF) } }
            DType.INT16 -> b.asShortBuffer().let { s -> FloatArray(n) { deq(spec, s.get(it).toInt()) } }
            DType.UINT8 -> FloatArray(n) { deq(spec, b.get(it).toInt() and 0xFF) }
            DType.INT8 -> FloatArray(n) { deq(spec, b.get(it).toInt()) }
        }
    }

    /** real → stored integer, clamped to the type's range. */
    fun quant(spec: IoSpec, x: Float): Int {
        val scale = spec.scale ?: 1.0
        val off = spec.offset ?: 0.0
        val q = Math.round(x / scale - off)
        val (lo, hi) = when (spec.dtype) {
            DType.UINT16 -> 0L to 65535L; DType.INT16 -> -32768L to 32767L
            DType.UINT8 -> 0L to 255L; else -> -128L to 127L
        }
        return q.coerceIn(lo, hi).toInt()
    }

    fun deq(spec: IoSpec, q: Int): Float = if (spec.scale == null) q.toFloat()
        else ((q + (spec.offset ?: 0.0)) * spec.scale).toFloat()

    /**
     * The ONNX Runtime Java type a tensor is created with. Java has no unsigned 16-bit type, so
     * uint16 graphs are declared as int16 in their wrappers (make_pack.py): the NPU receives the
     * same bytes either way.
     */
    fun javaType(d: DType): OnnxJavaType = when (d) {
        DType.FLOAT32 -> OnnxJavaType.FLOAT; DType.FLOAT16 -> OnnxJavaType.FLOAT16
        DType.INT32 -> OnnxJavaType.INT32; DType.INT64 -> OnnxJavaType.INT64
        DType.UINT16, DType.INT16 -> OnnxJavaType.INT16
        DType.UINT8 -> OnnxJavaType.UINT8; DType.INT8 -> OnnxJavaType.INT8
    }
}

/** IEEE half precision conversion (fp16 graph inputs/outputs). */
object Half {
    fun fromFloat(f: Float): Short {
        val bits = java.lang.Float.floatToIntBits(f)
        val sign = (bits ushr 16) and 0x8000
        var v = (bits and 0x7fffffff) + 0x1000
        if (v >= 0x47800000) {
            if ((bits and 0x7fffffff) >= 0x47800000) {
                if (v < 0x7f800000) return (sign or 0x7c00).toShort()
                return (sign or 0x7c00 or ((bits and 0x007fffff) ushr 13)).toShort()
            }
            return (sign or 0x7bff).toShort()
        }
        if (v >= 0x38800000) return (sign or ((v - 0x38000000) ushr 13)).toShort()
        if (v < 0x33000000) return sign.toShort()
        v = (bits and 0x7fffffff) ushr 23
        return (sign or ((((bits and 0x7fffff) or 0x800000) + (0x800000 ushr (v - 102))) ushr (126 - v))).toShort()
    }

    fun toFloat(h: Short): Float {
        val x = h.toInt() and 0xffff
        val sign = (x and 0x8000) shl 16
        val exp = (x ushr 10) and 0x1f
        val mant = x and 0x3ff
        val bits = when (exp) {
            0 -> if (mant == 0) sign else {
                var e = -1; var m = mant
                do { e++; m = m shl 1 } while (m and 0x400 == 0)
                sign or ((112 - e) shl 23) or ((m and 0x3ff) shl 13)
            }
            31 -> sign or 0x7f800000 or (mant shl 13)
            else -> sign or ((exp + 112) shl 23) or (mant shl 13)
        }
        return java.lang.Float.intBitsToFloat(bits)
    }
}

/** One open NPU graph. */
class NpuGraph(val spec: GraphSpec, private val session: OrtSession) : AutoCloseable {
    /**
     * Runs the graph. Inputs are given by name as floats (token ids too: exact up to 2^24); each
     * is converted to the graph's own type. Missing inputs are an error, not zeros.
     */
    fun run(inputs: Map<String, FloatArray>): Map<String, FloatArray> {
        val tensors = LinkedHashMap<String, OnnxTensor>()
        try {
            for (io in spec.inputs) {
                val v = inputs[io.name] ?: throw IllegalArgumentException("${spec.name}: missing input '${io.name}'")
                tensors[io.name] = OnnxTensor.createTensor(Npu.env, Codec.encode(io, v), io.shape, Codec.javaType(io.dtype))
            }
            val extra = inputs.keys - spec.inputs.map { it.name }.toSet()
            if (extra.isNotEmpty()) L.w("npu", "${spec.name}: ignored inputs $extra")
            session.run(tensors).use { res ->
                return spec.outputs.associate { io ->
                    val t = res.get(io.name).orElseThrow { IllegalStateException("${spec.name}: no output '${io.name}'") } as OnnxTensor
                    io.name to Codec.decode(io, t.byteBuffer)
                }
            }
        } finally {
            tensors.values.forEach { it.close() }
        }
    }

    override fun close() = session.close()
}

/**
 * The NPU graphs a pipeline runs, by name. Two kinds: [GraphCache] (a converted pack, ONNX Runtime
 * with EPContext wrappers) and [QnnDirectCache] (raw QNN context binaries, run in-process).
 */
interface NpuGraphs : AutoCloseable {
    fun has(name: String): Boolean
    /** The graph's inputs and outputs (loads it if needed). */
    fun spec(name: String, run: Run?): GraphSpec
    /** Runs [name]; outputs by tensor name, in the graph's order. */
    fun run(name: String, inputs: Map<String, FloatArray>, run: Run?): Map<String, FloatArray>
    /** Closes [name] unless memory is plentiful and [keepIfRoom] is set. */
    fun release(name: String, keepIfRoom: Boolean = false)
    /** Graphs that run in a fixed cycle from now on (empty: none); decides which kept graph to close first. */
    var cycle: List<String>
    /** Closes every kept graph that is not running right now (Android asked for memory). Returns how many. */
    fun trim(why: String): Int
    /** Loads [names] and keeps them until [unpin] (never evicted). False: not pinned, the cache
     *  goes on with its usual keep/close rules. Only the raw QNN runner pins. */
    fun pin(names: List<String>, run: Run?): Boolean = false
    fun unpin(why: String) {}
    /** Loads [name] ahead of a run if it fits without closing anything: ms, 0 if already open,
     *  null if skipped. Only the raw QNN runner prewarms. */
    fun preload(name: String): Long? = null
}

/**
 * Opens a pack's graphs on demand and keeps them open while memory allows, so the autoregressive
 * loop doesn't reload a 1.5 GB part on every call. Every load is timed into the run's report.
 */
class GraphCache(private val packDir: File, private val manifest: Manifest) : NpuGraphs {
    companion object {
        /** RAM that must stay free after a load (below this Android may kill the app). */
        const val MIN_FREE_MB = 1300L
        /** A graph stays open after use only while this much RAM is free (Sculpzy's measured value). */
        const val KEEP_FREE_MB = 1600L
    }

    private val open = LinkedHashMap<String, NpuGraph>()
    private val inUse = HashSet<String>()
    val loads = HashMap<String, Int>()
    @Volatile override var cycle: List<String> = emptyList()

    override fun has(name: String) = manifest.graphs.containsKey(name)
    override fun spec(name: String, run: Run?) = get(name, run).spec
    fun isOpen(name: String) = open.containsKey(name)

    @Synchronized
    fun get(name: String, run: Run?): NpuGraph {
        open[name]?.let { return it }
        val spec = manifest.graphs[name] ?: throw IllegalStateException("החבילה לא כוללת את החלק '$name'")
        val f = File(packDir, spec.onnx)
        if (!f.exists()) throw IllegalStateException("חסר קובץ ${spec.onnx}")
        val binMb = File(packDir, spec.bin).length() shr 20
        // Make room first: close parts (not needed soon first, see GraphKeep.victims) until this one fits.
        for (victim in GraphKeep.victims(open.keys.toList(), name, cycle)) {
            if (Mem.availMb() - binMb >= MIN_FREE_MB) break
            if (victim in inUse) continue
            L.i("npu", "closing $victim to make room for $name (${binMb} MB, ${Mem.availMb()} MB free)")
            open.remove(victim)?.close()
        }
        val load = {
            val t0 = System.nanoTime()
            val s = Npu.env.createSession(f.absolutePath, Npu.options())
            val ms = (System.nanoTime() - t0) / 1_000_000
            L.i("npu", "loaded $name on NPU in $ms ms", run?.id, mapOf("bin_mb" to binMb, "avail_mb" to Mem.availMb(), "rss_mb" to Mem.rssMb()))
            NpuGraph(spec, s)
        }
        val n = (loads[name] ?: 0) + 1
        loads[name] = n
        val g = run?.stage("טעינת $name" + if (n > 1) " (#$n)" else "") { load() } ?: load()
        open[name] = g
        return g
    }

    /** Runs [name] and logs the call (TRACE level: shown in test mode). */
    override fun run(name: String, inputs: Map<String, FloatArray>, run: Run?): Map<String, FloatArray> {
        val g = synchronized(this) { get(name, run).also { inUse += name } }
        try {
            val t0 = System.nanoTime()
            val out = g.run(inputs)
            L.t("npu", "exec $name ${(System.nanoTime() - t0) / 1_000_000} ms", run?.id)
            return out
        } finally {
            // Touch for LRU order.
            synchronized(this) { inUse -= name; open.remove(name)?.let { open[name] = it } }
        }
    }

    /** Closes [name] unless memory is plentiful and [keepIfRoom] is set. */
    @Synchronized
    override fun release(name: String, keepIfRoom: Boolean) {
        if (keepIfRoom && Mem.availMb() > KEEP_FREE_MB) return
        if (name in inUse) return
        open.remove(name)?.let { it.close(); L.d("npu", "closed $name") }
    }

    @Synchronized
    override fun trim(why: String): Int {
        val victims = open.keys.filter { it !in inUse }
        for (v in victims) open.remove(v)?.let { runCatching { it.close() } }
        if (victims.isNotEmpty()) L.i("npu", "$why: closed ${victims.size} kept graphs: $victims", extra = mapOf("avail_mb" to Mem.availMb()))
        return victims.size
    }

    @Synchronized
    override fun close() {
        open.values.forEach { runCatching { it.close() } }
        open.clear()
    }
}
