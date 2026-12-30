package com.kernel.ai.core.skills.js

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "KernelAI"
private const val TIMEOUT_MS = 15_000L
private const val BRIDGE_NAME = "Android"

/**
 * Executes a JavaScript skill packaged in `assets/skills/<skillName>/index.html`.
 *
 * Mirrors Google AI Edge Gallery's JS skill execution model:
 *  1. The skill's HTML file is loaded into a hidden WebView.
 *  2. `ai_edge_gallery_get_result(args)` is called asynchronously via JS injection.
 *  3. The skill calls `Android.onResult(json)` back to the native bridge.
 *  4. The result is returned as a String to the calling coroutine.
 *
 * WebView must be created on the main thread; the coroutine suspends on the main
 * dispatcher so the message loop can process WebView callbacks without blocking.
 *
 * Security (#3062): the page is served from `https://appassets.androidplatform.net`, so it has a real https origin
 * and the browser's CORS rules apply. The page's Content-Security-Policy limits `connect-src` to the skill's own hosts,
 * which also covers redirect targets and WebSockets. [JsSkillWebViewClient] answers the sub-requests it sees: an
 * off-list request gets an empty 403. Navigation away from the page is blocked. File and universal access stay off.
 */
@Singleton
class JsSkillRunner @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    suspend fun execute(skillName: String, args: Map<String, String>): String {
        // Refused before any WebView exists (#3062). RunJsSkill turns this into the usual failure reply.
        require(JsSkillAllowlist.isBundledSkill(skillName)) { "Unknown JS skill name." }
        return runInWebView(skillName, args)
    }

    private suspend fun runInWebView(skillName: String, args: Map<String, String>): String =
        withContext(Dispatchers.Main) {
            val call = JsSkillCall(skillName)
            val webView = newSkillWebView(context)
            try {
                webView.addJavascriptInterface(ResultBridge(call), BRIDGE_NAME)

                val argsJson = JSONObject(args as Map<*, *>).toString()

                webView.webViewClient = JsSkillWebViewClient(context.assets, skillName, call) { view ->
                    val js = """
                        (async () => {
                            try {
                                const result = await ai_edge_gallery_get_result($argsJson);
                                $BRIDGE_NAME.onResult(JSON.stringify({success:true,result:String(result)}));
                            } catch(e) {
                                $BRIDGE_NAME.onResult(JSON.stringify({success:false,error:String(e)}));
                            }
                        })();
                    """.trimIndent()
                    view.evaluateJavascript(js, null)
                }

                webView.loadUrl("https://${JsSkillAllowlist.ORIGIN_HOST}/assets/skills/$skillName/index.html")
                Log.d(TAG, "JsSkillRunner: loading skill=$skillName argKeys=${args.keys}")

                withTimeoutOrNull(TIMEOUT_MS) { call.await() }
                    ?: throw Exception("JS skill '$skillName' timed out after ${TIMEOUT_MS / 1000}s")
            } finally {
                call.destroyWebView { webView.destroy() }
            }
        }

    private class ResultBridge(private val call: JsSkillCall) {
        @JavascriptInterface
        fun onResult(jsonResult: String) {
            if (call.isCompleted) return
            try {
                val obj = JSONObject(jsonResult)
                if (obj.optBoolean("success", false)) {
                    call.succeed(obj.optString("result", ""))
                } else {
                    call.fail(Exception(obj.optString("error", "Unknown JS error")))
                }
            } catch (e: Exception) {
                call.fail(e)
            }
        }
    }
}

/**
 * The WebView settings for a bundled skill page (#3062). File and universal access and mixed content stay off:
 * the page loads over https from the app's own origin, so it needs none of them.
 */
@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
internal fun applyHardenedSettings(settings: WebSettings) {
    settings.javaScriptEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.allowFileAccessFromFileURLs = false
    settings.allowUniversalAccessFromFileURLs = false
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.cacheMode = WebSettings.LOAD_NO_CACHE
}

/**
 * The one place a skill WebView is made (#3062). The runner and the device test both use it, so the device test checks
 * the settings the runner really gets.
 */
internal fun newSkillWebView(context: Context): WebView =
    WebView(context).also { applyHardenedSettings(it.settings) }

