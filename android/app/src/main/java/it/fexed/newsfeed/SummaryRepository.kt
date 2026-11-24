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

internal enum class LiteRtExecutionBackend {
    CPU,
    GPU,
    NPU,
}

internal data class LiteRtModelSpec(
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val downloadUrl: String,
    val description: String,
    val target: String,
    val backends: List<LiteRtExecutionBackend>,
    val maxOutputTokens: Int,
)

private val tensorG3Model = LiteRtModelSpec(
    fileName = "gemma3-1b-tensor-g3.litertlm",
    sizeBytes = 584_417_280L,
    sha256 = "1325ae366d31950f137c9c357b9fa89448b176d76998180c08ceaca78bba98be",
    downloadUrl = "https://huggingface.co/cuesetac/gemma-3-1b-it-litertlm/resolve/fa24f0b6d88a93cb4610ab958480a52525cc720a/Gemma3-1B-IT_multi-prefill-seq_q4_ekv4096.litertlm",
    description = "Tensor G3 GPU/CPU · 584 MB",
    target = "Tensor G3 GPU/CPU",
    backends = listOf(LiteRtExecutionBackend.GPU, LiteRtExecutionBackend.CPU),
    maxOutputTokens = 96,
)

private val tensorG5Model = LiteRtModelSpec(
    fileName = "gemma3-1b-tensor-g5.litertlm",
    sizeBytes = 1_653_210_512L,
    sha256 = "744cc04e312dcccf4c6bcadc47269a8bef050636037ba073e68eac9bc7cba093",
    downloadUrl = "https://huggingface.co/litert-community/Gemma3-1B-IT-Tensor-NPU/resolve/c8d7806dc0b810ccbd51286dd977dd0688efff6f/Gemma3-1B-IT_int8_aot_ekv4096_G5.litertlm",
    description = "Tensor G5 NPU · 1.65 GB",
    target = "Tensor G5 NPU",
    backends = listOf(LiteRtExecutionBackend.NPU),
    maxOutputTokens = 160,
)

internal fun liteRtModelSpecForDevice(
    socModel: String,
    sdkInt: Int,
    supportedAbis: Set<String>,
): LiteRtModelSpec? {
    if (sdkInt < Build.VERSION_CODES.S || "arm64-v8a" !in supportedAbis) return null
    return when {
        socModel.contains("Tensor G3", ignoreCase = true) -> tensorG3Model
        socModel.contains("Tensor G5", ignoreCase = true) -> tensorG5Model
        else -> null
    }
}

internal fun withAlternativeProviderHint(error: String?, hasAlternative: Boolean): String? =
    if (error != null && hasAlternative) "$error An alternative on-device model is available." else error

internal fun formatSummaryBulletMarkers(text: String): String =
    SUMMARY_BULLET_PATTERN.replace(text, "$1•$2")

// AICore can report missing feature provisioning as 606 instead of UNAVAILABLE.
private const val AICORE_FEATURE_NOT_FOUND_ERROR_CODE = 606
private val SUMMARY_BULLET_PATTERN = Regex("(?m)^([ \\t]*)\\*([ \\t]+)")

