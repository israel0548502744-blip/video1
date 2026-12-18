package com.vidzy.app

import com.vidzy.app.engine.Availability
import com.vidzy.app.engine.Manifest
import com.vidzy.app.engine.Models
import com.vidzy.app.engine.Neodragon
import com.vidzy.app.engine.QnnDirectCache
import com.vidzy.app.engine.QnnNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Neodragon from Abraham's public Hugging Face build, run by the in-process QNN runner. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class NeodragonFilesTest {
    private val m = Models.NEODRAGON
    /** Every graph Neodragon.kt runs. */
    private val graphs = listOf("cliplp", "clipg", "distilt5f", "ctxadaptfp16", "clipl", "ssd1bunet", "ssd1bvaedec",
        "vaeenc", "mmdit_s0fs", "mmdit_s1fs", "mmdit_s2fs", "vaedecsn", "quicksrm2x")
    /** Every host file AppAssets, VideoStructure and the tokenizers read from the pack folder. */
    private val assets = listOf("pipeline_config.json", "ssd1b_addembed.ndw", "mmdit_temb.ndw", "video_structure.json",
        "video_structure.ndw", "clip_vocab.json", "clip_merges.txt", "t5_unigram.tsv")

    @Test fun downloadable() = assertEquals(Availability.DOWNLOAD, m.availability)

    @Test fun hasEveryGraphAndAsset() {
        val names = m.files.map { it.name }.toSet()
        for (g in graphs) assertTrue(g, QnnDirectCache.binName(g) in names)
        for (a in assets) assertTrue(a, a in names)
        assertEquals(graphs.size + assets.size, m.files.size)
        assertEquals(names.size, m.files.size)   // no duplicates
        for (s in Neodragon.STAGE_BIN) assertTrue(s, QnnDirectCache.binName(s) in names)
    }

    @Test fun weightsComeFirst() {
        val firstAsset = m.files.indexOfFirst { !it.name.endsWith(QnnDirectCache.SUFFIX) }
        assertEquals(graphs.size, firstAsset)
        assertTrue(m.files.drop(firstAsset).none { it.name.endsWith(QnnDirectCache.SUFFIX) })
    }

    @Test fun filesComeFromTheOneRepo() {
        for (f in m.files) {
            assertTrue(f.url, f.url.startsWith(Models.NEODRAGON_REPO + "/"))
            val path = f.url.removePrefix(Models.NEODRAGON_REPO + "/")
            assertEquals(f.url, if (f.name.endsWith(QnnDirectCache.SUFFIX)) f.name else "assets/${f.name}", path)
        }
    }

    @Test fun sizeIsAboutEightAndAHalfGigabytes() {
        val gb = m.totalBytes / 1e9
        assertTrue("$gb GB", gb in 8.0..9.0)
    }

    @Test fun manifestHasNoGraphsSoTheDirectRunnerIsUsed() {
        val man = Manifest.parse(m.manifestJson())
        assertTrue(man.graphs.isEmpty())
        assertEquals(m.files.size, man.files.size)
        // Files with no SHA-256 come back as null (size check only), the rest keep theirs.
        for ((spec, pf) in m.files.zip(man.files)) assertEquals(spec.sha256.ifEmpty { null }, pf.sha256)
    }

    @Test fun onlyTheSnapdragon8EliteIsAccepted() {
        assertNull(QnnNative.unsupportedChip("sm8750", "SM8750"))
        val why = QnnNative.unsupportedChip(null, "SM8650")
        assertNotNull(why)
        assertTrue(why!!.contains("SM8650"))
        assertTrue(why.contains("Snapdragon 8 Elite"))
    }

    @Test fun parsesTheRunnersTensorDescription() {
        val s = QnnNative.parseDescribe("vaedecsn", "vaedecsn_v79.bin",
            "in latent:1,16,1,40,64:562;in state_0:1,4,2,3:1032;out video:1,24,320,512:562;out nstate_0:1,4,2,3:1032;")
        assertEquals(listOf("latent", "state_0"), s.inputs.map { it.name })
        assertEquals(listOf("video", "nstate_0"), s.outputs.map { it.name })
        assertEquals(1 * 16 * 1 * 40 * 64, s.inputs[0].count)
        assertEquals(24 * 320 * 512, s.outputs[0].count)
        assertFalse(s.inputs[1].quantized)   // quantization is done in native code
    }

    @Test fun parsesAnEmptyDescription() {
        val s = QnnNative.parseDescribe("x", "x_v79.bin", "")
        assertTrue(s.inputs.isEmpty() && s.outputs.isEmpty())
    }
}
