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
}
