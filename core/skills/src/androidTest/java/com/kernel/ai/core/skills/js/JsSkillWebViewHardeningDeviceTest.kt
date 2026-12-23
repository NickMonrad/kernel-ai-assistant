package com.kernel.ai.core.skills.js

import android.content.Context
import android.webkit.JavascriptInterface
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
import java.util.concurrent.ConcurrentHashMap

/**
 * #3062 device check of the skill WebView's hardening. The WebView is made by [newSkillWebView], the same factory the
 * runner uses, so the settings checked here are the ones a real lookup gets. The WebSocket probe counts only a CSP
 * violation, so it fails when the policy is missing; the fetch probe is blocked by the request interceptor. Nothing
 * here reaches a real host: evil.example is refused by the interceptor and the CSP.
 *
 * Not run in this change (no phones were used). Run with am instrument, never a Gradle connected task
 * (see .docs/agents/validation.md).
 */
@RunWith(AndroidJUnit4::class)
class JsSkillWebViewHardeningDeviceTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /**
     * Runs inside the loaded page through the real client. Reports: fetch, websocket, navigation.
     * The WebSocket is "blocked" only when the page's CSP reports a connect-src violation, never on a plain error,
     * because evil.example does not resolve and a missing CSP would otherwise look like a block.
     */
    private val probeJs = """
        document.addEventListener('securitypolicyviolation', (e) => {
          if (String(e.violatedDirective).startsWith('connect-src')) Probe.report('websocket', 'blocked');
        });
        (async () => {
          try { await fetch('https://evil.example/x'); Probe.report('fetch', 'allowed'); }
          catch (e) { Probe.report('fetch', 'blocked'); }
          try {
            const ws = new WebSocket('wss://evil.example/x');
            ws.onopen = () => Probe.report('websocket', 'allowed');
          } catch (e) { /* a CSP block is reported by the violation event above */ }
          setTimeout(() => { location.href = 'https://evil.example/'; }, 100);
          setTimeout(() => Probe.report('navigation', 'stayed:' + location.host), 1500);
        })();
    """.trimIndent()

    @Test
    fun theRealClientBlocksAnOffListFetchWebSocketAndNavigation() {
        val results = ConcurrentHashMap<String, String>()
        val probe = object {
            @JavascriptInterface
            fun report(key: String, value: String) {
                results[key] = value
            }
        }
        lateinit var webView: WebView
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            webView = newSkillWebView(context)
            webView.addJavascriptInterface(probe, "Probe")
            webView.webViewClient = JsSkillWebViewClient(context.assets, "query-wikipedia", JsSkillCall("query-wikipedia")) { view ->
                view.evaluateJavascript(probeJs, null)
            }
            webView.loadUrl("https://appassets.androidplatform.net/assets/skills/query-wikipedia/index.html")
        }
        val deadline = System.currentTimeMillis() + 20_000
        while (results.size < 3 && System.currentTimeMillis() < deadline) Thread.sleep(100)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { webView.destroy() }

        assertEquals("blocked", results["fetch"])
        assertEquals("blocked", results["websocket"])
        assertEquals("stayed:appassets.androidplatform.net", results["navigation"])
    }

    @Test
    fun theThreeUnsafeSettingsAreOffAndFileAndMixedContentAreLocked() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val webView = newSkillWebView(context)
            try {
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
        assertEquals(
            JsSkillAllowlist.contentSecurityPolicy("query-wikipedia"),
            response.responseHeaders["Content-Security-Policy"],
        )
    }
}
