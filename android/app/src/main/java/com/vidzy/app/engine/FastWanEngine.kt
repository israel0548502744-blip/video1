package com.vidzy.app.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import com.vidzy.app.log.Device
import com.vidzy.app.log.L
import com.vidzy.app.log.Mem
import com.vidzy.app.log.Run
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

/**
 * FastWan 2.2 TI2V 5B image-to-video on the Snapdragon 8 Elite NPU (Latent Divergence's pack,
 * Apache-2.0): 480×480, 49 frames, 3 DMD steps.
 *
 * Layout of the pack (as the repo ships it):
 *  - dit/p0 (prologue) and dit/c0..c9 (3 DiT blocks each, c9 also the head): EPContext .onnx
 *    wrappers next to QNN HTP context binaries for QAIRT 2.51, run through ORT's QNN EP.
 *  - text/: UMT5-XXL as 4 int8 ONNX chunks plus an int8 embedding table, run on the CPU.
 *  - tae/: taew2_2 encoder and decoder (tiny autoencoder, MIT), run on the CPU.
 *
 * The pack's code is closed, so the tensor names are not known in advance: every part's inputs
 * and outputs are read from the session itself and wired by [FastWanBind]. An optional
 * fastwan_spec.json in the pack folder (made by convert/fastwan_inspect.py) overrides any of it.
 */
class FastWanEngine(private val packDir: File) : AutoCloseable {
    companion object {
        const val MAX_COOL_MS = 5 * 60_000L
        const val SPEC_FILE = "fastwan_spec.json"
        val PARTS = listOf("p0") + (0..9).map { "c$it" }

        /** Steps shown on the progress screen, in order. */
        val STEPS = listOf("text" to "קידוד הטקסט", "image" to "קידוד התמונה", "dit" to "יצירת התנועה (NPU)",
            "decode" to "פענוח הפריימים", "save" to "שמירת MP4")

        const val NO_NPU = "FastWan רץ רק על ה-NPU של Snapdragon 8 Elite (Galaxy S25). אין לו גרסה למעבד. " +
            "אפשר ליצור סרטון עם Wan 2.2 שרץ על המעבד"

        /** ONNX element type -> the app's [DType]; null for a type the app can't feed. */
        fun dtypeOf(t: TensorInfo.OnnxTensorType): DType? = when (t.name.removePrefix("ONNX_TENSOR_ELEMENT_DATA_TYPE_")) {
            "FLOAT" -> DType.FLOAT32; "FLOAT16" -> DType.FLOAT16; "INT32" -> DType.INT32; "INT64" -> DType.INT64
            "UINT16" -> DType.UINT16; "INT16" -> DType.INT16; "UINT8" -> DType.UINT8; "INT8" -> DType.INT8
            else -> null
        }
    }

    data class Progress(val step: String, val fraction: Float, val detail: String)

    /** One tensor at a session boundary, as the session reports it. */
    private class Io(val name: String, val shape: LongArray, val dtype: DType?, val typeName: String) {
        fun input() = FastWanBind.Input(name, shape)
        fun spec(resolved: LongArray = shape, scale: Double? = null, offset: Double? = null) =
            IoSpec(name, dtype ?: throw IllegalStateException("$name: סוג נתונים לא נתמך ($typeName)"), resolved, scale, offset)
    }

    private class Part(val name: String, val session: OrtSession, val inputs: List<Io>, val outputs: List<Io>, val binMb: Long) : AutoCloseable {
        override fun close() = session.close()
    }

