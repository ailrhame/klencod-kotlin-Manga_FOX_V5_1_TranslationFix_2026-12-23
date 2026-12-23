package com.manga.fox

import android.content.Context
import android.os.StatFs
import android.os.Debug
import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaModel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/** @N5CR4 — Qwen GGUF local inference bridge using the prebuilt llama-android AAR. */
object MangaFoxLocalLlm {
    private data class ModelSpec(
        val id: String,
        val label: String,
        val fileName: String,
        val url: String,
        val minBytes: Long,
        val minFreeBytes: Long,
        val minAvailableRamMb: Long
    )

    private val modelSpecs = listOf(
        ModelSpec(
            "1.5b", "Qwen2.5 1.5B · أخف للأجهزة المتوسطة",
            "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            "https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_K_M.gguf?download=true",
            900_000_000L, 1_400_000_000L, 1_700L
        ),
        ModelSpec(
            "3b", "Qwen2.5 3B · جودة أعلى للأجهزة ذات الذاكرة الكبيرة",
            "Qwen2.5-3B-Instruct-Q4_K_M.gguf",
            "https://huggingface.co/bartowski/Qwen2.5-3B-Instruct-GGUF/resolve/main/Qwen2.5-3B-Instruct-Q4_K_M.gguf?download=true",
            1_750_000_000L, 2_400_000_000L, 3_500L
        )
    )
    private const val KEY_MODEL_SELECTION = "qwen_model_selection_v2"
    private val busy = AtomicBoolean(false)

    @Volatile private var loadedPath: String? = null
    @Volatile private var loadedModelId: String? = null
    @Volatile private var cachedAutoDecision: String? = null
    @Volatile private var loadedModel: LlamaModel? = null
    @Volatile private var lastLoadFailure: String = "لم تبدأ محاولة تحميل النموذج بعد"
    @Volatile private var lastInferenceMillis: Long = -1L
    @Volatile private var lastInferenceBubbleCount: Int = 0
    @Volatile private var lastInferenceWindowCount: Int = 0
    @Volatile private var lastInferenceError: String = "لا توجد عملية ترجمة مسجلة بعد"

    fun lastLoadError(): String = lastLoadFailure

    /** Reports process PSS (native + managed memory) and most recent local inference metrics. */
    fun modelChoices(): List<Pair<String, String>> = listOf(
        "auto" to "تلقائي · الاختيار حسب RAM المتاحة",
        *modelSpecs.map { it.id to it.label }.toTypedArray()
    )