/**
 * The WebViewClient for one skill call (#3062). Answers every sub-request it sees with [answerRequest], blocks all
 * navigation, and injects the skill call once the page has finished loading via [injectCall].
 *
 * A 403 from [answerRequest] is reported to onReceivedHttpError (not overridden here), so a blocked sub-request does
 * not fail the lookup through onReceivedError.
 */
internal class JsSkillWebViewClient(
    private val assets: AssetManager,
    private val skillName: String,
    private val call: JsSkillCall,
    private val injectCall: (WebView) -> Unit,
) : WebViewClient() {
    private var callInjected = false

    override fun onPageFinished(view: WebView, url: String) {
        if (callInjected || call.isCompleted || url == "about:blank") return
        callInjected = true
        injectCall(view)
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        answerRequest(assets, skillName, request.url.toString())

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest?,
        error: WebResourceError?,
    ) {
        call.fail(Exception("WebView load error: ${error?.description}"))
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean =
        call.onRendererGone(
            didCrash = detail.didCrash(),
            rendererPriority = detail.rendererPriorityAtExit(),
            destroy = { view.destroy() },
        )
}

/**
 * Answers one sub-request of a skill WebView (#3062). Returns the bundled page for this skill, null to let the
 * request go to the network (an allowed host for this skill), or an empty 403 for anything else.
 */
internal fun answerRequest(assets: AssetManager, skillName: String, url: String): WebResourceResponse? {
    val pagePath = JsSkillAllowlist.pageAssetPath(url)
    if (pagePath != null) {
        if (pagePath != "skills/$skillName/index.html") return blocked()
        val headers = JsSkillAllowlist.pageResponseHeaders(skillName) ?: return blocked()
        return try {
            WebResourceResponse(
                "text/html", "UTF-8", 200, "OK",
                headers,
                assets.open(pagePath),
            )
        } catch (e: IOException) {
            Log.e(TAG, "JsSkillRunner: bundled page missing: $pagePath", e)
            WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
    }
    if (JsSkillAllowlist.isRequestAllowed(skillName, url)) return null
    Log.w(TAG, "JsSkillRunner: blocked request skill=$skillName")
    return blocked()
}

private fun blocked(): WebResourceResponse =
    WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

/**
 * One `JsSkillRunner.execute` call. Owns the pending result and guarantees it completes once:
 * later bridge results, load errors, or renderer-gone callbacks are ignored after the first.
 * Kept free of WebView types so the completion rules are unit-testable on the JVM.
 */
internal class JsSkillCall(private val skillName: String) {
    private val deferred = CompletableDeferred<String>()
    private var webViewDestroyed = false

    val isCompleted: Boolean get() = deferred.isCompleted

    suspend fun await(): String = deferred.await()

    /** Returns false if the call already completed. */
    fun succeed(result: String): Boolean = deferred.complete(result)

    /** Returns false if the call already completed. */
    fun fail(error: Throwable): Boolean = deferred.completeExceptionally(error)

    /**
     * The WebView renderer was killed (for example by lmkd). Fails the call once with
     * [JsSkillRendererGoneException], destroys the WebView, and returns true so the
     * default crash-the-app behaviour (returning false) does not apply.
     */
    fun onRendererGone(
        didCrash: Boolean,
        rendererPriority: Int,
        destroy: () -> Unit,
    ): Boolean {
        Log.w(
            TAG,
            "JsSkillRunner: renderer gone skill=$skillName didCrash=$didCrash " +
                "rendererPriorityAtExit=$rendererPriority alreadyCompleted=${deferred.isCompleted}",
        )
        fail(JsSkillRendererGoneException())
        destroyWebView(destroy)
        return true
    }

    /**
     * Destroys the WebView at most once; called from both the renderer-gone path and `finally`.
     * Must be called on the main thread: `WebView.destroy()` is main-thread only.
     */
    fun destroyWebView(destroy: () -> Unit) {
        if (webViewDestroyed) return
        webViewDestroyed = true
        destroy()
    }
}

/** Surfaced to the model/user as a failed skill result; the caller may retry. */
internal class JsSkillRendererGoneException :
    Exception("The JS renderer was interrupted; please try again.")
