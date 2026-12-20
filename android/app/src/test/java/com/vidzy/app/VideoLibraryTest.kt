package com.vidzy.app

import com.vidzy.app.engine.VideoLibrary
import com.vidzy.app.log.RunRec
import com.vidzy.app.log.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoLibraryTest {
    private fun run(prompt: String?) = RunRec("r1", 0, "generate", "wan21", mapOf("prompt" to prompt), Status.OK, 0, null, null,
        emptyList(), 0, 0, 0, 0, 0, false)

    @Test fun promptFromRunKeepsRealText() = assertEquals("a fox", VideoLibrary.promptFromRun(run("a fox")))
    @Test fun promptFromRunSkipsHashedPrompt() = assertNull(VideoLibrary.promptFromRun(run("len=12 hash=ab12cd34")))
    @Test fun promptFromRunNoRun() = assertNull(VideoLibrary.promptFromRun(null))

    @Test fun imagesAreMediaWithTheirOwnType() {
        val dir = java.nio.file.Files.createTempDirectory("lib").toFile()
        val png = java.io.File(dir, "r1.png").apply { writeBytes(ByteArray(10)) }
        val mp4 = java.io.File(dir, "r2.mp4").apply { writeBytes(ByteArray(10)) }
        val json = java.io.File(dir, "r1.json").apply { writeText("{}") }
        val part = java.io.File(dir, "r3.png.part").apply { writeBytes(ByteArray(10)) }
        val empty = java.io.File(dir, "r4.png").apply { createNewFile() }
        assertEquals(true, VideoLibrary.isImage(png)); assertEquals(false, VideoLibrary.isImage(mp4))
        assertEquals("image/png", VideoLibrary.mime(png)); assertEquals("video/mp4", VideoLibrary.mime(mp4))
        assertEquals(listOf("r1.png", "r2.mp4"), dir.listFiles()!!.filter { VideoLibrary.isMedia(it) }.map { it.name }.sorted())
        assertEquals("r1.json", VideoLibrary.metaFile(png).name)
        listOf(json, part, empty).forEach { assertEquals(false, VideoLibrary.isMedia(it)) }
        dir.deleteRecursively()
    }

    @Test fun imageStepsCoverEveryImageStage() {
        val steps = com.vidzy.app.engine.Neodragon.IMAGE_STEPS.map { it.first }
        assertEquals(listOf("text", "frame", "upscale", "save"), steps)
        assertEquals(true, com.vidzy.app.ui.imageDetail(com.vidzy.app.engine.Quality.NORMAL).contains("פי 2"))
    }
}
