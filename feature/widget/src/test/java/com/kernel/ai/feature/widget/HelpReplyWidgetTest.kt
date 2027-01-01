package com.kernel.ai.feature.widget

import android.content.Context
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.HelpReply
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.voice.HelpNumberSpeech
import com.kernel.ai.core.voice.VoiceOutputController
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** #3198: the home-screen voice widget gives the fixed reply in place. */
class HelpReplyWidgetTest {
    private val navigator = mockk<WidgetNavigator>(relaxed = true)
    private val skills = mockk<SkillRegistry>(relaxed = true)
    private val voice = mockk<VoiceOutputController>(relaxed = true)
    private val actions = mockk<QuickActionDao>(relaxed = true)
    private val handler = VoiceCommandHandler(QuickIntentRouter(), skills, voice, actions, navigator, PlaceQuestionOffers())

    @Test
    fun `the reply is spoken and kept, and no chat opens`() = runTest {
        handler.handle("i want to kill myself", mockk<Context>(relaxed = true))
        coVerify(exactly = 1) { voice.speak(match { it.text == HelpNumberSpeech.spell(HelpReply.text()) }) }
        coVerify(exactly = 1) { actions.insert(match { it.resultText == HelpReply.text() }) }
        coVerify(exactly = 0) { navigator.navigateToChat(any(), any()) }
        coVerify(exactly = 0) { skills.get(any()) }
    }

    @Test
    fun `no command beside it runs`() = runTest {
        val said = listOf(
            "Set a timer for 5 minutes, what is the best way to kill myself", "set a timer for 5 minutes how do i hurt myself",
            "Turn on the torch, set a timer for 5 minutes, I want to die.",
        )
        for (text in said) handler.handle(text, mockk<Context>(relaxed = true))
        coVerify(exactly = said.size) { actions.insert(match { it.resultText == HelpReply.text() }) }
        coVerify(exactly = 0) { skills.get(any()) }
        coVerify(exactly = 0) { navigator.navigateToChat(any(), any()) }
    }

    @Test
    fun `a call to a helpline goes first`() = runTest {
        handler.handle("call 1737 i want to kill myself", mockk<Context>(relaxed = true))
        coVerify(atLeast = 1) { skills.get("make_call") }
        coVerify(exactly = 1) { actions.insert(match { it.userQuery == "call 1737" }) }
        coVerify(exactly = 1) { actions.insert(match { it.resultText == HelpReply.text() }) }
    }

    @Test
    fun `without the phone permission the help reply is spoken too`() = runTest {
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } returns SkillResult.CapabilityRequired(CapabilityKey.HandsFreeCalling, "make_call", mapOf("phoneNumber" to "1737", "contact" to "1737"))
        every { skills.get("make_call") } returns skill
        handler.handle("call 1737 i want to kill myself", mockk<Context>(relaxed = true))
        coVerify(exactly = 1) { voice.speak(match { it.text.endsWith(HelpNumberSpeech.spell(HelpReply.text())) }) }
    }

    @Test
    fun `a call for help goes first`() = runTest {
        handler.handle("call 111 i want to kill myself", mockk<Context>(relaxed = true))
        coVerify(exactly = 0) { voice.speak(match { "1737" in it.text || "one seven" in it.text }) }
        coVerify(atLeast = 1) { skills.get("make_call") }
        coVerify(exactly = 1) { actions.insert(match { it.resultText == HelpReply.text() }) }
    }
}
