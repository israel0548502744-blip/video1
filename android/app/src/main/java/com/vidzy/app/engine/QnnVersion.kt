package com.vidzy.app.engine

import android.content.Context
import com.vidzy.app.log.L
import java.io.File

/**
 * Which QAIRT built a context binary, against the QNN runtime inside the app. The packs come from
 * different versions (Neodragon 2.49, LTX-Video 2.50, FastWan 2.51, image edit 2.45), and the app
 * ships one runtime. Qualcomm's rule: a runtime loads binaries of its own version or older.
 */
object QnnVersion {
    @JvmStatic private external fun describe(systemLib: String, backendLib: String, binPath: String): String?

    data class Info(val build: String, val runtime: String, val soc: String, val graphs: List<String>)

    /** "2.50.0.260828" out of "v2.50.0.260828094502_..." and the like; null when there is none. */
    fun parse(s: String): List<Int>? = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(s)?.destructured?.toList()?.map { it.toInt() }

    /** Null when [binary] can load on [runtime] as far as the versions say; otherwise why not, in Hebrew. */
    fun problem(binary: String, runtime: String): String? {
        val b = parse(binary) ?: return null
        val r = parse(runtime) ?: return null
        val newer = b[0] != r[0] || b[1] > r[1]
        return if (newer) "קובצי המודל נבנו עם QAIRT ${b.joinToString(".")}, וספריות ה-NPU באפליקציה הן ${r.joinToString(".")}. צריך גרסה חדשה יותר של Vidzy" else null
    }

    fun parseInfo(s: String): Info {
        val m = s.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }
        fun one(k: String) = m.firstOrNull { it.first == k }?.second ?: ""
        return Info(one("build"), one("runtime"), one("soc"), m.filter { it.first == "graph" }.map { it.second })
    }

    /** Reads the binary's header (fast: nothing is loaded on the NPU) and logs it. Null when it can't. */
    fun info(ctx: Context, bin: File): Info? = runCatching {
        // The NPU runner must open the QNN backend first: it sets where the Hexagon libraries are.
        if (QnnNative.check(ctx) != null) return null
        val dir = ctx.applicationInfo.nativeLibraryDir
        describe("$dir/libQnnSystem.so", "$dir/libQnnHtp.so", bin.absolutePath)?.let { parseInfo(it) }
    }.onFailure { L.w("qnn", "could not read the version of ${bin.name}: ${it.message}") }.getOrNull()
        ?.also { L.i("qnn", "${bin.name}: built with '${it.build}', soc '${it.soc}', graphs ${it.graphs}; runtime '${it.runtime}'") }

    /** Throws a clear Hebrew error when [bin] is newer than the app's runtime. */
    fun check(ctx: Context, bin: File) { info(ctx, bin)?.let { i -> problem(i.build, i.runtime)?.let { throw IllegalStateException(it) } } }
}
