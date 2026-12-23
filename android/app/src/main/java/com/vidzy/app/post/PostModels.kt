package com.vidzy.app.post

import android.content.Context
import com.vidzy.app.engine.GraphCache
import com.vidzy.app.engine.GraphSpec
import com.vidzy.app.engine.IoSpec
import com.vidzy.app.engine.NpuGraphs
import com.vidzy.app.engine.Packs
import com.vidzy.app.engine.QnnDirectCache
import com.vidzy.app.engine.QnnNative
import com.vidzy.app.log.Device
import com.vidzy.app.log.Run
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What the installed models let the editor offer. Nothing installed = nothing shown. */
data class PostCaps(
    /** Width and height of each installed smooth-motion model. */
    val smooth: List<Pair<Int, Int>> = emptyList(),
    val upscale: Set<Int> = emptySet(),
) {
    /** A video fits a model when it is no larger, standing or lying on its side. */
    fun canSmooth(w: Int, h: Int) = smooth.any { (a, b) -> (w <= a && h <= b) || (h <= a && w <= b) }
    fun any(w: Int, h: Int) = canSmooth(w, h) || upscale.isNotEmpty()
}

/**
 * Finds the editing models on the phone. They come in one pack, [PACK], installed like the others
 * (manifest.json + files). A graph's role is told by the start of its name:
 *
 *     rife*   two pictures -> the one between them (RIFE 4.25); the name ends with the size: rife425_1024x640
 *     up2*    enlarges 2x (QuickSRNet)
 *     up4*    enlarges 4x (Real-ESRGAN-General-x4v3)
 *
 * Neodragon's own QuickSRNet (`quicksrm2x`) also counts as a 2x model when Neodragon is installed,
 * so 2x works for every video without a new download.
 */
object PostModels {
    const val PACK = "vidzy_post"
    const val RIFE = "rife"
    const val UP2 = "up2"
    const val UP4 = "up4"
    private const val NEODRAGON_UP2 = "quicksrm2x"

    /** Graph names in a pack: from its manifest, or from its raw `<graph>_v79.bin` files. */
    internal fun graphNames(manifestGraphs: Set<String>, files: List<String>): List<String> =
        (if (manifestGraphs.isNotEmpty()) manifestGraphs.toList()
        else files.filter { it.endsWith(QnnDirectCache.SUFFIX) }.map { it.removeSuffix(QnnDirectCache.SUFFIX) }).sorted()

    private val SIZE = Regex("(\\d+)x(\\d+)$")

    internal fun capsOf(names: List<String>, neodragonUp2: Boolean) = PostCaps(
        names.filter { it.startsWith(RIFE) }.mapNotNull { n -> SIZE.find(n)?.destructured?.let { (w, h) -> w.toInt() to h.toInt() } }, buildSet {
        if (neodragonUp2 || names.any { it.startsWith(UP2) }) add(2)
        if (names.any { it.startsWith(UP4) }) add(4)
    })

    private fun names(ctx: Context): List<String> {
        val s = Packs.state(ctx, PACK) as? Packs.State.Ready ?: return emptyList()
        return graphNames(s.manifest.graphs.keys, s.manifest.files.map { it.name })
    }

    private fun neodragonUp2(ctx: Context): Boolean {
        val s = Packs.state(ctx, Packs.NEODRAGON) as? Packs.State.Ready ?: return false
        return NEODRAGON_UP2 in graphNames(s.manifest.graphs.keys, s.manifest.files.map { it.name })
    }

    /** Reads only file names and sizes: cheap enough for the screen. */
    fun caps(ctx: Context): PostCaps =
        if (QnnNative.unsupportedChip(Device.chip(), android.os.Build.SOC_MODEL) != null) PostCaps()
        else capsOf(names(ctx), neodragonUp2(ctx))

    /** The models one edit needs, opened on first use and closed with it. */
    class Session(private val ctx: Context, private val run: Run) : AutoCloseable {
        private val caches = HashMap<String, NpuGraphs>()

        private fun cache(pack: String): NpuGraphs = caches.getOrPut(pack) {
            val m = Packs.manifest(ctx, pack) ?: throw IllegalStateException("מודל השיפור לא מותקן")
            val dir: File = Packs.dir(ctx, pack)
            if (m.graphs.isNotEmpty()) GraphCache(dir, m) else QnnDirectCache(ctx, dir)
        }

