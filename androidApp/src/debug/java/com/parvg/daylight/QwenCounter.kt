package com.parvg.daylight

import android.util.JsonReader
import java.io.File
import java.text.Normalizer

/** Counts the already rendered chat prompt. No extra BOS, EOS or role delimiters. */
internal class QwenCounter(file: File) {
    private val added: Regex
    private val split: Regex
    private val rank = HashMap<String, Int>(210_000)
    private val alphabet: Array<String>

    init {
        // Qwen3 uses NFC, isolated regex splits, then GPT byte-level BPE without a prefix space.
        var extra = 256
        alphabet = Array(256) { b ->
            (if (b in 33..126 || b in 161..172 || b in 174..255) b else extra++).toChar().toString()
        }
        val literals = mutableListOf<String>()
        var pattern: String? = null
        // Stream the merges and skip the duplicate vocabulary to keep startup memory down.
        JsonReader(file.bufferedReader()).use { reader ->
            reader.fields { key ->
                when (key) {
                    "added_tokens" -> reader.items {
                        reader.fields { if (it == "content") literals += reader.nextString() else reader.skipValue() }
                    }
                    "pre_tokenizer" -> reader.fields { field ->
                        if (field != "pretokenizers") reader.skipValue() else reader.items {
                            reader.fields { name ->
                                if (name != "pattern") reader.skipValue() else reader.fields {
                                    if (it == "Regex") pattern = reader.nextString() else reader.skipValue()
                                }
                            }
                        }
                    }
                    "model" -> reader.fields { field ->
                        if (field != "merges") reader.skipValue() else reader.items {
                            reader.beginArray()
                            val pair = reader.nextString() + '\u0000' + reader.nextString()
                            reader.endArray()
                            rank[pair] = rank.size
                        }
                    }
                    else -> reader.skipValue()
                }
            }
        }
        check(literals.isNotEmpty() && rank.isNotEmpty())
        added = Regex(literals.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) })
        split = Regex(requireNotNull(pattern))
    }

    fun count(prompt: String): Int {
        val counts = HashMap<String, Int>()
        fun ordinary(part: String): Int {
            val text = Normalizer.normalize(part, Normalizer.Form.NFC)
            var cursor = 0
            var total = 0
            for (piece in split.findAll(text)) {
                check(piece.range.first == cursor)
                cursor = piece.range.last + 1
                total += counts.getOrPut(piece.value) { bpe(piece.value) }
            }
            check(cursor == text.length)
            return total
        }
        var pos = 0
        var result = 0
        for (token in added.findAll(prompt)) {
            result += ordinary(prompt.substring(pos, token.range.first)) + 1
            pos = token.range.last + 1
        }
        return result + ordinary(prompt.substring(pos))
    }

    private fun bpe(piece: String): Int {
        val symbols = piece.toByteArray(Charsets.UTF_8).mapTo(ArrayList()) { alphabet[it.toInt() and 255] }
        while (symbols.size > 1) {
            var best = Int.MAX_VALUE
            var at = -1
            for (i in 0 until symbols.lastIndex) {
                val priority = rank[symbols[i] + '\u0000' + symbols[i + 1]] ?: continue
                if (priority < best) {
                    best = priority
                    at = i
                }
            }
            if (at < 0) break
            symbols[at] = symbols[at] + symbols.removeAt(at + 1)
        }
        return symbols.size
    }

    private inline fun JsonReader.fields(read: (String) -> Unit) {
        beginObject()
        while (hasNext()) read(nextName())
        endObject()
    }

    private inline fun JsonReader.items(read: () -> Unit) {
        beginArray()
        while (hasNext()) read()
        endArray()
    }
}
