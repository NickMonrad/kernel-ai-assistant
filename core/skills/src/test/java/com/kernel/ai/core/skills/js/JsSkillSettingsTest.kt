package com.kernel.ai.core.skills.js

import android.webkit.WebSettings
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test

class JsSkillSettingsTest {

    @Suppress("DEPRECATION")
    @Test
    fun `the skill WebView settings set every flag, with both file-URL flags explicitly off`() {
        val settings = mockk<WebSettings>(relaxed = true)

        applyHardenedSettings(settings)

        verify { settings.javaScriptEnabled = true }
        verify { settings.allowFileAccess = false }
        verify { settings.allowContentAccess = false }
        verify { settings.allowFileAccessFromFileURLs = false }
        verify { settings.allowUniversalAccessFromFileURLs = false }
        verify { settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW }
        verify { settings.cacheMode = WebSettings.LOAD_NO_CACHE }
    }
}
