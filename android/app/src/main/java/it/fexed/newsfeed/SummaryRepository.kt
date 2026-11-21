package it.fexed.newsfeed

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.common.StreamingCallback
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.genai.summarization.SummarizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

enum class SummaryProvider {
    GEMINI_NANO,
    LITERT_GEMMA,
}

enum class ProviderState {
    READY,
    DOWNLOADABLE,
    DOWNLOADING,
}

data class SummaryProviderOption(
    val provider: SummaryProvider,
    val state: ProviderState,
    val description: String,
)

internal data class ProviderDiscovery(
    val options: List<SummaryProviderOption>,
    val error: String? = null,
)

internal data class SummaryRunResult(
    val text: String,
    val initializationMs: Long,
    val inferenceMs: Long,
)

internal class SummaryRepository(private val context: Context) {
    private val lock = Any()
    private val liteRtMutex = Mutex()
    private val geminiSummarizers = mutableMapOf<Int, Summarizer>()
    private var liteRtEngine: Engine? = null
    private val modelFile = File(File(context.noBackupFilesDir, "models"), MODEL_FILE_NAME)
    private val modelHashFile = File(modelFile.parentFile, "$MODEL_FILE_NAME.sha256")

    suspend fun discoverProviders(): ProviderDiscovery = withContext(Dispatchers.IO) {
        val options = mutableListOf<SummaryProviderOption>()
        var error: String? = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                when (summarizer().checkFeatureStatus().await()) {
                    FeatureStatus.AVAILABLE -> options += SummaryProviderOption(
                        SummaryProvider.GEMINI_NANO,
                        ProviderState.READY,
                        "Gemini Nano · managed by Android",
                    )
                    FeatureStatus.DOWNLOADABLE -> options += SummaryProviderOption(
                        SummaryProvider.GEMINI_NANO,
                        ProviderState.DOWNLOADABLE,
                        "Gemini Nano · download managed by Android",
                    )
                    FeatureStatus.DOWNLOADING -> options += SummaryProviderOption(
                        SummaryProvider.GEMINI_NANO,
                        ProviderState.DOWNLOADING,
                        "Gemini Nano · model download in progress",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Could not check Gemini Nano availability: ${e.message ?: e.javaClass.simpleName}"
            }
        }

        if (isTensorG5()) {
            options += SummaryProviderOption(
                SummaryProvider.LITERT_GEMMA,
                if (isModelDownloaded()) ProviderState.READY else ProviderState.DOWNLOADABLE,
                "Gemma 3 1B · Tensor G5 NPU · 1.65 GB",
            )
        }
        ProviderDiscovery(options, error)
    }

