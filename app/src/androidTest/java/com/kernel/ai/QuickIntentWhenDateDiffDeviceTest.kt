package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2436 on device: the "when is / when's" get_date_diff pattern through the Android regex engine (ICU). General
 * questions fall through to the model. Date and event targets, and the user's own labels, still route to
 * get_date_diff; the handler decides whether a label resolves. A null classifier means every RegexMatch comes from a
 * pattern.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentWhenDateDiffDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertDateDiff(input: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals(input, "get_date_diff", (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    private fun assertFallsThrough(input: String) {
        val result = router.route(input)
        assertTrue("\"$input\" must fall through to the model, routed: $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun generalWhenQuestions_fallThroughToModel() {
        assertFallsThrough("When's the best time to visit")
        assertFallsThrough("when's a good time to go")
        assertFallsThrough("when is it best to visit Japan")
        assertFallsThrough("when's the best time to plant tomatoes")
    }

    @Test
    fun dateAndEventWhenQuestions_routeToDateDiff() {
        assertDateDiff("when is Christmas")
        assertDateDiff("when's Easter")
        assertDateDiff("when is Mother's Day")
        assertDateDiff("when is next Friday")
        assertDateDiff("when is mums birthday")
        assertDateDiff("when's payday")
        assertDateDiff("When’s my wife’s birthday")
    }

    @Test
    fun whenIsChristmas_carriesTheEventAsTarget() {
        // The target must be the event itself, so the handler can resolve it.
        val result = router.route("when is Christmas") as QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("Christmas", result.intent.params["target_date"])
    }

    @Test
    fun existingDateDiffPhrases_stillRoute() {
        assertDateDiff("how many days until August 22")
        assertDateDiff("how long until my birthday")
    }

    @Test
    fun nzHolidayYearQuestions_routeToDateDiff() {
        // #2447: the "this year" / "next year" holiday pattern compiles and matches under ICU.
        assertDateDiff("when's King's Birthday this year")
        assertDateDiff("when’s King’s Birthday this year")
        assertDateDiff("when is Matariki next year")
        assertDateDiff("when is the labour day this year")
        assertDateDiff("when is Labour Day")
    }
}
