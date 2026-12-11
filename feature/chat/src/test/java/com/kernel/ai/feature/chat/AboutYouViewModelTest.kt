package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.download.ConversationModelRules
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.memory.repository.UserProfileRepository
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AboutYouViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val repository: UserProfileRepository = mockk(relaxed = true)
    private val chatPreferences: ChatPreferences = mockk(relaxed = true)
    private val downloadManager: ModelDownloadManager = mockk(relaxed = true)

    private val profileText = MutableStateFlow("")
    private val dismissed = MutableStateFlow(false)
    private val states = MutableStateFlow<Map<KernelModel, DownloadState>>(emptyMap())
    private val readyModel = ConversationModelRules.autoConversationModel(HardwareTier.FLAGSHIP)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { repository.observe() } returns profileText
        every { chatPreferences.aboutYouDismissed } returns dismissed
        every { downloadManager.downloadStates } returns states
        every { downloadManager.deviceTier } returns HardwareTier.FLAGSHIP
    }

    private fun observedViewModel(): AboutYouViewModel {
        val viewModel = AboutYouViewModel(repository, chatPreferences, downloadManager)
        CoroutineScope(dispatcher).launch { viewModel.prompt.collect {} }
        dispatcher.scheduler.advanceUntilIdle()
        return viewModel
    }

    @Test
    fun `empty profile not dismissed shows the card, disabled until the model is ready`() {
        assertEquals(AboutYouPromptState(modelReady = false), observedViewModel().prompt.value)
    }

    @Test
    fun `card reports ready once the conversation model is installed`() {
        states.value = mapOf(readyModel to DownloadState.Downloaded("/models/ready"))
        assertEquals(AboutYouPromptState(modelReady = true), observedViewModel().prompt.value)
    }

    @Test
    fun `filled profile hides the card`() {
        profileText.value = "My name is Test User."
        assertNull(observedViewModel().prompt.value)
    }

    @Test
    fun `dismissed card stays hidden for an empty profile`() {
        dismissed.value = true
        assertNull(observedViewModel().prompt.value)
    }

    @Test
    fun `not now persists the dismissal and writes nothing to the profile`() {
        val viewModel = observedViewModel()
        viewModel.dismiss()
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { chatPreferences.setAboutYouDismissed(true) }
        coVerify(exactly = 0) { repository.save(any()) }
    }
}

/** Pure intro chat rules: opening text, skip words and the confirmation copy. */
class IntroChatTest {

    @Test
    fun `on-screen opening lists what to share and ends with skip`() {
        val text = IntroChat.ON_SCREEN_OPENING
        assertTrue(text.startsWith("Tell me a bit about yourself so I can help you better. For example:"))
        assertEquals(5, text.lines().count { it.startsWith("•") })
        assertTrue(text.contains("brief or detailed, casual or formal"))
        assertTrue(text.endsWith("or say skip."))
    }

    @Test
    fun `spoken opening is one short sentence and never the list`() {
        val spoken = IntroChat.SPOKEN_OPENING
        assertFalse(spoken.contains("•"))
        assertFalse(spoken.contains("\n"))
        assertTrue(spoken.contains("your name, where you live, family, hobbies"))
    }

    @Test
    fun `skip words are recognised whatever the case and punctuation`() {
        assertTrue(IntroChat.isSkip("Skip"))
        assertTrue(IntroChat.isSkip(" never mind! "))
        assertFalse(IntroChat.isSkip("My name is Test User"))
    }

    @Test
    fun `confirmation names the user when the profile has a name`() {
        assertTrue(IntroChat.savedReply("Nick").startsWith("Thanks, Nick — I've saved that to your profile."))
        assertTrue(IntroChat.savedReply(null).startsWith("Thanks — I've saved that to your profile."))
    }

    @Test
    fun `replies that start with skip are skips`() {
        assertTrue(IntroChat.isSkip("skip it"))
        assertTrue(IntroChat.isSkip("skip for now"))
        assertTrue(IntroChat.isSkip("skip, thanks"))
        assertTrue(IntroChat.isSkip("Skip!"))
    }

    @Test
    fun `bare skip words are skips with or without punctuation`() {
        listOf("no", "No.", "nah", "not now", "cancel", "stop", "pass", "never mind", "no thanks!").forEach {
            assertTrue(IntroChat.isSkip(it), it)
        }
    }

    @Test
    fun `a sentence that mentions skip is not a skip`() {
        assertFalse(IntroChat.isSkip("I like to skip rope"))
        assertFalse(IntroChat.isSkip("Test User, I'm a nurse who likes to skip"))
    }

    @Test
    fun `an empty profile takes the reply unchanged`() {
        assertEquals("Test User. I'm a nurse.", IntroChat.combined("", "Test User. I'm a nurse.", 2000))
    }

    @Test
    fun `a re-intro is appended on a new line`() {
        assertEquals("Old fact.\nTest User.", IntroChat.combined("Old fact.\n", "Test User.", 2000))
    }

    @Test
    fun `whole lines are dropped from the oldest end after the first line`() {
        val existing = "Name\nline two\nline three"
        assertEquals("Name\nline three\nReply", IntroChat.combined(existing, "Reply", maxLength = 21))
        assertEquals("Name\nReply", IntroChat.combined(existing, "Reply", maxLength = 20))
    }

    @Test
    fun `an oversized reply keeps the first line and is cut at a word boundary to fit`() {
        assertEquals("Name\none two", IntroChat.combined("Name\nline two", "one two three four five", maxLength = 12))
        assertEquals("Name\none", IntroChat.combined("Name", "one two three four five", maxLength = 10))
    }

    @Test
    fun `an oversized reply never wipes the existing profile`() {
        val result = IntroChat.combined("Name\nRole: nurse", "x".repeat(500), maxLength = 40)
        assertTrue(result.startsWith("Name\n"), result)
        assertTrue(result.length <= 40, result)
    }

    @Test
    fun `a first line that alone exceeds the limit is cut at a word boundary, never mid-word`() {
        assertEquals("Old name", IntroChat.combined("Old name here", "XYZ", maxLength = 10))
    }

    @Test
    fun `blank lines in the existing profile are kept when nothing is trimmed`() {
        assertEquals("Name\n\nMore\nReply", IntroChat.combined("Name\n\nMore", "Reply", maxLength = 100))
    }

    @Test
    fun `nope, no sorry and maybe later are skips`() {
        listOf("Nope", "No sorry", "no sorry, I'd rather not", "Maybe later, ask me again").forEach {
            assertTrue(IntroChat.isSkip(it), it)
        }
        assertFalse(IntroChat.isSkip("No kids, but two cats"))
    }

    @Test
    fun `a bare no thanks, nah and not now with trailing words are skips`() {
        listOf("No, thanks.", "Not now, thanks", "Nah, maybe later", "no thank you", "nevermind").forEach {
            assertTrue(IntroChat.isSkip(it), it)
        }
    }

    @Test
    fun `No kids but two cats is not a skip`() {
        assertFalse(IntroChat.isSkip("No kids, but two cats"))
    }

    @Test
    fun `stop, pass and cancel only skip as the whole reply`() {
        assertFalse(IntroChat.isSkip("Stop motion animator"))
        assertFalse(IntroChat.isSkip("Pass the salt, I am a nurse"))
        assertFalse(IntroChat.isSkip("Cancelled my gym membership"))
    }
}

