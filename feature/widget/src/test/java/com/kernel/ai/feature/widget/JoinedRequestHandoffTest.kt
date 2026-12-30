package com.kernel.ai.feature.widget

import android.content.Context
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.voice.VoiceOutputController
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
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

    @Test
    fun `a command that is taken back runs nothing and is answered in place (#3007)`() = runTest {
        val navigator = mockk<WidgetNavigator>(relaxed = true)
        val skillRegistry = mockk<SkillRegistry>(relaxed = true)
        val voiceOutput = mockk<VoiceOutputController>(relaxed = true)
        val quickActionDao = mockk<QuickActionDao>(relaxed = true)
        val handler = VoiceCommandHandler(
            quickIntentRouter = QuickIntentRouter(),
            skillRegistry = skillRegistry,
            voiceOutputController = voiceOutput,
            quickActionDao = quickActionDao,
            navigator = navigator,
            placeQuestionOffers = PlaceQuestionOffers(),
        )

        handler.handle("Delete all my alarms. No, don't.", mockk<Context>(relaxed = true))

        coVerify(exactly = 1) { voiceOutput.speak(match { it.text == "OK, I haven't done anything." }) }
        coVerify(exactly = 1) { quickActionDao.insert(match { it.resultText == "OK, I haven't done anything." }) }
        coVerify(exactly = 0) { navigator.navigateToChat(any(), any()) }
        coVerify(exactly = 0) { skillRegistry.get(any()) }
    }

    /** #3167: the chat runs the command and answers the rest, so the widget may not run it as well. */
    @Test
    fun `a command with overheard speech opens chat once and runs nothing in the widget`() = runTest {
        val navigator = mockk<WidgetNavigator>(relaxed = true)
        val skillRegistry = mockk<SkillRegistry>(relaxed = true)
        val voiceOutput = mockk<VoiceOutputController>(relaxed = true)
        val handler = VoiceCommandHandler(
            quickIntentRouter = QuickIntentRouter(),
            skillRegistry = skillRegistry,
            voiceOutputController = voiceOutput,
            quickActionDao = mockk<QuickActionDao>(relaxed = true),
            navigator = navigator,
            placeQuestionOffers = PlaceQuestionOffers(),
        )
        val said = "Turn off the torch. Wonder who's there for"

        handler.handle(said, mockk<Context>(relaxed = true))

        coVerify(exactly = 1) { navigator.navigateToChat(any(), said) }
        coVerify(exactly = 0) { skillRegistry.get(any()) }
        coVerify(exactly = 0) { voiceOutput.speak(any()) }
    }

    /** #3064: the skill is a recorder, so nothing dials. */
    @Test
    fun `a joined emergency request from the widget runs only the call in place`() = runTest {
        val calls = mutableListOf<SkillCall>()
        val recorder = object : Skill {
            override val name = "run_intent"
            override val description = "Run intent"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success("Press call to ring 111.").also { calls += call }
        }
        val skillRegistry = mockk<SkillRegistry>()
        every { skillRegistry.get(any()) } answers { recorder.takeIf { firstArg<String>() == "run_intent" } }
        val navigator = mockk<WidgetNavigator>(relaxed = true)
        val voiceOutput = mockk<VoiceOutputController>(relaxed = true)
        val quickActionDao = mockk<QuickActionDao>(relaxed = true)
        val handler = VoiceCommandHandler(
            quickIntentRouter = QuickIntentRouter(),
            skillRegistry = skillRegistry,
            voiceOutputController = voiceOutput,
            quickActionDao = quickActionDao,
            navigator = navigator,
            placeQuestionOffers = PlaceQuestionOffers(),
        )

        for (input in listOf("turn on the torch and call 111", "he's not breathing call 111 and turn on the torch")) {
            calls.clear()
            handler.handle(input, mockk(relaxed = true))
            assertEquals(listOf(mapOf("intent_name" to "make_call", "contact" to "111")), calls.map { it.arguments }, input)
        }
        val reply = "Press call to ring 111. I haven't done the rest yet: turn on the torch. Ask me again."
        coVerify(exactly = 2) { voiceOutput.speak(match { it.text == reply }) }
        coVerify(exactly = 2) { quickActionDao.insert(match { it.resultText == reply }) }
        coVerify(exactly = 0) { navigator.navigateToChat(any(), any()) }
    }
}
