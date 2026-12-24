package com.vidzy.app

import com.vidzy.app.engine.Availability
import com.vidzy.app.engine.FewStep
import com.vidzy.app.engine.Manifest
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.WanEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ModelsTest {
    @Test fun downloadableModelsAreComplete() {
        for (m in Models.all.filter { it.availability == Availability.DOWNLOAD }) {
            assertTrue(m.id, m.files.isNotEmpty())
            for (f in m.files) {
                assertTrue(f.name, f.size > 0)
                // Every large file is hash-checked; only small text files outside Git LFS (Neodragon's
                // tokenizer and config files, for which Hugging Face gives no SHA-256) are size-only.
                if (f.sha256.isEmpty()) assertTrue("${f.name} needs a SHA-256", f.size < 2_000_000)
                else assertTrue(f.name, Regex("[0-9a-f]{64}").matches(f.sha256))
                assertTrue(f.name, f.url.startsWith("https://"))
            }
            // CPU models pick a size from presets; FastWan on the NPU has one fixed size.
            if (m.backend == com.vidzy.app.engine.Backend.CPU) assertTrue(m.id, m.presets.isNotEmpty())
        }
    }

    @Test fun wanPresetsFitTheModel() {
        for (m in listOf(Models.WAN21, Models.WAN22_5B, Models.WAN21_RCM)) for (p in m.presets) {
            // Wan 2.2 5B: 16x VAE and 2x2 patches -> multiples of 32; Wan 2.1: 8x VAE -> 16.
            val mult = if (m == Models.WAN22_5B) 32 else 16
            assertEquals("${m.id} ${p.id} width", 0, p.width % mult)
            assertEquals("${m.id} ${p.id} height", 0, p.height % mult)
            assertEquals("${m.id} ${p.id} frames 4n+1", 1, p.frames % 4)
        }
    }

    @Test fun wanPresetEngineOptionsAreWellFormed() {
        // Same format the native side parses: "key=t:value;..." with t in b, i, f, s, or F (float list).
        val item = Regex("[a-z_.]+=([bifs]:[^;]+|F:-?[0-9.]+(,-?[0-9.]+)*)")
        for (m in listOf(Models.WAN21, Models.WAN22_5B, Models.WAN21_RCM)) for (p in m.presets) {
            for (part in p.extras.split(';').filter { it.isNotEmpty() })
                assertTrue("${m.id} ${p.id} '$part'", item.matches(part))
            assertTrue("${m.id} ${p.id} threads", p.threads >= 0)
        }
        for (part in WanEngine.CONTEXT_EXTRAS.split(';').filter { it.isNotEmpty() })
            assertTrue("context '$part'", item.matches(part))
    }

    @Test fun rcmSigmasMatchTheReferenceSampler() {
        // Values from rcm/inference/wan2pt1_t2v_rcm_infer.py: TrigFlow times [atan(80), 1.5, 1.4, 1.0, 0]
        // mapped with sin(a) / (cos(a) + sin(a)).
        val four = FewStep.rcmSigmas(4)
        val want = listOf(0.98765f, 0.93378f, 0.85290f, 0.60898f, 0f)
        assertEquals(want.size, four.size)
        for (i in want.indices) assertEquals("sigma $i", want[i], four[i], 1e-4f)
        assertEquals(listOf(four[0], four[1], 0f), FewStep.rcmSigmas(2))
        assertEquals(listOf(four[0], 0f), FewStep.rcmSigmas(1))
        assertEquals("sample.sigmas=F:0.98765,0.93378,0.85290,0.60898,0.00000", FewStep.sigmasOption(four))
    }

    @Test fun rcmSigmasRejectBadInput() {
        for (bad in listOf(0, 5)) {
            try { FewStep.rcmSigmas(bad); org.junit.Assert.fail("steps $bad") } catch (e: IllegalArgumentException) {}
        }
        try { FewStep.sigmasOption(listOf(0.5f, 0.6f, 0f)); org.junit.Assert.fail("rising") } catch (e: IllegalArgumentException) {}
        try { FewStep.sigmasOption(listOf(0.9f, 0.1f)); org.junit.Assert.fail("no zero") } catch (e: IllegalArgumentException) {}
    }

    @Test fun distilledPresetsRunWithoutCfg() {
        // cfg 1 makes stable-diffusion.cpp skip the negative prompt pass; the sigma count sets the steps.
        for (p in Models.WAN21_RCM.presets) {
            assertEquals(p.id, 1f, p.cfg)
            assertEquals(p.id, "lcm", p.method)
            assertTrue(p.id, !p.extras.contains("cache.mode"))  // a step cache has nothing to skip in 2-4 steps
            val sigmas = p.extras.substringAfter("sample.sigmas=F:").split(',')
            assertEquals(p.id, p.steps + 1, sigmas.size)
        }
        assertTrue(Models.WAN21_RCM !in Models.creatable)  // not before the converted file passed a real run
        assertTrue(Models.WAN21.presets.all { it.method == "euler" })
    }

    @Test fun fewStepPresetsHaveNoStepCache() {
        // A step cache predicts steps from a few warm-up steps; with 10 steps or fewer it saves little and
        // was on when the S25 turned out smears (2026-12-21), so no preset of 10 steps or fewer uses one.
        for (m in listOf(Models.WAN21, Models.WAN22_5B, Models.WAN21_RCM)) for (p in m.presets)
            if (p.steps <= 10) assertTrue("${m.id} ${p.id}", !p.extras.contains("cache.mode"))
    }

    @Test fun wanThreadsLeaveCoresFree() {
        assertEquals(6, WanEngine.threadsFor(8))   // Galaxy S25: 2 prime + 6 performance cores
        assertEquals(6, WanEngine.threadsFor(12))
        assertEquals(4, WanEngine.threadsFor(6))
        assertEquals(2, WanEngine.threadsFor(4))
        assertEquals(2, WanEngine.threadsFor(2))
        assertEquals(1, WanEngine.threadsFor(1))
        assertEquals(8, WanEngine.threadsFor(8, preset = 8))
        assertEquals(8, WanEngine.threadsFor(8, preset = 16))
    }

    @Test fun builtInManifestParses() {
        val m = Manifest.parse(Models.WAN21.manifestJson())
        assertEquals(Models.WAN21.id, m.id)
        assertEquals(Models.WAN21.files.size, m.files.size)
        assertTrue(m.graphs.isEmpty())
        assertEquals(Models.WAN21.files.map { it.url }, m.files.map { it.url })
        assertEquals(Models.WAN21.totalBytes, m.totalBytes)
    }
}

