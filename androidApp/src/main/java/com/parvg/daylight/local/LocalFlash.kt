package com.parvg.daylight.local

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.AssetManager
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.parvg.daylight.BuildConfig
import daylight.store.AssistantBackend
import daylight.store.AssistantBackendError
import daylight.store.AssistantBackendException
import daylight.store.AssistantTier
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The Flash model running on this phone (Daylight Local).
 *
 * Setup: the GGUF ships inside the APK as uncompressed asset parts (an asset can't be mmapped and one file is over
 * 2 GiB). On first launch the parts are joined into no-backup storage, checked against the SHA-256 baked in at build
 * time, and renamed into place. A killed copy resumes at the last finished part.
 *
 * Memory: the model is loaded (mmap) when the assistant window opens and freed 60 s after it closes, on
 * onTrimMemory, and as soon as the app leaves the foreground. It is never kept loaded in the background.
 */
internal class LocalFlash private constructor(private val app: Context) {

    sealed interface Setup {
        /** This build carries no model (debug builds, unless one was pushed for development). */
        data object NotBundled : Setup
        data object Waiting : Setup
        /** Joining the parts; [fraction] of the whole setup, 0..1. */
        data class Copying(val fraction: Float) : Setup
        data class Checking(val fraction: Float) : Setup
        data class NoSpace(val neededBytes: Long, val freeBytes: Long) : Setup
        data class Failed(val message: String) : Setup
        data object Ready : Setup
    }

    enum class Load { UNLOADED, LOADING, LOADED, FAILED }

    private class Part(val path: String, val size: Long)
    private class Manifest(val size: Long, val sha256: String, val parts: List<Part>)

    private val _setup = MutableStateFlow<Setup>(Setup.Waiting)
    val setup: StateFlow<Setup> = _setup.asStateFlow()
    private val _load = MutableStateFlow(Load.UNLOADED)
    val load: StateFlow<Load> = _load.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Guards [handle] and every native call: one load, count or generation at a time. */
    private val lock = ReentrantLock()
    private var handle = 0L
    private var setupJob: Job? = null
    private var unloadJob: Job? = null
    @Volatile private var modelFile: File? = null
    @Volatile private var windowOpen = false
    @Volatile private var foreground = true
    /** Bumped whenever the model should go away; a generation started under an older value stops. */
    private val epoch = AtomicInteger()
    private val manifest: Manifest? = readManifest()
    private val dir = File(app.noBackupFilesDir, "model")

    init {
        val dev = File(dir, DEV_MODEL)
        when {
            // Development only: a debuggable build carries no model, but one can be pushed with run-as.
            BuildConfig.DEBUG && dev.isFile -> { modelFile = dev; _setup.value = Setup.Ready }
            manifest == null -> _setup.value = Setup.NotBundled
            else -> files(manifest).let { f ->
                if (f.final.length() == manifest.size && f.ok.isFile && f.ok.readText().trim() == manifest.sha256) {
                    modelFile = f.final
                    _setup.value = Setup.Ready
                }
            }
        }
    }

    // ---- Setup ---------------------------------------------------------------------------------------------

    private class Files(val final: File, val ok: File, val temp: File, val progress: File)
    private fun files(m: Manifest): Files {
        val tag = "flash-" + m.sha256.take(12)
        return Files(File(dir, "$tag.gguf"), File(dir, "$tag.ok"), File(dir, "$tag.part"), File(dir, "$tag.progress"))
    }

    private fun readManifest(): Manifest? = try {
        val props = Properties().apply { app.assets.open(MANIFEST).use { load(it) } }
        val count = props.getProperty("parts").toInt()
        Manifest(props.getProperty("size").toLong(), props.getProperty("sha256").trim().lowercase(),
            (0 until count).map { i ->
                val (path, size) = props.getProperty("part.$i").split(':')
                Part(path, size.toLong())
            })
    } catch (_: Exception) { null }

