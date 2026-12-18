package com.parvg.daylight.local

import android.content.ComponentCallbacks2
import android.content.Context
import android.net.Uri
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
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The Flash model running on this phone (Daylight Local).
 *
 * Setup: the GGUF is not in the APK (that made it 2.2 GB, and every update needed that much free space again). The
 * tester is given the file separately and chooses it once in the assistant; it is copied into no-backup storage in one
 * pass that also hashes it, checked against the size and SHA-256 pinned at build time, and renamed into place. The
 * stored name depends only on the hash, so an update of the app keeps a model that is already in place.
 *
 * Memory: the model is loaded (mmap) when the assistant window opens and freed 60 s after it closes, on
 * onTrimMemory, and as soon as the app leaves the foreground. It is never kept loaded in the background.
 */
internal class LocalFlash private constructor(private val app: Context) {

    sealed interface Setup {
        /** No model yet: the assistant asks the person to choose the file they were given. */
        data object NeedsFile : Setup
        /** Copying and hashing the chosen file; [fraction] 0..1. */
        data class Copying(val fraction: Float) : Setup
        data class NoSpace(val neededBytes: Long, val freeBytes: Long) : Setup
        data class Failed(val message: String) : Setup
        data object Ready : Setup
    }

    enum class Load { UNLOADED, LOADING, LOADED, FAILED }

    private val _setup = MutableStateFlow<Setup>(Setup.NeedsFile)
    val setup: StateFlow<Setup> = _setup.asStateFlow()
    private val _load = MutableStateFlow(Load.UNLOADED)
    val load: StateFlow<Load> = _load.asStateFlow()
    private val _added = MutableStateFlow(false)
    /** True once a file was added in this run, so the window can say the downloaded copy may be deleted. */
    val added: StateFlow<Boolean> = _added.asStateFlow()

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
    private val dir = File(app.noBackupFilesDir, "model")

    init {
        val dev = File(dir, DEV_MODEL)
        val expected = BuildConfig.MODEL_SHA256.lowercase()
        modelFile = when {
            // Development only: a debuggable build accepts a model pushed with run-as.
            BuildConfig.DEBUG && dev.isFile -> dev
            expected.isNotEmpty() -> finalFile(expected).takeIf { isInPlace(expected) }
            // A build with no pinned model (debug) takes whichever model was added last.
            else -> dir.listFiles { f -> f.name.endsWith(".ok") }?.maxByOrNull { it.lastModified() }
                ?.readText()?.trim()?.takeIf { isInPlace(it) }?.let(::finalFile)
        }
        if (modelFile != null) _setup.value = Setup.Ready
    }

    // ---- Setup ---------------------------------------------------------------------------------------------

    private fun tag(sha: String) = "flash-" + sha.take(12)
    private fun finalFile(sha: String) = File(dir, tag(sha) + ".gguf")
    private fun okFile(sha: String) = File(dir, tag(sha) + ".ok")
    /** The model for [sha] was copied and checked before (by this build or an earlier one, which used the same names). */
    private fun isInPlace(sha: String) = finalFile(sha).isFile && okFile(sha).isFile && okFile(sha).readText().trim() == sha &&
        (BuildConfig.MODEL_SIZE <= 0 || finalFile(sha).length() == BuildConfig.MODEL_SIZE)

    /** Copies the file the person chose into place, checking it as it goes. One import at a time; choosing again retries. */
    fun importFrom(uri: Uri) {
        if (setupJob?.isActive == true) return
        _setup.value = Setup.Copying(0f)
        setupJob = scope.launch {
            val temp = File(dir, "import.part")
            try {
                import(uri, temp)
            } catch (e: CancellationException) {
                temp.delete()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "import failed: ${e.javaClass.simpleName}")
                temp.delete()
                _setup.value = Setup.Failed("Couldn’t add the model file. Choose it again.")
            }
        }
    }

    private fun import(uri: Uri, temp: File) {
        val resolver = app.contentResolver
        val expectedSize = BuildConfig.MODEL_SIZE
        val expectedSha = BuildConfig.MODEL_SHA256.lowercase()
        // The size is known before copying, so a wrong pick (a photo, the APK, an older model) fails at once.
        val size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize }?.takeIf { it > 0 } ?: -1L
        if (expectedSize > 0 && size >= 0 && size != expectedSize) return wrongFile()
        val total = if (expectedSize > 0) expectedSize else size
        dir.mkdirs()
        // Anything else in the folder is an older model or a broken copy: it only takes space.
        dir.listFiles()?.filter { it.name != DEV_MODEL }?.forEach { it.delete() }
        val need = (if (total > 0) total else 0L) + MARGIN
        val free = StatFs(dir.path).availableBytes
        if (free < need) {
            _setup.value = Setup.NoSpace(need, free)
            return
        }
        val started = SystemClock.elapsedRealtime()
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        var magic = true
        resolver.openInputStream(uri)?.use { input ->
            temp.outputStream().use { out ->
                val buffer = ByteArray(4 shl 20)
                var shown = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (written == 0L) magic = n >= 4 && String(buffer, 0, 4, Charsets.US_ASCII) == "GGUF"
                    if (!magic) break
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    written += n
                    if (expectedSize > 0 && written > expectedSize) break
                    if (total > 0 && written - shown >= PROGRESS_STEP) {
                        shown = written
                        _setup.value = Setup.Copying((written.toFloat() / total).coerceAtMost(1f))
                    }
                }
                out.fd.sync()
            }
        } ?: throw IOException("can't open the file")
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (!magic || written == 0L || (expectedSize > 0 && written != expectedSize) ||
            (expectedSha.isNotEmpty() && sha != expectedSha)) {
            temp.delete()
            return wrongFile()
        }
        if (!temp.renameTo(finalFile(sha))) throw IOException("rename failed")
        writeAtomically(okFile(sha), sha)
        Log.i(TAG, "model added in ${(SystemClock.elapsedRealtime() - started) / 1000.0}s")
        modelFile = finalFile(sha)
        _added.value = true
        _setup.value = Setup.Ready
        if (windowOpen && foreground) preload()
    }

    private fun wrongFile() {
        val name = BuildConfig.MODEL_NAME.ifEmpty { "the Flash model file" }
        _setup.value = Setup.Failed("That isn’t the right model file. Choose $name.")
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
        private const val DEV_MODEL = "dev.gguf"
        /** Room kept free beyond the model itself, so adding it never fills the phone to the last byte. */
        const val MARGIN = 200L shl 20
        private const val PROGRESS_STEP = 16L shl 20
        /** Copy weights into the CPU backend's faster layout (more RAM) instead of using them straight from mmap. */
        private const val REPACK = false

        @Volatile private var instance: LocalFlash? = null
        fun get(context: Context): LocalFlash = instance ?: synchronized(this) {
            instance ?: LocalFlash(context.applicationContext).also { instance = it }
        }
        /** Tests only: forget the instance, so the next [get] reads the model folder again. */
        @androidx.annotation.VisibleForTesting internal fun reset() = synchronized(this) { instance = null }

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
