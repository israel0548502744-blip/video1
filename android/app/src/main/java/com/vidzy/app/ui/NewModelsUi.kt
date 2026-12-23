package com.vidzy.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.engine.EditEngine
import com.vidzy.app.engine.LtxEngine
import com.vidzy.app.engine.ModelSpec
import com.vidzy.app.engine.NewModels

// The screens' parts for LTX-Video and image edit (engine/NewModels.kt).

/** One line under the model picker. */
fun newModelHint(spec: ModelSpec): String = NewModels.ltxVariant(spec.id)?.shape?.let {
    "רץ על ה-NPU של הטלפון: ${Fmt.ltr("${it.width}×${it.height}")}, ${it.frames} פריימים. " +
        "עובד מטקסט, וגם מתמונת פתיחה אם בוחרים אחת. בפינת הסרטון יופיע הסימן AI, כי הרישיון של המודל דורש את זה."
} ?: "רץ על ה-NPU של הטלפון: בוחרים תמונה, כותבים באנגלית מה לשנות, ומקבלים תמונה חדשה. המקור לא משתנה."

fun newModelSteps(model: String) = if (model == NewModels.EDIT.id) EditEngine.STEPS else LtxEngine.STEPS

/** How much of the original picture an edit keeps: InstructPix2Pix's image guidance. */
enum class EditKeep(val he: String, val value: Float, val detail: String) {
    BOLD("שינוי חזק", 1.2f, "ההוראה חשובה יותר, והתמונה יכולה להשתנות הרבה"),
    BALANCED("מאוזן", 1.5f, "ברירת המחדל של המודל"),
    GENTLE("שינוי עדין", 1.9f, "נשארים קרוב לתמונה המקורית"),
}

@Composable
fun EditStrength(modifier: Modifier, value: Float, onChange: (Float) -> Unit) {
    val now = EditKeep.entries.minBy { kotlin.math.abs(it.value - value) }
    Section(modifier, title = "כמה לשנות") {
        Segmented(EditKeep.entries, now, { it.he }) { onChange(it.value) }
        Spacer(Modifier.height(6.dp))
        Text(now.detail, color = C.Sub, fontSize = 12.sp)
    }
}

/** The use rules a model's license asks to pass on: closed by default, one tap to read. */
@Composable
fun ModelTerms(terms: String, startOpen: Boolean = false) {
    var open by remember { mutableStateOf(startOpen) }
    Spacer(Modifier.height(6.dp))
    SoftButton(if (open) "סגירת תנאי השימוש" else "תנאי השימוש במודל", Modifier.fillMaxWidth()) { open = !open }
    if (open) {
        Spacer(Modifier.height(6.dp))
        Text(Txt.bidi(terms), color = C.Sub, fontSize = 12.sp, lineHeight = 18.sp)
    }
}
