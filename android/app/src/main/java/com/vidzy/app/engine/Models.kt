package com.vidzy.app.engine

import org.json.JSONArray
import org.json.JSONObject

/** Where a model runs on the phone. */
enum class Backend(val he: String) { NPU("NPU"), CPU("מעבד ראשי (CPU)") }

/** How far a model is from running in the app, said plainly on the models screen. */
enum class Availability(val he: String) {
    DOWNLOAD("אפשר להוריד"),
    WAITING_ACCESS("ממתין לגישה"),
    NEEDS_CONVERSION("דורש המרה, עוד לא זמין"),
}

data class RemoteFile(val name: String, val url: String, val size: Long, val sha256: String)

/**
 * A generation preset for a Wan model on the CPU. The times in [detail] are what was measured on a
 * 4-core x86 server (docs/HANDOFF.md); the phone is not measured yet.
 * [threads]: CPU worker threads, 0 = automatic ([WanEngine.threadsFor]).
 * [extras]: generation options for stable-diffusion.cpp ("key=t:value;..."), e.g. a step cache.
 * [method]: the sampler. Distilled few-step models need "lcm" with their own sigmas ([FewStep]).
 */
data class WanPreset(val id: String, val he: String, val detail: String, val width: Int, val height: Int,
                     val frames: Int, val steps: Int, val cfg: Float, val flowShift: Float, val fullVae: Boolean,
                     val threads: Int = 0, val extras: String = "", val method: String = "euler")

data class ModelSpec(
    val id: String,
    val title: String,
    /** Name on the model picker. */
    val short: String = title,
    val subtitle: String,
    val backend: Backend,
    val availability: Availability,
    /** What it needs before it can run, in Hebrew; shown on the models screen. */
    val status: String,
    val license: String,
    val files: List<RemoteFile> = emptyList(),
    val presets: List<WanPreset> = emptyList(),
    val fps: Int = 16,
) {
    val totalBytes get() = files.sumOf { it.size }

    /** The manifest written next to the files once the download is complete. */
    fun manifestJson(): String = JSONObject().apply {
        put("id", id); put("title", title); put("version", "1"); put("license", license)
        put("files", JSONArray().apply {
            files.forEach { put(JSONObject().put("name", it.name).put("size", it.size).put("sha256", it.sha256).put("url", it.url)) }
        })
    }.toString()
}

/**
 * The four researched models. Wan runs through stable-diffusion.cpp on the CPU; files come
 * straight from Hugging Face (and the tiny decoder from GitHub), each checked by size and SHA-256.
 * Sizes and hashes were read from the Hugging Face API on 2026-12-16 and checked by a full download.
 */
object Models {
    private const val HF = "https://huggingface.co"

    /** umT5-XXL encoder, 4-bit (Apache-2.0, google/umt5-xxl quantized by city96). Shared by both Wan models. */
    val UMT5 = RemoteFile("umt5-xxl-encoder-Q4_K_M.gguf",
        "$HF/city96/umt5-xxl-encoder-gguf/resolve/main/umt5-xxl-encoder-Q4_K_M.gguf",
        3_655_145_312, "17cf97a5bbbc60a646d6105b832b6f657ce904a8a1ad970e4b59df0c67584a40")

    val NEODRAGON = ModelSpec(
        id = Packs.NEODRAGON, title = "Neodragon",
        subtitle = "Qualcomm AI Research · טקסט לווידאו · 49 פריימים",
        backend = Backend.NPU, availability = Availability.WAITING_ACCESS,
        status = "הקבצים המקומפלים ל-NPU נמצאים במאגר פרטי ב-Hugging Face; ממתינים לאישור גישה. כשתהיה כתובת חבילה, מורידים אותה כאן.",
        license = "BSD-3-Clause-Clear (קוד); רישיון המשקלות טרם נבדק",
    )

