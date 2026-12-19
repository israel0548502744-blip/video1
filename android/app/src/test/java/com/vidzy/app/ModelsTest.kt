package com.vidzy.app

import com.vidzy.app.engine.Availability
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
        for (m in listOf(Models.WAN21, Models.WAN22_5B)) for (p in m.presets) {
            // Wan 2.2 5B: 16x VAE and 2x2 patches -> multiples of 32; Wan 2.1: 8x VAE -> 16.
            val mult = if (m == Models.WAN22_5B) 32 else 16
            assertEquals("${m.id} ${p.id} width", 0, p.width % mult)
            assertEquals("${m.id} ${p.id} height", 0, p.height % mult)
            assertEquals("${m.id} ${p.id} frames 4n+1", 1, p.frames % 4)
        }
    }

    @Test fun wanPresetEngineOptionsAreWellFormed() {
        // Same format the native side parses: "key=t:value;..." with t in b, i, f, s.
        val item = Regex("[a-z_.]+=[bifs]:[^;]+")
        for (m in listOf(Models.WAN21, Models.WAN22_5B)) for (p in m.presets) {
            for (part in p.extras.split(';').filter { it.isNotEmpty() })
                assertTrue("${m.id} ${p.id} '$part'", item.matches(part))
            assertTrue("${m.id} ${p.id} threads", p.threads >= 0)
        }
        for (part in WanEngine.CONTEXT_EXTRAS.split(';').filter { it.isNotEmpty() })
            assertTrue("context '$part'", item.matches(part))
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
}
