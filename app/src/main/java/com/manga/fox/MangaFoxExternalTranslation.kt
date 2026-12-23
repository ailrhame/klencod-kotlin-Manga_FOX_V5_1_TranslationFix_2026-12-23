package com.manga.fox

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Optional translation fallbacks. Network use is explicitly opt-in and never replaces local Qwen. */
internal object MangaFoxExternalTranslation {
    data class Result(val text: String, val provider: String)

    fun translate(context: Context, source: String): Result? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (source.isBlank()) return null
        val normalized = source.trim()

        if (prefs.getBoolean("external_libre_enabled", false)) {
            val base = (prefs.getString("external_libre_url", "") ?: "").trim().trimEnd('/')
            val cacheKey = cacheKey("libre:${base.lowercase()}", normalized)
            prefs.getString(cacheKey, null)?.takeIf { it.isNotBlank() }?.let {
                return Result(it, "LibreTranslate · cache")
            }
            runCatching { libreTranslate(context, normalized) }.getOrNull()
                ?.takeIf(::isPlausibleArabic)?.let {
                    prefs.edit().putString(cacheKey, it).apply()
                    return Result(it, "LibreTranslate")
                }
        }

        if (prefs.getBoolean("external_mymemory_enabled", false)) {
            val cacheKey = cacheKey("mymemory:zh-CN-ar", normalized)
            prefs.getString(cacheKey, null)?.takeIf { it.isNotBlank() }?.let {
                return Result(it, "MyMemory · cache")
            }
            runCatching { myMemoryTranslateLongText(normalized) }.getOrNull()
                ?.takeIf(::isPlausibleArabic)?.let {
                    prefs.edit().putString(cacheKey, it).apply()
                    return Result(it, "MyMemory")
                }
        }
        return null
    }

    private fun cacheKey(providerScope: String, source: String): String {
        val bytes = java.security.MessageDigest.getInstance("SHA-256")
            .digest((providerScope + "\u0000" + source).toByteArray(Charsets.UTF_8))
        val digest = bytes.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        return "ext_zh_ar_$digest"
    }

    private fun libreTranslate(context: Context, text: String): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val base = (prefs.getString("external_libre_url", "") ?: "").trim().trimEnd('/')
        require(base.startsWith("https://", true)) { "LibreTranslate requires an HTTPS server URL" }
        val payload = JSONObject().put("q", text).put("source", "zh").put("target", "ar").put("format", "text")
        val key = MangaFoxSecureSecretStore.get(context, MangaFoxApiProvider.LIBRE).orEmpty()
        if (key.isNotBlank()) payload.put("api_key", key)
        val response = request("$base/translate", "POST", payload.toString(), "application/json")
        return JSONObject(response).optString("translatedText", "").trim()
    }

    private fun myMemoryTranslateLongText(text: String): String {
        val chunks = splitUtf8Chunks(text, maxBytes = 480)
        require(chunks.isNotEmpty()) { "No translatable text was produced" }
        val translated = ArrayList<String>(chunks.size)
        for ((index, chunk) in chunks.withIndex()) {
            val value = myMemoryTranslateChunk(chunk)
            require(value.isNotBlank()) { "MyMemory returned an empty translation for segment ${index + 1}" }
            translated.add(value)
        }
        return translated.joinToString(" ").replace(Regex("\\s+"), " ").trim()
    }

    private fun splitUtf8Chunks(text: String, maxBytes: Int): List<String> {
        require(maxBytes in 64..500) { "MyMemory chunk size must be between 64 and 500 UTF-8 bytes" }
        val result = ArrayList<String>()
        val current = StringBuilder()
        var currentBytes = 0
        var index = 0

        fun flushAt(boundary: Int? = null) {
            val value = current.toString()
            if (value.isEmpty()) return
            if (boundary != null && boundary in 0 until value.length) {
                val head = value.substring(0, boundary + 1).trim()
                val tail = value.substring(boundary + 1).trimStart()
                if (head.isNotEmpty()) result.add(head)
                current.clear()
                current.append(tail)
                currentBytes = tail.toByteArray(Charsets.UTF_8).size
            } else {
                val clean = value.trim()
                if (clean.isNotEmpty()) result.add(clean)
                current.clear()
                currentBytes = 0
            }
        }

        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            val token = text.substring(index, index + charCount)
            val tokenBytes = token.toByteArray(Charsets.UTF_8).size
            require(tokenBytes <= maxBytes) { "A single Unicode code point exceeds the request byte limit" }

            if (currentBytes + tokenBytes > maxBytes) {
                val value = current.toString()
                val boundary = value.indexOfLast { it.isWhitespace() || it in "。！？!?؟，,、；;：:" }
                val canSplitNaturally = boundary >= (value.length * 2 / 3)
                flushAt(if (canSplitNaturally) boundary else null)
                if (currentBytes + tokenBytes > maxBytes) flushAt()
            }

            current.append(token)
            currentBytes += tokenBytes
            index += charCount

            if (currentBytes >= maxBytes * 3 / 4 && token.any { it in "。！？!?؟；;" }) {
                flushAt()
            }
        }
        flushAt()
        check(result.all { it.toByteArray(Charsets.UTF_8).size <= maxBytes }) {
            "Internal UTF-8 chunking error"
        }
        return result
    }

    private fun myMemoryTranslateChunk(text: String): String {
        // MyMemory documents a 500-byte maximum for the q parameter.
        require(text.toByteArray(Charsets.UTF_8).size <= 500) {
            "MyMemory segment exceeds its 500-byte request limit"
        }
        val query = URLEncoder.encode(text, "UTF-8")
        val url = "https://api.mymemory.translated.net/get?q=$query&langpair=zh-CN%7Car"
        val response = request(url, "GET", null, null)
        val root = JSONObject(response)
        val status = root.optString("responseStatus", "")
        require(status == "200") {
            root.optString("responseDetails", "MyMemory returned response status $status")
        }
        return root.optJSONObject("responseData")?.optString("translatedText", "")?.trim().orEmpty()
    }

    private fun request(address: String, method: String, body: String?, contentType: String?): String {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 9000
            readTimeout = 12000
            useCaches = false
            setRequestProperty("Accept", "application/json")
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            if (body != null) doOutput = true
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val payload = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            check(code in 200..299) { "Translation service HTTP $code: ${payload.take(160)}" }
            return payload
        } finally { connection.disconnect() }
    }

    private fun isPlausibleArabic(value: String): Boolean {
        if (value.isBlank() || value.any {
                it in '\u3040'..'\u30FF' || it in '\u3400'..'\u4DBF' ||
                    it in '\u4E00'..'\u9FFF' || it in '\uAC00'..'\uD7AF'
            }) return false
        val letters = value.count { it.isLetter() }.coerceAtLeast(1)
        val arabic = value.count { ch ->
            ch.isLetter() && (ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' ||
                ch in '\u08A0'..'\u08FF' || ch in '\uFB50'..'\uFDFF' ||
                ch in '\uFE70'..'\uFEFF')
        }
        return arabic >= 2 && arabic.toDouble() / letters >= 0.35
    }
}
