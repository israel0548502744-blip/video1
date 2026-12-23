package com.vidzy.app.lab

/**
 * Ready-made ideas: a Hebrew name to tap, and the English text the models get. The text always
 * lands in the field where the user sees and edits it; nothing is added behind their back.
 */
object LabIdeas {
    data class Idea(val he: String, val prompt: String)
    data class Group(val he: String, val why: String, val ideas: List<Idea>)

    /** Chosen to show different strengths, so a comparison teaches something. */
    val scenes = listOf(
        Group("חיות", "בודק פרווה ותנועה", listOf(
            Idea("שועל בשלג", "a red fox running through fresh snow at golden hour"),
            Idea("חתול על חלון", "a fluffy orange cat sitting on a windowsill, slowly turning its head, soft morning light"),
            Idea("שרקן אוכל גזר", "a cute guinea pig eating a carrot on green grass, close up"),
            Idea("צב ים", "a sea turtle swimming over a colorful coral reef, sun rays through the water"),
        )),
        Group("טבע", "בודק מים, אור ורקע", listOf(
            Idea("גלים בשקיעה", "ocean waves rolling onto a sandy beach at sunset, cinematic"),
            Idea("יער בגשם", "rain falling in a dense green forest, drops on leaves, slow motion"),
            Idea("פרח נפתח", "time lapse of a pink flower blooming, black background, macro shot"),
            Idea("מגדלור", "a lighthouse on a cliff in a storm, big waves crashing on the rocks"),
        )),
        Group("אנשים", "בודק פנים וידיים, הדבר הכי קשה", listOf(
            Idea("אופה", "a baker kneading dough on a wooden table, flour in the air, warm light"),
            Idea("רוקדת בגשם", "a woman in a yellow raincoat dancing in the rain on a city street at night"),
            Idea("ילד ועפיפון", "a boy running on a hill with a red kite, wide shot, blue sky"),
        )),
        Group("דמיון", "בודק יצירתיות", listOf(
            Idea("עיר עתידנית", "a futuristic city at night with flying cars and neon lights, aerial view"),
            Idea("דרקון קטן", "a tiny friendly dragon breathing a small flame, sitting on a stack of old books"),
            Idea("אי מרחף", "a floating island with a waterfall above the clouds, sunrise, fantasy art"),
            Idea("אסטרונאוט", "an astronaut riding a horse on the moon, earth in the sky"),
        )),
        Group("חפצים", "בודק פרטים קטנים", listOf(
            Idea("קפה מהביל", "steam rising from a cup of coffee on a wooden table, close up, morning light"),
            Idea("רכבת צעצוע", "a toy train driving through a miniature village, tilt shift"),
            Idea("נר נדלק", "a match lighting a candle in a dark room, macro shot"),
        )),
    )

    /** For models that change a picture: an order, not a scene. */
    val edits = listOf(
        Group("לשנות תמונה", "הוראה למודל עריכה", listOf(
            Idea("להוסיף שלג", "make it snow"),
            Idea("לשקיעה", "make it sunset"),
            Idea("לציור שמן", "turn it into an oil painting"),
            Idea("לחורף", "make it winter"),
            Idea("לאנימה", "make it look like an anime drawing"),
        )),
    )

    /** Words added to the end of the text, in plain sight. A second tap takes them off. */
    val styles = listOf(
        Idea("קולנועי", "cinematic lighting"), Idea("הילוך איטי", "slow motion"), Idea("תקריב", "close up"),
        Idea("מהאוויר", "aerial view"), Idea("אנימציה", "3d animation style"), Idea("צבעי מים", "watercolor painting"),
        Idea("שחור לבן", "black and white"), Idea("לילה", "at night"),
    )

    fun hasStyle(prompt: String, s: Idea) = prompt.split(',').any { it.trim().equals(s.prompt, ignoreCase = true) }

    fun toggleStyle(prompt: String, s: Idea): String =
        if (hasStyle(prompt, s)) prompt.split(',').map { it.trim() }.filter { it.isNotEmpty() && !it.equals(s.prompt, ignoreCase = true) }.joinToString(", ")
        else listOf(prompt.trim().trimEnd(','), s.prompt).filter { it.isNotEmpty() }.joinToString(", ")

    /** A random idea, never the one already in the field. */
    fun surprise(groups: List<Group>, not: String, random: kotlin.random.Random = kotlin.random.Random): Idea =
        groups.flatMap { it.ideas }.let { all -> all.filter { it.prompt != not }.ifEmpty { all }.random(random) }
}