        fun interpolator(): FrameInterpolator? {
            val n = names(ctx).filter { it.startsWith(RIFE) }
            return if (n.isEmpty()) null else PaddedInterpolator(n.map { NpuPairNet(cache(PACK), it, run) })
        }

        fun upscaler(factor: Int, strength: Float): FrameUpscaler {
            val own = names(ctx).firstOrNull { it.startsWith(if (factor == 4) UP4 else UP2) }
            val net = when {
                own != null -> NpuImageNet(cache(PACK), own, run)
                factor == 2 && neodragonUp2(ctx) -> NpuImageNet(cache(Packs.NEODRAGON), NEODRAGON_UP2, run)
                else -> throw IllegalStateException("מודל ההגדלה פי $factor לא מותקן")
            }
            check(net.scale == factor) { "$own enlarges ${net.scale}x, not ${factor}x" }
            return BlendedUpscaler(TiledUpscaler(net), strength)
        }

        override fun close() { caches.values.forEach { runCatching { it.close() } }; caches.clear() }
    }
}

/**
 * How a picture lies in a model's tensor: [1,3,H,W] or [1,H,W,3]. The pipeline always works in
 * planes (CHW); graphs compiled channel-last are converted here.
 */
internal class PictureIo(io: IoSpec) {
    val name = io.name
    val last: Boolean
    val w: Int
    val h: Int
    init {
        val d = io.shape.map { it.toInt() }.let { s -> if (s.size == 4) s.drop(1) else s }
        require(d.size == 3 && (d[0] == 3 || d[2] == 3)) { "${io.name}: not a picture (${io.shape.toList()})" }
        last = d[0] != 3
        h = if (last) d[0] else d[1]; w = if (last) d[1] else d[2]
    }
    fun pack(chw: FloatArray): FloatArray = if (!last) chw else FloatArray(chw.size) { chw[it % 3 * w * h + it / 3] }
    fun unpack(v: FloatArray): FloatArray = if (!last) v else FloatArray(v.size) { v[it % (w * h) * 3 + it / (w * h)] }
}

/** An enlarging model on the NPU. Its size and layout are read from the compiled graph itself. */
class NpuImageNet(private val cache: NpuGraphs, private val graph: String, private val run: Run?) : ImageNet {
    private val spec: GraphSpec by lazy { cache.spec(graph, run) }
    private val inp by lazy { PictureIo(spec.inputs.single()) }
    private val out by lazy { PictureIo(spec.outputs.first()) }
    override val inW get() = inp.w
    override val inH get() = inp.h
    override val scale get() = sqrt(out.w.toDouble() * out.h / (inp.w.toDouble() * inp.h)).roundToInt()
    override fun run(rgb: FloatArray): FloatArray =
        out.unpack(cache.run(graph, mapOf(inp.name to inp.pack(rgb)), run).getValue(out.name))
}

/** A frame-interpolation model on the NPU: two pictures and, if the graph has it, the moment between them. */
class NpuPairNet(private val cache: NpuGraphs, private val graph: String, private val run: Run?) : PairNet {
    private class Io(val a: PictureIo, val b: PictureIo, val time: IoSpec?, val out: PictureIo)
    private val io by lazy { cache.spec(graph, run).let { roles(it) }.let { (a, b, t, o) -> Io(PictureIo(a!!), PictureIo(b!!), t, PictureIo(o!!)) } }
    override val w get() = io.a.w
    override val h get() = io.a.h
    override val timed get() = io.time != null
    override fun run(a: FloatArray, b: FloatArray, t: Float): FloatArray {
        val feed = hashMapOf(io.a.name to io.a.pack(a), io.b.name to io.b.pack(b))
        // The moment is one number, or a whole plane filled with it.
        io.time?.let { feed[it.name] = FloatArray(it.count) { t } }
        return io.out.unpack(cache.run(graph, feed, run).getValue(io.out.name))
    }

    companion object {
        /** First picture, second picture, time (or null), output. Pictures are told apart by their names' order. */
        internal fun roles(s: GraphSpec): List<IoSpec?> {
            val pics = s.inputs.filter { it.count > 3 && runCatching { PictureIo(it) }.isSuccess }.sortedBy { it.name }
            require(pics.size == 2) { "${s.name}: expected two picture inputs, found ${pics.map { it.name }}" }
            return listOf(pics[0], pics[1], s.inputs.firstOrNull { it !in pics }, s.outputs.first())
        }
    }
}
