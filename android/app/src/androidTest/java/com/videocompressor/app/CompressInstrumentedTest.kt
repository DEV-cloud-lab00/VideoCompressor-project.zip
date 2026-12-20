package com.videocompressor.app

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs the real Rust + MediaCodec pipeline on a sample video (assets/sample.mp4, generated
 * by CI with ffmpeg). Run: ./gradlew connectedDebugAndroidTest on a device/emulator.
 */
@RunWith(AndroidJUnit4::class)
class CompressInstrumentedTest {

    private fun sample(): File {
        val inst = InstrumentationRegistry.getInstrumentation()
        val f = File(inst.targetContext.cacheDir, "sample.mp4")
        inst.context.assets.open("sample.mp4").use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    @Test
    fun nativeLibraryLoads() {
        assertTrue(NativeBridge.nativeVersion().isNotEmpty())
    }

    @Test
    fun balancedPresetShrinksSampleAndOutputIsValid() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val src = sample()
        val pfd = ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY)
        val probe = Parse.probe(NativeBridge.nativeProbeAndPlan(pfd.fd, src.length())).getOrThrow()
        assertEquals(6, probe.presets.size)
        val preset = probe.presets.first { it.id == "balanced" }

        val out = File(ctx.cacheDir, "out_test.mp4").also { it.delete() }
        var last = -1
        val res = Parse.result(
            NativeBridge.nativeCompress(pfd.fd, src.length(), out.path, preset.planJson) { last = it },
        )
        pfd.close()

        assertTrue("compress failed: ${res.error}", res.ok)
        assertEquals(100, last)
        assertTrue("output ${out.length()} not smaller than input ${src.length()}", out.length() in 1 until src.length())
        assertNull(Storage.verifyOutput(out, probe.source.durationMs))
    }

    @Test
    fun cancelStopsTheJob() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val src = sample()
        val pfd = ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY)
        val probe = Parse.probe(NativeBridge.nativeProbeAndPlan(pfd.fd, src.length())).getOrThrow()
        val out = File(ctx.cacheDir, "out_cancel.mp4")
        val res = Parse.result(
            NativeBridge.nativeCompress(pfd.fd, src.length(), out.path, probe.presets[0].planJson) { NativeBridge.nativeCancel() },
        )
        pfd.close()
        assertTrue(res.cancelled)
        out.delete()
    }
}
