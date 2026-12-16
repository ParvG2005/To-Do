package com.parvg.daylight

import android.os.Debug
import android.os.SystemClock.elapsedRealtime
import android.util.Log
import com.google.ai.edge.litertlm.*
import daylight.store.androidSnapshot
import daylight.store.openStore
import java.io.BufferedReader
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Local-only demo APK. The base app, backup and model never share a package. */
class CheckpointApp : DaylightApp(), LocalPreview {
    @Volatile var completedDecodes = 0
        private set
    @Volatile var successfulInferences = 0
        private set
    private val apiKeyFile get() = File(filesDir, "preview-api.key")
    private val weights get() = File(filesDir, "model.litertlm")
    private val counter by lazy { QwenCounter(File(filesDir, "tokenizer.json")) }
    private val engine by lazy {
        Engine(EngineConfig(modelPath = weights.absolutePath, backend = Backend.CPU(threadCount = 3),
            maxNumTokens = 1024, cacheDir = cacheDir.absolutePath)).also { it.initialize() }
    }

    override fun onCreate() {
        super.onCreate()
        if (!apiKeyFile.exists() && !weights.isFile) return
        ProPreview(this).apply { activate(ProPlan.MONTH); setHidden(false) }
        val seed = File(filesDir, "seed-once")
        if (seed.isFile && openStore(this).androidSnapshot().tasks.isEmpty()) {
            val bytes = File(filesDir, "grad-student-public.daylight").readBytes()
            val data = Base64.getEncoder().encodeToString(bytes)
            check(JSONObject(openStore(this).restoreBackup(data, true)).getBoolean("ok"))
            seed.delete()
        }
    }

    private fun render(messages: String): String {
        val turns = JSONArray(messages)
        require(turns.length() == 2)
        return buildString {
            for (i in 0..1) {
                val turn = turns.getJSONObject(i)
                append("<|im_start|>").append(turn.getString("role")).append('\n')
                append(turn.getString("content")).append("<|im_end|>\n")
            }
            append("<|im_start|>assistant\n<think>\n\n</think>\n\n")
        }
    }

