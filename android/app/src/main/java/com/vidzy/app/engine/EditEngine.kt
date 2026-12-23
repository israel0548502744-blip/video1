package com.vidzy.app.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.vidzy.app.log.Device
import com.vidzy.app.log.L
import com.vidzy.app.log.Mem
import com.vidzy.app.log.Run
import java.io.File
import java.nio.LongBuffer

/**
 * InstructPix2Pix: changes a picture by a written instruction ("make it snowy"). Latent
 * Divergence's build for the Snapdragon 8 Elite: UNet and VAE halves as EPContext .onnx wrappers
 * next to QNN context binaries, through ONNX Runtime's QNN EP like FastWan; CLIP's text encoder
 * runs on the CPU. Fixed 512×512, so the picture is fitted into the square (nothing is cut) and the
 * bars are cut off the result.
 */
class EditEngine(private val packDir: File) : AutoCloseable {
    companion object {
        const val MAX_COOL_MS = 5 * 60_000L
        val STEPS = listOf("text" to "קידוד ההוראה", "image" to "קידוד התמונה", "edit" to "עריכה (NPU)", "decode" to "פענוח התמונה", "save" to "שמירת PNG")
        const val NO_NPU = "עריכת תמונה רצה רק על ה-NPU של Snapdragon 8 Elite (כמו ב-Galaxy S25)"
        private const val CLIP_BOS = 49406
        private const val CLIP_EOS = 49407

        /** Where a [w]×[h] picture sits inside a square of [size] without cutting it: x, y, width, height. */
        fun fit(w: Int, h: Int, size: Int = EditMath.SIZE): IntArray {
            val k = size.toDouble() / maxOf(w, h)
            val fw = Math.round(w * k).toInt().coerceIn(1, size); val fh = Math.round(h * k).toInt().coerceIn(1, size)
            return intArrayOf((size - fw) / 2, (size - fh) / 2, fw, fh)
        }
    }

    data class Progress(val step: String, val fraction: Float, val detail: String)

    private val open = LinkedHashMap<String, OrtSession>()

    private fun npu(part: String, run: Run): OrtSession = open[part] ?: run.stage("טעינת $part ל-NPU") {
        val f = File(packDir, "$part/model.onnx")
        if (!f.exists()) throw IllegalStateException("חסר קובץ $part/model.onnx. אפשר להוריד שוב את המודל במסך המודלים")
        val binMb = File(packDir, "$part/model.bin").length() shr 20
        while (open.isNotEmpty() && Mem.availMb() - binMb < GraphCache.MIN_FREE_MB) { val (k, v) = open.entries.first(); v.close(); open.remove(k) }
        val s = try { Npu.env.createSession(f.absolutePath, Npu.options()) } catch (e: OrtException) {
            L.e("edit", "QNN session for $part failed: ${e.message}", e, run.id)
            throw IllegalStateException("טעינת $part ל-NPU נכשלה (${e.message?.take(160)})")
        }
        L.i("edit", "loaded $part (${binMb} MB)", run.id, mapOf("avail_mb" to Mem.availMb(),
            "inputs" to s.inputInfo.values.joinToString { "${it.name}:${it.info}" }, "outputs" to s.outputInfo.values.joinToString { "${it.name}:${it.info}" }))
        s.also { open[part] = it }
    }

    private fun shape(s: OrtSession, name: String) = (s.inputInfo.getValue(name).info as TensorInfo)

    /** Runs a one-output graph with float inputs given by size: each graph's inputs all differ in size. */
    private fun exec(part: String, s: OrtSession, vararg values: FloatArray): FloatArray {
        val tensors = LinkedHashMap<String, OnnxTensor>()
        try {
            for ((name, node) in s.inputInfo) {
                val ti = node.info as TensorInfo
                val dtype = FastWanEngine.dtypeOf(ti.onnxType) ?: throw IllegalStateException("$part: סוג נתונים לא נתמך ב-$name (${ti.onnxType})")
                val io = IoSpec(name, dtype, ti.shape, null, null)
                val v = values.singleOrNull { it.size == io.count } ?: throw IllegalStateException("$part: קלט לא מוכר '$name' (${ti.shape.joinToString("×")})")
                tensors[name] = OnnxTensor.createTensor(Npu.env, Codec.encode(io, v), io.shape, Codec.javaType(dtype))
            }
            s.run(tensors).use { res ->
                val t = res.get(0) as OnnxTensor
                val ti = t.info as TensorInfo
                return Codec.decode(IoSpec("out", FastWanEngine.dtypeOf(ti.onnxType)!!, ti.shape, null, null), t.byteBuffer)
            }
        } finally { tensors.values.forEach { it.close() } }
    }

    // ---- words ---------------------------------------------------------------------------------

