package com.kernel.ai.core.skills.js

import java.net.URI

/**
 * Fixed rules for the hidden WebView that runs bundled JS skills (#3062). Pure Kotlin so the JVM tests cover them.
 *
 * A bundled page is served from [ORIGIN_HOST] under `/assets/skills/<name>/index.html`. Each skill may reach only the
 * hosts listed for it, over https on the default port. Anything else is refused.
 */
internal object JsSkillAllowlist {

    const val ORIGIN_HOST = "appassets.androidplatform.net"

    /** One fixed host list per bundled skill. Keys must match `LockedActionPolicy.BUNDLED_JS_SKILLS`. */
    private val hostsBySkill: Map<String, Set<String>> = mapOf(
        "query-wikipedia" to setOf("en.wikipedia.org"),
        "get-weather-city" to setOf("geocoding-api.open-meteo.com", "api.open-meteo.com"),
    )

    val skillNames: Set<String> get() = hostsBySkill.keys

    /** Exact match only: no trimming, no case folding, so `/`, `..`, empty and unknown names all fail. */
    fun isBundledSkill(name: String): Boolean = name in hostsBySkill

    /** The asset path (`skills/<name>/index.html`) for a page request, or null when the URL is not that page. */
    fun pageAssetPath(url: String): String? {
        val uri = parse(url) ?: return null
        if (!isPlainHttps(uri) || uri.host.lowercase() != ORIGIN_HOST) return null
        val parts = uri.path?.split('/') ?: return null
        // Expected: "", "assets", "skills", <name>, "index.html"
        if (parts.size != 5 || parts[1] != "assets" || parts[2] != "skills" || parts[4] != "index.html") return null
        val name = parts[3]
        if (!isBundledSkill(name)) return null
        return "skills/$name/index.html"
    }

    /**
     * The Content-Security-Policy header for a bundled page (#3062). It covers what `shouldInterceptRequest` cannot see:
     * redirect targets and WebSockets. The pages use only an inline script, so nothing else is allowed. Null for an
     * unknown skill.
     */
    fun contentSecurityPolicy(skillName: String): String? {
        val hosts = hostsBySkill[skillName] ?: return null
        val connect = hosts.sorted().joinToString(" ") { "https://$it" }
        return "default-src 'none'; script-src 'unsafe-inline'; connect-src $connect; base-uri 'none'; form-action 'none'"
    }

    /** The response headers for a bundled page: the CSP only. Null for an unknown skill. */
    fun pageResponseHeaders(skillName: String): Map<String, String>? =
        contentSecurityPolicy(skillName)?.let { mapOf("Content-Security-Policy" to it) }

    /** True when [skillName] may load [url] from the network. */
    fun isRequestAllowed(skillName: String, url: String): Boolean {
        val hosts = hostsBySkill[skillName] ?: return false
        val uri = parse(url) ?: return false
        return isPlainHttps(uri) && uri.host.lowercase() in hosts
    }

    private fun isPlainHttps(uri: URI): Boolean =
        uri.scheme == "https" && uri.userInfo == null && (uri.port == -1 || uri.port == 443) && uri.host != null

    private fun parse(url: String): URI? = try {
        URI(url)
    } catch (e: Exception) {
        null
    }
}
