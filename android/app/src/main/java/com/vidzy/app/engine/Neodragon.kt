// The generation flow is ported from neodragon-demo's Video.kt and FirstFrame.kt
// (https://github.com/AbrahamPaulJ/neodragon-demo), Copyright (c) 2026, the neodragon-demo
// contributors, The Clear BSD License (BSD-3-Clause-Clear); full text in docs/THIRD_PARTY.md.
// Changes: runs through ONNX Runtime + QNN (GraphCache) or the in-process runner (QnnDirectCache); every step is
// a timed stage in the run report; heat checks between units; frames stream into the MP4 encoder.
package com.vidzy.app.engine

import android.content.Context
import android.graphics.Bitmap
import com.vidzy.app.log.L
import com.vidzy.app.log.Run
import com.vidzy.app.log.Sensors
import com.vidzy.app.log.ThermalStop
import java.io.File
import java.util.Random

/** Output levels for Neodragon (the research report's "draft" and "normal" tiers). */
enum class Quality(val he: String, val detail: String, val upscale: Boolean) {
    DRAFT("טיוטה", "2 שניות, 320×512, בלי הגדלה", false),
    NORMAL("רגיל", "2 שניות, 640×1024, עם הגדלה פי 2", true),
}

/** [resume]: continue a cut-off generation. [checkpoint]: save the state after every unit (off in benchmarks). */
data class GenRequest(val prompt: String, val seed: Long, val quality: Quality, val image: Bitmap? = null,
                      val resume: Checkpoint? = null, val checkpoint: Boolean = true,
                      // long video (longvideo/): the text already encoded, the previous part's last units, and a look at the frames
                      val text: TextCond? = null, val prior: List<Latent> = emptyList(), val tap: FrameTap? = null)

/** A prompt as the video model reads it. */
class TextCond(val pooled: FloatArray, val context: FloatArray, val t5mask: FloatArray)

/** long video: sees and changes the frames of a run on their way into the file. */
interface FrameTap {
    /** Whether [raw] wants frame [i] (0..48). */
    fun wants(i: Int): Boolean
    /** Frame [i] in the model's own size, before enlarging. Called before [show] of the same frame. */
    fun raw(i: Int, frame: Bitmap)
    /** What goes into the file for frame [i] (it may be [frame] itself); null = leave it out. */
    fun show(i: Int, frame: Bitmap): Bitmap?
    /** All the run's units, the starting picture first. */
    fun units(all: List<Latent>)
}

data class ImageResult(val file: File, val bitmap: Bitmap, val width: Int, val height: Int)

data class GenResult(val video: File, val poster: Bitmap, val frames: Int, val width: Int, val height: Int, val fps: Int)

/**
 * Neodragon text-to-video (Qualcomm AI Research, BSD-3-Clause-Clear weights): 49 frames at 24 fps.
 *
 *     cliplp / clipg       pooled text embeddings -> the MMDiT's 2048-d pooled_projections
 *     distilt5f            prompt -> [1,128,2048]
 *     ctxadaptfp16         -> [1,128,1536] cross-attention context
 *     clipl, clipg, ssd1bunet, ssd1bvaedec   the first frame (SSD-1B, 4 LCM steps)
 *     vaeenc               first frame -> the unit-0 latent
 *     mmdit_s0fs/s1fs/s2fs autoregressive pyramid: 6 units x 3 stages = 18 calls
 *     vaedecsn             streaming decode, 8 frames per latent
 *     quicksrm2x           2x upscale -> 640x1024 (NORMAL only)
 */
