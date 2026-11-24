package it.fexed.newsfeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SummaryRepositoryTest {
    @Test
    fun reportsUnprovisionedAicoreFeatureAsUnavailable() {
        assertEquals(
            "Gemini Nano summarization is not provisioned by AICore on this device. Check for system updates and retry.",
            geminiAvailabilityError(606, "FEATURE_NOT_FOUND"),
        )
    }

    @Test
    fun preservesUnexpectedAvailabilityErrors() {
        assertEquals(
            "Could not check Gemini Nano availability: service busy",
            geminiAvailabilityError(9, "service busy"),
        )
    }

    @Test
    fun exposesTensorG3ModelForArm64AndroidDevices() {
        val model = liteRtModelSpecForDevice("Tensor G3", 37, setOf("arm64-v8a"))

        assertNotNull(model)
        assertEquals("gemma3-1b-tensor-g3.litertlm", model?.fileName)
        assertEquals(584_417_280L, model?.sizeBytes ?: 0L)
        assertEquals("Tensor G3 GPU/CPU · 584 MB", model?.description)
        assertEquals(
            listOf(LiteRtExecutionBackend.GPU, LiteRtExecutionBackend.CPU),
            model?.backends,
        )
        assertEquals(96, model?.maxOutputTokens ?: 0)
    }

    @Test
    fun keepsTensorG5ModelAndRejectsUnsupportedDevices() {
        val model = liteRtModelSpecForDevice("Tensor G5", 37, setOf("arm64-v8a"))

        assertNotNull(model)
        assertEquals("gemma3-1b-tensor-g5.litertlm", model?.fileName)
        assertEquals(1_653_210_512L, model?.sizeBytes ?: 0L)
        assertEquals(listOf(LiteRtExecutionBackend.NPU), model?.backends)
        assertNull(liteRtModelSpecForDevice("Tensor G4", 37, setOf("arm64-v8a")))
        assertNull(liteRtModelSpecForDevice("Tensor G3", 37, setOf("x86_64")))
        assertNull(liteRtModelSpecForDevice("Tensor G3", 30, setOf("arm64-v8a")))
    }

    @Test
    fun availabilityErrorExplainsWhenAnAlternativeIsAvailable() {
        val error = "Gemini Nano summarization is not provisioned by AICore on this device."

        assertEquals(
            "$error An alternative on-device model is available.",
            withAlternativeProviderHint(error, hasAlternative = true),
        )
        assertEquals(error, withAlternativeProviderHint(error, hasAlternative = false))
    }

    @Test
    fun formatsMarkdownListMarkersAsTypographicBullets() {
        assertEquals(
            "• First point\n  • Second point\nAn inline * stays unchanged",
            formatSummaryBulletMarkers("* First point\n  * Second point\nAn inline * stays unchanged"),
        )
    }
}
