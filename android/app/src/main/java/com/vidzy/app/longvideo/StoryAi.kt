package com.vidzy.app.longvideo

import com.vidzy.app.ui.Txt

/**
 * The message the user copies into any AI chat, and reading the AI's answer back. The app itself
 * never talks to an AI: the user carries the text both ways.
 *
 * The answer is plain labelled lines and not JSON: chat apps change quotes and add bold, and a
 * labelled line survives that. Each part also gets a Hebrew line, so the user knows what will happen
 * without reading English.
 */
object StoryAi {
    /** The model reads about 60 English words; these limits leave room for its own style words. */
    const val SCENE_WORDS = 25
    const val PART_WORDS = 18
    private const val MAX_WORDS = 50

    fun message(idea: String, parts: Int, seconds: Int): String = """
        |אני מכין סרטון של $seconds שניות שנראה כמו צילום אחד רצוף. תוכנה שמבינה רק אנגלית יוצרת אותו ב-$parts חלקים קצרים, של 2 שניות בערך. כל חלק מתחיל מהתמונה האחרונה של החלק הקודם.
        |
        |הרעיון שלי: ${idea.trim()}
        |
        |תכתוב את הטקסטים לתוכנה לפי הכללים האלה:
        |1. SCENE הוא תיאור קבוע באנגלית, עד $SCENE_WORDS מילים: מי או מה רואים (מראה, צבעים, בגדים), איפה, איזה אור ואיזה סגנון. בלי פעולות. הוא מצורף לכל החלקים.
        |2. כל PART הוא באנגלית, עד $PART_WORDS מילים: רק מה שקורה בחלק הזה. תנועה אחת פשוטה וברורה, שממשיכה בדיוק מהמקום שבו החלק הקודם נגמר.
        |3. הסיפור מתקדם קצת בכל חלק, ולא חוזר על אותה תנועה.
        |4. אותן דמויות ואותו מקום לאורך כל הסרטון. בלי מעבר לסצנה אחרת, בלי דמות חדשה שמופיעה פתאום, בלי כתוביות ובלי דיבור.
        |5. הדמות הראשית נשארת בתוך התמונה בסוף כל חלק, כי ממנה החלק הבא ממשיך.
        |6. אחרי כל PART תוסיף שורת HEBREW קצרה בעברית, שמסבירה לי מה יראו בו.
        |
        |תחזיר רק את השורות האלה, בבלוק קוד אחד ובלי הסברים:
        |SCENE: ...
        |${(1..parts).joinToString("\n") { "PART $it: ...\nHEBREW $it: ..." }}
    """.trimMargin()

    /** What was read from an answer. [problem]: in Hebrew, what is wrong with it; null = all is there. */
    data class Answer(val scene: String, val parts: List<Pair<String, String>>, val problem: String?)

    // "PART 3:", "**Part 3** -", "- PART 3 – ...", "חלק 3:", "HEBREW:" (then it belongs to the part above it)
    private val label = Regex("""^(SCENE|PART|HEBREW|סצנה|חלק|בעברית)\s*#?\s*(\d{1,2})?\s*(?:\([^)]*\)\s*)?[:：.\-–—]\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val invisible = Regex("[\u200B-\u200F\u202A-\u202E\u2060-\u2069\uFEFF]")
    private val decoration = Regex("""^[\s>*#`•·\-]+|[\s*`]+$""")

    fun read(text: String, count: Int): Answer {
        var scene = ""
        val en = HashMap<Int, String>(); val he = HashMap<Int, String>()
        var put: ((String) -> Unit)? = null
        var last = 0
        for (raw in text.lines()) {
            val line = raw.replace(invisible, "").replace('\u00A0', ' ').replace("**", "").replace("__", "").replace(decoration, "")
            val m = label.find(line)
            if (m != null) {
                val n = m.groupValues[2].toIntOrNull()
                val target: (String) -> Unit = when (m.groupValues[1].uppercase()) {
                    "SCENE", "סצנה" -> { v -> scene = v }
                    "PART", "חלק" -> { val k = n ?: (last + 1); last = k; { v -> en[k] = v } }
                    else -> { val k = n ?: last; { v -> he[k] = v } }
                }
                val value = clean(m.groupValues[3])
                target(value)
                // The value may be on the next line, or go on there. A blank line ends it.
                put = { more -> target((value + " " + clean(more)).trim()) }
            } else if (line.isBlank()) { if (put != null && !waiting(scene, en, he, last)) put = null }
            else { put?.invoke(line); put = null }
        }
        val parts = (1..count).map { clean(he[it] ?: "") to clean(en[it] ?: "") }
        return Answer(scene, parts, problem(scene, parts.map { it.second }, text))
    }

    /** The label just read has no text yet: a blank line before its text is fine. */
    private fun waiting(scene: String, en: Map<Int, String>, he: Map<Int, String>, last: Int) =
        if (last == 0) scene.isBlank() else en[last].isNullOrBlank() || he[last]?.isBlank() == true

    private fun clean(s: String) = s.trim().trim('"', '“', '”', '„', '*', '`').trim().let { if (it == "..." || it == "…") "" else it }

    private fun problem(scene: String, en: List<String>, all: String): String? {
        val missing = en.indices.filter { en[it].isBlank() }
        val hebrew = en.indices.filter { Txt.hasHebrew(en[it]) }
        return when {
            all.isBlank() -> "אין שום דבר להדביק. קודם מעתיקים את התשובה של ה-AI."
            "הרעיון שלי:" in all && missing.size == en.size -> "זו ההודעה שלנו ולא התשובה. צריך להדביק אותה אצל ה-AI, ואז להעתיק את מה שהוא ענה."
            missing.size == en.size && scene.isBlank() -> "לא מצאתי כאן את התשובה של ה-AI. צריך להעתיק את כל התשובה, מ-${"SCENE"} ועד הסוף."
            missing.isNotEmpty() -> "בתשובה חסר ${numbers(missing, withIn = false)}. אפשר לבקש מה-AI להשלים, ולהעתיק שוב את הכול."
            scene.isBlank() -> "בתשובה חסרה השורה SCENE. אפשר לבקש מה-AI להוסיף אותה, ולהעתיק שוב את הכול."
            Txt.hasHebrew(scene) || hebrew.isNotEmpty() -> "ה-AI כתב בעברית במקום באנגלית. אפשר לבקש ממנו: \"תכתוב את SCENE ואת PART באנגלית\"."
            else -> null
        }
    }

    /** "חלק 3" or "חלקים 2, 4 ו-5"; [withIn] is for after the letter ב. */
    fun numbers(zeroBased: List<Int>, withIn: Boolean = true): String {
        val n = zeroBased.map { it + 1 }
        return if (n.size == 1) "חלק ${n[0]}" else "חלקים " + n.dropLast(1).joinToString(", ") + " ו-" + n.last()
    }

    /**
     * The text for the model: who and where, then what happens. When the AI wrote too much, the fixed
     * description is shortened and not the action, because the action is what moves the story on.
     */
    fun prompt(scene: String, action: String): String {
        val a = action.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(MAX_WORDS - 15)
        val s = scene.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(MAX_WORDS - a.size)
        return (s.joinToString(" ").trimEnd('.', ',', ' ') + ". " + a.joinToString(" ").trimEnd('.', ',', ' ')).trimStart('.', ' ')
    }
}