class Neodragon(private val ctx: Context, private val packDir: File, manifest: Manifest) : AutoCloseable {
    companion object {
        const val PROMPT_MODIFIER = ", cinematic, realistic textures, high detail, natural colours"
        val STAGE_BIN = GraphKeep.STAGES.toTypedArray()
        const val FPS = 24
        /** How long to wait for a cool-down before going on at a reduced pace (never a stop for that alone). */
        const val MAX_COOL_MS = 3 * 60_000L
        /** At the reduced pace: the pause before each MMDiT unit while the phone is still hot. */
        const val SLOW_PAUSE_MS = 30_000L

        /** Steps shown on the progress screen, in order. */
        /** Steps of image mode, in order. */
        val IMAGE_STEPS = listOf("text" to "טוקנייזרים", "frame" to "ציור התמונה (SSD-1B)", "upscale" to "הגדלה פי 2", "save" to "שמירת PNG")
        val STEPS = listOf("text" to "מקודדי טקסט", "frame" to "פריים ראשון", "vae" to "קידוד הפריים",
            "mmdit" to "יצירת התנועה (MMDiT)", "decode" to "פענוח והגדלה", "save" to "שמירת MP4")
    }

    /** A converted pack (graphs in the manifest) runs through ONNX Runtime; Abraham's raw
     *  `<graph>_v79.bin` files (no graphs in the manifest) run through the in-process QNN runner. */
    val cache: NpuGraphs = if (manifest.graphs.isNotEmpty()) GraphCache(packDir, manifest) else QnnDirectCache(ctx, packDir)
    private val vs get() = VideoStructure.cfg

    data class Progress(val step: String, val fraction: Float, val detail: String)

    /** Whether this run goes on at a reduced pace (it did not cool down in [MAX_COOL_MS]). */
    private var slow = false

    /** NPU limits: pause only near real throttling; a long wait slows the run down instead of stopping it. */
    private fun thermalGate(run: Run, checkCancel: () -> Unit, onProgress: (Progress) -> Unit, step: String, fraction: Float) {
        slow = HeatGate.gate(run, checkCancel, ThermalGuard.NPU, MAX_COOL_MS, slowOnTimeout = true,
            slowPauseMs = SLOW_PAUSE_MS, slow = slow) { msg -> onProgress(Progress(step, fraction, msg)) }
    }

