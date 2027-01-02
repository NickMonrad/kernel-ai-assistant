package com.kernel.ai.feature.widget

import android.content.Context
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.intent.PlaceSuggestion
import com.kernel.ai.core.skills.intent.lookupMissQuestion
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue

class VoiceCommandServiceTest {

    private lateinit var quickIntentRouter: QuickIntentRouter
    private lateinit var skillRegistry: SkillRegistry
    private lateinit var voiceOutputController: VoiceOutputController
    private lateinit var quickActionDao: QuickActionDao
    private lateinit var navigator: WidgetNavigator
    private lateinit var context: Context
    private lateinit var handler: VoiceCommandHandler
    private lateinit var placeQuestionOffers: PlaceQuestionOffers

    @BeforeEach
    fun setup() {
        quickIntentRouter = mockk()
        skillRegistry = mockk()
        voiceOutputController = mockk(relaxed = true)
        quickActionDao = mockk(relaxed = true)
        navigator = mockk(relaxed = true)
        context = mockk(relaxed = true)
        placeQuestionOffers = PlaceQuestionOffers()
        handler = VoiceCommandHandler(quickIntentRouter, skillRegistry, voiceOutputController, quickActionDao, navigator, placeQuestionOffers)
        every { quickIntentRouter.pendingSlotFor(any(), any()) } returns null
    }

    @Test
    fun `RegexMatch routes to in-place execution and speaks result`() = runTest {
        val transcript = "turn on flashlight"
        val matchedIntent = QuickIntentRouter.MatchedIntent("toggle_flashlight", mapOf("state" to "on"))
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)

        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "toggle_flashlight"
        every { skillRegistry.get("toggle_flashlight") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("Flashlight on.", spokenSummary = "Flashlight on.")

        handler.handle(transcript, context)

        coVerify { voiceOutputController.speak(VoiceSpeakRequest("Flashlight on.")) }
        coVerify { quickActionDao.insert(any()) }
    }

    @Test
    fun `list clarification direct reply is stored and spoken instead of reported as a failure`() = runTest {
        val transcript = "Add an item to my shopping list"
        val clarification = "What would you like to add?"
        val matchedIntent = QuickIntentRouter.MatchedIntent(
            "add_to_list",
            mapOf("item" to "an item", "list_name" to "shopping list"),
        )
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)

        val runIntent = mockk<Skill>()
        every { runIntent.name } returns "run_intent"
        every { skillRegistry.get("add_to_list") } returns null
        every { skillRegistry.get("run_intent") } returns runIntent
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply(clarification)
        val action = slot<QuickActionEntity>()

        handler.handle(transcript, context)