    fun selectedModelId(context: Context): String {
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODEL_SELECTION, "auto") ?: "auto"
        if (stored != "auto") return modelSpecs.firstOrNull { it.id == stored }?.id ?: "1.5b"
        return recommendModelId(context)
    }

    fun modelSelection(context: Context): String = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(KEY_MODEL_SELECTION, "auto") ?: "auto"

    fun setModelSelection(context: Context, id: String) {
        require(id == "auto" || modelSpecs.any { it.id == id }) { "اختيار نموذج غير معروف" }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODEL_SELECTION, id).apply()
        if (id == "auto") cachedAutoDecision = null
        val target = modelFile(context, selectedModelId(context))
        // Never release native weights while an inference call is using them.
        // The next load() will replace the old model after the active call exits.
        if (!busy.get() && loadedPath != target.absolutePath) release()
    }

    private fun memoryInfo(context: Context): android.app.ActivityManager.MemoryInfo {
        val info = android.app.ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.getMemoryInfo(info)
        return info
    }

    fun recommendModelId(context: Context): String {
        // Do not switch model identity mid-session after loading 3B reduces available RAM.
        loadedModelId?.let { return it }
        cachedAutoDecision?.let { return it }
        val info = memoryInfo(context)
        val totalMb = info.totalMem / (1024L * 1024L)
        val availableMb = info.availMem / (1024L * 1024L)
        return (if (totalMb >= 8_000L && availableMb >= 3_500L) "3b" else "1.5b")
            .also { cachedAutoDecision = it }
    }

    fun modelLabel(context: Context): String = modelSpecs.first { it.id == selectedModelId(context) }.label

    fun diagnosticsSummary(context: Context): String {
        val pssMb = runCatching { Debug.getPss().toDouble() / 1024.0 }.getOrDefault(0.0)
        val runtime = Runtime.getRuntime()
        val heapUsedMb = (runtime.totalMemory() - runtime.freeMemory()).toDouble() / (1024.0 * 1024.0)
        val info = memoryInfo(context)
        val totalMb = info.totalMem / (1024L * 1024L)
        val availableMb = info.availMem / (1024L * 1024L)
        val selected = selectedModelId(context)
        val selectedFile = modelFile(context, selected)
        val modelMb = selectedFile.takeIf { it.isFile }?.length()?.toDouble()?.div(1024.0 * 1024.0) ?: 0.0
        val lastTime = if (lastInferenceMillis >= 0L) "${lastInferenceMillis}ms" else "غير متاح"
        return "RAM الكلية: ${totalMb}MB · المتاحة الآن: ${availableMb}MB · الاختيار التلقائي: ${recommendModelId(context)}\n" +
            "النموذج المختار: ${modelSpecs.first { it.id == selected }.label} · الملف: ${if (selectedFile.isFile) "موجود" else "غير منزّل"} (${String.format(java.util.Locale.US, "%.0f", modelMb)}MB)\n" +
            "ذاكرة العملية PSS: ${String.format(java.util.Locale.US, "%.0f", pssMb)}MB · Heap: ${String.format(java.util.Locale.US, "%.0f", heapUsedMb)}MB\n" +
            "آخر ترجمة: $lastTime · الفقاعات: $lastInferenceBubbleCount · الدفعات: $lastInferenceWindowCount\n" +
            "حالة المحرك: ${if (isLoaded()) "محمّل" else "غير محمّل"} · ${lastInferenceError.take(120)}"
    }
    fun nativeStatus(): String = when {
        loadedModel != null -> "محرك llama.cpp جاهز · النموذج محمّل"
        else -> "مكتبة llama-android مضافة؛ النموذج غير محمّل"
    }

    fun modelFile(context: Context, modelId: String = selectedModelId(context)): File {
        val spec = modelSpecs.firstOrNull { it.id == modelId } ?: modelSpecs.first()
        return File(context.filesDir, "ai_models/${spec.fileName}")
    }

    fun isModelDownloaded(context: Context): Boolean = isModelDownloaded(context, selectedModelId(context))

    fun isModelDownloaded(context: Context, modelId: String): Boolean {
        val spec = modelSpecs.firstOrNull { it.id == modelId } ?: return false
        val file = modelFile(context, modelId)
        if (!file.isFile || file.length() < spec.minBytes) return false
        return runCatching {
            RandomAccessFile(file, "r").use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                magic.contentEquals(byteArrayOf(0x47, 0x47, 0x55, 0x46))
            }
        }.getOrDefault(false)
    }

    fun isLoaded(): Boolean = loadedModel != null && loadedPath != null

    /** Resumable, model-specific download with GGUF header and final-size validation. */
    fun downloadModel(
        context: Context,
        modelId: String = selectedModelId(context),
        onProgress: (Long, Long) -> Unit
    ): File {
        val spec = modelSpecs.firstOrNull { it.id == modelId } ?: throw IllegalArgumentException("نموذج غير معروف")
        val target = modelFile(context, modelId)
        val parent = target.parentFile ?: throw IllegalStateException("تعذر تحديد مجلد النموذج")
        if (!parent.exists() && !parent.mkdirs()) throw IllegalStateException("تعذر إنشاء مجلد النموذج")
        val partial = File(parent, target.name + ".part")
        if (StatFs(parent.absolutePath).availableBytes < spec.minFreeBytes) {
            throw IllegalStateException("المساحة الحرة غير كافية لتنزيل ${spec.label}؛ وفر ${spec.minFreeBytes / 1_000_000}MB على الأقل")
        }

        var offset = if (partial.isFile) partial.length() else 0L
        val connection = (URL(spec.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 25_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MangaFox-Android/3.2")
            if (offset > 0L) setRequestProperty("Range", "bytes=$offset-")
        }
        try {
            val status = connection.responseCode
            if (offset > 0L && status != HttpURLConnection.HTTP_PARTIAL) {
                partial.delete()
                offset = 0L
                connection.disconnect()
                return downloadModel(context, modelId, onProgress)
            }
            if (status !in 200..299) throw IllegalStateException("فشل تنزيل النموذج: HTTP $status")
            val contentLength = connection.getHeaderFieldLong("Content-Length", -1L)
            val contentRange = connection.getHeaderField("Content-Range")
            val rangeTotal = contentRange?.substringAfterLast('/')?.toLongOrNull() ?: -1L
            val expectedTotal = if (rangeTotal > 0L) rangeTotal else if (contentLength > 0L) contentLength + offset else -1L
            connection.inputStream.use { input ->
                RandomAccessFile(partial, "rw").use { output ->
                    if (offset == 0L) output.setLength(0L)
                    output.seek(offset)
                    val buffer = ByteArray(1024 * 1024)
                    var downloaded = offset
                    var lastReport = offset
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        if (downloaded - lastReport >= 5L * 1024L * 1024L) {
                            lastReport = downloaded
                            onProgress(downloaded, expectedTotal)
                        }
                    }
                    onProgress(downloaded, expectedTotal)
                    output.fd.sync()
                }
            }
            if (partial.length() < spec.minBytes) throw IllegalStateException("ملف النموذج غير مكتمل (${partial.length()} bytes)")
            if (expectedTotal > 0L && partial.length() != expectedTotal) {
                throw IllegalStateException("حجم النموذج لا يطابق الحجم المتوقع؛ أعد استكمال التنزيل")
            }
            RandomAccessFile(partial, "r").use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                if (!magic.contentEquals(byteArrayOf(0x47, 0x47, 0x55, 0x46))) {
                    throw IllegalStateException("الملف المستلم ليس GGUF صالحاً")
                }
            }
            if (target.exists() && !target.delete()) throw IllegalStateException("تعذر استبدال ملف النموذج القديم")
            if (!partial.renameTo(target)) throw IllegalStateException("تعذر تثبيت ملف النموذج")
            return target
        } finally {
            connection.disconnect()
        }
    }

    /** Loads the local GGUF model through the AAR; caller should use a worker thread. */
    @Synchronized
    fun load(context: Context, modelId: String = selectedModelId(context)): Boolean {
        val spec = modelSpecs.firstOrNull { it.id == modelId } ?: run {
            lastLoadFailure = "نموذج غير معروف"
            return false
        }
        val file = modelFile(context, modelId)
        if (!file.isFile) {
            lastLoadFailure = "ملف النموذج غير موجود: ${file.absolutePath}"
            return false
        }
        if (file.length() < spec.minBytes || !isModelDownloaded(context, modelId)) {
            lastLoadFailure = "ملف GGUF غير مكتمل أو تالف؛ الحجم الحالي ${file.length()} bytes"
            return false
        }
        // A model that is already resident must remain usable even when its own
        // allocation has reduced the system's currently available RAM.
        if (loadedPath == file.absolutePath && loadedModel != null && loadedModelId == modelId) {
            lastLoadFailure = "النموذج محمّل مسبقاً"
            return true
        }
        val availableMb = memoryInfo(context).availMem / (1024L * 1024L)
        if (availableMb < spec.minAvailableRamMb) {
            lastLoadFailure = "RAM المتاحة ${availableMb}MB لا تكفي بأمان لـ ${spec.label}. أغلق التطبيقات الأخرى أو اختر التلقائي/1.5B."
            return false
        }

        return try {
            loadedModel?.let { runCatching { Llama.releaseModel(it) } }
            loadedModel = null
            loadedPath = null
            loadedModelId = null

            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val model = runBlocking {
                Llama.loadModel(
                    modelPath = file.absolutePath,
                    config = LlamaConfig(
                        contextSize = 2048,
                        threads = threads,
                        gpuLayers = 0,
                        temperature = 0.25f,
                        topP = 0.90f,
                        topK = 40,
                        seed = -1
                    )
                )
            }
            loadedModel = model
            loadedPath = file.absolutePath
            loadedModelId = modelId
            lastLoadFailure = "تم تحميل ${spec.label} بنجاح عبر llama-android"
            true
        } catch (error: Throwable) {
            loadedModel = null
            loadedPath = null
            loadedModelId = null
            val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            lastLoadFailure = "فشل تحميل محرك Qwen: $detail"
            false
        }
    }

    data class Bubble(val id: Int, val language: String, val text: String, val translatedText: String? = null)

    /** Synchronous facade retained so existing MainActivity call sites remain unchanged. */
    @Synchronized
    fun translatePageContext(
        context: Context,
        blocks: List<Bubble>,
        glossary: List<MangaFoxKnowledgeStore.GlossaryEntry>,
        characters: List<MangaFoxKnowledgeStore.CharacterEntry>,
        previousContext: List<Bubble> = emptyList()
    ): Map<Int, String> {
        require(blocks.isNotEmpty()) { "لا توجد فقاعات للترجمة" }
        check(busy.compareAndSet(false, true)) { "محرك الترجمة المحلي مشغول" }
        val inferenceStartedNanos = System.nanoTime()
        try {
            check(load(context)) { lastLoadFailure }
            val model = loadedModel ?: throw IllegalStateException("لم يتم إنشاء جلسة Qwen")

            val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val mode = preferences.getString(PREF_QWEN_TRANSLATION_MODE, "balanced") ?: "balanced"
            val chineseScriptMode = preferences.getString(PREF_ZH_SCRIPT, "auto") ?: "auto"
            val chineseScriptDescription = when (chineseScriptMode) {
                "Hans" -> "الصينية المبسطة (简体中文)"
                "Hant" -> "الصينية التقليدية (繁體中文)"
                else -> "اكتشاف تلقائي للمبسطة أو التقليدية"
            }
            val containsChinese = blocks.any { it.language == "zh" }
            val containsJapanese = blocks.any { it.language == "ja" }
            val containsKorean = blocks.any { it.language == "ko" }
            val isSmallModel = loadedModelId == "1.5b"
            // Qwen 1.5B uses a 2048-token context here. Keep its batches and prompt compact.
            val (windowCharLimit, bubbleLimit, glossaryLimit, characterLimit, tokenLimit) = when {
                isSmallModel -> when (mode) {
                    "quick" -> listOf(260, 1, 3, 2, 320)
                    "precise" -> listOf(520, 2, 6, 4, 420)
                    else -> listOf(420, 2, 5, 3, 380)
                }
                mode == "quick" -> listOf(1500, 12, 12, 8, 620)
                mode == "precise" -> listOf(2250, 20, 32, 16, 950)
                else -> listOf(1950, 16, 24, 12, 820)
            }
            val pageCorpus = (blocks.asSequence().map { it.text } + previousContext.asSequence().map { it.text })
                .joinToString(" ").lowercase(java.util.Locale.ROOT)
            fun relevanceScore(term: String): Int {
                val normalized = term.trim().lowercase(java.util.Locale.ROOT)
                if (normalized.length < 2) return 0
                return Regex(Regex.escape(normalized)).findAll(pageCorpus).count()
            }
            val glossaryText = glossary.mapIndexed { index, entry ->
                Triple(index, entry, relevanceScore(entry.source))
            }.sortedWith(
                compareByDescending<Triple<Int, MangaFoxKnowledgeStore.GlossaryEntry, Int>> { it.third }
                    .thenBy { it.first }
            ).take(glossaryLimit).joinToString("\n") { (_, entry, _) ->
                "${entry.source.take(100)} = ${entry.arabic.take(140)} ${entry.note.take(100)}"
            }
            val characterText = characters.mapIndexed { index, entry ->
                Triple(index, entry, relevanceScore(entry.name))
            }.sortedWith(
                compareByDescending<Triple<Int, MangaFoxKnowledgeStore.CharacterEntry, Int>> { it.third }
                    .thenBy { it.first }
            ).take(characterLimit).joinToString("\n") { (_, entry, _) ->
                "${entry.name.take(80)} | ${entry.voice.take(100)} | ${entry.notes.take(120)}"
            }
            // Carry the previous page and already translated windows forward as source/Arabic pairs.
            val rollingContext = previousContext.takeLast(if (isSmallModel) 2 else 5).toMutableList()

            // The chosen profile changes only batching/context density; it never truncates source bubbles.
            val windows = ArrayList<List<Bubble>>()
            var current = ArrayList<Bubble>()
            var chars = 0
            for (bubble in blocks) {
                val cost = bubble.text.length + 48
                if (current.isNotEmpty() && (chars + cost > windowCharLimit || current.size >= bubbleLimit)) {
                    windows.add(current)
                    current = ArrayList()
                    chars = 0
                }
                current.add(bubble)
                chars += cost
            }
            if (current.isNotEmpty()) windows.add(current)

            val result = LinkedHashMap<Int, String>()
            var incompleteWindowCount = 0
            fun parseTranslationRows(generatedText: String): Map<Int, String> {
                val jsonStart = generatedText.indexOf('{')
                val jsonEnd = generatedText.lastIndexOf('}')
                if (jsonStart < 0 || jsonEnd <= jsonStart) return emptyMap()
                val rows = runCatching {
                    JSONObject(generatedText.substring(jsonStart, jsonEnd + 1)).optJSONArray("translations")
                }.getOrNull() ?: return emptyMap()
                val parsed = LinkedHashMap<Int, String>()
                for (rowIndex in 0 until rows.length()) {
                    val row = rows.optJSONObject(rowIndex) ?: continue
                    val id = row.optInt("id", -1)
                    val value = row.optString("text").trim()
                    if (id >= 0 && value.isNotBlank()) parsed[id] = value
                }
                return parsed
            }
            runBlocking {
                windows.forEachIndexed { windowIndex, window ->
                    val windowContextText = rollingContext.takeLast(if (isSmallModel) 2 else 5).joinToString("\n") { item ->
                        val arabic = item.translatedText?.takeIf { it.isNotBlank() }
                            ?.let { " = ${it.take(if (isSmallModel) 70 else 180)}" }.orEmpty()
                        "${item.text.take(if (isSmallModel) 90 else 220)}$arabic"
                    }
                    val payload = JSONArray()
                    window.forEach { bubble ->
                        payload.put(
                            JSONObject()
                                .put("id", bubble.id)
                                .put("language", bubble.language)
                                .put("text", bubble.text)
                        )
                    }

                    val systemPrompt = if (isSmallModel) {
                        """
ترجم نصوص المانجا إلى العربية الفصحى فقط.
${if (containsChinese) "المصدر صيني ($chineseScriptDescription). افهم الجملة كاملة، وانقل أسماء الأشخاص صوتياً إلى العربية، ولا تترك أي حرف صيني." else ""}
${if (containsJapanese) "المصدر ياباني وقد يتضمن كانجي؛ لا تصنّف الكانجي المشترك على أنه صيني، وحافظ على معنى الجسيمات ونهايات الحوار اليابانية." else ""}
${if (containsKorean) "المصدر كوري؛ حافظ على معنى الجسيمات ومستوى الاحترام ونهايات التخاطب." else ""}
السياق السابق للفهم فقط: ${windowContextText.ifBlank { "لا يوجد" }}
لا تلخّص ولا تحذف معنى أو نداء أو نفي. لا تدمج الفقاعات. أعد لكل id ترجمة عربية طبيعية موجزة.
القاموس: ${glossaryText.take(300).ifBlank { "لا يوجد" }}
أخرج JSON صالحاً فقط: {"translations":[{"id":0,"text":"الترجمة العربية"}]}
                        """.trimIndent()
                    } else {
                        """
أنت مترجم مانجا ومانهوا محترف إلى العربية الفصحى. افهم المشهد والحوار قبل ترجمة كل فقاعة.
سياق الحوار السابق (آخر الفقاعات من الصفحة السابقة أو الدفعة السابقة؛ استخدم النص العربي السابق لفهم استمرار الحوار فقط، ولا تكرر ترجمته):
${windowContextText.ifBlank { "لا يوجد سياق سابق" }}
${if (containsChinese) "نوع الكتابة الصينية المحدد في إعدادات التطبيق: $chineseScriptDescription. تعامل مع المبسطة والتقليدية بوصفهما اختلافاً كتابياً للنص نفسه، ولا تغيّر أسماء الأعلام بسبب اختلاف شكل الحروف." else ""}
${if (containsJapanese) "المصدر ياباني؛ استخدم قراءة السياق الياباني للكانجي ولا تطبق قواعد الصينية المبسطة أو التقليدية عليه." else ""}
${if (containsKorean) "المصدر كوري؛ انقل الاحترام ودرجات الرسمية والعلاقات الاجتماعية إلى صياغة عربية مناسبة." else ""}
قواعد إلزامية:
- اقرأ الفقاعات في المجموعة كسياق حواري واحد، واربط الضمائر والمتحدث والمخاطَب وتسلسل الأحداث.
- أعد ترجمة مستقلة لكل id، ولا تدمج فقاعتين ولا تغيّر الترتيب.
- لا تترجم كلمة بكلمة؛ انقل المعنى المقصود بصياغة عربية طبيعية موجزة تناسب فقاعة المانجا.
- حافظ على النفي والشرط والسخرية والغضب والتردد والتلميحات بحسب السياق.
- فسّر التعابير الاصطلاحية والأمثال والشتائم والمزاح بحسب المقصود في المشهد، ولا تنقل بنيتها حرفياً إذا أفسدت المعنى.
- اجعل الحوار عربياً طبيعياً ومختصراً، مع الحفاظ على شخصية المتحدث ودرجة الرسمية والانفعال.
- ثبّت الأسماء والألقاب والمصطلحات وفق القاموس، ولا تخترع جنس الشخصية أو معلومات غير موجودة.
- عند غموض الضمير أو المتحدث، اختر الصياغة العربية الأقل افتراضاً ولا تضف معلومة من عندك.
- لا تضف شرحاً أو ملاحظات أو نصاً خارج JSON.
- أخرج JSON فقط بالشكل: {"translations":[{"id":0,"text":"الترجمة"}]}, وكل id مرة واحدة.

قاموس المصطلحات:
${glossaryText.ifBlank { "لا يوجد" }}

الشخصيات:
${characterText.ifBlank { "لا توجد بيانات" }}
                        """.trimIndent()
                    }

                    val maxTokens = max(320, (window.sumOf { it.text.length } / 2 + 220)).coerceAtMost(tokenLimit)
                    // Preserve every valid row even when the model returns truncated JSON or
                    // omits one ID. A damaged window must never erase earlier successful windows.
                    val generated = runCatching {
                        Llama.complete(
                            model = model,
                            prompt = payload.toString(),
                            systemPrompt = systemPrompt,
                            maxTokens = maxTokens
                        ).text.trim()
                    }.getOrDefault("")
                    fun usableArabic(bubble: Bubble, value: String?): Boolean {
                        val translated = value?.trim().orEmpty()
                        if (translated.isBlank() || translated.equals(bubble.text.trim(), ignoreCase = true)) return false
                        val arabicLetters = translated.count { ch ->
                            ch.isLetter() && (ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' ||
                                ch in '\u08A0'..'\u08FF' || ch in '\uFB50'..'\uFDFF' ||
                                ch in '\uFE70'..'\uFEFF')
                        }
                        val allLetters = translated.count { it.isLetter() }.coerceAtLeast(1)
                        val isCjkSource = bubble.language in setOf("zh", "ja", "ko") || bubble.text.any {
                            it in '\u3040'..'\u30FF' || it in '\u3400'..'\u4DBF' ||
                                it in '\u4E00'..'\u9FFF' || it in '\uAC00'..'\uD7AF'
                        }
                        // CJK translations may retain a few romanized names; don't reject
                        // fluent Arabic solely because those names reduce the script ratio.
                        val minimumArabicShare = if (isCjkSource) 0.48f else 0.62f
                        if (arabicLetters < 2 || arabicLetters.toFloat() / allLetters < minimumArabicShare) return false
                        if (isCjkSource) {
                            if (translated.any { it in '\u3040'..'\u30FF' || it in '\u3400'..'\u4DBF' ||
                                    it in '\u4E00'..'\u9FFF' || it in '\uAC00'..'\uD7AF' }) return false
                            val sourceGlyphs = bubble.text.count { it in '\u3400'..'\u4DBF' || it in '\u4E00'..'\u9FFF' }
                            // Very short Arabic fragments for a substantial Chinese sentence
                            // are commonly truncated model responses; send them through retry.
                            if (sourceGlyphs >= 7 && arabicLetters < 5) return false
                        }
                        val words = translated.split(Regex("\\s+")).filter { it.length > 1 }
                        if (words.size >= 5) {
                            val frequencies = words.groupingBy { it }.eachCount()
                            val mostRepeated = frequencies.values.maxOrNull() ?: 0
                            if (mostRepeated.toFloat() / words.size > 0.45f) return false
                            val bigrams = words.zipWithNext().map { it.first + " " + it.second }
                            if (bigrams.size >= 4 && bigrams.groupingBy { it }.eachCount().values.maxOrNull()?.let { it >= 3 } == true) return false
                        }
                        if (translated.count { it == '�' || it == '?' } > translated.length / 10) return false
                        // Prevent runaway hallucinated expansions from being accepted as valid.
                        return translated.length <= bubble.text.length * 5 + 48
                    }
                    parseTranslationRows(generated).forEach { (id, value) ->
                        val bubble = window.firstOrNull { it.id == id }
                        if (bubble != null && usableArabic(bubble, value)) result[id] = value
                    }

                    // Re-run absent or malformed outputs individually, not just empty IDs.
                    val missingInWindow = window.filter { !usableArabic(it, result[it.id]) }
                    if (missingInWindow.isNotEmpty()) incompleteWindowCount++
                    missingInWindow.forEach { bubble ->
                        runCatching {
                            val singlePayload = JSONArray().put(
                                JSONObject().put("id", bubble.id)
                                    .put("language", bubble.language).put("text", bubble.text)
                            )
                            val isCjk = bubble.language == "zh" || bubble.text.any { it in '\u4E00'..'\u9FFF' }
                            val retryPrompt = if (isCjk) {
                                "ترجم الصينية إلى العربية الفصحى ترجمة أمينة للسياق. حافظ على الأرقام وأسماء الأشخاص والأماكن والألقاب، ولا تخترع فاعلاً أو جنساً أو معلومة غير موجودة. لا تترجم كل حرف منفرداً إذا كان المعنى اصطلاحياً. لا تلخص ولا تضف شرحاً، ولا تترك أي حرف صيني في الناتج. أعد JSON فقط: {\"translations\":[{\"id\":${bubble.id},\"text\":\"الترجمة العربية\"}]}"
                            } else {
                                "ترجم النص إلى العربية الفصحى ترجمة كاملة وطبيعية دون حذف أو شرح. أعد JSON فقط: {\"translations\":[{\"id\":${bubble.id},\"text\":\"الترجمة العربية\"}]}"
                            }
                            val singleGenerated = Llama.complete(
                                model = model,
                                prompt = singlePayload.toString(),
                                systemPrompt = retryPrompt,
                                maxTokens = max(256, (bubble.text.length / 2 + 180)).coerceAtMost(if (isSmallModel) 360 else tokenLimit)
                            ).text.trim()
                            parseTranslationRows(singleGenerated)[bubble.id]
                        }.getOrNull()?.takeIf { usableArabic(bubble, it) }?.let { result[bubble.id] = it }
                    }
                    window.forEach { bubble ->
                        result[bubble.id]?.takeIf { it.isNotBlank() }?.let { arabic ->
                            rollingContext.add(bubble.copy(translatedText = arabic))
                        }
                    }
                    while (rollingContext.size > if (isSmallModel) 2 else 5) rollingContext.removeAt(0)
                }
            }
            lastInferenceMillis = ((System.nanoTime() - inferenceStartedNanos) / 1_000_000L).coerceAtLeast(0L)
            lastInferenceBubbleCount = blocks.size
            lastInferenceWindowCount = windows.size
            if (result.isEmpty()) throw IllegalStateException("لم يُرجع Qwen أي ترجمة قابلة للاستخدام")
            val missingCount = blocks.count { result[it.id].isNullOrBlank() }
            lastInferenceError = if (missingCount == 0) "آخر ترجمة اكتملت بنجاح"
                else "ترجمة جزئية: ${result.size}/${blocks.size} · نوافذ احتاجت إعادة محاولة: $incompleteWindowCount"
            return result
        } catch (error: Throwable) {
            lastInferenceMillis = ((System.nanoTime() - inferenceStartedNanos) / 1_000_000L).coerceAtLeast(0L)
            lastInferenceBubbleCount = blocks.size
            lastInferenceWindowCount = 0
            lastInferenceError = "تعذرت الترجمة: ${error.message ?: error.javaClass.simpleName}"
            throw IllegalStateException(error.message ?: "فشلت الترجمة المحلية", error)
        } finally {
            busy.set(false)
        }
    }

    /** Creates Arabic phonetic spellings for repeated proper-name candidates. */
    @Synchronized
    fun suggestArabicNames(
        context: Context,
        names: List<Pair<Int, String>>,
        glossary: List<MangaFoxKnowledgeStore.GlossaryEntry>,
        characters: List<MangaFoxKnowledgeStore.CharacterEntry>
    ): Map<Int, String> {
        if (names.isEmpty()) return emptyMap()
        check(busy.compareAndSet(false, true)) { "محرك Qwen مشغول بترجمة أخرى" }
        val started = System.nanoTime()
        try {
            check(load(context)) { lastLoadFailure }
            val model = loadedModel ?: throw IllegalStateException("لم يتم تحميل نموذج Qwen")
            val result = LinkedHashMap<Int, String>()
            val windows = names.take(24).chunked(8)
            windows.forEach { window ->
                val payload = JSONArray()
                window.forEach { (id, sourceName) ->
                    payload.put(JSONObject().put("id", id).put("name", sourceName.take(80)))
                }
                val glossaryText = glossary.take(12).joinToString("\n") {
                    "${it.source.take(60)} = ${it.arabic.take(70)}"
                }
                val characterText = characters.take(8).joinToString("\n") {
                    "${it.name.take(60)} | ${it.voice.take(45)} | ${it.notes.take(55)}"
                }
                val systemPrompt = """
أنت خبير نقل صوتي للأسماء الأجنبية إلى الكتابة العربية.
حوّل أسماء الأشخاص والشخصيات والأماكن فقط إلى أقرب كتابة عربية للنطق، ولا تترجم معناها ولا تخترع اسماً جديداً.
- حافظ على الاسم نفسه عند تكراره، واستفد من القاموس والشخصيات المعروفة أدناه.
- للأسماء اليابانية والكورية والصينية، انقل النطق الأقرب إلى العربية ولا تخمّن معنى الرموز.
- إذا كان الاسم ملتبساً، اختر نقلاً صوتياً محافظاً ولا تضف لقباً أو جنساً.
- أخرج JSON فقط بالشكل: {"names":[{"id":0,"arabic":"الاسم بالعربية"}]}، وكل id مرة واحدة.
القاموس:
${glossaryText.ifBlank { "لا يوجد" }}
الشخصيات:
${characterText.ifBlank { "لا توجد بيانات" }}
                """.trimIndent()
                val generated = runBlocking {
                    Llama.complete(
                        model = model,
                        prompt = payload.toString(),
                        systemPrompt = systemPrompt,
                        maxTokens = (window.size * 34).coerceIn(160, 360)
                    )
                }.text.trim()
                val jsonStart = generated.indexOf('{')
                val jsonEnd = generated.lastIndexOf('}')
                if (jsonStart < 0 || jsonEnd <= jsonStart) return@forEach
                val rows = runCatching {
                    JSONObject(generated.substring(jsonStart, jsonEnd + 1)).optJSONArray("names")
                }.getOrNull() ?: return@forEach
                for (index in 0 until rows.length()) {
                    val row = rows.optJSONObject(index) ?: continue
                    val id = row.optInt("id", -1)
                    val value = row.optString("arabic").trim()
                    if (id >= 0 && value.any { it in '\u0600'..'\u06FF' }) result[id] = value
                }
            }
            lastInferenceMillis = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0L)
            lastInferenceBubbleCount = names.size
            lastInferenceWindowCount = windows.size
            lastInferenceError = if (result.isNotEmpty()) "اكتملت اقتراحات الأسماء العربية" else "لم ينتج النموذج مقابلات عربية صالحة"
            return result
        } catch (error: Throwable) {
            lastInferenceMillis = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0L)
            lastInferenceBubbleCount = names.size
            lastInferenceWindowCount = 0
            lastInferenceError = "تعذر اقتراح الأسماء: ${error.message ?: error.javaClass.simpleName}"
            throw IllegalStateException(error.message ?: "تعذر اقتراح الأسماء", error)
        } finally {
            busy.set(false)
        }
    }

    @Synchronized
    fun release() {
        loadedModel?.let { runCatching { Llama.releaseModel(it) } }
        loadedModel = null
        loadedPath = null
        loadedModelId = null
    }
}