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
 */
data class WanPreset(val id: String, val he: String, val detail: String, val width: Int, val height: Int,
                     val frames: Int, val steps: Int, val cfg: Float, val flowShift: Float, val fullVae: Boolean,
                     val threads: Int = 0, val extras: String = "")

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

    /** Abraham Paul Jose's public build of Neodragon for the Snapdragon 8 Elite (BSD-3-Clause-Clear). */
    const val NEODRAGON_REPO = "$HF/AbrahamPJ/neodragon-npu-s25u/resolve/main"

    private fun nd(graph: String, size: Long, sha: String) =
        RemoteFile(QnnDirectCache.binName(graph), "$NEODRAGON_REPO/${QnnDirectCache.binName(graph)}", size, sha)
    /** Small host-side files. The text files are not in Git LFS, so Hugging Face gives no SHA-256
     *  for them: only their size is checked ("" = no hash). */
    private fun ndAsset(name: String, size: Long, sha: String = "") = RemoteFile(name, "$NEODRAGON_REPO/assets/$name", size, sha)

    /**
     * Neodragon: QNN context binaries compiled with QAIRT 2.49 for SM8750 (Hexagon V79), run by the
     * in-process QNN runner ([QnnDirectCache]). Sizes and hashes were read from the Hugging Face API
     * on 2026-12-18 (the build session downloaded the files and matched sizes and LFS hashes).
     * Weights first, in pipeline order; the 13 graphs the app runs, not the repo's unused variants.
     */
    val NEODRAGON = ModelSpec(
        id = Packs.NEODRAGON, title = "Neodragon",
        subtitle = "Qualcomm AI Research · טקסט לווידאו על ה-NPU · 49 פריימים",
        backend = Backend.NPU, availability = Availability.DOWNLOAD,
        status = "רץ על ה-NPU של Snapdragon 8 Elite בלבד. הקבצים מהבנייה הציבורית של Abraham Paul Jose ב-Hugging Face. בטלפון עוד לא נבדק אצלנו.",
        license = "BSD-3-Clause-Clear (משקלות Qualcomm, קבצי ה-NPU והקוד של neodragon-demo); רישיון QAIRT של Qualcomm לספריות ה-NPU",
        files = listOf(
            nd("cliplp", 249_451_112, "135afbb0de6d9d02f6808c135f6ad29654a561b1228e478f53fd74035451a91f"),
            nd("clipg", 1_402_277_416, "14b3eedffae9d043d8abb6109feb601b4039e377944ae7770e77dc839fcd47cc"),
            nd("distilt5f", 260_050_504, "5a359f74ca88ea3d382e9045a2a2020749ad3fac6b79851cb3f0987430d1d17b"),
            nd("ctxadaptfp16", 260_531_784, "3a36983433862425e84375d09696f42d7c5f08ffdb93ab775955b16ab9f38be0"),
            nd("clipl", 233_993_824, "70f33dd9861dd4c55e94cf9d712b8065e5207f22e0c8a9abc2d213d8fa2424e9"),
            nd("ssd1bunet", 1_358_184_480, "9e5e13d33edee384a1c4c742bfd2fe03c3be5500beb4c190b738e0dee628ab0a"),
            nd("ssd1bvaedec", 85_467_216, "562bf3c50d9ae6e7e9c9c2f6b9646d59512e511a0de22b7c5e8ebccfd861e90b"),
            nd("vaeenc", 41_667_768, "16ea108929fdd311179a1317c77542926986b3225c377cf3275bf2218ceb1c65"),
            nd("mmdit_s0fs", 1_525_163_128, "2e8f1424946b685dcf452645195d3b07e7a3c3a4319ec5477d6acc7d043799c3"),
            nd("mmdit_s1fs", 1_533_523_064, "ffde0039df8dfacd7bd45d272f710a7ba8d6e26cd1b117511bfa78932c00a78b"),
            nd("mmdit_s2fs", 1_573_344_888, "1c3a469b8035809a7ef49e767ab2a1bf9c6268c705c01175e11b65db8713bf52"),
            nd("vaedecsn", 12_104_632, "8e4f6932a1868c95931852986b9d1ad34df37d21b872921be5cb80891e41bd3b"),
            nd("quicksrm2x", 377_880, "ed68c4f6087d33fdcdde7fbee0b677890770f5f000cfa114dd641a74636edd25"),
            ndAsset("mmdit_temb.ndw", 33_055_080, "29ab941f7f8b144efee864e6e8d80763072f4ead5f439777ce8fea1ac94e8677"),
            ndAsset("ssd1b_addembed.ndw", 20_981_936, "eb3d5671fc56962110d5591a01d8167324785823088bcc6570fee371a5f881bd"),
            ndAsset("video_structure.ndw", 4_402_736, "dc937773f691f54ba4b664964992e15d805f55c1495d8a5c09481779bf11cbf7"),
            ndAsset("video_structure.json", 12_972),
            ndAsset("pipeline_config.json", 565),
            ndAsset("clip_vocab.json", 1_059_962),
            ndAsset("clip_merges.txt", 524_619),
            ndAsset("t5_unigram.tsv", 649_836),
        ),
        fps = 24,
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

    val MOBILEWAN = ModelSpec(
        id = "mobilewan", title = "MobileWan",
        subtitle = "Qualcomm AI Research · Wan 2.2 5B מוקטן לטלפון",
        backend = Backend.NPU, availability = Availability.NEEDS_CONVERSION,
        status = "פורסם רק קוד למחשב (PyTorch) ומשקלות. גרסת טלפון לא שוחררה: צריך לייצא ל-ONNX ולקמפל ל-NPU בעצמנו (מנגנון קשב מיוחד, 480×832, 81 פריימים).",
        license = "BSD-3-Clause-Clear (קוד); כרטיס המודל: מחקר בלבד",
    )

    val all = listOf(WAN21, WAN22_5B, NEODRAGON, MOBILEWAN)
    /** Models the create screen offers. */
    val creatable = listOf(WAN21, WAN22_5B, NEODRAGON)
    fun byId(id: String) = all.firstOrNull { it.id == id }
}
