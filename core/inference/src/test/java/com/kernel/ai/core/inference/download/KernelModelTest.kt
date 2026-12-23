package com.kernel.ai.core.inference.download

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KernelModelTest {

    @Test
    fun `isDeprecated defaults to false for all current models`() {
        KernelModel.entries.forEach { model ->
            assertFalse(model.isDeprecated, "Unexpected deprecated model ${model.name}")
        }
    }

    @Test
    fun `Arctic assets use a stable ungated rolling release source`() {
        val model = KernelModel.ARCTIC_EMBED_M_V1_5
        val vocab = KernelModel.ARCTIC_EMBED_V1_5_VOCAB
        val releasePrefix =
            "https://github.com/NickMonrad/kernel-ai-assistant/releases/download/model-arctic-embed-m-v1.5-current/"

        assertTrue(model.isRequired)
        assertFalse(model.isGated)
        assertEquals("arctic-embed-m-v1.5-int8.tflite", model.fileName)
        assertEquals(113_850_784L, model.approxSizeBytes)
        assertEquals("${releasePrefix}${model.fileName}", model.downloadUrl)
        assertTrue(vocab.isRequired)
        assertFalse(vocab.isGated)
        assertEquals("arctic-embed-m-v1.5-vocab.txt", vocab.fileName)
        assertEquals(231_508L, vocab.approxSizeBytes)
        assertEquals("${releasePrefix}${vocab.fileName}", vocab.downloadUrl)
    }

    @Test
    fun `every model has its own file name`() {
        val names = KernelModel.entries.map { it.fileName }
        assertEquals(names.size, names.toSet().size, "duplicate fileName among ${names.groupBy { it }.filterValues { it.size > 1 }.keys}")
    }

    @Test
    fun `Gemma and asr4all downloads show the Terms link, other models do not`() {
        assertTrue(KernelModel.GEMMA_4_E4B.showsTermsOfUseLink)
        assertTrue(KernelModel.GEMMA_4_E2B.showsTermsOfUseLink)
        KernelModel.entries.filter { it.requiresTermsAcceptance }.forEach { model ->
            assertTrue(model.showsTermsOfUseLink, model.name)
        }
        assertFalse(KernelModel.ARCTIC_EMBED_M_V1_5.showsTermsOfUseLink)
    }

    @Test
    fun `no model download uses resolve main or lacks a sha256, except the reviewed exceptions`() {
        val problems = KernelModel.entries
            .filter { it.downloadUrl.isNotBlank() }
            .mapNotNull { model ->
                val exception = UNPINNED_DOWNLOADS[model]
                when {
                    exception != null -> null
                    model.downloadUrl.contains("/resolve/main/") ->
                        "${model.name} uses resolve/main"
                    model.sha256.isNullOrBlank() -> "${model.name} has no sha256"
                    else -> null
                }
            }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun `every unpinned exception is still a download that needs one`() {
        UNPINNED_DOWNLOADS.forEach { (model, reason) ->
            assertTrue(reason.isNotBlank(), "${model.name} needs a reason")
            assertTrue(model.downloadUrl.contains("/resolve/main/"), "${model.name} no longer uses resolve/main")
            assertTrue(model.sha256 == null, "${model.name} now has a sha256: remove it from the exception list")
        }
    }

    @Test
    fun `every pinned download has a sha256 and a sized revision`() {
        KernelModel.entries
            .filter { it.downloadUrl.isNotBlank() && it.sha256 != null }
            .forEach { model ->
                assertTrue(Regex("^[0-9a-f]{64}$").matches(model.sha256!!), "${model.name} sha256 is not 64 lowercase hex")
                assertFalse(model.downloadUrl.contains("/resolve/main/"), "${model.name} is pinned but uses main")
                assertTrue(model.approxSizeBytes > 0L, model.name)
            }
    }

    @Test
    fun `Gemma downloads are the files tested on phones`() {
        val e2b = KernelModel.GEMMA_4_E2B
        assertEquals(
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm",
            e2b.downloadUrl,
        )
        assertEquals(2_481_831_936L, e2b.approxSizeBytes)
        assertEquals("3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415", e2b.sha256)

        val e4b = KernelModel.GEMMA_4_E4B
        assertEquals(
            "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/b36a48015f01c40eb6f973fc4dd3b7e67d1f734e/gemma-4-E4B-it.litertlm",
            e4b.downloadUrl,
        )
        assertEquals(3_486_040_064L, e4b.approxSizeBytes)
        assertEquals("5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d", e4b.sha256)
    }

    @Test
    fun `file names are unchanged by the pin so existing installs are still found`() {
        assertEquals("gemma-4-E2B-it.litertlm", KernelModel.GEMMA_4_E2B.fileName)
        assertEquals("gemma-4-E4B-it.litertlm", KernelModel.GEMMA_4_E4B.fileName)
    }

    private companion object {
        /**
         * Downloads that stay on `resolve/main` with no checksum, because the Hub gives none (the file is a
         * plain git blob, not LFS) or the file needs a login. Each one must name its reason.
         */
        val UNPINNED_DOWNLOADS: Map<KernelModel, String> = mapOf(
            KernelModel.SHERPA_SENSEVOICE_TOKENS to
                "tokens.txt is a plain git file: the Hub gives no sha256 for it (checked 23 Dec 2026)",
            KernelModel.SHERPA_WHISPER_TINY_EN_TOKENS to
                "tokens.txt is a plain git file: the Hub gives no sha256 for it (checked 23 Dec 2026)",
            KernelModel.SHERPA_PARAFORMER_TOKENS to
                "tokens.txt is a plain git file: the Hub gives no sha256 for it (checked 23 Dec 2026)",
        )
    }
}