    fun generate(req: GenRequest, run: Run, out: File, checkCancel: () -> Unit, onProgress: (Progress) -> Unit): GenResult {
        AppAssets.load(packDir)
        VideoStructure.load(packDir)
        slow = false
        cache.cycle = emptyList()
        QnnRuntime.active?.let { L.i("neodragon", "QNN runtime $it ${QnnRuntime.buildId}".trim(), run.id) }
        val numStages = VideoStructure.numStages
        val startUnit = VideoStructure.startUnit
        val numUnits = VideoStructure.numUnits
        val latC = VideoStructure.latC
        val H = vs.getInt("video_height") / 8
        val W = vs.getInt("video_width") / 8
        val full = req.prompt + vs.optString("prompt_modifier", PROMPT_MODIFIER)
        val chol = vs.getJSONArray("block_noise_chol").let { a ->
            Array(4) { i -> a.getJSONArray(i).let { r -> FloatArray(4) { r.getDouble(it).toFloat() } } }
        }
        val gamma = vs.getDouble("gamma")
        val origStart = vs.getJSONArray("orig_start_sigmas").let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
        val stageT = vs.getJSONArray("stage_timestep").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
        fun ints(a: IntArray) = FloatArray(a.size) { a[it].toFloat() }

        val cp = req.resume
        val pooled: FloatArray; val context: FloatArray; val t5mask: FloatArray
        val history = ArrayList<Latent>()
        val noise: Latent
        val rng: Random
        var firstUnit = startUnit
        if (cp == null) {
            rng = Random(req.seed)
            // ---- 1. text ---------------------------------------------------------------------
            onProgress(Progress("text", 0f, "CLIP + DistilT5"))
            val clipTok = run.stage("טוקנייזרים") { ClipTokenizer(packDir) }
            val cond = req.text ?: run.stage("מקודדי טקסט") { encodeText(full, clipTok, run) }
            checkCancel()


            // ---- 3. first frame -> unit-0 latent ---------------------------------------------
            val firstBmp: Bitmap = if (req.image != null) {
                onProgress(Progress("frame", 1f, "התמונה שלך"))
                L.i("neodragon", "first frame: user image (SSD-1B skipped)", run.id)
                req.image
            } else {
                onProgress(Progress("frame", 0f, "SSD-1B"))
                run.stage("פריים ראשון (SSD-1B)") { firstFrame(full, req.seed, run, clipTok) { i, n -> onProgress(Progress("frame", i / n.toFloat(), "צעד $i מתוך $n")) } }
            }
            if (req.image == null) LivePreview.still(firstBmp, "התמונה הראשונה של הסרטון. עכשיו נוצרת התנועה")  // live preview
            // Free the first-frame graphs before the MMDiT maps three ~1.5 GB stages.
            for (n in listOf("ssd1bunet", "ssd1bvaedec", "clipl", "clipg")) cache.release(n)
            checkCancel()

            onProgress(Progress("vae", 0f, ""))
            val firstLatent = run.stage("קידוד הפריים (VAE)") {
                val img = bitmapToChw(firstBmp, vs.getInt("video_width"), vs.getInt("video_height"))
                val moments = cache.run("vaeenc", mapOf("image" to img), run).values.first()
                cache.release("vaeenc", keepIfRoom = true)
                // moments = [mean | logvar]; the reference samples from the distribution.
                val nLat = latC * H * W
                val lat = Latent(latC, 1, H, W)
                for (i in 0 until nLat) {
                    val std = kotlin.math.exp(0.5 * moments[nLat + i]).toFloat()
                    lat.d[i] = moments[i] + std * rng.nextGaussian().toFloat()
                }
                val sf = vs.getDouble("vae_scale_factor").toFloat()
                val sh = vs.getDouble("vae_shift_factor").toFloat()
                for (i in lat.d.indices) lat.d[i] = (lat.d[i] - sh) * sf
                lat
            }

            pooled = cond.pooled; context = cond.context; t5mask = cond.t5mask
            val noiseFull = Latent(latC, numUnits, H, W).also { l -> for (i in l.d.indices) l.d[i] = rng.nextGaussian().toFloat() }
            noise = downsampleNoise2x(noiseFull, numStages - 1)
            history.add(firstLatent)
            history.addAll(req.prior); firstUnit += req.prior.size  // long video: go on from the previous part's last units
        } else {
            L.i("resume", "continuing ${cp.runId} from unit ${cp.nextUnit}/${cp.numUnits}", run.id)
            onProgress(Progress("text", 1f, "ממשיך מאיפה שנעצר"))
            pooled = cp.pooled; context = cp.context; t5mask = cp.t5mask
            rng = cp.rng
            noise = cp.noise.latent()
            cp.history.forEach { history.add(it.latent()) }
            firstUnit = cp.nextUnit
            run.note("resume_from_unit", cp.nextUnit.toLong())
        }
        // Conditioning temb per stage (host, fp32: the sinusoids stay out of the graphs).
        val temb = FloatArray(numStages * 1536).also { buf ->
            for (s in 0 until numStages) hostTemb(stageT[s], pooled).copyInto(buf, s * 1536)
        }

        // ---- 4. autoregressive loop -------------------------------------------------------
        val totalCalls = (numUnits - startUnit) * numStages
        // Nothing that ran before the loop is needed again in this video: close it all (also graphs
        // a prewarm loaded but this run skipped, e.g. SSD-1B when the user gave a picture).
        for (n in GraphKeep.ONCE_PER_RUN) cache.release(n)
        // The stage graphs run in a fixed cycle (s0, s1, s2, s0, ...): tell the cache, so when not all
        // three fit it closes the one needed last, not the one needed next.
        cache.cycle = STAGE_BIN.toList()
        // Load all three once and keep them for every unit (apk-14 reloaded them 12 extra times:
        // 4-6 s each against <1 s of work). Falls back to the cycle rule if the phone can't hold them.
        onProgress(Progress("mmdit", (firstUnit - startUnit) * numStages / totalCalls.toFloat(), "טעינת שלבי MMDiT"))
        val pinned = cache.pin(STAGE_BIN.toList(), run)
        L.i("neodragon", if (pinned) "MMDiT stages pinned for all units" else "MMDiT stages not pinned: cycle-aware loading", run.id)
        var call = (firstUnit - startUnit) * numStages
        try { for (unit in firstUnit until numUnits) {
            checkCancel()
            thermalGate(run, checkCancel, onProgress, "mmdit", call / totalCalls.toFloat())
            val lat = run.stage("MMDiT יחידה $unit") {
                val pyr = pyramid(Latent.catTime(history), numStages)
                var lat = noise.slice(unit, unit + 1)
                for (stage in 0 until numStages) {
                    if (stage > 0) lat = upsamplePyramidal(lat, 1.0 - origStart[stage], gamma, chol, rng)
                    val c = VideoStructure.call(unit, stage)
                    val real = ArrayList<Latent>()
                    for (hsl in c.history) real.add(pyr[hsl[0]].slice(hsl[1], hsl[2]))
                    real.add(lat)
                    val t0 = System.nanoTime()
                    val pred = runMmdit(c, stage, real, context, temb, t5mask, run)
                    run.note("mmdit u${unit}s$stage", (System.nanoTime() - t0) / 1_000_000)
                    // One Euler step, sigma 1 -> 0.
                    for (i in lat.d.indices) lat.d[i] -= pred[i]
                    call++
                    onProgress(Progress("mmdit", call / totalCalls.toFloat(), "יחידה ${unit + 1}/$numUnits, שלב ${stage + 1}/$numStages"))
                }
                lat
            }
            history.add(lat)
            if (req.checkpoint && unit + 1 < numUnits) run.stage("שמירת נקודת המשך") {
                Checkpoint.save(ctx, Checkpoint(run.id, req.prompt, req.seed, req.quality.name, unit + 1, numUnits,
                    pooled, context, t5mask, history.map { Checkpoint.Lat.of(it) }, Checkpoint.Lat.of(noise), rng))
            }
        } } finally {
            cache.unpin("MMDiT loop ended")
            cache.cycle = emptyList()
        }
        req.tap?.units(history)
        // Freed after the last unit (their file pages stay cached, so the next video loads them faster).
        for (n in STAGE_BIN) cache.release(n)
        checkCancel()

        // ---- 5. decode (+ upscale) straight into the MP4 encoder --------------------------
        onProgress(Progress("decode", 0f, ""))
        val upscale = req.quality.upscale && cache.has("quicksrm2x")
        if (req.quality.upscale && !upscale) L.w("neodragon", "QuickSRNet not in pack: video stays 320x512", run.id)
        val h = vs.getInt("video_height"); val w = vs.getInt("video_width")
        val outW = if (upscale) w * 2 else w; val outH = if (upscale) h * 2 else h
        var poster: Bitmap? = null
        var count = 0
        val encoder = VideoEncoder(out, outW, outH, FPS)
        try {
            run.stage(if (upscale) "פענוח והגדלה" else "פענוח") {
                var at = 0
                decodeVideo(Latent.catTime(history), upscale, run, req.tap) { made ->
                    val bmp = if (req.tap == null) made else req.tap.show(at, made)
                    if (bmp != null) {
                        if (poster == null) poster = bmp.copy(Bitmap.Config.ARGB_8888, false)
                        encoder.add(bmp); bmp.recycle()
                        count++
                    }
                    if (bmp !== made) made.recycle()
                    at++
                    onProgress(Progress("decode", at / vs.getInt("num_frames").toFloat(), "פריים $at"))
                }
            }
            cache.release("vaedecsn", keepIfRoom = true); cache.release("quicksrm2x", keepIfRoom = true)
            onProgress(Progress("save", 0f, ""))
            run.stage("שמירת MP4") { encoder.finish() }
        } catch (e: Throwable) {
            encoder.abort(); throw e
        }
        L.i("neodragon", "video ${outW}x$outH, $count frames, ${out.length() shr 10} KB", run.id)
        return GenResult(out, poster!!, count, outW, outH, FPS)
    }