internal fun geminiAvailabilityError(errorCode: Int, detail: String): String =
    if (errorCode == AICORE_FEATURE_NOT_FOUND_ERROR_CODE) {
        "Gemini Nano summarization is not provisioned by AICore on this device. Check for system updates and retry."
    } else {
        "Could not check Gemini Nano availability: $detail"
    }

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

    suspend fun discoverProviders(): ProviderDiscovery = withContext(Dispatchers.IO) {
        val options = mutableListOf<SummaryProviderOption>()
        var error: String? = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                when (summarizer().checkFeatureStatus().await()) {
                    FeatureStatus.UNAVAILABLE -> error = "Gemini Nano summarization is not available on this device."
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
            } catch (e: GenAiException) {
                error = geminiAvailabilityError(e.errorCode, e.message ?: e.javaClass.simpleName)
            } catch (e: Exception) {
                error = "Could not check Gemini Nano availability: ${e.message ?: e.javaClass.simpleName}"
            }
        }

        val modelSpec = currentLiteRtModelSpec()
        if (modelSpec != null) {
            options += SummaryProviderOption(
                SummaryProvider.LITERT_GEMMA,
                if (isModelDownloaded(modelSpec)) ProviderState.READY else ProviderState.DOWNLOADABLE,
                modelSpec.description,
            )
        }
        if (options.isEmpty() && error != null && modelSpec == null) {
            error = "$error The alternate LiteRT model requires a supported Tensor G3 or Tensor G5 device, so no compatible summarizer is currently available."
        }
        ProviderDiscovery(
            options,
            withAlternativeProviderHint(error, options.any { it.provider != SummaryProvider.GEMINI_NANO }),
        )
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
        val modelSpec = currentLiteRtModelSpec()
            ?: throw IllegalStateException("The LiteRT model is not available for this device.")
        val modelFile = modelFile(modelSpec)
        val modelHashFile = modelHashFile(modelSpec)
        modelFile.parentFile?.mkdirs()
        val temporaryFile = File(modelFile.parentFile, "${modelSpec.fileName}.download")
        var existingBytes = temporaryFile.length()
        if (existingBytes > modelSpec.sizeBytes) {
            if (!temporaryFile.delete()) throw IllegalStateException("Could not clear the incomplete model download.")
            existingBytes = 0
        }
        val started = SystemClock.elapsedRealtime()
        if (existingBytes == modelSpec.sizeBytes) {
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
            val downloadedHash = digest.digest().toHex()
            if (downloadedHash == modelSpec.sha256) {
                installVerifiedModel(temporaryFile, modelFile, modelHashFile, downloadedHash)
                onProgress(modelSpec.sizeBytes, modelSpec.sizeBytes)
                return@withContext SystemClock.elapsedRealtime() - started
            }
            if (!temporaryFile.delete()) {
                throw IllegalStateException("The incomplete model download could not be cleared.")
            }
            existingBytes = 0
        }
        removePreviousTensorG3NpuModelIfPresent(modelSpec)
        val requiredBytes = modelSpec.sizeBytes - existingBytes + MIN_FREE_SPACE_BYTES
        val availableBytes = StatFs(context.noBackupFilesDir.absolutePath).availableBytes
        if (availableBytes < requiredBytes) {
            throw IllegalStateException("More free storage is required to finish downloading the LiteRT model.")
        }

        val connection = URL(modelSpec.downloadUrl).openConnection() as HttpURLConnection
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
            val expectedResponseBytes = modelSpec.sizeBytes - offset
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
            onProgress(total, modelSpec.sizeBytes)
            connection.inputStream.use { input ->
                FileOutputStream(temporaryFile, offset > 0).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > modelSpec.sizeBytes) throw IllegalStateException("The downloaded model is larger than expected.")
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        onProgress(total, modelSpec.sizeBytes)
                    }
                    output.fd.sync()
                }
            }
            val downloadedHash = digest.digest().toHex()
            if (total != modelSpec.sizeBytes || downloadedHash != modelSpec.sha256) {
                temporaryFile.delete()
                throw IllegalStateException("The downloaded model failed its size or integrity check.")
            }
            installVerifiedModel(temporaryFile, modelFile, modelHashFile, downloadedHash)
            onProgress(total, modelSpec.sizeBytes)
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
            val modelSpec = currentLiteRtModelSpec()
                ?: throw IllegalStateException("The LiteRT model is not available for this device.")
            val modelFile = modelFile(modelSpec)
            val modelHashFile = modelHashFile(modelSpec)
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
        val modelSpec = currentLiteRtModelSpec()
            ?: throw IllegalStateException("The LiteRT model is not available for this device.")
        ensureModelIntegrity(modelSpec)
        val (engine, initializationMs) = getLiteRtEngine(modelSpec)
        val conversation = engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(
                    "You summarize news articles accurately. Do not add facts not present in the article.",
                ),
                maxOutputToken = modelSpec.maxOutputTokens,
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
                conversation.sendMessageAsync(prompt, maxOutputToken = modelSpec.maxOutputTokens).collect { message ->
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

    private suspend fun getLiteRtEngine(modelSpec: LiteRtModelSpec): Pair<Engine, Long> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            liteRtEngine?.takeIf(Engine::isInitialized)?.let { return@withContext it to 0L }
            val started = SystemClock.elapsedRealtime()
            var lastFailure: Throwable? = null
            for (executionBackend in modelSpec.backends) {
                val engine = try {
                    Engine(
                        EngineConfig(
                            modelPath = modelFile(modelSpec).absolutePath,
                            backend = backendFor(executionBackend),
                            cacheDir = context.cacheDir.absolutePath,
                        ),
                    )
                } catch (e: Exception) {
                    lastFailure?.let(e::addSuppressed)
                    lastFailure = e
                    continue
                } catch (e: LinkageError) {
                    lastFailure?.let(e::addSuppressed)
                    lastFailure = e
                    continue
                }
                try {
                    engine.initialize()
                    liteRtEngine = engine
                    return@withContext engine to (SystemClock.elapsedRealtime() - started)
                } catch (e: CancellationException) {
                    closeFailedEngine(engine, e)
                    throw e
                } catch (e: Exception) {
                    closeFailedEngine(engine, e)
                    lastFailure?.let(e::addSuppressed)
                    lastFailure = e
                } catch (e: LinkageError) {
                    closeFailedEngine(engine, e)
                    lastFailure?.let(e::addSuppressed)
                    lastFailure = e
                }
            }
            val failure = lastFailure ?: IllegalStateException("No LiteRT execution backend is configured.")
            throw IllegalStateException(
                "Could not initialize the ${modelSpec.target} model: ${failure.message ?: failure.javaClass.simpleName}",
                failure,
            )
        }
    }

    private fun backendFor(backend: LiteRtExecutionBackend): Backend = when (backend) {
        LiteRtExecutionBackend.CPU -> Backend.CPU()
        LiteRtExecutionBackend.GPU -> Backend.GPU()
        LiteRtExecutionBackend.NPU -> Backend.NPU(context.applicationInfo.nativeLibraryDir)
    }

    private fun closeFailedEngine(engine: Engine, failure: Throwable) {
        try {
            engine.close()
        } catch (closeFailure: Exception) {
            failure.addSuppressed(closeFailure)
        } catch (closeFailure: LinkageError) {
            failure.addSuppressed(closeFailure)
        }
    }

    private suspend fun ensureModelIntegrity(modelSpec: LiteRtModelSpec) = withContext(Dispatchers.IO) {
        val modelFile = modelFile(modelSpec)
        val modelHashFile = modelHashFile(modelSpec)
        if (!modelFile.isFile || modelFile.length() != modelSpec.sizeBytes) {
            throw IllegalStateException("Download the LiteRT model before using it.")
        }
        if (modelHashFile.isFile && modelHashFile.readText() == modelSpec.sha256) return@withContext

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
        if (digest.digest().toHex() != modelSpec.sha256) {
            modelFile.delete()
            modelHashFile.delete()
            throw IllegalStateException("The saved LiteRT model failed its integrity check. Download it again.")
        }
        modelHashFile.writeText(modelSpec.sha256)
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

    private fun isModelDownloaded(modelSpec: LiteRtModelSpec): Boolean {
        val modelFile = modelFile(modelSpec)
        return modelFile.isFile && modelFile.length() == modelSpec.sizeBytes
    }

    private fun removePreviousTensorG3NpuModelIfPresent(modelSpec: LiteRtModelSpec) {
        if (modelSpec != tensorG3Model) return
        val previousModelFile = modelFile(modelSpec)
        val previousHashFile = modelHashFile(modelSpec)
        if (previousModelFile.length() != LEGACY_TENSOR_G3_MODEL_SIZE_BYTES ||
            !previousHashFile.isFile ||
            previousHashFile.readText() != LEGACY_TENSOR_G3_MODEL_SHA256
        ) {
            return
        }
        if (!previousModelFile.delete()) {
            throw IllegalStateException("Could not remove the incompatible previous Tensor G3 model.")
        }
        previousHashFile.delete()
    }

    private fun installVerifiedModel(
        temporaryFile: File,
        modelFile: File,
        modelHashFile: File,
        sha256: String,
    ) {
        if (modelFile.exists() && !modelFile.delete()) {
            throw IllegalStateException("Could not replace the previous LiteRT model.")
        }
        if (!temporaryFile.renameTo(modelFile)) {
            throw IllegalStateException("Could not save the downloaded model.")
        }
        modelHashFile.writeText(sha256)
    }

    private fun currentLiteRtModelSpec(): LiteRtModelSpec? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return liteRtModelSpecForDevice(
            socModel = Build.SOC_MODEL,
            sdkInt = Build.VERSION.SDK_INT,
            supportedAbis = Build.SUPPORTED_ABIS.toSet(),
        )
    }

    private fun modelFile(modelSpec: LiteRtModelSpec): File =
        File(File(context.noBackupFilesDir, "models"), modelSpec.fileName)

    private fun modelHashFile(modelSpec: LiteRtModelSpec): File =
        File(modelFile(modelSpec).parentFile, "${modelSpec.fileName}.sha256")

    private companion object {
        const val MIN_FREE_SPACE_BYTES = 100L * 1024 * 1024
        const val LEGACY_TENSOR_G3_MODEL_SIZE_BYTES = 874_631_968L
        const val LEGACY_TENSOR_G3_MODEL_SHA256 = "43f1b935cc24fb2e636f3ef910ad02ee838cebe2393900da3d2a629ffd091c3e"
    }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