    /** Joins the model into place if it isn't yet. Safe to call again (Retry); one copy runs at a time. */
    fun startSetup() {
        val m = manifest ?: return
        if (_setup.value == Setup.Ready || setupJob?.isActive == true) return
        _setup.value = Setup.Waiting
        setupJob = scope.launch {
            try {
                install(m)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "setup failed: ${e.javaClass.simpleName}")
                val free = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
                val need = m.size + MARGIN - files(m).temp.length()
                _setup.value = if (free < need) Setup.NoSpace(need, free)
                    else Setup.Failed("Couldn’t set up the assistant. Try again.")
            }
        }
    }

    private fun install(m: Manifest) {
        dir.mkdirs()
        val f = files(m)
        // Anything else in the folder is an older model (or a broken copy of one): it only takes space.
        dir.listFiles()?.filter { it.name != DEV_MODEL && !it.name.startsWith(f.final.nameWithoutExtension) }?.forEach { it.delete() }

        var done = if (f.temp.isFile) f.progress.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: 0 else 0
        if (done !in 0..m.parts.size) done = 0
        var doneBytes = m.parts.take(done).sumOf { it.size }
        if (f.temp.length() < doneBytes) { done = 0; doneBytes = 0 }

        val need = m.size - doneBytes + MARGIN
        val free = StatFs(dir.path).availableBytes
        if (free < need) {
            _setup.value = Setup.NoSpace(need, free)
            return
        }
        val started = SystemClock.elapsedRealtime()
        _setup.value = Setup.Copying(COPY_SHARE * doneBytes / m.size)
        RandomAccessFile(f.temp, "rw").use { out ->
            // A part that was being written when the app was killed is dropped and written again.
            out.setLength(doneBytes)
            out.seek(doneBytes)
            val buffer = ByteArray(1 shl 20)
            var written = doneBytes
            var shown = 0L
            for (i in done until m.parts.size) {
                val part = m.parts[i]
                var copied = 0L
                app.assets.open(part.path, AssetManager.ACCESS_STREAMING).use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        copied += n
                        written += n
                        if (written - shown >= PROGRESS_STEP) {
                            shown = written
                            _setup.value = Setup.Copying(COPY_SHARE * written / m.size)
                        }
                    }
                }
                if (copied != part.size) throw IOException("part $i is ${copied} bytes, expected ${part.size}")
                out.fd.sync()
                writeAtomically(f.progress, (i + 1).toString())
            }
        }
        val copiedAt = SystemClock.elapsedRealtime()
        _setup.value = Setup.Checking(COPY_SHARE)
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(f.temp).use { input ->
            val buffer = ByteArray(4 shl 20)
            var read = 0L
            var shown = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
                read += n
                if (read - shown >= PROGRESS_STEP) {
                    shown = read
                    _setup.value = Setup.Checking(COPY_SHARE + (1 - COPY_SHARE) * read / m.size)
                }
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (hash != m.sha256 || f.temp.length() != m.size) {
            f.temp.delete()
            f.progress.delete()
            _setup.value = Setup.Failed("The assistant files didn’t check out. Try again.")
            return
        }
        if (!f.temp.renameTo(f.final)) throw IOException("rename failed")
        writeAtomically(f.ok, m.sha256)
        f.progress.delete()
        Log.i(TAG, "setup done: copy ${(copiedAt - started) / 1000.0}s, check ${(SystemClock.elapsedRealtime() - copiedAt) / 1000.0}s")
        modelFile = f.final
        _setup.value = Setup.Ready
        if (windowOpen && foreground) preload()
    }

    private fun writeAtomically(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.outputStream().use { it.write(text.toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(target)) throw IOException("rename failed")
    }

    // ---- Lifecycle -----------------------------------------------------------------------------------------

    fun windowOpened() {
        windowOpen = true
        unloadJob?.cancel()
        if (foreground) preload()
    }

    fun windowClosed() {
        windowOpen = false
        unloadJob?.cancel()
        unloadJob = scope.launch {
            delay(IDLE_UNLOAD_MS)
            release(force = false)
        }
    }

    fun onForeground() {
        foreground = true
        if (windowOpen) preload()
    }

    fun onBackground() {
        foreground = false
        unloadJob?.cancel()
        release(force = true)
    }

    fun onTrimMemory(@Suppress("UNUSED_PARAMETER") level: Int) {
        // From API 34 only UI_HIDDEN and BACKGROUND arrive, both with no window on screen.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || !windowOpen) release(force = true)
    }

    private fun preload() {
        if (_setup.value != Setup.Ready) return
        scope.launch { ensureLoaded() }
    }

    /** Stops a generation in progress and frees the model, unless the window is open again by then. */
    private fun release(force: Boolean) {
        epoch.incrementAndGet()
        if (lock.isLocked) runCatching { LlamaBridge.nativeAbort() }
        scope.launch {
            lock.withLock {
                if (handle == 0L || (!force && windowOpen && foreground)) return@withLock
                LlamaBridge.nativeFree(handle)
                handle = 0L
                _load.value = Load.UNLOADED
                Log.i(TAG, "model freed")
            }
        }
    }

    /** Loads the model if it isn't loaded. False when it isn't set up, the app is in the background, or loading failed. */
    fun ensureLoaded(): Boolean = lock.withLock {
        if (handle != 0L) return true
        val file = modelFile ?: return false
        if (!foreground) return false
        _load.value = Load.LOADING
        val started = SystemClock.elapsedRealtime()
        handle = try {
            LlamaBridge.init(app.applicationInfo.nativeLibraryDir)
            LlamaBridge.nativeLoad(file.path, WINDOW, threads(), REPACK)
        } catch (e: Throwable) {
            Log.w(TAG, "load failed: ${e.javaClass.simpleName}")
            0L
        }
        _load.value = if (handle != 0L) Load.LOADED else Load.FAILED
        Log.i(TAG, "load ${if (handle != 0L) "ok" else "failed"} in ${SystemClock.elapsedRealtime() - started} ms")
        handle != 0L
    }

    private fun threads() = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    // ---- Inference -----------------------------------------------------------------------------------------

    fun count(prompt: String): Int = lock.withLock {
        if (handle == 0L) throw AssistantBackendException(AssistantBackendError.UNAVAILABLE)
        val n = LlamaBridge.nativeCount(handle, prompt.encodeToByteArray())
        if (n < 0) throw AssistantBackendException(AssistantBackendError.FAILED)
        n
    }

    fun generate(prompt: String, grammar: String, onDelta: (String) -> Unit): String = lock.withLock {
        val started = epoch.get()
        if (handle == 0L || !foreground) throw AssistantBackendException(AssistantBackendError.UNAVAILABLE)
        val bytes = prompt.encodeToByteArray()
        val tokens = LlamaBridge.nativeCount(handle, bytes)
        if (tokens < 0) throw AssistantBackendException(AssistantBackendError.FAILED)
        if (tokens >= WINDOW) throw AssistantBackendException(AssistantBackendError.LIMIT)
        val reply = ByteArrayOutputStream()
        val tail = ByteArrayOutputStream()
        val sink = PieceSink { piece ->
            reply.write(piece)
            tail.write(piece)
            val pending = tail.toByteArray()
            val cut = completeUtf8(pending)
            if (cut > 0) {
                onDelta(String(pending, 0, cut, Charsets.UTF_8))
                tail.reset()
                tail.write(pending, cut, pending.size - cut)
            }
            epoch.get() == started
        }
        when (LlamaBridge.nativeGenerate(handle, bytes, grammar.encodeToByteArray(), WINDOW - tokens, sink)) {
            LlamaBridge.OK -> reply.toString(Charsets.UTF_8.name())
            LlamaBridge.LIMIT -> throw AssistantBackendException(AssistantBackendError.LIMIT)
            LlamaBridge.CANCELLED -> throw AssistantBackendException(AssistantBackendError.UNAVAILABLE)
            else -> throw AssistantBackendException(AssistantBackendError.FAILED)
        }
    }

    companion object {
        private const val TAG = "DaylightLLM"
        const val WINDOW = 1024
        const val IDLE_UNLOAD_MS = 60_000L
        private const val MANIFEST = "model/flash.manifest"
        private const val DEV_MODEL = "dev.gguf"
        /** Room kept free beyond the model itself, so setup never fills the phone to the last byte. */
        const val MARGIN = 200L shl 20
        private const val PROGRESS_STEP = 16L shl 20
        private const val COPY_SHARE = .8f
        /** Copy weights into the CPU backend's faster layout (more RAM) instead of using them straight from mmap. */
        private const val REPACK = false

        @Volatile private var instance: LocalFlash? = null
        fun get(context: Context): LocalFlash = instance ?: synchronized(this) {
            instance ?: LocalFlash(context.applicationContext).also { instance = it }
        }

        /** Length of the longest prefix of [bytes] that doesn't end inside a UTF-8 character. */
        internal fun completeUtf8(bytes: ByteArray): Int {
            val size = bytes.size
            var i = size - 1
            // Walk back over continuation bytes (10xxxxxx) to the lead byte of the last character.
            while (i >= 0 && size - i <= 4 && (bytes[i].toInt() and 0xC0) == 0x80) i--
            if (i < 0 || size - i > 4) return size
            val lead = bytes[i].toInt() and 0xFF
            val length = when {
                lead < 0x80 -> 1
                lead >= 0xF0 -> 4
                lead >= 0xE0 -> 3
                lead >= 0xC0 -> 2
                else -> 1
            }
            return if (i + length > size) i else size
        }
    }
}

/** [AssistantBackend] over [LocalFlash]: Flash only, nothing leaves the device. */
internal class LocalFlashBackend(private val flash: LocalFlash) : AssistantBackend {
    override val local: Boolean get() = true

    override fun available(tier: AssistantTier): Boolean = tier == AssistantTier.FLASH && flash.ensureLoaded()

    override fun count(tier: AssistantTier, prompt: String): Int {
        if (tier != AssistantTier.FLASH) throw AssistantBackendException(AssistantBackendError.UNAVAILABLE)
        return flash.count(prompt)
    }

    override fun generate(tier: AssistantTier, prompt: String, grammar: String, onDelta: (String) -> Unit): String {
        if (tier != AssistantTier.FLASH) throw AssistantBackendException(AssistantBackendError.UNAVAILABLE)
        return flash.generate(prompt, grammar, onDelta)
    }
}