    /** CLIP + DistilT5: [full] (with the style words) -> what the video model reads. */
    private fun encodeText(full: String, clipTok: ClipTokenizer, run: Run): TextCond {
        fun ints(a: IntArray) = FloatArray(a.size) { a[it].toFloat() }
        val idsL = clipTok.encode(full, AppAssets.config.getInt("pad_id_clip_l"), 77)
        val idsG = clipTok.encode(full, AppAssets.config.getInt("pad_id_clip_g"), 77)
        val pooledL = cache.run("cliplp", mapOf("input_ids" to ints(idsL)), run).values.first { it.size == 768 }
        val pooledG = cache.run("clipg", mapOf("input_ids" to ints(idsG)), run).values.first { it.size == 1280 }
        cache.release("cliplp", keepIfRoom = true)
        val pooled = FloatArray(2048)
        System.arraycopy(pooledL, 0, pooled, 0, 768)
        System.arraycopy(pooledG, 0, pooled, 768, 1280)
        val (t5ids, t5mask) = T5Tokenizer(packDir).encode(full)
        L.d("neodragon", "t5 tokens ${t5mask.count { it > 0f }}", run.id)
        val promptEmbeds = cache.run("distilt5f", mapOf("attention_mask" to t5mask, "input_ids" to ints(t5ids)), run).values.first()
        cache.release("distilt5f", keepIfRoom = true)
        val context = cache.run("ctxadaptfp16", mapOf("prompt_embeds" to promptEmbeds), run).values.first()
        cache.release("ctxadaptfp16", keepIfRoom = true)
        return TextCond(pooled, context, t5mask)
    }