    private val spec: JSONObject = File(packDir, SPEC_FILE).takeIf { it.exists() }?.let { JSONObject(it.readText()) } ?: JSONObject()
    private val explicit: Map<String, String> = spec.optJSONObject("bind")?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } } ?: emptyMap()
    private val imageRange = spec.optString("image_range", "ZERO_ONE").let { FastWanMath.Range.valueOf(it) }
    private val latMean = spec.optJSONArray("latent_mean")?.let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
    private val latStd = spec.optJSONArray("latent_std")?.let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }

    /** Open DiT parts, least recently used first. */
    private val open = LinkedHashMap<String, Part>()

    private fun ios(m: Map<String, ai.onnxruntime.NodeInfo>): List<Io> = m.values.map { n ->
        val ti = n.info as? TensorInfo ?: throw IllegalStateException("${n.name}: לא טנזור")
        Io(n.name, ti.shape, dtypeOf(ti.onnxType), ti.onnxType.name)
    }

    private fun quant(part: String, name: String): Pair<Double?, Double?> =
        spec.optJSONObject("quant")?.optJSONObject("$part.$name")?.let { it.getDouble("scale") to it.getDouble("offset") } ?: (null to null)

    private fun cpuOptions() = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(4)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }

    // ---- DiT parts on the NPU ------------------------------------------------------------------

    private fun part(name: String, run: Run): Part {
        open.remove(name)?.let { open[name] = it; return it }
        val f = File(packDir, "dit/$name/model.onnx")
        if (!f.exists()) throw IllegalStateException("חסר קובץ dit/$name/model.onnx. אפשר להוריד שוב את המודל במסך המודלים")
        val binMb = File(packDir, "dit/$name/model.bin").length() shr 20
        while (open.isNotEmpty() && Mem.availMb() - binMb < GraphCache.MIN_FREE_MB) {
            val (victim, p) = open.entries.first()
            L.i("fastwan", "closing $victim to make room for $name (${binMb} MB, ${Mem.availMb()} MB free)", run.id)
            p.close(); open.remove(victim)
        }
        return run.stage("טעינת $name ל-NPU") {
            val s = try { Npu.env.createSession(f.absolutePath, Npu.options()) }
            catch (e: OrtException) {
                L.e("fastwan", "QNN session for $name failed: ${e.message}", e, run.id)
                throw IllegalStateException("$NO_NPU (טעינת $name נכשלה: ${e.message?.take(160)})")
            }
            val p = Part(name, s, ios(s.inputInfo), ios(s.outputInfo), binMb)
            L.i("fastwan", "loaded $name", run.id, mapOf("bin_mb" to binMb, "avail_mb" to Mem.availMb(),
                "inputs" to p.inputs.joinToString { "${it.name}:${it.typeName.removePrefix("ONNX_TENSOR_ELEMENT_DATA_TYPE_")}[${it.shape.joinToString("x")}]" },
                "outputs" to p.outputs.joinToString { "${it.name}:${it.typeName.removePrefix("ONNX_TENSOR_ELEMENT_DATA_TYPE_")}[${it.shape.joinToString("x")}]" }))
            open[name] = p
            p
        }
    }

    /** Runs [s] with float values, each converted to the input's own type; returns all outputs as floats. */
    private fun exec(label: String, s: OrtSession, inputs: List<Pair<IoSpec, FloatArray>>, outputs: List<Io>, outSpec: (Io, LongArray) -> IoSpec): Map<String, Pair<LongArray, FloatArray>> {
        val tensors = LinkedHashMap<String, OnnxTensor>()
        try {
            for ((io, v) in inputs) {
                if (io.dtype == DType.UINT16) throw IllegalStateException(
                    "$label: הקלט ${io.name} הוא uint16, ו-ONNX Runtime ל-Java לא יכול ליצור טנזור כזה. צריך עטיפה עם int16 או float")
                tensors[io.name] = OnnxTensor.createTensor(Npu.env, Codec.encode(io, v), io.shape, Codec.javaType(io.dtype))
            }
            s.run(tensors).use { res ->
                return outputs.associate { o ->
                    val t = res.get(o.name).orElseThrow { IllegalStateException("$label: אין פלט ${o.name}") } as OnnxTensor
                    val shape = (t.info as TensorInfo).shape
                    o.name to (shape to Codec.decode(outSpec(o, shape), t.byteBuffer))
                }
            }
        } finally { tensors.values.forEach { it.close() } }
    }

    // ---- text: UMT5-XXL in 4 int8 chunks on the CPU --------------------------------------------

    /** Embedding rows of [ids]: int8 table × one fp32 scale per row, read straight from disk. */
    private fun embed(ids: IntArray): FloatArray {
        val hid = FastWanMath.TEXT_HIDDEN
        val out = FloatArray(ids.size * hid)
        val row = ByteArray(hid)
        val sb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        RandomAccessFile(File(packDir, "text/embed_q8.bin"), "r").use { q ->
            RandomAccessFile(File(packDir, "text/embed_scale.bin"), "r").use { sc ->
                for ((i, id) in ids.withIndex()) {
                    q.seek(id.toLong() * hid); q.readFully(row)
                    sc.seek(id.toLong() * 4); sb.clear(); sc.readFully(sb.array()); val scale = sb.getFloat(0)
                    for (k in 0 until hid) out[i * hid + k] = row[k] * scale
                }
            }
        }
        return out
    }

    /** [1, 512, 4096] context for the DiT: the prompt's hidden states, zero-padded like Wan does. */
    fun encodeText(prompt: String, run: Run, onPart: (Int) -> Unit): FloatArray {
        val (tok, layout) = run.stage("טוקנייזר UMT5") { UmT5Tokenizer.parse(File(packDir, "text/umt5_vocab.bin").readBytes()) }
        L.d("fastwan", "umt5 vocab layout: $layout", run.id)
        val ids = tok.encode(prompt)
        val len = ids.size
        L.d("fastwan", "umt5 tokens $len", run.id)
        var hidden: FloatArray? = null
        var seq = len
        for (c in 0 until FastWanMath.TEXT_CHUNKS) {
            onPart(c)
            hidden = run.stage("מקודד טקסט ${c + 1}/${FastWanMath.TEXT_CHUNKS}") {
                Npu.env.createSession(File(packDir, "text/umt5_te_c$c.onnx").absolutePath, cpuOptions()).use { s ->
                    val ins = ios(s.inputInfo); val outs = ios(s.outputInfo)
                    val hIn = ins.firstOrNull { it.shape.lastOrNull() == FastWanMath.TEXT_HIDDEN.toLong() }
                        ?: throw IllegalStateException("umt5_te_c$c: אין קלט של 4096")
                    if (c == 0) {
                        val d = hIn.shape[hIn.shape.size - 2]
                        if (d > 0) { seq = d.toInt(); L.w("fastwan", "text chunk has a fixed length $seq: padding without a mask", run.id) }
                    }
                    val padded = IntArray(seq) { if (it < len) ids[it] else UmT5Tokenizer.PAD_ID }
                    val h = hidden ?: embed(padded)
                    val feed = ins.map { io ->
                        val shape = io.shape.map { if (it < 0) seq.toLong() else it }.toLongArray()
                        val v = if (io === hIn) h else {
                            val b = FastWanMath.t5Buckets(seq)
                            if (b.size.toLong() != shape.fold(1L) { a, x -> a * x }) throw IllegalStateException(
                                "umt5_te_c$c: הקלט ${io.name} (${shape.joinToString("×")}) לא בגודל של טבלת המרחקים")
                            FloatArray(b.size) { b[it].toFloat() }
                        }
                        io.spec(shape) to v
                    }
                    val res = exec("umt5_te_c$c", s, feed, outs) { o, sh -> o.spec(sh) }
                    (res.values.firstOrNull { it.second.size == seq * FastWanMath.TEXT_HIDDEN }
                        ?: throw IllegalStateException("umt5_te_c$c: אין פלט של 4096")).second
                }
            }
        }
        val ctx = FloatArray(FastWanMath.TEXT_MAX * FastWanMath.TEXT_HIDDEN)
        System.arraycopy(hidden!!, 0, ctx, 0, minOf(len, FastWanMath.TEXT_MAX) * FastWanMath.TEXT_HIDDEN)
        return ctx
    }

    // ---- image -> latent frame 0 (taew2_2 encoder, CPU) ---------------------------------------

    /** Centre square crop scaled to 480×480, as planar RGB in [0,1]. */
    private fun imageChw(b0: Bitmap): FloatArray {
        val side = minOf(b0.width, b0.height)
        val crop = Bitmap.createBitmap(b0, (b0.width - side) / 2, (b0.height - side) / 2, side, side)
        val b = Bitmap.createScaledBitmap(crop, FastWanMath.WIDTH, FastWanMath.HEIGHT, true)
        val px = IntArray(FastWanMath.WIDTH * FastWanMath.HEIGHT)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val hw = px.size
        val out = FloatArray(3 * hw)
        for (i in 0 until hw) {
            val p = px[i]
            out[i] = ((p shr 16) and 0xFF) / 255f; out[hw + i] = ((p shr 8) and 0xFF) / 255f; out[2 * hw + i] = (p and 0xFF) / 255f
        }
        return out
    }

    fun encodeImage(img: Bitmap, run: Run): FloatArray = run.stage("קידוד התמונה (taew2_2)") {
        Npu.env.createSession(File(packDir, "tae/tae_enc.onnx").absolutePath, cpuOptions()).use { s ->
            val io = ios(s.inputInfo).single()
            require(io.shape.size == 5) { "tae_enc: קלט ${io.shape.joinToString("×")}" }
            val cAxis = if (io.shape[2] == 3L) 2 else if (io.shape[1] == 3L) 1 else throw IllegalStateException("tae_enc: אין ציר של 3 ערוצים")
            val tAxis = if (cAxis == 2) 1 else 2
            val frames = if (io.shape[tAxis] > 0) io.shape[tAxis].toInt() else 4
            val shape = io.shape.copyOf().also { it[tAxis] = frames.toLong() }
            val chw = imageChw(img).let { a -> FloatArray(a.size) { FastWanMath.toRange(a[it], imageRange) } }
            val hw = FastWanMath.WIDTH * FastWanMath.HEIGHT
            // The picture repeated in every frame: frame 0 of the latent holds it alone.
            val x = FloatArray(frames * 3 * hw)
            for (t in 0 until frames) for (c in 0 until 3) {
                val dst = if (cAxis == 2) (t * 3 + c) * hw else (c * frames + t) * hw
                System.arraycopy(chw, c * hw, x, dst, hw)
            }
            val (shp, v) = exec("tae_enc", s, listOf(io.spec(shape) to x), ios(s.outputInfo)) { o, sh -> o.spec(sh) }.values.first()
            val ax = FastWanBind.channelAxis(shp)
            val t = (if (ax == 1) shp[2] else shp[1]).toInt()
            val plane = FastWanMath.LAT_H * FastWanMath.LAT_W
            val cond = FloatArray(FastWanMath.LAT_C * plane)
            for (c in 0 until FastWanMath.LAT_C) {
                val src = if (ax == 1) (c * t) * plane else c * plane
                System.arraycopy(v, src, cond, c * plane, plane)
            }
            if (latMean != null && latStd != null) for (c in 0 until FastWanMath.LAT_C) for (i in 0 until plane)
                cond[c * plane + i] = (cond[c * plane + i] - latMean[c]) / latStd[c]
            cond
        }
    }

    // ---- DiT: one call = p0, c0..c9 ------------------------------------------------------------

    private val rope by lazy { FastWanMath.rope() }
    private val ropeHalf by lazy { FastWanMath.rope(half = true) }

    private fun made(role: FastWanBind.Role, io: Io, lat: FloatArray, t: Int, ctx: FloatArray): FloatArray = when (role) {
        FastWanBind.Role.LATENT -> if (FastWanBind.channelAxis(io.shape) == 1) lat
            else FastWanMath.ncthwToNtchw(lat, FastWanMath.LAT_C, FastWanMath.LAT_T, FastWanMath.LAT_H * FastWanMath.LAT_W)
        FastWanBind.Role.LATENT_PATCHES -> FastWanMath.patchify(lat)
        FastWanBind.Role.TIMESTEP -> FastWanMath.timesteps(t, io.input().count.toInt())
        FastWanBind.Role.TIME_SINUSOID -> FastWanMath.sinusoidRows(t.toFloat(), io.input().count.toInt())
        FastWanBind.Role.TEXT -> ctx
        FastWanBind.Role.ROPE_COS -> rope.first
        FastWanBind.Role.ROPE_SIN -> rope.second
        FastWanBind.Role.ROPE_COS_HALF -> ropeHalf.first
        FastWanBind.Role.ROPE_SIN_HALF -> ropeHalf.second
    }

    private var planLogged = false

    /** One pass of the whole DiT: the flow prediction v for latent [lat] at timestep [t], NCTHW. */
    private fun dit(lat: FloatArray, t: Int, ctx: FloatArray, run: Run, checkCancel: () -> Unit, onPart: (Int) -> Unit): FloatArray {
        val pool = HashMap<String, FloatArray>()
        val avail = ArrayList<FastWanBind.Avail>()
        var last: Part? = null
        var lastOut: Map<String, Pair<LongArray, FloatArray>> = emptyMap()
        for ((i, name) in PARTS.withIndex()) {
            checkCancel()
            HeatGate.check(run, checkCancel, MAX_COOL_MS, resumable = false) { msg -> L.i("fastwan", msg, run.id) }
            onPart(i)
            val p = part(name, run)
            val plan = FastWanBind.plan(name, p.inputs.map { it.input() }, avail, explicit)
            if (!planLogged) L.i("fastwan", "bind $name: " + plan.entries.joinToString { (k, v) ->
                "$k<-" + when (v) { is FastWanBind.Source.Pool -> v.key; is FastWanBind.Source.Made -> v.role.name } }, run.id)
            val feed = p.inputs.map { io ->
                val v = when (val src = plan.getValue(io.name)) {
                    is FastWanBind.Source.Pool -> pool[src.key] ?: throw IllegalStateException("$name: אין ערך ל-${src.key}")
                    is FastWanBind.Source.Made -> made(src.role, io, lat, t, ctx)
                }
                val (sc, off) = quant(name, io.name)
                io.spec(io.shape, sc, off) to v
            }
            val t0 = System.nanoTime()
            val out = exec(name, p.session, feed, p.outputs) { o, sh -> val (sc, off) = quant(name, o.name); o.spec(sh, sc, off) }
            run.note("fastwan $name t$t", (System.nanoTime() - t0) / 1_000_000)
            for ((k, v) in out) { pool["$name.$k"] = v.second; avail += FastWanBind.Avail(name, k, v.second.size.toLong()) }
            last = p; lastOut = out
        }
        planLogged = true
        val lp = last!!
        val forced = spec.optString("final", "").takeIf { it.isNotEmpty() }?.substringAfter('.')
        val (fname, patches) = forced?.let { n -> n to (lp.outputs.first { it.name == n }.shape.size != 5) }
            ?: FastWanBind.finalOutput(lp.outputs.map { it.input() })
            ?: throw IllegalStateException("c9: לא נמצא פלט בגודל של ה-latent. צריך fastwan_spec.json")
        val (shape, v) = lastOut.getValue(fname)
        return when {
            patches -> FastWanMath.unpatchify(v)
            FastWanBind.channelAxis(shape) == 2 -> FastWanMath.ntchwToNcthw(v, FastWanMath.LAT_C, FastWanMath.LAT_T, FastWanMath.LAT_H * FastWanMath.LAT_W)
            else -> v
        }
    }

    // ---- decode (taew2_2, CPU) -----------------------------------------------------------------

    private fun decode(lat: FloatArray, run: Run, onFrame: (Bitmap) -> Unit): Int = run.stage("פענוח (taew2_2)") {
        val x = lat.copyOf()
        if (latMean != null && latStd != null) {
            val per = FastWanMath.LAT_T * FastWanMath.LAT_H * FastWanMath.LAT_W
            for (c in 0 until FastWanMath.LAT_C) for (i in 0 until per) x[c * per + i] = x[c * per + i] * latStd[c] + latMean[c]
        }
        Npu.env.createSession(File(packDir, "tae/tae_dec.onnx").absolutePath, cpuOptions()).use { s ->
            val io = ios(s.inputInfo).single()
            // NCTHW when the graph says 48 channels on axis 1, else taehv's own NTCHW. The pack's
            // decoder has a fixed time axis (9 latent frames): decode 13 in overlapping windows.
            val ncthw = io.shape.size == 5 && io.shape[1] == FastWanMath.LAT_C.toLong()
            val fixedT = (if (ncthw) io.shape[2] else io.shape[1]).toInt()
            val win = if (fixedT in 1 until FastWanMath.LAT_T) fixedT else FastWanMath.LAT_T
            val per = FastWanMath.LAT_H * FastWanMath.LAT_W
            val ntchw = FastWanMath.ncthwToNtchw(x, FastWanMath.LAT_C, FastWanMath.LAT_T, per)
            var img = IntArray(0)
            var made = 0
            for ((start, keepFrom) in FastWanMath.decodeWindows(FastWanMath.LAT_T, win)) {
                val shape = if (ncthw) longArrayOf(1, 48, win.toLong(), 30, 30) else longArrayOf(1, win.toLong(), 48, 30, 30)
                val feed = if (ncthw) FloatArray(FastWanMath.LAT_C * win * per).also { f ->
                    for (c in 0 until FastWanMath.LAT_C) System.arraycopy(x, (c * FastWanMath.LAT_T + start) * per, f, c * win * per, win * per)
                } else ntchw.copyOfRange(start * FastWanMath.LAT_C * per, (start + win) * FastWanMath.LAT_C * per)
                val (osh, v) = exec("tae_dec", s, listOf(io.spec(shape) to feed), ios(s.outputInfo)) { o, sh -> o.spec(sh) }.values.first()
                require(osh.size == 5) { "tae_dec: פלט ${osh.joinToString("×")}" }
                val cAxis = if (osh[2] == 3L) 2 else 1
                val t = (if (cAxis == 2) osh[1] else osh[2]).toInt()
                val h = osh[3].toInt(); val w = osh[4].toInt(); val hw = h * w
                // A graph that keeps taehv's 3 warm-up frames gives 4·n frames: drop them.
                val skip = if (t == 4 * win) 3 else 0
                if (img.size != hw) img = IntArray(hw)
                for (f in skip + keepFrom until t) {
                    if (made >= FastWanMath.FRAMES) break
                    fun at(c: Int, i: Int) = v[if (cAxis == 2) (f * 3 + c) * hw + i else (c * t + f) * hw + i]
                    for (i in 0 until hw) {
                        val r = (FastWanMath.fromRange(at(0, i), imageRange) * 255f + 0.5f).toInt().coerceIn(0, 255)
                        val g = (FastWanMath.fromRange(at(1, i), imageRange) * 255f + 0.5f).toInt().coerceIn(0, 255)
                        val b = (FastWanMath.fromRange(at(2, i), imageRange) * 255f + 0.5f).toInt().coerceIn(0, 255)
                        img[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                    onFrame(Bitmap.createBitmap(img, w, h, Bitmap.Config.ARGB_8888))
                    made++
                }
            }
            made
        }
    }

    // ---- the whole run -------------------------------------------------------------------------

    fun generate(prompt: String, seed: Long, image: Bitmap, run: Run, out: File, checkCancel: () -> Unit, onProgress: (Progress) -> Unit): GenResult {
        if (Device.chip() != "sm8750") throw IllegalStateException(NO_NPU)
        val rng = Random(seed)

        onProgress(Progress("text", 0f, "UMT5"))
        val ctx = encodeText(prompt, run) { c -> onProgress(Progress("text", c / FastWanMath.TEXT_CHUNKS.toFloat(), "חלק ${c + 1} מתוך ${FastWanMath.TEXT_CHUNKS}")) }
        checkCancel()

        onProgress(Progress("image", 0f, "480×480"))
        val cond = encodeImage(image, run)
        checkCancel()

        val steps = FastWanMath.DMD_STEPS
        val calls = steps.size * PARTS.size
        var lat = FastWanMath.noise(rng).also { FastWanMath.putFirstFrame(it, cond) }
        var x0 = lat
        for ((k, t) in steps.withIndex()) {
            val sigma = FastWanMath.sigma(t)
            val v = run.stage("DiT צעד ${k + 1}/${steps.size}") {
                dit(lat, t, ctx, run, checkCancel) { i ->
                    onProgress(Progress("dit", (k * PARTS.size + i) / calls.toFloat(), "צעד ${k + 1} מתוך ${steps.size}, חלק ${i + 1} מתוך ${PARTS.size}"))
                }
            }
            x0 = FastWanMath.x0FromFlow(lat, v, sigma).also { FastWanMath.putFirstFrame(it, cond) }
            if (k + 1 < steps.size) {
                lat = FastWanMath.renoise(x0, FastWanMath.noise(rng), FastWanMath.sigma(steps[k + 1]))
                FastWanMath.putFirstFrame(lat, cond)
            }
        }
        close()  // the DiT parts take ~7 GB; free them before decoding
        checkCancel()

        onProgress(Progress("decode", 0f, ""))
        val encoder = VideoEncoder(out, FastWanMath.WIDTH, FastWanMath.HEIGHT, FastWanMath.FPS)
        var poster: Bitmap? = null
        val count: Int
        try {
            var n = 0
            count = decode(x0, run) { bmp ->
                if (poster == null) poster = bmp.copy(Bitmap.Config.ARGB_8888, false)
                encoder.add(bmp); n++
                onProgress(Progress("decode", n / FastWanMath.FRAMES.toFloat(), "פריים $n מתוך ${FastWanMath.FRAMES}"))
            }
            onProgress(Progress("save", 0f, ""))
            run.stage("שמירת MP4") { encoder.finish() }
        } catch (e: Throwable) { encoder.abort(); throw e }
        return GenResult(out, poster!!, count, FastWanMath.WIDTH, FastWanMath.HEIGHT, FastWanMath.FPS)
    }

    @Synchronized
    override fun close() {
        open.values.forEach { runCatching { it.close() } }
        open.clear()
    }
}
