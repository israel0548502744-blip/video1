package com.vidzy.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.log.L

/** User settings, observable by Compose. */
object Prefs {
    private var sp: SharedPreferences? = null

    /** "Test mode": logs DEBUG and TRACE lines too (every MMDiT call, every tensor shape). */
    var debugMode by mutableStateOf(false); private set
    /** Put full prompts in logs and reports (off: only their length and a fingerprint). */
    var includePrompts by mutableStateOf(false); private set
    /** White-on-black (default) or black-on-white. */
    var dark by mutableStateOf(true); private set
    /** Where model packs are downloaded from: a folder URL holding manifest.json and the files. */
    var packUrl by mutableStateOf(""); private set
    /** Experimental: run Wan's video model on the GPU (OpenCL). Read when the engine loads. */
    var gpuExperimental by mutableStateOf(false); private set
    /** Show what the video looks like while it is made (LivePreview). Read when a generation starts. */
    var livePreview by mutableStateOf(true); private set
    /** Neodragon opens the QNN 2.49 runtime its binaries were compiled with, when the build bundles it
     *  (QnnRuntime). Read when the NPU runner starts (once per app process). */
    var qnnMatchNeodragon by mutableStateOf(true); private set
    /** App version and CPU/GPU of the last Wan self-test that passed ("" before one passed). */
    var wanSelfTestPassed = ""; private set
    /** Test mode only: also save each Wan run's final latent for the report (see engine.Latents). */
    var saveLatent by mutableStateOf(false); private set
    /** The engine mode the Wan self-test picked on this phone (see WanSelfTest.MODES). */
    var wanMode by mutableStateOf("default"); private set

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).also { sp = it }
        debugMode = p.getBoolean("debug", false)
        includePrompts = p.getBoolean("prompts", false)
        dark = p.getBoolean("dark", true)
        packUrl = p.getString("pack_url", "") ?: ""
        gpuExperimental = p.getBoolean("gpu_experimental", false)
        livePreview = p.getBoolean("live_preview", true)
        qnnMatchNeodragon = p.getBoolean("qnn_match_neodragon", true)
        wanSelfTestPassed = p.getString("wan_selftest", "") ?: ""
        wanMode = p.getString("wan_mode", "default") ?: "default"
        saveLatent = p.getBoolean("save_latent", false)
        L.verbose = debugMode
    }

    fun saveDebug(on: Boolean) { debugMode = on; L.verbose = on; sp?.edit()?.putBoolean("debug", on)?.apply(); L.i("settings", "test mode ${if (on) "on" else "off"}") }
    fun saveIncludePrompts(on: Boolean) { includePrompts = on; sp?.edit()?.putBoolean("prompts", on)?.apply(); L.i("settings", "include prompts ${if (on) "on" else "off"}") }
    fun saveDark(on: Boolean) { dark = on; sp?.edit()?.putBoolean("dark", on)?.apply(); L.i("settings", "look ${if (on) "dark" else "light"}") }
    fun saveGpuExperimental(on: Boolean) { gpuExperimental = on; sp?.edit()?.putBoolean("gpu_experimental", on)?.apply(); L.i("settings", "experimental GPU ${if (on) "on" else "off"}") }
    fun saveLivePreview(on: Boolean) { livePreview = on; sp?.edit()?.putBoolean("live_preview", on)?.apply(); L.i("settings", "live preview ${if (on) "on" else "off"}") }
    fun saveQnnMatchNeodragon(on: Boolean) { qnnMatchNeodragon = on; sp?.edit()?.putBoolean("qnn_match_neodragon", on)?.apply(); L.i("settings", "QNN 2.49 runtime for Neodragon ${if (on) "on" else "off"}") }
    fun saveSaveLatent(on: Boolean) { saveLatent = on; sp?.edit()?.putBoolean("save_latent", on)?.apply(); L.i("settings", "save Wan latent ${if (on) "on" else "off"}") }
    fun saveWanMode(id: String) { wanMode = id; sp?.edit()?.putString("wan_mode", id)?.apply() }
    fun saveWanSelfTestPassed(key: String) { wanSelfTestPassed = key; sp?.edit()?.putString("wan_selftest", key)?.apply() }
    fun savePackUrl(url: String) { packUrl = url.trim(); sp?.edit()?.putString("pack_url", packUrl)?.apply(); L.i("settings", "pack url changed") }

    /** How a prompt appears in logs: in full only when the user allowed it. */
    fun promptForLog(p: String): String {
        if (includePrompts) return p
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(p.trim().lowercase().toByteArray())
            .take(4).joinToString("") { "%02x".format(it) }
        return "len=${p.length} hash=$h"
    }
}