    // adb reverse forwards this loopback port to the Mac. Never retry an API
    // request against another host or silently substitute the on-device model.
    private fun <T> post(path: String, key: String, prompt: String, read: (BufferedReader) -> T): T {
        val data = JSONObject().put("prompt", prompt).toString().toByteArray(Charsets.UTF_8)
        val connection = URL("http://127.0.0.1:18793/$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5_000
            connection.readTimeout = if (path == "count") 10_000 else 90_000
            connection.requestMethod = "POST"
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(prompt.toByteArray(Charsets.UTF_8))
            connection.setRequestProperty("X-Daylight-Prompt-SHA256", Base64.getEncoder().encodeToString(digest))
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(data.size)
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Cache-Control", "no-store")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.outputStream.use { it.write(data) }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                connection.errorStream?.bufferedReader()?.use { reader ->
                    reader.readLine()?.let { checkApiError(JSONObject(it), path) }
                }
                throw PreviewUnavailable(false)
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use(read)
        } finally {
            connection.disconnect()
        }
    }

    private fun checkApiError(event: JSONObject, path: String) {
        if (event.has("error")) {
            val limit = event.optString("error") == "limit"
            throw PreviewUnavailable(tooLong = limit && path == "count", duringReply = limit && path == "generate")
        }
    }

    private fun apiCount(key: String, prompt: String): Int = post("count", key, prompt) { reader ->
        val result = JSONObject(reader.readText())
        checkApiError(result, "count")
        val tokens = result.get("count")
        require(tokens is Int && tokens > 0)
        tokens
    }

    private fun apiGenerate(key: String, prompt: String, onDelta: (String) -> Unit) {
        val deadline = elapsedRealtime() + 100_000
        post("generate", key, prompt) { reader ->
            var length = 0
            while (true) {
                val line = reader.readLine() ?: throw PreviewUnavailable(false)
                check(elapsedRealtime() < deadline)
                val event = JSONObject(line)
                checkApiError(event, "generate")
                require(event.length() == 1)
                if (event.opt("done") == true) {
                    require(length > 0)
                    break
                }
                val delta = event.get("delta") as String
                length += delta.length
                require(length <= 32_768)
                onDelta(delta)
            }
        }
    }

    private fun nativeGenerate(
        prompt: String, count: Int, start: Long, raw: StringBuilder,
        firstToken: () -> Long, onDelta: (String) -> Unit
    ) {
        var error: Throwable? = null
        val latch = CountDownLatch(1)
        try {
            engine.createSession(SessionConfig(SamplerConfig(1, 1.0, 0.0, 42))).use { session ->
                session.generateContentStream(listOf(InputData.Text(prompt)), object : ResponseCallback {
                    override fun onNext(response: String) {
                        onDelta(response)
                    }
                    override fun onDone() { latch.countDown() }
                    override fun onError(throwable: Throwable) { error = throwable; latch.countDown() }
                })
                if (!latch.await(100, TimeUnit.SECONDS)) {
                    session.cancelProcess()
                    error("Timed out")
                }
                error?.let { throw it }
            }
        } catch (e: Exception) {
            val generated = counter.count(raw.toString())
            if (raw.isNotEmpty() && count + generated >= 1024) {
                Log.i("Checkpoint", "Reply limit input=$count output=$generated firstMs=${firstToken()-start} pssMiB=${Debug.getPss()/1024}")
                throw PreviewUnavailable(tooLong = false, duringReply = true)
            }
            Log.w("Checkpoint", "Runtime ${e.javaClass.simpleName} input=$count output=$generated")
            throw e
        }
    }

    @Synchronized override fun preview(model: Planner, text: String): String {
        val store = model.store
        val key = apiKeyFile.takeIf { it.exists() }?.readText()?.trim()
        if (key == null && !weights.isFile) return store.assistantPreview(text)
        if (key != null && (key.isEmpty() || key.any { it.code !in 33..126 })) throw PreviewUnavailable(false)
        val start = elapsedRealtime()
        var count = 0
        val messages = store.assistantModelMessages(text, 192) {
            val prompt = render(it)
            count = if (key != null) apiCount(key, prompt) else counter.count(prompt)
            count
        }
        if (messages == "[]") {
            Log.i("Checkpoint", "No inference, input tokens=$count")
            throw PreviewUnavailable(count > 832)
        }
        val raw = StringBuilder()
        var first = 0L
        val onDelta: (String) -> Unit = { delta ->
            if (first == 0L && delta.isNotEmpty()) first = elapsedRealtime()
            raw.append(delta)
        }
        val prompt = render(messages)
        if (key == null) {
            nativeGenerate(prompt, count, start, raw, { first }, onDelta)
        } else {
            try {
                apiGenerate(key, prompt, onDelta)
            } catch (e: PreviewUnavailable) {
                if (e.duringReply) {
                    val firstMs = if (first == 0L) 0 else first - start
                    Log.i("Checkpoint", "Reply limit input=$count firstMs=$firstMs pssMiB=${Debug.getPss()/1024}")
                }
                throw e
            }
        }
        val output = raw.toString().substringBefore("<|im_end|>")
        completedDecodes++
        val parsed = runCatching { JSONObject(output) }.getOrNull()
        if (parsed != null) successfulInferences++
        val tool = parsed?.optJSONArray("commands")?.optJSONObject(0)?.optString("tool")
            ?.takeIf { it.matches(Regex("[A-Za-z]{1,48}")) }
        val outcome = parsed?.optString("outcome")?.takeIf { it in setOf("propose", "refuse", "clarify", "unchanged") }
        val elapsed = elapsedRealtime() - start
        Log.i("Checkpoint", "input=$count firstMs=${first-start} totalMs=$elapsed pssMiB=${Debug.getPss()/1024} outcome=$outcome tool=$tool")
        return store.assistantModelPreview(text, output, 5)
    }
}