    suspend fun downloadGeminiNano(onProgress: (Long, Long) -> Unit): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            throw IllegalStateException("Gemini Nano requires Android 8.0 or later.")
        }
        val started = SystemClock.elapsedRealtime()
        var bytesToDownload = 0L
        summarizer().downloadFeature(object : DownloadCallback {
            override fun onDownloadStarted(bytesToDownloadValue: Long) {
                bytesToDownload = bytesToDownloadValue
                onProgress(0L, bytesToDownload)
            }

            override fun onDownloadProgress(totalBytesDownloaded: Long) {
                onProgress(totalBytesDownloaded, bytesToDownload)
            }

            override fun onDownloadCompleted() {
                onProgress(bytesToDownload, bytesToDownload)
            }

            override fun onDownloadFailed(e: GenAiException) {
                onProgress(0L, bytesToDownload)
            }
        }).await()
        if (summarizer().checkFeatureStatus().await() != FeatureStatus.AVAILABLE) {
            throw IllegalStateException("Gemini Nano finished downloading but is not ready on this device.")
        }
        return SystemClock.elapsedRealtime() - started
    }

    suspend fun downloadLiteRtModel(onProgress: (Long, Long) -> Unit): Long = withContext(Dispatchers.IO) {
        if (!isTensorG5()) throw IllegalStateException("The LiteRT model is only built for Tensor G5 devices.")
        modelFile.parentFile?.mkdirs()
        val temporaryFile = File(modelFile.parentFile, "$MODEL_FILE_NAME.download")
        var existingBytes = temporaryFile.length()
        if (existingBytes > MODEL_SIZE_BYTES) {
            if (!temporaryFile.delete()) throw IllegalStateException("Could not clear the incomplete model download.")
            existingBytes = 0
        }
        val started = SystemClock.elapsedRealtime()
        if (existingBytes == MODEL_SIZE_BYTES) {
            val digest = MessageDigest.getInstance("SHA-256")
            temporaryFile.inputStream().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            if (digest.digest().toHex() == MODEL_SHA256) {
                if (!temporaryFile.renameTo(modelFile)) {
                    throw IllegalStateException("Could not save the downloaded model.")
                }
                modelHashFile.writeText(MODEL_SHA256)
                onProgress(MODEL_SIZE_BYTES, MODEL_SIZE_BYTES)
                return@withContext SystemClock.elapsedRealtime() - started
            }
            if (!temporaryFile.delete()) {
                throw IllegalStateException("The incomplete model download could not be cleared.")
            }
            existingBytes = 0
        }
        val requiredBytes = MODEL_SIZE_BYTES - existingBytes + MIN_FREE_SPACE_BYTES
        val availableBytes = StatFs(context.noBackupFilesDir.absolutePath).availableBytes
        if (availableBytes < requiredBytes) {
            throw IllegalStateException("More free storage is required to finish downloading the LiteRT model.")
        }

        val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
        connection.apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "FexedNewsReel/1.0")
            if (existingBytes > 0) setRequestProperty("Range", "bytes=$existingBytes-")
        }
        try {
            val responseCode = connection.responseCode
            var offset = existingBytes
            if (responseCode == HttpURLConnection.HTTP_OK && offset > 0) {
                if (!temporaryFile.delete()) throw IllegalStateException("Could not restart the model download.")
                offset = 0
            } else if (responseCode != HttpURLConnection.HTTP_OK && responseCode != HttpURLConnection.HTTP_PARTIAL) {
                throw IllegalStateException("The LiteRT model download failed (HTTP $responseCode).")
            }
            if (responseCode == HttpURLConnection.HTTP_PARTIAL) {
                val contentRange = connection.getHeaderField("Content-Range").orEmpty()
                if (!contentRange.startsWith("bytes $offset-")) {
                    temporaryFile.delete()
                    throw IllegalStateException("The model server returned an invalid partial download.")
                }
            }
            val expectedResponseBytes = MODEL_SIZE_BYTES - offset
            if (connection.contentLengthLong > 0 && connection.contentLengthLong != expectedResponseBytes) {
                throw IllegalStateException("The model source returned an unexpected file size.")
            }

            val digest = MessageDigest.getInstance("SHA-256")
            if (offset > 0) {
                temporaryFile.inputStream().use { input ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
            }
            var total = offset
            onProgress(total, MODEL_SIZE_BYTES)
            connection.inputStream.use { input ->
                FileOutputStream(temporaryFile, offset > 0).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MODEL_SIZE_BYTES) throw IllegalStateException("The downloaded model is larger than expected.")
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        onProgress(total, MODEL_SIZE_BYTES)
                    }
                    output.fd.sync()
                }
            }
            if (total != MODEL_SIZE_BYTES || digest.digest().toHex() != MODEL_SHA256) {
                temporaryFile.delete()
                throw IllegalStateException("The downloaded model failed its size or integrity check.")
            }
            if (!temporaryFile.renameTo(modelFile)) {
                throw IllegalStateException("Could not save the downloaded model.")
            }
            modelHashFile.writeText(MODEL_SHA256)
            onProgress(total, MODEL_SIZE_BYTES)
            SystemClock.elapsedRealtime() - started
        } finally {
            connection.disconnect()
        }
    }

    suspend fun summarize(
        provider: SummaryProvider,
        articleText: String,
        language: String?,
        onText: (String) -> Unit,
    ): SummaryRunResult = when (provider) {
        SummaryProvider.GEMINI_NANO -> summarizeWithGeminiNano(articleText, language, onText)
        SummaryProvider.LITERT_GEMMA -> summarizeWithLiteRt(articleText, onText)
    }

    suspend fun removeLiteRtModel() = liteRtMutex.withLock {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                liteRtEngine?.let { engine ->
                    if (engine.isInitialized()) engine.close()
                }
                liteRtEngine = null
            }
            modelHashFile.delete()
            if (modelFile.exists() && !modelFile.delete()) {
                throw IllegalStateException("Could not remove the downloaded LiteRT model.")
            }
        }
    }

    fun close() {
        synchronized(lock) {
            geminiSummarizers.values.forEach { it.close() }
            geminiSummarizers.clear()
            liteRtEngine?.let { engine ->
                if (engine.isInitialized()) engine.close()
            }
            liteRtEngine = null
        }
    }

    private suspend fun summarizeWithGeminiNano(
        articleText: String,
        language: String?,
        onText: (String) -> Unit,
    ): SummaryRunResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            throw IllegalStateException("Gemini Nano is not supported on this Android version.")
        }
        val languageCode = language?.substringBefore('-')?.substringBefore('_')?.lowercase(Locale.ROOT)
        val languageType = when (languageCode) {
            "ja" -> SummarizerOptions.Language.JAPANESE
            "ko" -> SummarizerOptions.Language.KOREAN
            else -> SummarizerOptions.Language.ENGLISH
        }
        val client = summarizer(languageType)
        val initializationStarted = SystemClock.elapsedRealtime()
        client.prepareInferenceEngine().await()
        val initializationMs = SystemClock.elapsedRealtime() - initializationStarted

        val request = SummarizationRequest.builder(articleText).build()
        val streamedText = StringBuilder()
        val inferenceStarted = SystemClock.elapsedRealtime()
        val result = client.runInference(request, object : StreamingCallback {
            override fun onNewText(additionalText: String) {
                streamedText.append(additionalText)
                onText(streamedText.toString())
            }
        }).await()
        val summary = result.summary
        if (summary.isBlank()) throw IllegalStateException("Gemini Nano returned an empty summary.")
        return SummaryRunResult(
            summary,
            initializationMs,
            SystemClock.elapsedRealtime() - inferenceStarted,
        )
    }

    private suspend fun summarizeWithLiteRt(
        articleText: String,
        onText: (String) -> Unit,
    ): SummaryRunResult = liteRtMutex.withLock {
        if (!isTensorG5()) throw IllegalStateException("The LiteRT model is only built for Tensor G5 devices.")
        ensureModelIntegrity()
        val (engine, initializationMs) = getLiteRtEngine()
        val conversation = engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(
                    "You summarize news articles accurately. Do not add facts not present in the article.",
                ),
                maxOutputToken = MAX_OUTPUT_TOKENS,
            ),
        )
        val output = StringBuilder()
        val prompt = buildString {
            append("Summarize this article in three concise bullet points. Preserve important names, dates, numbers, and attribution. ")
            append("Use only facts in the article and do not speculate.\n\n")
            append(articleText)
        }
        val inferenceStarted = SystemClock.elapsedRealtime()
        try {
            withContext(Dispatchers.IO) {
                conversation.sendMessageAsync(prompt, maxOutputToken = MAX_OUTPUT_TOKENS).collect { message ->
                    output.append(message.toString())
                    onText(output.toString())
                }
            }
        } finally {
            conversation.close()
        }
        val summary = output.toString().trim()
        if (summary.isBlank()) throw IllegalStateException("The LiteRT model returned an empty summary.")
        SummaryRunResult(summary, initializationMs, SystemClock.elapsedRealtime() - inferenceStarted)
    }

    private suspend fun getLiteRtEngine(): Pair<Engine, Long> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            liteRtEngine?.takeIf(Engine::isInitialized)?.let { return@withContext it to 0L }
            val engine = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = Backend.NPU(context.applicationInfo.nativeLibraryDir),
                    cacheDir = context.cacheDir.absolutePath,
                ),
            )
            val started = SystemClock.elapsedRealtime()
            try {
                engine.initialize()
            } catch (e: Exception) {
                if (engine.isInitialized()) engine.close()
                throw IllegalStateException("Could not initialize the Tensor G5 NPU model: ${e.message ?: e.javaClass.simpleName}", e)
            }
            liteRtEngine = engine
            engine to (SystemClock.elapsedRealtime() - started)
        }
    }

    private suspend fun ensureModelIntegrity() = withContext(Dispatchers.IO) {
        if (!modelFile.isFile || modelFile.length() != MODEL_SIZE_BYTES) {
            throw IllegalStateException("Download the LiteRT model before using it.")
        }
        if (modelHashFile.isFile && modelHashFile.readText() == MODEL_SHA256) return@withContext

        val digest = MessageDigest.getInstance("SHA-256")
        modelFile.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        if (digest.digest().toHex() != MODEL_SHA256) {
            modelFile.delete()
            modelHashFile.delete()
            throw IllegalStateException("The saved LiteRT model failed its integrity check. Download it again.")
        }
        modelHashFile.writeText(MODEL_SHA256)
    }

    private fun summarizer(language: Int = SummarizerOptions.Language.ENGLISH): Summarizer = synchronized(lock) {
        geminiSummarizers.getOrPut(language) {
            Summarization.getClient(
                SummarizerOptions.builder(context)
                    .setInputType(SummarizerOptions.InputType.ARTICLE)
                    .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
                    .setLanguage(language)
                    .build(),
            )
        }
    }

    private fun isModelDownloaded(): Boolean =
        modelFile.isFile && modelFile.length() == MODEL_SIZE_BYTES

    private fun isTensorG5(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            Build.SOC_MODEL.contains("Tensor G5", ignoreCase = true) &&
            Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }

    private companion object {
        const val MODEL_FILE_NAME = "gemma3-1b-tensor-g5.litertlm"
        const val MODEL_SIZE_BYTES = 1_653_210_512L
        const val MIN_FREE_SPACE_BYTES = 100L * 1024 * 1024
        const val MAX_OUTPUT_TOKENS = 160
        const val MODEL_SHA256 = "744cc04e312dcccf4c6bcadc47269a8bef050636037ba073e68eac9bc7cba093"
        const val MODEL_URL =
            "https://huggingface.co/litert-community/Gemma3-1B-IT-Tensor-NPU/resolve/c8d7806dc0b810ccbd51286dd977dd0688efff6f/Gemma3-1B-IT_int8_aot_ekv4096_G5.litertlm"
    }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
