package com.kernel.ai.core.skills.js

import com.kernel.ai.core.skills.intent.LockedActionPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsSkillAllowlistTest {

    private val wikipedia = "https://en.wikipedia.org/api/rest_v1/page/summary/New_Zealand"

    @Test
    fun `skill keys match the bundled skills the lock-screen gate trusts`() {
        assertEquals(LockedActionPolicy.BUNDLED_JS_SKILLS, JsSkillAllowlist.skillNames)
    }

    @Test
    fun `exact host and https are allowed for the skill that owns it`() {
        assertTrue(JsSkillAllowlist.isRequestAllowed("query-wikipedia", wikipedia))
        assertTrue(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://en.wikipedia.org/w/api.php?x=1"))
        assertTrue(JsSkillAllowlist.isRequestAllowed("get-weather-city", "https://api.open-meteo.com/v1/forecast?a=b"))
        assertTrue(
            JsSkillAllowlist.isRequestAllowed(
                "get-weather-city",
                "https://geocoding-api.open-meteo.com/v1/search?name=Auckland",
            ),
        )
    }

    @Test
    fun `a host is refused for a skill it does not belong to`() {
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://api.open-meteo.com/v1/forecast"))
        assertFalse(JsSkillAllowlist.isRequestAllowed("get-weather-city", wikipedia))
    }

    @Test
    fun `lookalike hosts and suffix tricks are refused`() {
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://en.wikipedia.org.evil.com/x"))
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://evil-en.wikipedia.org/x"))
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://evil.com/?h=en.wikipedia.org"))
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://en.wikipedia.org@evil.com/x"))
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://en.wikipedia.org.:443/x"))
    }

    @Test
    fun `plain http is refused and a non-default port is refused`() {
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "http://en.wikipedia.org"))
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "http://en.wikipedia.org/x"))
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://en.wikipedia.org:8443/x"))
        assertTrue(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://en.wikipedia.org:443/x"))
    }

    @Test
    fun `host comparison ignores case, and malformed or unknown-skill requests are refused`() {
        assertTrue(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "https://EN.Wikipedia.org/x"))
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", "not a url"))
        assertFalse(JsSkillAllowlist.isRequestAllowed("no-such-skill", wikipedia))
        assertFalse(JsSkillAllowlist.isRequestAllowed("", wikipedia))
        assertFalse(JsSkillAllowlist.isRequestAllowed("query-wikipedia", ""))
    }

    @Test
    fun `only exact bundled skill names are accepted`() {
        assertTrue(JsSkillAllowlist.isBundledSkill("query-wikipedia"))
        assertTrue(JsSkillAllowlist.isBundledSkill("get-weather-city"))
        assertFalse(JsSkillAllowlist.isBundledSkill(""))
        assertFalse(JsSkillAllowlist.isBundledSkill(" query-wikipedia"))
        assertFalse(JsSkillAllowlist.isBundledSkill("query-wikipedia/"))
        assertFalse(JsSkillAllowlist.isBundledSkill("../query-wikipedia"))
        assertFalse(JsSkillAllowlist.isBundledSkill(".."))
        assertFalse(JsSkillAllowlist.isBundledSkill("/"))
        assertFalse(JsSkillAllowlist.isBundledSkill("QUERY-WIKIPEDIA"))
        assertFalse(JsSkillAllowlist.isBundledSkill("unknown-skill"))
    }

    @Test
    fun `the bundled page for its own skill resolves to its asset path`() {
        assertEquals(
            "skills/query-wikipedia/index.html",
            JsSkillAllowlist.pageAssetPath("https://appassets.androidplatform.net/assets/skills/query-wikipedia/index.html"),
        )
    }

    @Test
    fun `page requests for unknown names, traversal, other hosts or schemes do not resolve`() {
        val origin = "https://appassets.androidplatform.net"
        assertNull(pageUrl(origin, "unknown"))
        assertNull(pageUrl(origin, ".."))
        assertNull(JsSkillAllowlist.pageAssetPath("$origin/assets/skills/../skills/query-wikipedia/index.html"))
        assertNull(JsSkillAllowlist.pageAssetPath("$origin/assets/skills/query-wikipedia/other.html"))
        assertNull(JsSkillAllowlist.pageAssetPath("$origin/assets/skills/query-wikipedia/index.html/extra"))
        assertNull(JsSkillAllowlist.pageAssetPath("http://appassets.androidplatform.net/assets/skills/query-wikipedia/index.html"))
        assertNull(JsSkillAllowlist.pageAssetPath("https://evil.com/assets/skills/query-wikipedia/index.html"))
        assertNull(JsSkillAllowlist.pageAssetPath(wikipedia))
    }

    @Test
    fun `the policy for each skill names exactly its own hosts and blocks everything else`() {
        assertEquals(
            "default-src 'none'; script-src 'unsafe-inline'; connect-src https://en.wikipedia.org; " +
                "base-uri 'none'; form-action 'none'",
            JsSkillAllowlist.contentSecurityPolicy("query-wikipedia"),
        )
        assertEquals(
            "default-src 'none'; script-src 'unsafe-inline'; " +
                "connect-src https://api.open-meteo.com https://geocoding-api.open-meteo.com; " +
                "base-uri 'none'; form-action 'none'",
            JsSkillAllowlist.contentSecurityPolicy("get-weather-city"),
        )
    }

    @Test
    fun `the policy has no wildcard, no eval and no other sources`() {
        for (skill in JsSkillAllowlist.skillNames) {
            val csp = JsSkillAllowlist.contentSecurityPolicy(skill)!!
            assertFalse(csp.contains("*"), skill)
            assertFalse(csp.contains("unsafe-eval"), skill)
            assertFalse(csp.contains("http://"), skill)
        }
    }

    @Test
    fun `the page response carries exactly the CSP header for its own skill`() {
        assertEquals(
            mapOf("Content-Security-Policy" to JsSkillAllowlist.contentSecurityPolicy("query-wikipedia")),
            JsSkillAllowlist.pageResponseHeaders("query-wikipedia"),
        )
        assertNull(JsSkillAllowlist.pageResponseHeaders("no-such-skill"))
    }

    @Test
    fun `an unknown skill has no policy`() {
        assertNull(JsSkillAllowlist.contentSecurityPolicy("no-such-skill"))
        assertNull(JsSkillAllowlist.contentSecurityPolicy("../query-wikipedia"))
        assertNull(JsSkillAllowlist.contentSecurityPolicy(""))
    }

    private fun pageUrl(origin: String, name: String) =
        JsSkillAllowlist.pageAssetPath("$origin/assets/skills/$name/index.html")
}