    val WAN21 = ModelSpec(
        id = "wan21_1_3b", title = "Wan 2.1 T2V 1.3B", short = "Wan 2.1",
        subtitle = "Alibaba Wan · טקסט לווידאו · רץ על המעבד הראשי",
        backend = Backend.CPU, availability = Availability.DOWNLOAD,
        status = "רץ דרך stable-diffusion.cpp על המעבד. נבדק על שרת; על הטלפון עוד לא נמדד.",
        license = "Apache-2.0 (מודל, מקודד טקסט, VAE); MIT (המפענח הקטן, stable-diffusion.cpp)",
        files = listOf(
            RemoteFile("Wan2.1-T2V-1.3B-Q8_0.gguf", "$HF/samuelchristlie/Wan2.1-T2V-1.3B-GGUF/resolve/main/Wan2.1-T2V-1.3B-Q8_0.gguf",
                1_535_768_800, "30a44f695b4275a915810120360d6fd26152ec303c2226b5152ec33a93c380e4"),
            UMT5,
            RemoteFile("wan_2.1_vae.safetensors", "$HF/Comfy-Org/Wan_2.1_ComfyUI_repackaged/resolve/main/split_files/vae/wan_2.1_vae.safetensors",
                253_815_318, "2fc39d31359a4b0a64f55876d8ff7fa8d780956ae2cb13463b0223e15148976b"),
            RemoteFile("taew2_1.safetensors", "https://github.com/madebyollin/taehv/raw/main/safetensors/taew2_1.safetensors",
                22_642_902, "04766eac0221b5390b985ae3fdcca652cbb4b1e8b82b28ea7ff89dfad1b1a93f"),
        ),
        presets = listOf(
            // Spectrum step cache: predicts some late steps instead of running the model (about 3 of
            // 10 here, about 29% less sampling time in a CPU test). Draft only until a real run on the
            // phone shows the video quality holds.
            WanPreset("draft", "טיוטה", "256×256, 17 פריימים (שנייה), 10 צעדים, מפענח מהיר", 256, 256, 17, 10, 6f, 3f, false,
                extras = "cache.mode=s:spectrum"),
            WanPreset("normal", "רגיל", "416×240, 17 פריימים (שנייה), 20 צעדים, מפענח מלא", 416, 240, 17, 20, 6f, 3f, true),
        ),
    )

    val WAN22_5B = ModelSpec(
        id = "wan22_ti2v_5b", title = "Wan 2.2 TI2V 5B", short = "Wan 2.2",
        subtitle = "Alibaba Wan · טקסט לווידאו · רץ על המעבד הראשי",
        backend = Backend.CPU, availability = Availability.DOWNLOAD,
        status = "רץ דרך stable-diffusion.cpp על המעבד. נבדק על שרת ב-480×832 (יצא שועל ברור); בגודל קטן יותר יצא רעש, לכן יש רק את הגודל שנבדק. על הטלפון עוד לא נמדד.",
        license = "Apache-2.0 (מודל, מקודד טקסט); MIT (המפענח הקטן, stable-diffusion.cpp)",
        files = listOf(
            RemoteFile("Wan2.2-TI2V-5B-Q4_K_M.gguf", "$HF/QuantStack/Wan2.2-TI2V-5B-GGUF/resolve/main/Wan2.2-TI2V-5B-Q4_K_M.gguf",
                3_433_116_000, "95b19697b7f98e65b0a543640e9ca7b4dfec32e2a6e3731e8e10708be52655e2"),
            UMT5,
            RemoteFile("taew2_2.safetensors", "https://github.com/madebyollin/taehv/raw/main/safetensors/taew2_2.safetensors",
                22_848_048, "b84609b2a133d48434bd9636bfcb44bf05168dc436e2d3cecf26256faa1f5325"),
        ),
        presets = listOf(
            WanPreset("normal", "רגיל", "480×832 לאורך, 17 פריימים, 20 צעדים, מפענח מהיר", 480, 832, 17, 20, 6f, 3f, false),
        ),
        fps = 24,
    )

