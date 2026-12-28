package com.kernel.ai.feature.widget

import android.content.Context
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.voice.VoiceOutputController
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** #2581 — a forget request from the home-screen voice widget opens chat; it runs nothing in place. */
class VoiceCommandForgetHandoffTest {

    @Test
    fun `a forget request from the widget opens chat and runs nothing in place (#2581)`() = runTest {
        val navigator = mockk<WidgetNavigator>(relaxed = true)
        val skillRegistry = mockk<SkillRegistry>(relaxed = true)
        val handler = VoiceCommandHandler(
            quickIntentRouter = QuickIntentRouter(),
            skillRegistry = skillRegistry,
            voiceOutputController = mockk<VoiceOutputController>(relaxed = true),
            quickActionDao = mockk<QuickActionDao>(relaxed = true),
            navigator = navigator,
            placeQuestionOffers = PlaceQuestionOffers(),
        )
        val context = mockk<Context>(relaxed = true)

        handler.handle("forget that I'm allergic to nuts", context)

        coVerify(exactly = 1) { navigator.navigateToChat(context, "forget that I'm allergic to nuts") }
        // #2960: so does the undo, which belongs to the chat too.
        handler.handle("undo the forget", context)
        coVerify(exactly = 1) { navigator.navigateToChat(context, "undo the forget") }
        coVerify(exactly = 0) { skillRegistry.get(any()) }
    }
}
