package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2662 review: a trailing word that is a content word ("Cheers" is an album name) keeps its intent and value. */
class QuickIntentRouterAlbumSignOffTest {

    private val router = QuickIntentRouter()

    @Test
    fun `a trailing sign-off word that names an album keeps the album intent`() {
        val result = router.route("play the album Cheers") as? QuickIntentRouter.RouteResult.RegexMatch
        assertTrue(result != null, "expected a regex match")
        assertEquals("play_media_album", result!!.intent.intentName)
        assertEquals("Cheers", result.intent.params["album"])
    }
}
