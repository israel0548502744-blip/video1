package com.vidzy.app.engine

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Saved Wan latents (hidden diagnostic option, Prefs.saveLatent): the model's final latent before
 * the decoder, as files/latents/<run id>.npy with <run id>.json beside it (model, preset, seed,
 * decoder). They go into the report zip, and convert/decode_latent.py decodes them on a server
 * with the same decoder, which splits a broken video into "bad latent" and "bad decoding".
 */
object Latents {
    /** Wan 2.1 at 256×256, 17 frames: 16 × 5 × 32 × 32 floats = 320 KB each. */
    const val KEEP = 4

    fun dir(ctx: Context) = File(ctx.filesDir, "latents")
    fun fileFor(ctx: Context, runId: String) = File(dir(ctx), "$runId.npy")
    fun files(ctx: Context): List<File> = dir(ctx).listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()

    fun meta(spec: ModelSpec, preset: WanPreset, seed: Long, mode: WanSelfTest.Mode, threads: Int, runId: String): String =
        JSONObject().apply {
            put("run", runId); put("model", spec.id); put("preset", preset.id)
            put("width", preset.width); put("height", preset.height); put("frames", preset.frames); put("steps", preset.steps)
            put("cfg", preset.cfg.toDouble()); put("flow_shift", preset.flowShift.toDouble()); put("method", preset.method)
            put("seed", seed); put("decoder", if (preset.fullVae) "vae" else "tae"); put("fps", spec.fps)
            put("engine_mode", mode.id); put("threads", threads); put("extras", WanSelfTest.generationExtras(preset.extras, mode))
        }.toString()

    /** Run ids whose files go, newest [keep] kept (run ids sort by time). */
    fun toDelete(runIds: Collection<String>, keep: Int = KEEP): Set<String> =
        runIds.distinct().sortedDescending().drop(keep).toSet()

    /** Removes all but the newest [KEEP] latents (and their .json). */
    fun prune(ctx: Context) {
        val all = files(ctx)
        val gone = toDelete(all.filter { it.name.endsWith(".npy") }.map { it.name.removeSuffix(".npy") })
        all.filter { it.name.substringBeforeLast('.') in gone }.forEach { it.delete() }
    }
}
