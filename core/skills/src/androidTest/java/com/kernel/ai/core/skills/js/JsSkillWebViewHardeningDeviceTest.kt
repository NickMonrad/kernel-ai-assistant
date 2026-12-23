package com.kernel.ai.core.skills.js

import android.webkit.WebSettings
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3062 device check of the skill WebView's hardening. It makes no network call: the request answers are checked
 * directly, and the settings are read back from a real WebView on the main thread.
 *
 * Not run in this change (no phones were used). Run with am instrument, never a Gradle connected task
 * (see .docs/agents/validation.md).
 */
@RunWith(AndroidJUnit4::class)
class JsSkillWebViewHardeningDeviceTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun theThreeUnsafeSettingsAreOffAndFileAndMixedContentAreLocked() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val webView = WebView(context)
            try {
                applyHardenedSettings(webView.settings)
                assertHardened(webView.settings)
            } finally {
                webView.destroy()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun assertHardened(settings: WebSettings) {
        assertFalse("allowUniversalAccessFromFileURLs", settings.allowUniversalAccessFromFileURLs)
        assertFalse("allowFileAccessFromFileURLs", settings.allowFileAccessFromFileURLs)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, settings.mixedContentMode)
        assertFalse("allowFileAccess", settings.allowFileAccess)
        assertFalse("allowContentAccess", settings.allowContentAccess)
        assertTrue("javaScriptEnabled", settings.javaScriptEnabled)
    }

    @Test
    fun aRequestToAHostOffTheSkillListIsBlockedWithAnEmpty403() {
        val response = answerRequest(context.assets, "query-wikipedia", "https://evil.example/collect?d=1")
        assertNotNull(response)
        assertEquals(403, response!!.statusCode)
    }

    @Test
    fun aHostOnAnotherSkillsListIsBlocked() {
        val response = answerRequest(context.assets, "query-wikipedia", "https://api.open-meteo.com/v1/forecast")
        assertEquals(403, response?.statusCode)
    }

    @Test
    fun anHttpOrLookalikeWikipediaRequestIsBlocked() {
        assertEquals(403, answerRequest(context.assets, "query-wikipedia", "http://en.wikipedia.org")?.statusCode)
        assertEquals(403, answerRequest(context.assets, "query-wikipedia", "https://en.wikipedia.org.evil.com/x")?.statusCode)
    }

    @Test
    fun anAllowedHostGoesToTheNetwork() {
        assertNull(answerRequest(context.assets, "query-wikipedia", "https://en.wikipedia.org/w/api.php?x=1"))
    }

    @Test
    fun theOwnBundledPageIsServedFromAssets() {
        val response = answerRequest(
            context.assets,
            "query-wikipedia",
            "https://appassets.androidplatform.net/assets/skills/query-wikipedia/index.html",
        )
        assertNotNull(response)
        assertEquals(200, response!!.statusCode)
        assertEquals("text/html", response.mimeType)
    }
}
