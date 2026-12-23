package com.vidzy.app.engine

/** One downloadable size of LTX-Video: its shape and where its files are in the pack. */
class LtxVariant(val id: String, val folder: String, val shape: LtxShape, val t5File: String) {
    /** The NPU files this size needs, in the order the engine uses them. */
    val npuFiles: List<String> get() = (LtxEngine.CHUNKS + listOf("ltxv_vae_${shape.width}x${shape.height}x${shape.vaeFrames}",
        "ltxv_vae_enc_${shape.width}x${shape.height}")).map { "$folder/$it.bin" }
}

/**
 * LTX-Video (two sizes) and InstructPix2Pix on the NPU. Each is a separate model with a separate
 * folder on the phone: deleting its entry from [all] removes it from the app and touches nothing else.
 *
 * NOT READY: `files` is empty and `availability` is PREPARING until the build session has read the
 * sizes and SHA-256 with tools/ltx/hf_files.py and a real run has passed (CLAUDE.md). Then fill
 * `files`, set DOWNLOAD, and the create screen offers the model by itself.
 */
object NewModels {
    private const val LTX_T5 = "t5xxl_fp16-q4_0.gguf"
    val LTX_SHORT = LtxVariant("ltxv_2b_098_npu", "v79", LtxShape(768, 512, 25), LTX_T5)
    val LTX_LONG = LtxVariant("ltxv_2b_098_npu_5s", "v79/512x320x121", LtxShape(512, 320, 121, vaeFrames = 25), LTX_T5)
    val ltxVariants = listOf(LTX_SHORT, LTX_LONG)

    /** Where the files come from; read by tools/ltx/hf_files.py too. */
    const val LTX_REPO = "timmyboy26/LTX-Video-2B-0.9.8-distilled-QNN"
    const val LTX_T5_REPO = "calcuis/ltxv-gguf"
    const val EDIT_REPO = "latentdivergence/instruct-pix2pix-npu-8elite"

    private const val LTX_LICENSE = "LTX-Video Open Weights License (Lightricks): מותר שימוש מסחרי לעסק עם הכנסה שנתית מתחת ל-10 מיליון דולר, עם הגבלות שימוש. " +
        "קובצי ה-NPU שונו מהמקור (הומרו, כווצו וקומפלו). מקודד הטקסט T5-XXL של Google"
    private const val LTX_TERMS = "מי שמשתמש במודל מתחייב לתנאים של Lightricks, וצריך להעביר אותם הלאה למי שמקבל ממנו את המודל. אסור להשתמש בו כדי:\n" +
        "• לעבור על החוק, או לפגוע בקטינים\n" +
        "• להפיץ מידע שקרי כדי לפגוע באחרים\n" +
        "• להפיץ פרטים אישיים שיכולים לפגוע באדם\n" +
        "• להתחזות לאדם אחר בלי הסכמתו (דיפ-פייק)\n" +
        "• להשמיץ, להטריד, לאיים או להפלות\n" +
        "• לתת ייעוץ רפואי, או לקבל החלטות אוטומטיות שפוגעות בזכויות של אדם\n" +
        "• לחזות עבריינות, או לשמש לאכיפת חוק, להגירה או למשפט\n" +
        "• ליצור תוכנה זדונית\n" +
        "• להפיץ את הסרטון בלי לומר בבירור שמכונה יצרה אותו. לכן בפינת הסרטון מופיע הסימן AI\n" +
        "עסק עם הכנסה של 10 מיליון דולר ומעלה בשנה צריך רישיון מסחרי מ-Lightricks. הנוסח המלא והמחייב באנגלית נמצא בקובץ LICENSE.txt שיורד עם המודל."

    private fun ltx(v: LtxVariant, title: String, short: String, subtitle: String, what: String) = ModelSpec(
        id = v.id, title = title, short = short, subtitle = subtitle,
        backend = Backend.NPU, availability = Availability.PREPARING,
        status = "$what על ה-NPU של Snapdragon 8 Elite, 8 צעדים. הקוד מוכן; עוד לא נבדק עם קובצי המודל, ולכן אי אפשר להוריד עדיין.",
        license = LTX_LICENSE, files = emptyList(), fps = LtxMath.FPS, terms = LTX_TERMS)

    val LTX = ltx(LTX_SHORT, "LTX-Video 2B (NPU)", "LTX", "Lightricks · טקסט או תמונה לסרטון · 768×512",
        "סרטון של שנייה (25 פריימים, 768×512) מטקסט או מתמונה,")
    val LTX_5S = ltx(LTX_LONG, "LTX-Video 2B, 5 שניות (NPU)", "LTX ארוך", "Lightricks · טקסט או תמונה לסרטון · 512×320",
        "סרטון של 5 שניות (121 פריימים, 512×320) מטקסט או מתמונה,")

    val EDIT = ModelSpec(
        id = "instruct_pix2pix_npu", title = "עריכת תמונה בטקסט (InstructPix2Pix)", short = "עריכת תמונה",
        subtitle = "Latent Divergence · משנה תמונה לפי הוראה כתובה · 512×512",
        backend = Backend.NPU, availability = Availability.PREPARING,
        status = "בוחרים תמונה, כותבים מה לשנות, ומקבלים תמונה ערוכה. 10 צעדים על ה-NPU של Snapdragon 8 Elite. הקוד מוכן; עוד לא נבדק עם קובצי המודל, ולכן אי אפשר להוריד עדיין.",
        license = "CreativeML OpenRAIL-M (בסיס Stable Diffusion 1.5, עם הגבלות שימוש); MIT (InstructPix2Pix, CLIP)",
        files = emptyList(),
        terms = "מי שמשתמש במודל מתחייב להגבלות של רישיון OpenRAIL-M, וצריך להעביר אותן הלאה למי שמקבל ממנו את המודל. אסור להשתמש בו כדי:\n" +
            "• לעבור על החוק, או לפגוע בקטינים\n" +
            "• להפיץ מידע שקרי או פרטים אישיים כדי לפגוע באחרים\n" +
            "• להשמיץ, להטריד או להפלות אנשים\n" +
            "• לנצל חולשה של אנשים, או לקבל החלטות אוטומטיות שפוגעות בזכויות שלהם\n" +
            "• לתת ייעוץ רפואי, או לשמש לאכיפת חוק, להגירה או למשפט\n" +
            "הנוסח המלא והמחייב באנגלית נמצא בקובץ LICENSE.txt שיורד עם המודל.")

    /** The files the edit engine opens (the repo's NPU parts, its CPU text encoder and tokenizer). */
    val EDIT_FILES = listOf("unet/model.onnx", "unet/model.bin", "vae_encoder_npu/model.onnx", "vae_encoder_npu/model.bin",
        "vae_decoder_npu/model.onnx", "vae_decoder_npu/model.bin", "text_encoder/model.onnx", "tokenizer/vocab.json", "tokenizer/merges.txt")

    val all = listOf(LTX, LTX_5S, EDIT)
    /** What the create screen may offer: only models the user can really install. */
    val creatable get() = all.filter { it.availability == Availability.DOWNLOAD }

    fun ltxVariant(id: String) = ltxVariants.firstOrNull { it.id == id }
}