    /** CLIP ViT-L/14 hidden states [77, 768] of each text. */
    private fun encodeText(texts: List<String>, run: Run): List<FloatArray> = run.stage("מקודד טקסט CLIP") {
        val tok = ClipTokenizer(packDir, "tokenizer/vocab.json", "tokenizer/merges.txt", CLIP_BOS, CLIP_EOS)
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
        Npu.env.createSession(File(packDir, "text_encoder/model.onnx").absolutePath, opts).use { s ->
            val name = s.inputInfo.keys.single()
            texts.map { text ->
                val ids = tok.encode(text, CLIP_EOS)
                val is32 = shape(s, name).onnxType == TensorInfo.OnnxTensorType.ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32
                val t = if (is32) OnnxTensor.createTensor(Npu.env, java.nio.IntBuffer.wrap(ids), longArrayOf(1, 77))
                    else OnnxTensor.createTensor(Npu.env, LongBuffer.wrap(LongArray(77) { ids[it].toLong() }), longArrayOf(1, 77))
                t.use { s.run(mapOf(name to it)).use { res ->
                    val out = (0 until res.size()).map { i -> res.get(i) as OnnxTensor }.firstOrNull { o -> (o.info as TensorInfo).shape.contentEquals(longArrayOf(1, 77, 768)) }
                        ?: throw IllegalStateException("מקודד הטקסט: אין פלט של 77×768")
                    val ti = out.info as TensorInfo
                    Codec.decode(IoSpec("h", FastWanEngine.dtypeOf(ti.onnxType)!!, ti.shape, null, null), out.byteBuffer)
                } }
            }
        }
    }

    // ---- the whole run -------------------------------------------------------------------------

    /**
     * [keepPicture]: image guidance, higher keeps more of the original (1.0 to 2.0 is useful).
     */
    fun edit(image: Bitmap, instruction: String, seed: Long, run: Run, out: File, checkCancel: () -> Unit,
             keepPicture: Float = EditMath.IMAGE_GUIDANCE, onProgress: (Progress) -> Unit): ImageResult {
        if (Device.chip() != "sm8750") throw IllegalStateException(NO_NPU)
        val size = EditMath.SIZE

        onProgress(Progress("text", 0f, "CLIP"))
        val (cond, uncond) = encodeText(listOf(instruction, ""), run)
        checkCancel()

        onProgress(Progress("image", 0f, "${size}×$size"))
        val (fx, fy, fw, fh) = fit(image.width, image.height).toList()
        val square = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(square).apply {
            // Stretched copy behind the picture instead of black bars, which the model would try to edit.
            val p = Paint(Paint.FILTER_BITMAP_FLAG)
            drawBitmap(image, null, Rect(0, 0, size, size), p)
            drawBitmap(image, null, Rect(fx, fy, fx + fw, fy + fh), p)
        }
        val imgLat = npu("vae_encoder_npu", run).let { s -> run.stage("קידוד התמונה") { exec("vae_encoder_npu", s, Pixels.toPlanar(square)) } }
        require(imgLat.size == EditMath.LATENT) { "vae_encoder: ${imgLat.size}" }
        checkCancel()

        val unet = npu("unet", run)
        val steps = EditMath.STEPS
        val x = EditMath.sample(imgLat, seed, keepPicture, steps, step = { i, body ->
            checkCancel()
            HeatGate.check(run, checkCancel, MAX_COOL_MS, resumable = false) { onProgress(Progress("edit", i / steps.toFloat(), it)) }
            onProgress(Progress("edit", i / steps.toFloat(), "צעד ${i + 1} מתוך $steps"))
            run.stage("עריכה צעד ${i + 1}/$steps", null, body)
        }) { inp, t, words -> exec("unet", unet, inp, floatArrayOf(t), if (words) cond else uncond) }
        checkCancel()

        onProgress(Progress("decode", 0f, ""))
        val dec = npu("vae_decoder_npu", run)
        val v = run.stage("פענוח התמונה") { exec("vae_decoder_npu", dec, FloatArray(x.size) { x[it] / EditMath.VAE_SCALE }) }
        val px = Pixels.frame(v, longArrayOf(1, 3, size.toLong(), size.toLong()), 0, 1, size, size)
        val whole = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
        val result = if (fw == size && fh == size) whole else Bitmap.createBitmap(whole, fx, fy, fw, fh)

        onProgress(Progress("save", 0f, ""))
        run.stage("שמירת PNG") {
            out.parentFile?.mkdirs()
            out.outputStream().use { if (!result.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IllegalStateException("שמירת התמונה נכשלה") }
        }
        return ImageResult(out, result, result.width, result.height)
    }

    override fun close() { open.values.forEach { runCatching { it.close() } }; open.clear() }
}
