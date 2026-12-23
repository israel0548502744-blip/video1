package com.vidzy.app

import com.vidzy.app.engine.Availability
import com.vidzy.app.engine.Backend
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.NewModels
import com.vidzy.app.engine.Packs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class NewModelsTest {
    @Test fun registeredOnceAndHiddenUntilReady() {
        assertEquals(Models.all.size, Models.all.map { it.id }.toSet().size)
        for (m in NewModels.all) {
            assertTrue(m.id, m in Models.all); assertEquals(Backend.NPU, m.backend)
            assertEquals(m.id, m.availability == Availability.DOWNLOAD, m in Models.creatable)
            assertTrue("${m.id} terms", m.terms.contains("LICENSE.txt"))
        }
    }

    /** Once the build session fills the file lists, they must hold everything the engines open. */
    @Test fun readyModelsHaveEveryFileTheEngineOpens() {
        for (v in NewModels.ltxVariants) Models.byId(v.id)!!.takeIf { it.files.isNotEmpty() }?.let { m ->
            val names = m.files.map { it.name }
            assertTrue("${m.id}: ${v.npuFiles + v.t5File - names.toSet()}", names.containsAll(v.npuFiles + v.t5File + "LICENSE.txt"))
        }
        NewModels.EDIT.takeIf { it.files.isNotEmpty() }?.let { m -> assertTrue(m.files.map { it.name }.containsAll(NewModels.EDIT_FILES + "LICENSE.txt")) }
        for (n in NewModels.LTX_LONG.npuFiles + NewModels.EDIT_FILES) assertEquals(n, Packs.safeName(n))
        // Both LTX sizes hold a v79/..chunk0.bin: their "checked" marks must not mix the files up.
        assertFalse(NewModels.LTX_LONG.npuFiles.any { it in NewModels.LTX_SHORT.npuFiles })
    }
}