        coVerify { quickActionDao.insert(capture(action)) }
        assertEquals(clarification, action.captured.resultText)
        assertTrue(action.captured.isSuccess)
        coVerify { voiceOutputController.speak(VoiceSpeakRequest(clarification)) }
    }

    @Test
    fun `FallThrough fires navigateToChat with transcript`() = runTest {
        val transcript = "tell me a story"
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.FallThrough(transcript)

        handler.handle(transcript, context)

        verify { navigator.navigateToChat(context, transcript) }
    }

    @Test
    fun `ClassifierMatch that needs confirmation goes to chat and runs nothing in place`() = runTest {
        val transcript = "lights off please"
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.ClassifierMatch(
            intent = QuickIntentRouter.MatchedIntent("toggle_flashlight_off", emptyMap()),
            confidence = 0.884f,
            needsConfirmation = true,
        )

        handler.handle(transcript, context)

        verify { navigator.navigateToChat(context, transcript) }
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `NeedsSlot fires navigateToActions with transcript`() = runTest {
        val transcript = "call"
        val matchedIntent = QuickIntentRouter.MatchedIntent("make_call", emptyMap())
        val slotSpec = mockk<com.kernel.ai.core.skills.slot.SlotSpec>(relaxed = true)
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.NeedsSlot(matchedIntent, slotSpec)

        handler.handle(transcript, context)

        verify { navigator.navigateToActions(context, transcript) }
    }

    @Test
    fun `a place miss offer hands the question to the Actions screen with the transcript`() = runTest {
        val transcript = "weather in Rupeo"
        val matchedIntent = QuickIntentRouter.MatchedIntent("get_weather", mapOf("location" to "Rupeo"))
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)

        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "get_weather"
        every { skillRegistry.get("get_weather") } returns skill
        coEvery { skill.execute(any()) } answers {
            placeQuestionOffers.offer(lookupMissQuestion("Rupeo", PlaceSuggestion("Ruapehu", 0..4)))
            SkillResult.DirectReply("Did you mean Ruapehu?", spokenSummary = "Did you mean Ruapehu?")
        }

        handler.handle(transcript, context)

        verify { navigator.navigateToActions(context, transcript) }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
        assertNull(placeQuestionOffers.take())
    }

    @Test
    fun `a did-you-mean contact question opens the Actions screen and writes no history row`() = runTest {
        val transcript = "text Mark Smith hi"
        val matchedIntent = QuickIntentRouter.MatchedIntent("send_sms", mapOf("contact" to "Mark Smith", "message" to "hi"))
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "send_sms"
        every { skillRegistry.get("send_sms") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.SlotQuestion(
            com.kernel.ai.core.skills.slot.PendingSlotRequest(
                intentName = "send_sms",
                existingParams = mapOf("contact" to "Mark Smith", "message" to "hi"),
                missingSlot = com.kernel.ai.core.skills.slot.SlotSpec("contact_choice", "Did you mean {contact_choice_name}?"),
            ),
        )

        handler.handle(transcript, context)

        verify { navigator.navigateToActions(context, transcript) }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `a question about an alarm that moves opens the Actions screen (#3326)`() = runTest {
        val transcript = "move my alarm to 8am"
        every { quickIntentRouter.route(transcript) } returns
            QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("change_alarm", mapOf("time" to "8:00")))
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "change_alarm"
        every { skillRegistry.get("change_alarm") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.SlotQuestion(
            com.kernel.ai.core.skills.slot.PendingSlotRequest(
                intentName = "change_alarm",
                existingParams = mapOf("time" to "8:00"),
                missingSlot = com.kernel.ai.core.skills.slot.SlotSpec("which_alarm", "Which one should I change?"),
            ),
        )

        handler.handle(transcript, context)

        verify { navigator.navigateToActions(context, transcript) }
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `the question whether to cancel an alarm opens the Actions screen (#3421)`() = runTest {
        val transcript = "I don't need the alarm for 6am"
        every { quickIntentRouter.route(transcript) } returns
            QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("ask_to_cancel", mapOf("kind" to "alarm")))
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "ask_to_cancel"
        every { skillRegistry.get("ask_to_cancel") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.SlotQuestion(
            com.kernel.ai.core.skills.slot.PendingSlotRequest(
                intentName = "cancel_alarm",
                existingParams = mapOf("cancel_items" to "[]"),
                missingSlot = com.kernel.ai.core.skills.slot.SlotSpec("cancel_clock", "Shall I cancel it?"),
            ),
        )

        handler.handle(transcript, context)

        verify { navigator.navigateToActions(context, transcript) }
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `a which-one reminder question is not opened in Quick Actions by the widget (review r1 M3)`() = runTest {
        val transcript = "delete the reminder"
        val matchedIntent = QuickIntentRouter.MatchedIntent("delete_reminder", mapOf("title" to "Dentist"))
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "delete_reminder"
        every { skillRegistry.get("delete_reminder") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.SlotQuestion(
            com.kernel.ai.core.skills.slot.PendingSlotRequest(
                intentName = "delete_reminder",
                existingParams = mapOf("title" to "Dentist"),
                missingSlot = com.kernel.ai.core.skills.slot.SlotSpec("which_reminder", "Which reminder?"),
            ),
        )

        handler.handle(transcript, context)

        // Only the did-you-mean question opens the sheet from the widget; the reminder question keeps its old path.
        verify(exactly = 0) { navigator.navigateToActions(context, transcript) }
        coVerify { quickActionDao.insert(any()) }
    }

    @Test
    fun `a place offer left by an earlier turn does not prompt an unrelated command`() = runTest {
        val transcript = "turn on flashlight"
        val matchedIntent = QuickIntentRouter.MatchedIntent("toggle_flashlight", mapOf("state" to "on"))
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)
        placeQuestionOffers.offer(lookupMissQuestion("Rupeo", PlaceSuggestion("Ruapehu", 0..4)))

        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "toggle_flashlight"
        every { skillRegistry.get("toggle_flashlight") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("Flashlight on.", spokenSummary = "Flashlight on.")

        handler.handle(transcript, context)

        verify(exactly = 0) { navigator.navigateToActions(any(), any()) }
        coVerify { voiceOutputController.speak(VoiceSpeakRequest("Flashlight on.")) }
    }

    @Test
    fun `ClassifierMatch routes to in-place execution`() = runTest {
        val transcript = "turn off wifi"
        val matchedIntent = QuickIntentRouter.MatchedIntent("toggle_wifi", mapOf("state" to "off"))
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.ClassifierMatch(
            matchedIntent, confidence = 0.92f, needsConfirmation = false
        )

        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "toggle_wifi"
        every { skillRegistry.get("toggle_wifi") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.Success("Wi-Fi disabled.", spokenSummary = "Wi-Fi disabled.")

        handler.handle(transcript, context)

        coVerify { skill.execute(any()) }
        coVerify { voiceOutputController.speak(VoiceSpeakRequest("Wi-Fi disabled.")) }
    }

    @Test
    fun `meal planner regex match navigates to chat instead of in-place execution`() = runTest {
        val transcript = "let's plan meals"
        val matchedIntent = QuickIntentRouter.MatchedIntent("start_meal_planner", emptyMap())
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)

        handler.handle(transcript, context)

        verify { navigator.navigateToChat(context, transcript) }
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `RegexMatch with model fallthrough failure navigates to chat instead of speaking the miss`() = runTest {
        val transcript = "what do I need at the meeting"
        val matchedIntent = QuickIntentRouter.MatchedIntent(
            "get_list_items",
            mapOf("list_name" to "meeting", "fallthrough_on_missing" to "true"),
        )
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)

        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "get_list_items"
        every { skillRegistry.get("get_list_items") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.Failure(
            "get_list_items",
            "I couldn't find a list called \"meeting\".",
            fallThroughToModel = true,
        )

        handler.handle(transcript, context)

        verify { navigator.navigateToChat(context, transcript) }
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
    }

    @Test
    fun `weather place with no match hands the voice request to chat without speaking the miss`() = runTest {
        // #2431: the widget hands the fall-through to chat, which runs the request once more from its memo.
        val transcript = "what's the weather like in Game of Thrones"
        val matchedIntent = QuickIntentRouter.MatchedIntent("get_weather", mapOf("location" to "Game of Thrones"))
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)

        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "get_weather_gps"
        every { skillRegistry.get("get_weather") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.Failure(
            "get_weather_gps",
            "I couldn't find that location for weather.",
            fallThroughToModel = true,
            technicalDetail = "get_weather: no place matched \"Game of Thrones\"",
        )

        handler.handle(transcript, context)

        verify { navigator.navigateToChat(context, transcript) }
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
    }

    @Test
    fun `RegexMatch failure without model fallthrough still speaks the miss`() = runTest {
        val transcript = "what do I need at the meeting"
        val matchedIntent = QuickIntentRouter.MatchedIntent(
            "get_list_items",
            mapOf("list_name" to "meeting", "fallthrough_on_missing" to "true"),
        )
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)

        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "get_list_items"
        every { skillRegistry.get("get_list_items") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.Failure(
            "get_list_items",
            "I couldn't find a list called \"meeting\".",
        )

        handler.handle(transcript, context)

        coVerify { voiceOutputController.speak(VoiceSpeakRequest("I couldn't find a list called \"meeting\".")) }
        verify(exactly = 0) { navigator.navigateToChat(any(), any()) }
    }

    @Test
    fun `DND capability required speaks human guidance instead of the capability enum name`() = runTest {
        val transcript = "turn off do not disturb"
        val matchedIntent = QuickIntentRouter.MatchedIntent("toggle_dnd_off", emptyMap())
        every { quickIntentRouter.route(transcript) } returns QuickIntentRouter.RouteResult.RegexMatch(matchedIntent)

        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "toggle_dnd_off"
        every { skillRegistry.get("toggle_dnd_off") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.CapabilityRequired(
            CapabilityKey.DoNotDisturbControl,
            "toggle_dnd_off",
        )

        handler.handle(transcript, context)

        coVerify { voiceOutputController.speak(VoiceSpeakRequest("I need Do Not Disturb access to do that. Turn it on in Jandal Settings, under App Permissions.")) }
        verify(exactly = 0) { navigator.navigateToChat(any(), any()) }
    }
}
