package com.vidzy.app

import com.vidzy.app.engine.Gpu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GpuTest {
    @Test fun backendOptions() {
        assertEquals("backend=s:diffusion=GPUOpenCL,te=cpu,vae=cpu", Gpu.backendExtra("GPUOpenCL"))
        assertEquals("backend=s:cpu", Gpu.backendExtra(null))
    }

    @Test fun extrasJoinSkippingEmpty() {
        assertEquals("backend=s:cpu", Gpu.withExtra("", "backend=s:cpu"))
        assertEquals("a=b:1;backend=s:cpu", Gpu.withExtra("a=b:1", "backend=s:cpu"))
        assertEquals("a=b:1", Gpu.withExtra("a=b:1", ""))
        assertEquals("", Gpu.withExtra("", ""))
    }

    @Test fun findsOnlyGpuDevices() {
        assertEquals(listOf("GPUOpenCL"), Gpu.gpuDevices("CPU\tCPU\nGPUOpenCL\tQUALCOMM Adreno(TM) 830\n"))
        assertEquals(emptyList<String>(), Gpu.gpuDevices("CPU\tCPU\n"))
        assertEquals(emptyList<String>(), Gpu.gpuDevices(""))
    }

    @Test fun guardLeavesMarkerOnlyWhileWorking() {
        val dir = Files.createTempDirectory("gpu").toFile()
        val marker = File(dir, "gpu_in_use")
        val g = Gpu.Guard(marker)
        assertEquals(42, g.around("generate") { assertTrue(marker.exists()); 42 })
        assertFalse(marker.exists())
        assertNull(g.takeCrash())
        // A body that throws still clears the marker.
        runCatching { g.around("create") { throw IllegalStateException("x") } }
        assertFalse(marker.exists())
        dir.deleteRecursively()
    }

    @Test fun guardReportsACrashOnce() {
        val dir = Files.createTempDirectory("gpu").toFile()
        val marker = File(dir, "gpu_in_use").apply { writeText("generate on GPUOpenCL") }
        val g = Gpu.Guard(marker)
        assertEquals("generate on GPUOpenCL", g.takeCrash())
        assertNull(g.takeCrash())
        dir.deleteRecursively()
    }
}