    /** long video: the texts of all parts in one go, so the text models load once and not before every part. */
    fun encodeTexts(prompts: List<String>, run: Run, checkCancel: () -> Unit): List<TextCond> {
        AppAssets.load(packDir)
        VideoStructure.load(packDir)
        cache.cycle = emptyList()
        val tok = run.stage("טוקנייזרים") { ClipTokenizer(packDir) }
        return run.stage("מקודדי טקסט ×${prompts.size}") {
            prompts.map { checkCancel(); encodeText(it + vs.optString("prompt_modifier", PROMPT_MODIFIER), tok, run) }
        }
    }

    /** Prompt -> first frame with SSD-1B and 4 LCM steps (FirstFrame.kt). */
    /**
     * Image mode: only Neodragon's first stage (CLIP-L/G + SSD-1B UNet, 4 LCM steps, SSD-1B VAE
     * decoder), saved as a PNG. No video graphs are loaded. With [Quality.upscale] the image goes
     * through QuickSRNet 2x when its size matches the upscaler's (the video frame size).
     */
    fun image(req: GenRequest, run: Run, out: File, checkCancel: () -> Unit, onProgress: (Progress) -> Unit): ImageResult {
        AppAssets.load(packDir)
        VideoStructure.load(packDir)
        slow = false
        cache.cycle = emptyList()
        val full = req.prompt + vs.optString("prompt_modifier", PROMPT_MODIFIER)
        onProgress(Progress("text", 0f, "CLIP"))
        val tok = run.stage("טוקנייזרים") { ClipTokenizer(packDir) }
        checkCancel()
        onProgress(Progress("frame", 0f, "SSD-1B"))
        var bmp = run.stage("תמונה (SSD-1B)") {
            firstFrame(full, req.seed, run, tok) { i, n -> onProgress(Progress("frame", i / n.toFloat(), "צעד $i מתוך $n")); checkCancel() }
        }
        for (n in listOf("ssd1bunet", "ssd1bvaedec", "clipl", "clipg")) cache.release(n, keepIfRoom = true)
        checkCancel()
        val vw = vs.getInt("video_width"); val vh = vs.getInt("video_height")
        if (req.quality.upscale) {
            if (bmp.width == vw && bmp.height == vh) {
                onProgress(Progress("upscale", 0f, "QuickSRNet"))
                bmp = run.stage("הגדלה פי 2") {
                    val px = IntArray(vw * vh); bmp.getPixels(px, 0, vw, 0, 0, vw, vh)
                    val plane = vw * vh
                    val v = FloatArray(3 * plane)
                    for (i in 0 until plane) {
                        val c = px[i]
                        v[i] = ((c shr 16) and 0xFF) / 127.5f - 1f
                        v[plane + i] = ((c shr 8) and 0xFF) / 127.5f - 1f
                        v[2 * plane + i] = (c and 0xFF) / 127.5f - 1f
                    }
                    upscaleFrame(v, 0, vh, vw, run).also { cache.release("quicksrm2x", keepIfRoom = true) }
                }
            } else L.i("neodragon", "image ${bmp.width}x${bmp.height} does not match the upscaler (${vw}x$vh): kept as is", run.id)
        }
        onProgress(Progress("save", 0f, ""))
        run.stage("שמירת PNG") {
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".part")
            tmp.outputStream().use { if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) error("שמירת התמונה נכשלה") }
            if (!tmp.renameTo(out)) error("שמירת התמונה נכשלה")
        }
        L.i("neodragon", "image ${bmp.width}x${bmp.height}, ${out.length() shr 10} KB", run.id)
        return ImageResult(out, bmp, bmp.width, bmp.height)
    }

    private fun firstFrame(full: String, seed: Long, run: Run, tok: ClipTokenizer, onStep: (Int, Int) -> Unit): Bitmap {
        val cfg = AppAssets.config
        val height = cfg.getInt("height"); val width = cfg.getInt("width")
        val latH = height / 8; val latW = width / 8
        val tokens = cfg.getInt("tokens")
        val timesteps = cfg.getJSONArray("timesteps").let { a -> IntArray(a.length()) { a.getInt(it) } }
        fun ints(a: IntArray) = FloatArray(a.size) { a[it].toFloat() }
        val idsL = tok.encode(full, cfg.getInt("pad_id_clip_l"), tokens)
        val idsG = tok.encode(full, cfg.getInt("pad_id_clip_g"), tokens)
        val outL = cache.run("clipl", mapOf("input_ids" to ints(idsL)), run)
        val outG = cache.run("clipg", mapOf("input_ids" to ints(idsG)), run)
        val hl = outL.values.first()
        // Select by size, not name: 98560 vs 1280 is unambiguous.
        val hg = outG.values.first { it.size == tokens * 1280 }
        val pooled = outG.values.first { it.size == 1280 }
        val ehs = FloatArray(tokens * 2048)
        for (t in 0 until tokens) {
            System.arraycopy(hl, t * 768, ehs, t * 2048, 768)
            System.arraycopy(hg, t * 1280, ehs, t * 2048 + 768, 1280)
        }
        cache.release("clipl", keepIfRoom = true)

        val addDim = cfg.getInt("add_time_proj_dim")
        val timeDim = cfg.getInt("time_proj_dim")
        val flip = cfg.getBoolean("flip_sin_to_cos")
        val shift = cfg.getDouble("freq_shift").toFloat()
        val timeIds = floatArrayOf(height.toFloat(), width.toFloat(), 0f, 0f, height.toFloat(), width.toFloat())
        val timeIdsEmb = FloatArray(timeIds.size * addDim)
        timeIds.forEachIndexed { i, v -> timestepEmbedding(v, addDim, flip, shift).copyInto(timeIdsEmb, i * addDim) }
        val addIn = FloatArray(1280 + timeIdsEmb.size)
        System.arraycopy(pooled, 0, addIn, 0, 1280)
        System.arraycopy(timeIdsEmb, 0, addIn, 1280, timeIdsEmb.size)
        val aug = linear(silu(linear(addIn, AppAssets["add_embedding.linear_1.weight"], AppAssets["add_embedding.linear_1.bias"])),
            AppAssets["add_embedding.linear_2.weight"], AppAssets["add_embedding.linear_2.bias"])
        val tEmb = timesteps.associateWith { timestepEmbedding(it.toFloat(), timeDim, flip, shift) }

        val sched = LcmScheduler(timesteps)
        val rng = Random(seed)
        val n = 4 * latH * latW
        var lat = FloatArray(n) { (rng.nextGaussian() * sched.initNoiseSigma).toFloat() }
        var denoised = lat
        timesteps.forEachIndexed { i, t ->
            val noise = cache.run("ssd1bunet", mapOf("sample" to lat, "t_emb" to tEmb.getValue(t), "aug_emb" to aug,
                "encoder_hidden_states" to ehs), run).values.first()
            val (prev, den) = sched.step(noise, t, lat, i, rng)
            lat = prev; denoised = den
            onStep(i + 1, timesteps.size)
        }
        val sf = cfg.getDouble("vae_scaling_factor").toFloat()
        val img = cache.run("ssd1bvaedec", mapOf("latent" to FloatArray(n) { denoised[it] / sf }), run).values.first()
        val hw = height * width
        val px = IntArray(hw) { i -> (0xFF shl 24) or (ch(img[i]) shl 16) or (ch(img[hw + i]) shl 8) or ch(img[2 * hw + i]) }
        return Bitmap.createBitmap(px, width, height, Bitmap.Config.ARGB_8888)
    }

    /** `silu(time_text_embed(t, pooled))`, kept out of the graph. */
    private fun hostTemb(timestepRatio: Float, pooled: FloatArray): FloatArray {
        val proj = timestepEmbedding(timestepRatio, 256, true, 0f)
        val tEmb = linear(silu(linear(proj, AppAssets["timestep_embedder.linear_1.weight"], AppAssets["timestep_embedder.linear_1.bias"])),
            AppAssets["timestep_embedder.linear_2.weight"], AppAssets["timestep_embedder.linear_2.bias"])
        val pEmb = linear(silu(linear(pooled, AppAssets["text_embedder.linear_1.weight"], AppAssets["text_embedder.linear_1.bias"])),
            AppAssets["text_embedder.linear_2.weight"], AppAssets["text_embedder.linear_2.bias"])
        return silu(FloatArray(tEmb.size) { tEmb[it] + pEmb[it] })
    }

    /** Pad the real latents onto the envelope slots and run the stage graph. */
    private fun runMmdit(c: VideoStructure.Call, stage: Int, real: List<Latent>, context: FloatArray, temb: FloatArray,
                         textMask: FloatArray, run: Run): FloatArray {
        val feed = HashMap<String, FloatArray>()
        for ((slot, shape) in c.envShapes.withIndex()) {
            val (ri, nPad) = c.padPlan[slot].let { it[0] to it[1] }
            val padded = Latent(VideoStructure.latC, shape[0], shape[1], shape[2])
            if (ri >= 0) {
                val x = real[ri]
                // Front padding: real frames sit at the END (split_output takes the trailing tokens).
                for (ci in 0 until x.c) System.arraycopy(x.d, ci * x.frame, padded.d, ci * padded.frame + nPad * padded.plane, x.t * x.plane)
            }
            feed["latent_$slot"] = padded.d
        }
        feed["encoder_hidden_states"] = context
        feed["temb_act"] = FloatArray(1536) { temb[stage * 1536 + it] }
        feed["attn_mask"] = VideoStructure.attnMask(c, textMask)
        feed["rope_cos"] = c.ropeCos.data
        feed["rope_sin"] = c.ropeSin.data
        return cache.run(STAGE_BIN[stage], feed, run).values.first()
    }

    /** Streaming decode: one latent frame in, 8 video frames out, MemBlock states carried along. */
    private fun decodeVideo(latents: Latent, upscale: Boolean, run: Run, tap: FrameTap? = null, emit: (Bitmap) -> Unit) {
        val h = vs.getInt("video_height"); val w = vs.getInt("video_width")
        val sf = vs.getDouble("vae_scale_factor").toFloat(); val sh = vs.getDouble("vae_shift_factor").toFloat()
        val vsf = vs.getDouble("vae_video_scale_factor").toFloat(); val vsh = vs.getDouble("vae_video_shift_factor").toFloat()
        // The first latent frame and the rest use different scale/shift factors.
        val un = Latent(latents.c, latents.t, latents.h, latents.w, latents.d.copyOf())
        for (ci in 0 until un.c) for (ti in 0 until un.t) {
            val base = (ci * un.t + ti) * un.plane
            val (s, o) = if (ti == 0) sf to sh else vsf to vsh
            for (i in 0 until un.plane) un.d[base + i] = un.d[base + i] / s + o
        }
        val spec = cache.spec("vaedecsn", run)
        var states = spec.inputs.filter { it.name.startsWith("state_") }.associate { it.name to FloatArray(it.count) }
        // 7 latent frames x 8 = 56 emitted; the first 7 are causal warm-up padding -> 49 frames.
        val trim = 7
        val want = vs.getInt("num_frames")
        var emitted = 0; var sent = 0
        for (ti in 0 until un.t) {
            val r = cache.run("vaedecsn", states + ("latent" to un.slice(ti, ti + 1).d), run)
            val video = r.getValue("video")
            states = states.keys.associateWith { k -> r.getValue("n$k") }
            // [1, 8*3, H, W]: frame-major, frame f owns channels [3f, 3f+3).
            val nF = video.size / (3 * h * w)
            for (f in 0 until nF) {
                if (emitted++ < trim) continue
                if (sent >= want) break
                if (tap?.wants(sent) == true) framesToBitmap(video, f, h, w).let { tap.raw(sent, it); it.recycle() }
                emit(if (upscale) upscaleFrame(video, f, h, w, run) else framesToBitmap(video, f, h, w))
                sent++
            }
            if (sent >= want) break
        }
    }

    /** QuickSRNet 2x: decoder emits [-1,1], QuickSRNet takes and returns [0,1]. */
    private fun upscaleFrame(v: FloatArray, f: Int, h: Int, w: Int, run: Run): Bitmap {
        val plane = h * w; val base = f * 3 * plane
        val inp = FloatArray(3 * plane)
        for (c in 0 until 3) for (i in 0 until plane) inp[c * plane + i] = ((v[base + c * plane + i] + 1f) * 0.5f).coerceIn(0f, 1f)
        val up = cache.run("quicksrm2x", mapOf("frame" to inp), run).values.first()
        val p2 = 4 * plane
        val px = IntArray(p2) { i -> (0xFF shl 24) or (ch01(up[i]) shl 16) or (ch01(up[p2 + i]) shl 8) or ch01(up[2 * p2 + i]) }
        return Bitmap.createBitmap(px, w * 2, h * 2, Bitmap.Config.ARGB_8888)
    }

    private fun framesToBitmap(v: FloatArray, f: Int, h: Int, w: Int): Bitmap {
        val plane = h * w; val base = f * 3 * plane
        val px = IntArray(plane) { i -> (0xFF shl 24) or (ch(v[base + i]) shl 16) or (ch(v[base + plane + i]) shl 8) or ch(v[base + 2 * plane + i]) }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun ch01(v: Float) = (v * 255f).toInt().coerceIn(0, 255)
    private fun ch(v: Float) = ((v + 1f) * 127.5f).toInt().coerceIn(0, 255)

    /** Centre-crop to the target aspect, then scale: a photo is never stretched. */
    private fun bitmapToChw(b0: Bitmap, w: Int, h: Int): FloatArray {
        val want = w.toFloat() / h; val have = b0.width.toFloat() / b0.height
        val b = when {
            kotlin.math.abs(want - have) < 1e-3 -> b0
            have > want -> { val cw = (b0.height * want).toInt().coerceAtMost(b0.width); Bitmap.createBitmap(b0, (b0.width - cw) / 2, 0, cw, b0.height) }
            else -> { val chh = (b0.width / want).toInt().coerceAtMost(b0.height); Bitmap.createBitmap(b0, 0, (b0.height - chh) / 2, b0.width, chh) }
        }
        val s = Bitmap.createScaledBitmap(b, w, h, true)
        val px = IntArray(w * h).also { s.getPixels(it, 0, w, 0, 0, w, h) }
        val plane = w * h
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = px[i]
            out[i] = ((p shr 16 and 0xFF) / 127.5f) - 1f
            out[plane + i] = ((p shr 8 and 0xFF) / 127.5f) - 1f
            out[2 * plane + i] = ((p and 0xFF) / 127.5f) - 1f
        }
        return out
    }

    override fun close() = cache.close()
}