class SharedFileTest {
    @Test fun bothWanModelsUseTheSameTextEncoder() {
        val a = Models.WAN21.files.first { it.name == Models.UMT5.name }
        val b = Models.WAN22_5B.files.first { it.name == Models.UMT5.name }
        assertEquals(a, b)
    }

    @Test fun latentFilesKeepTheNewestRuns() {
        val ids = listOf("r1224-100000-a", "r1224-090000-b", "r1224-110000-c", "r1224-080000-d", "r1224-120000-e", "r1223-230000-f")
        assertEquals(setOf("r1224-080000-d", "r1223-230000-f"), com.vidzy.app.engine.Latents.toDelete(ids, keep = 4))
        assertEquals(emptySet<String>(), com.vidzy.app.engine.Latents.toDelete(ids.take(3), keep = 4))
    }

    @Test fun latentMetaNamesTheDecoderAndSettings() {
        val draft = Models.WAN21.presets.first { it.id == "draft" }
        val m = org.json.JSONObject(com.vidzy.app.engine.Latents.meta(Models.WAN21, draft, 42, com.vidzy.app.engine.WanSelfTest.mode("t1"), 1, "r1"))
        assertEquals("tae", m.getString("decoder"))   // the draft uses the tiny decoder
        assertEquals(256, m.getInt("width")); assertEquals(17, m.getInt("frames")); assertEquals(42L, m.getLong("seed"))
        assertEquals("t1", m.getString("engine_mode")); assertEquals(16, m.getInt("fps"))
        val normal = Models.WAN21.presets.first { it.id == "normal" }
        assertEquals("vae", org.json.JSONObject(com.vidzy.app.engine.Latents.meta(Models.WAN21, normal, 1, com.vidzy.app.engine.WanSelfTest.MODES[0], 6, "r2")).getString("decoder"))
    }
}

