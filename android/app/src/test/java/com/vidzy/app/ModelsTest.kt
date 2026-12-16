package com.vidzy.app

import com.vidzy.app.engine.Availability
import com.vidzy.app.engine.Manifest
import com.vidzy.app.engine.Models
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
                assertTrue(f.name, Regex("[0-9a-f]{64}").matches(f.sha256))
                assertTrue(f.name, f.url.startsWith("https://"))
            }
            assertTrue(m.id, m.presets.isNotEmpty())
        }
    }

    @Test fun wanPresetsFitTheModel() {
        for (p in Models.WAN21.presets) {
            assertEquals("${p.id} width", 0, p.width % 16)
            assertEquals("${p.id} height", 0, p.height % 16)
            assertEquals("${p.id} frames 4n+1", 1, p.frames % 4)
        }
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