    /**
     * Wan 2.1 T2V 1.3B distilled with rCM: 4 steps (or 2) and no CFG, so one model pass per step
     * instead of two. The app's draft today runs ~14 passes (10 steps x 2, ~3 skipped by the step
     * cache) and "normal" 40, so the expected sampling speed-up at the same size is ~3.5x and ~10x.
     *
     * Source: worstcoder/rcm-Wan, rCM_Wan2.1_T2V_1.3B_480p.pt (2.84 GB, bf16 PyTorch file; the
     * repo is tagged Apache-2.0 and is the reproduction the NVlabs/rcm code (Apache-2.0) runs).
     * stable-diffusion.cpp cannot read it as is: tools/rcm/convert_rcm.py turns it into Wan's own
     * safetensors layout, then `sd-cli -M convert --type q8_0` makes the GGUF (docs/DISTILLED_WAN.md).
     * The text encoder, VAE and tiny decoder are the ones Wan 2.1 already uses.
     *
     * Not downloadable until the converted file is hosted, its size and SHA-256 are filled in
     * here, and a real run passed (CLAUDE.md). Then set availability to DOWNLOAD and add it to
     * [creatable].
     */
    val WAN21_RCM = ModelSpec(
        id = "wan21_1_3b_rcm", title = "Wan 2.1 1.3B מהיר (rCM)", short = "Wan 2.1 מהיר",
        subtitle = "Wan 2.1 מזוקק · 4 צעדים בלי CFG · רץ על המעבד הראשי",
        backend = Backend.CPU, availability = Availability.NEEDS_CONVERSION,
        status = "גרסה מזוקקת של Wan 2.1: 4 צעדים במקום 20, ומעבר אחד בכל צעד במקום שניים. צפוי להיות מהיר פי 3 עד 10. צריך להמיר את המשקלות ל-GGUF ולבדוק ריצה אמיתית לפני שאפשר להוריד.",
        license = "Apache-2.0 (משקלות rCM, Wan 2.1, מקודד טקסט, VAE); MIT (המפענח הקטן, stable-diffusion.cpp)",
        files = emptyList(),
        presets = listOf(
            WanPreset("fast_draft", "טיוטה מהירה", "256×256, 17 פריימים (שנייה), 2 צעדים, מפענח מהיר", 256, 256, 17, 2, 1f, 3f, false,
                extras = FewStep.sigmasOption(FewStep.rcmSigmas(2)), method = "lcm"),
            WanPreset("fast", "מהיר", "416×240, 17 פריימים (שנייה), 4 צעדים, מפענח מלא", 416, 240, 17, 4, 1f, 3f, true,
                extras = FewStep.sigmasOption(FewStep.rcmSigmas(4)), method = "lcm"),
        ),
    )

    /**
     * Where the rCM weights come from, for the build session that converts and hosts them.
     * Size read from the Hugging Face file list on 2026-12-18; no SHA-256 published there.
     */
    const val RCM_SOURCE_URL = "$HF/worstcoder/rcm-Wan/resolve/main/rCM_Wan2.1_T2V_1.3B_480p.pt"
    /** The name the converted file must have (WanEngine picks the file whose name starts with "Wan"). */
    const val RCM_GGUF_NAME = "Wan2.1-T2V-1.3B-rCM-Q8_0.gguf"

    val MOBILEWAN = ModelSpec(
        id = "mobilewan", title = "MobileWan",
        subtitle = "Qualcomm AI Research · Wan 2.2 5B מוקטן לטלפון",
        backend = Backend.NPU, availability = Availability.NEEDS_CONVERSION,
        status = "פורסם רק קוד למחשב (PyTorch) ומשקלות. גרסת טלפון לא שוחררה: צריך לייצא ל-ONNX ולקמפל ל-NPU בעצמנו (מנגנון קשב מיוחד, 480×832, 81 פריימים).",
        license = "BSD-3-Clause-Clear (קוד); כרטיס המודל: מחקר בלבד",
    )

    val all = listOf(WAN21, WAN22_5B, WAN21_RCM, NEODRAGON, MOBILEWAN)
    /** Models the create screen offers. */
    val creatable = listOf(WAN21, WAN22_5B, NEODRAGON)
    fun byId(id: String) = all.firstOrNull { it.id == id }
}
