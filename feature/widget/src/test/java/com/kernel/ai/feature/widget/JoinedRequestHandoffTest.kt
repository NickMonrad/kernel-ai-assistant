package com.kernel.ai.feature.widget

import android.content.Context
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.voice.VoiceOutputController
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** ADR 0023 step 2 (a2.1b): a joined request from the home-screen voice widget opens chat; it runs nothing in place. */
class JoinedRequestHandoffTest {

    @Test
    fun `a joined request from the widget opens chat and runs no clause in place`() = runTest {
        val input = "set a timer for 5 minutes and turn on the torch"
        val router = mockk<QuickIntentRouter>(relaxed = true)
        every { router.route(input) } returns RouteResult.Clauses(
            input = input,
            clauses = listOf(
                RouteResult.Clauses.Clause(
                    "set a timer for 5 minutes",
                    RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("set_timer", mapOf("duration" to "5 minutes"))),
                ),
                RouteResult.Clauses.Clause(
                    "turn on the torch",
                    RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("toggle_flashlight_on", emptyMap())),
                ),
            ),
            handOff = null,
        )
        val navigator = mockk<WidgetNavigator>(relaxed = true)
        val skillRegistry = mockk<SkillRegistry>(relaxed = true)
        val handler = VoiceCommandHandler(
            quickIntentRouter = router,
            skillRegistry = skillRegistry,
            voiceOutputController = mockk<VoiceOutputController>(relaxed = true),
            quickActionDao = mockk<QuickActionDao>(relaxed = true),
            navigator = navigator,
            placeQuestionOffers = PlaceQuestionOffers(),
        )
        val context = mockk<Context>(relaxed = true)

        handler.handle(input, context)

        coVerify(exactly = 1) { navigator.navigateToChat(context, input) }
        coVerify(exactly = 0) { skillRegistry.get(any()) }
    }
}
