package com.parvg.daylight.local

import android.app.Application
import android.net.Uri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File

/**
 * The model is a separate file the tester chooses. A debug build pins no hash, so any GGUF is accepted; anything
 * else is refused without being kept. Release builds also check the pinned size and SHA-256 (same code path).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class LocalFlashImportTest {
    private lateinit var app: Application

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        LocalFlash.reset()
        // Robolectric reports no free space unless told otherwise: give the model folder 4 GB.
        val dir = File(app.noBackupFilesDir, "model").apply { mkdirs() }
        ShadowStatFs.registerStats(dir, 1_048_576, 1_048_576, 1_048_576)
    }

    @After fun tearDown() = LocalFlash.reset()

    private fun file(name: String, bytes: ByteArray) = File(app.cacheDir, name).apply { writeBytes(bytes) }

    private fun LocalFlash.awaitSettled(): LocalFlash.Setup {
        repeat(200) {
            val s = setup.value
            if (s !is LocalFlash.Setup.Copying) return s
            Thread.sleep(25)
        }
        return setup.value
    }

    @Test fun startsAskingForTheFile() {
        assertEquals(LocalFlash.Setup.NeedsFile, LocalFlash.get(app).setup.value)
    }

    @Test fun aGgufFileIsAddedAndSurvivesARestart() {
        val flash = LocalFlash.get(app)
        flash.importFrom(Uri.fromFile(file("flash.gguf", "GGUF".toByteArray() + ByteArray(64 * 1024) { it.toByte() })))
        assertEquals(LocalFlash.Setup.Ready, flash.awaitSettled())
        assertTrue(flash.added.value)
        val kept = File(app.noBackupFilesDir, "model").listFiles()!!.map { it.name }
        assertTrue(kept.toString(), kept.any { it.startsWith("flash-") && it.endsWith(".gguf") })
        assertFalse(kept.contains("import.part"))
        // A new process finds the model already in place and doesn't ask again.
        LocalFlash.reset()
        assertEquals(LocalFlash.Setup.Ready, LocalFlash.get(app).setup.value)
    }

    @Test fun aFileThatIsNotAModelIsRefusedAndNotKept() {
        val flash = LocalFlash.get(app)
        flash.importFrom(Uri.fromFile(file("photo.jpg", byteArrayOf(-1, -40, -1, -32) + ByteArray(1024))))
        val result = flash.awaitSettled()
        assertTrue(result.toString(), result is LocalFlash.Setup.Failed && "right model file" in result.message)
        assertTrue(File(app.noBackupFilesDir, "model").listFiles().orEmpty().none { it.name.endsWith(".gguf") || it.name == "import.part" })
    }
}
