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
    /** The app's side is written; files or a real run are still missing (NewModels.kt). */
    PREPARING("בהכנה, עוד לא זמין"),
    /** Converted and run on the server, but the file is not on any download site yet. */
    NEEDS_UPLOAD("ממתין להעלאה"),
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
    /** What the license asks to pass on to the user, in Hebrew; empty when nothing beyond [license]. */
    val terms: String = "",
    /** Measured speed in Hebrew (where it was measured), shown on the models screen; "" = none. */
    val speed: String = "",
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

    /** Tiny decoder for Wan 2.2 (MIT, madebyollin/taehv). Shared by Wan 2.2 and FastWan on the CPU. */
    val TAEW2_2 = RemoteFile("taew2_2.safetensors", "https://github.com/madebyollin/taehv/raw/main/safetensors/taew2_2.safetensors",
        22_848_048, "b84609b2a133d48434bd9636bfcb44bf05168dc436e2d3cecf26256faa1f5325")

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
            // No step cache (2026-12-21): the Spectrum cache ("cache.mode=s:spectrum", ~3 of 10 steps
            // predicted, ~29% less sampling on the server) was on here when the S25 Ultra turned out
            // coloured smears. It is not the proven cause, but a prediction from only 4 warm-up steps is
            // the first thing to rule out, and with 10 steps or fewer there is little to save. The
            // phone's self-test ladder can still try it (WanSelfTest.MODES).
            WanPreset("draft", "טיוטה", "256×256, 17 פריימים (שנייה), 10 צעדים, מפענח מהיר", 256, 256, 17, 10, 6f, 3f, false),
            WanPreset("normal", "רגיל", "416×240, 17 פריימים (שנייה), 20 צעדים, מפענח מלא", 416, 240, 17, 20, 6f, 3f, true),
        ),
        speed = "בשרת עם 4 ליבות: טיוטה בערך 9 דקות, רגיל בערך 52 דקות. בטלפון עוד לא נמדד.",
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
            TAEW2_2,
        ),
        presets = listOf(
            WanPreset("normal", "רגיל", "480×832 לאורך, 17 פריימים, 20 צעדים, מפענח מהיר", 480, 832, 17, 20, 6f, 3f, false),
        ),
        fps = 24,
        speed = "בשרת עם 4 ליבות: בערך 25 דקות. בטלפון עוד לא נמדד.",
    )

    /** Latent Divergence's FastWan pack, pinned to one commit so the hashes never move. */
    private const val FASTWAN_REPO = "$HF/latentdivergence/fastwan22-ti2v-5b-i2v-npu-8elite-49f/resolve/2f7ca459320ba4a694377ff446a56902d7ff9d4a"
    private fun fw(name: String, size: Long, sha: String) = RemoteFile(name, "$FASTWAN_REPO/$name", size, sha)

    /**
     * FastWan 2.2 TI2V 5B, image to video on the NPU (FastWanEngine). Sizes and SHA-256 from the
     * Hugging Face tree API at commit 2f7ca459 (2026-12-18); the build session checked all files
     * against the repo's SHA256SUMS.
     */
    val FASTWAN = ModelSpec(
        id = "fastwan22_ti2v_5b_npu", title = "FastWan 2.2 TI2V 5B (NPU)", short = "FastWan",
        subtitle = "Latent Divergence · FastVideo · מתמונה לסרטון · NPU",
        backend = Backend.NPU, availability = Availability.DOWNLOAD,
        status = "מתמונה לסרטון בלבד: 480×480, 49 פריימים (שתי שניות), 3 צעדים, על ה-NPU של Snapdragon 8 Elite. ניסיוני: עוד לא הורץ על הטלפון.",
        license = "Apache-2.0 (מודל, מקודד טקסט); MIT (המפענח הקטן taew2_2)",
        files = listOf(
            fw("dit/p0/model.onnx", 507, "33fb52f645ca30e7b3b8f947965a6fa3382580d24859fa9641f7da8d9357c6a5"),
            fw("dit/p0/model.bin", 89_612_288, "3d8fb1a5eef1fae49bcb129cf04c49cb133eefd5b42e961d3cba01257b910d7b"),
            fw("dit/c0/model.onnx", 450, "df4e6f9d950edaae4616c4cf27f3fcb10746c3f48a41414b5de617cd38b61a08"),
            fw("dit/c0/model.bin", 624_394_240, "e2e269945959767023bc521150ab1d4bd004c9cf24b7db0e010c88b8b7b1a238"),
            fw("dit/c1/model.onnx", 450, "f7e526adec1f51562c91fa9317a3dcffb08a2122aced9ae281038c038b9b4e2e"),
            fw("dit/c1/model.bin", 630_685_696, "40227c4b79af925e6f438f3b23f5a12f5936708c4a033841d936b44aa0ff01a6"),
            fw("dit/c2/model.onnx", 450, "f7e526adec1f51562c91fa9317a3dcffb08a2122aced9ae281038c038b9b4e2e"),
            fw("dit/c2/model.bin", 630_710_272, "78dd28dba1a9bcea7cdd08a411d41ea1c84a3162e1d7c8473fe7b98c85e44db6"),
            fw("dit/c3/model.onnx", 450, "f7e526adec1f51562c91fa9317a3dcffb08a2122aced9ae281038c038b9b4e2e"),
            fw("dit/c3/model.bin", 630_628_352, "433771b4364047c5cefc7a84d6613f1f346b1859c81800f83ba930e810c0f67d"),
            fw("dit/c4/model.onnx", 450, "f7e526adec1f51562c91fa9317a3dcffb08a2122aced9ae281038c038b9b4e2e"),
            fw("dit/c4/model.bin", 630_697_984, "1a80157c7139ea1ee66c895002cd96168759680e0aea5f15fbfbda5c6f919439"),
            fw("dit/c5/model.onnx", 450, "f7e526adec1f51562c91fa9317a3dcffb08a2122aced9ae281038c038b9b4e2e"),
            fw("dit/c5/model.bin", 630_677_504, "2ecc187b1cb8d0ff27ed1c03da26cdeae35cfc062f56fbd9a8affa4b533d3846"),
            fw("dit/c6/model.onnx", 450, "f7e526adec1f51562c91fa9317a3dcffb08a2122aced9ae281038c038b9b4e2e"),
            fw("dit/c6/model.bin", 637_247_488, "fbe0116da4a74e6b9c3aee33f619f687f96c1eb8e29924ff387b724343b29336"),
            fw("dit/c7/model.onnx", 450, "f7e526adec1f51562c91fa9317a3dcffb08a2122aced9ae281038c038b9b4e2e"),
            fw("dit/c7/model.bin", 630_755_328, "f8bd2f78ef1028d0c70105a55684d2e8a5d18de38d9836dabf8496866e538f84"),
            fw("dit/c8/model.onnx", 450, "f7e526adec1f51562c91fa9317a3dcffb08a2122aced9ae281038c038b9b4e2e"),
            fw("dit/c8/model.bin", 630_710_272, "b71d1183fb57dfe6639dab8294d0638fbf3ca2e0b0d472eb6a5837c2fcdabb99"),
            fw("dit/c9/model.onnx", 508, "be86153cd7e2e544bb0b8a81968611fea7e1a055727ce935d865318e0d0497a1"),
            fw("dit/c9/model.bin", 632_115_200, "29b2354aad1b8227e1137d82afbf56b52590f0ae643bc356f690eb95f53155b2"),
            fw("tae/tae_enc.onnx", 6_064_321, "28a5cedf21d3137bd775e03e65aee0fa031ef7cb32feba0c0dd7edefd0a6a4f6"),
            fw("tae/tae_dec.onnx", 39_737_195, "62ccbc89a0a2c12ec29876e5108e39dfcbab86e796fde41dc589505b98c6a447"),
            fw("text/embed_q8.bin", 1_050_148_864, "9f7974c34de498243977db2b30f47d9bc3b8feb1c24c8229d1017ce3f09bd5d0"),
            fw("text/embed_scale.bin", 1_025_536, "9db1946f83488bc9d30a206f153d1a948fe3ce304aa4c9b43b24a794bd78ddbe"),
            fw("text/umt5_vocab.bin", 3_785_133, "496770c7a423b6518fc2e5292c3750496faaafb78a0c262b91b0ae553baf48ef"),
            fw("text/umt5_te_c0.onnx", 34_973, "f4882145ca2e269cf41e73400132e7bb9ed89ceaf15cafc9e3aa298ded442ef9"),
            fw("text/umt5_te_c0.onnx.data", 1_302_577_152, "d7bedc275d527b766c2999ae758ac89c5278ca15319e35fb9aaa46811a1f5e85"),
            fw("text/umt5_te_c1.onnx", 35_025, "8877f699158f0425cc58926acfedf1ce096b0102ae656ee01dfe078bc3281bd2"),
            fw("text/umt5_te_c1.onnx.data", 1_302_577_152, "115180f5ef78683da1c160395f098f203e28e5bde36bc0ef7eb2149da8b857e5"),
            fw("text/umt5_te_c2.onnx", 35_169, "61809861c6df02014ce9a4bf2db28813a890e46b6e0b85b808f7a2e0e10d67cf"),
            fw("text/umt5_te_c2.onnx.data", 1_302_577_152, "15cad94caa6de48defee8972fb61afe55150348f0e3b1f970c8f7ff4be4f648a"),
            fw("text/umt5_te_c3.onnx", 35_581, "559e67bb45da1c03e84549065b832a55ed2d9bcdb5f56aa31a72247ec6dba38d"),
            fw("text/umt5_te_c3.onnx.data", 1_302_593_536, "24e27394a8b0f634404cc21a56cdece1b46911191fcc7303ce2b705a5d998f62"),
        ),
        fps = 24,
    )

    /**
     * Wan 2.1 T2V 1.3B distilled with rCM: 2 or 4 steps and no CFG, so one model pass per step instead
     * of two (Wan 2.1's draft runs 20 passes, "normal" 40).
     *
     * Source: worstcoder/rcm-Wan @142d77a3, rCM_Wan2.1_T2V_1.3B_480p.pt (2,838,262,729 bytes, sha256
     * 3baa20e8...7370a, bf16; Apache-2.0, the checkpoint NVlabs/rcm's README loads). Converted on
     * 2026-12-25 with tools/rcm/convert_rcm.py (no torch needed; 825 tensors, same names and shapes as
     * Wan2.1-T2V-1.3B-Q8_0.gguf) and `sd-cli -M convert --type q8_0` at the pinned commit 25168e5.
     * Text encoder and tiny decoder are Wan 2.1's (hard-linked, not downloaded twice); the conversion is
     * reproducible (same bytes from a second run).
     *
     * Server-verified only (x86, 4 threads, sd-cli and the app's JNI bridge; docs/DISTILLED_WAN.md):
     * a clear fox running in snow at every preset size. Not run on a phone.
     *
     * Not downloadable until the GGUF is uploaded somewhere and [RCM_GGUF_URL] is filled in
     * (docs/DISTILLED_WAN.md, "Upload"): no address is made up here.
     */
    val WAN21_RCM = ModelSpec(
        id = "wan21_1_3b_rcm", title = "Wan 2.1 1.3B מהיר (rCM)", short = "Wan 2.1 מהיר",
        subtitle = "Wan 2.1 מזוקק · 2 עד 4 צעדים בלי CFG · רץ על המעבד הראשי",
        backend = Backend.CPU, availability = if (RCM_GGUF_URL.isEmpty()) Availability.NEEDS_UPLOAD else Availability.DOWNLOAD,
        status = "גרסה מזוקקת של Wan 2.1, עם 2 עד 4 צעדים במקום 10 עד 20 ומעבר אחד בכל צעד במקום שניים. " +
            "נבדק על שרת: שועל ברור בשלג בכל הגדלים. על הטלפון עוד לא נמדד. " +
            if (RCM_GGUF_URL.isEmpty()) "הקובץ המומר מוכן אבל עוד לא הועלה לאתר הורדה, לכן אי אפשר להוריד אותו עדיין." else "",
        license = "Apache-2.0 (משקלות rCM, Wan 2.1, מקודד טקסט); MIT (המפענח הקטן, stable-diffusion.cpp)",
        // Every preset uses the tiny decoder, so the full VAE (254 MB) is left out.
        files = listOf(RemoteFile(RCM_GGUF_NAME, RCM_GGUF_URL, 1_519_451_808, "4e5ab165dd0e0006be92115da8f135d1f3a1d6a7407da1f1656439b97489b5ab")) +
            WAN21.files.filter { it.name == UMT5.name || it.name.startsWith("taew") },
        presets = listOf(
            WanPreset("fast_draft", "טיוטה מהירה", "256×256, 17 פריימים (שנייה), 2 צעדים, מפענח מהיר", 256, 256, 17, 2, 1f, 3f, false,
                extras = FewStep.sigmasOption(FewStep.rcmSigmas(2)), method = "lcm"),
            WanPreset("fast", "מהיר", "416×240, 17 פריימים (שנייה), 4 צעדים, מפענח מהיר", 416, 240, 17, 4, 1f, 3f, false,
                extras = FewStep.sigmasOption(FewStep.rcmSigmas(4)), method = "lcm"),
            WanPreset("tall", "לאורך", "320×576 לאורך, 17 פריימים (שנייה), 4 צעדים, מפענח מהיר", 320, 576, 17, 4, 1f, 3f, false,
                extras = FewStep.sigmasOption(FewStep.rcmSigmas(4)), method = "lcm"),
        ),
        speed = "בשרת עם 4 ליבות: טיוטה מהירה בערך 1.7 דקות, מהיר בערך 4.3 דקות, לאורך בערך 7.5 דקות (Wan 2.1 הרגיל: 9 עד 52). בטלפון עוד לא נמדד.",
    )

    /** Where the rCM weights come from (worstcoder/rcm-Wan, pinned to the commit that was converted). */
    const val RCM_SOURCE_URL = "$HF/worstcoder/rcm-Wan/resolve/142d77a331f1516fea772607c1bf25a2785a2505/rCM_Wan2.1_T2V_1.3B_480p.pt"
    /** The name the converted file must have (WanEngine picks the file whose name starts with "Wan"). */
    const val RCM_GGUF_NAME = "Wan2.1-T2V-1.3B-rCM-Q8_0.gguf"
    /**
     * Download address of the converted GGUF (size and SHA-256 above). Empty: nobody has uploaded it yet.
     * After the upload, put the pinned address here ("https://huggingface.co/<repo>/resolve/<commit>/$RCM_GGUF_NAME");
     * the model then becomes downloadable and appears on the create screen.
     */
    const val RCM_GGUF_URL = ""

    /**
     * FastWan 2.2 TI2V 5B (FastVideo, DMD-distilled Wan 2.2 TI2V 5B, full attention) on the CPU through
     * stable-diffusion.cpp: 3 steps, no CFG, lcm with sigmas 1, 0.757, 0.522, 0 ([FewStep.FASTWAN_SIGMAS]),
     * text to video. Same text encoder and tiny decoder as Wan 2.2 (hard-linked).
     *
     * Weights: PatiPix/FastWan2.2-TI2V-5B-GGUF @8dd948e8, FastWan2.2-TI2V-5B-Q6_K.gguf (Apache-2.0; made
     * from FastVideo/FastWan2.2-TI2V-5B-FullAttn-Diffusers @3e187042 with sd-cli -M convert, per its README).
     * Size and SHA-256 from the Hugging Face API, confirmed by a full download on 2026-12-25. Saved under a
     * name that starts with "Wan" (WanEngine picks the diffusion file by that prefix).
     *
     * Server-verified only (x86, 4 threads, sd-cli and the app's JNI bridge): a clear fox in snow at
     * 480×832. Not run on a phone. A smaller Q4_K conversion (2.85 GB) also ran fine on the server but is
     * not hosted anywhere (docs/DISTILLED_WAN.md).
     */
    val FASTWAN_CPU = ModelSpec(
        id = "fastwan22_ti2v_5b_cpu", title = "FastWan 2.2 TI2V 5B (מעבד)", short = "Wan 2.2 מהיר",
        subtitle = "FastVideo · Wan 2.2 מזוקק · 3 צעדים בלי CFG · רץ על המעבד הראשי",
        backend = Backend.CPU, availability = Availability.DOWNLOAD,
        status = "גרסה מזוקקת של Wan 2.2 5B, עם 3 צעדים במקום 20 ומעבר אחד בכל צעד במקום שניים. טקסט לסרטון. " +
            "נבדק על שרת: שועל ברור בשלג ב-480×832. על הטלפון עוד לא נמדד.",
        license = "Apache-2.0 (FastWan 2.2 של FastVideo, קובץ ה-GGUF של PatiPix, Wan 2.2, מקודד טקסט); MIT (המפענח הקטן, stable-diffusion.cpp)",
        files = listOf(
            RemoteFile(FASTWAN_CPU_GGUF_NAME, "$HF/PatiPix/FastWan2.2-TI2V-5B-GGUF/resolve/8dd948e84ba5342cf3bf1cc0fcb3ce654100a611/FastWan2.2-TI2V-5B-Q6_K.gguf",
                4_141_808_800, "219b7707993aab360e4b187e2a652a67831bab396f4c6e053a0dfaf40cce172f"),
            UMT5,
            TAEW2_2,
        ),
        presets = listOf(
            WanPreset("normal", "רגיל", "480×832 לאורך, 13 פריימים (חצי שנייה), 3 צעדים, מפענח מהיר", 480, 832, 13, 3, 1f, 3f, false,
                extras = FewStep.sigmasOption(FewStep.FASTWAN_SIGMAS), method = "lcm"),
        ),
        fps = 24,
        speed = "בשרת עם 4 ליבות: בערך 2.5 דקות (Wan 2.2 הרגיל: בערך 25). בטלפון עוד לא נמדד.",
    )
    const val FASTWAN_CPU_GGUF_NAME = "Wan2.2-TI2V-5B-FastWan-Q6_K.gguf"

    val MOBILEWAN = ModelSpec(
        id = "mobilewan", title = "MobileWan",
        subtitle = "Qualcomm AI Research · Wan 2.2 5B מוקטן לטלפון",
        backend = Backend.NPU, availability = Availability.NEEDS_CONVERSION,
        status = "פורסם רק קוד למחשב (PyTorch) ומשקלות. גרסת טלפון לא שוחררה: צריך לייצא ל-ONNX ולקמפל ל-NPU בעצמנו (מנגנון קשב מיוחד, 480×832, 81 פריימים).",
        license = "BSD-3-Clause-Clear (קוד); כרטיס המודל: מחקר בלבד",
    )

    val all = listOf(WAN21, WAN22_5B, WAN21_RCM, FASTWAN_CPU, NEODRAGON, FASTWAN) + NewModels.all /* LTX, image edit */ + MOBILEWAN
    /** Models the create screen offers: the downloadable ones (a model waiting for an upload or still in
     *  preparation is left out; LTX and image edit only once downloadable). */
    val creatable get() = listOf(WAN21, WAN22_5B, WAN21_RCM, FASTWAN_CPU, NEODRAGON, FASTWAN).filter { it.availability == Availability.DOWNLOAD } +
        NewModels.creatable
    fun byId(id: String) = all.firstOrNull { it.id == id }
}
