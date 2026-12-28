package com.kernel.ai.core.skills.js

import android.content.res.AssetManager
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The real client's overrides, called directly. The Android stubs return false/null for unoverridden methods, so
 * removing an override makes these fail. Status codes and the headers on a response need a device (see the device test).
 */
class JsSkillWebViewClientTest {

    private val client = JsSkillWebViewClient(
        mockk<AssetManager>(relaxed = true),
        "query-wikipedia",
        JsSkillCall("query-wikipedia"),
    ) {}
    private val view = mockk<WebView>(relaxed = true)

    private fun request(url: String): WebResourceRequest {
        val uri = mockk<Uri>()
        every { uri.toString() } returns url
        return mockk<WebResourceRequest> { every { this@mockk.url } returns uri }
    }

    @Test
    fun `navigation away from the page is always blocked`() {
        assertTrue(client.shouldOverrideUrlLoading(view, request("https://evil.example/")))
        assertTrue(client.shouldOverrideUrlLoading(view, request("https://en.wikipedia.org/wiki/Mercury")))
    }

    @Test
    fun `an off-list sub-request gets a response, not the network`() {
        assertNotNull(client.shouldInterceptRequest(view, request("https://evil.example/collect?d=1")))
        assertNotNull(client.shouldInterceptRequest(view, request("http://en.wikipedia.org/x")))
    }

    @Test
    fun `an allowed sub-request for this skill goes to the network`() {
        assertNull(client.shouldInterceptRequest(view, request("https://en.wikipedia.org/w/api.php?x=1")))
    }

    @Test
    fun `the bundled page for this skill gets a response`() {
        assertNotNull(
            client.shouldInterceptRequest(
                view,
                request("https://appassets.androidplatform.net/assets/skills/query-wikipedia/index.html"),
            ),
        )
    }
}
