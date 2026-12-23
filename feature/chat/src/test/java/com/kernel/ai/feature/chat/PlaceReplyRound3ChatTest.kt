package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.isPlaceSlot
import com.kernel.ai.core.skills.slot.placeReplyRunsOtherCommandWithoutLookup
import io.mockk.every
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2979 round 3, chat surface. Real router. A place question is open; the reply is a natural command or a name with no
 * place word. Every skill call is recorded by a test recorder; no phone is called.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaceReplyRound3ChatTest : ChatViewModelTestFixture() {

    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val convId = "conv-existing"
    private val contractRouter = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())
    private val tooLong = "one two three four five six seven eight nine ten eleven twelve thirteen"

    private val executed = mutableListOf<String>()

    private fun recorder(skill: String): Skill = object : Skill {
        override val name = skill
        override val description = "Recorder"
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            executed += "$skill intent=${call.arguments["intent_name"].orEmpty()} dest=${call.arguments["destination"].orEmpty()}"
            return SkillResult.Success("Done.")
        }
    }

    private fun useRealValidators() {
        val real = SlotValidationRegistry()
        every { slotValidationRegistry.validateParams(any(), any()) } answers { real.validateParams(firstArg(), secondArg()) }
        every { slotValidationRegistry.validate(any(), any(), any()) } answers {
            real.validate(firstArg(), secondArg(), thirdArg())
        }
    }

    private fun kind(route: QuickIntentRouter.RouteResult): String = when (route) {
        is QuickIntentRouter.RouteResult.RegexMatch -> "regex:${route.intent.intentName}"
        is QuickIntentRouter.RouteResult.NeedsSlot -> "needsSlot:${route.intent.intentName}"
        is QuickIntentRouter.RouteResult.Clauses -> "clauses"
        is QuickIntentRouter.RouteResult.ClassifierMatch -> "classifier:${route.intent.intentName}"
        is QuickIntentRouter.RouteResult.FallThrough -> "fallthrough"
    }

    private fun isCommandRoute(route: QuickIntentRouter.RouteResult): Boolean =
        route is QuickIntentRouter.RouteResult.RegexMatch && route.intent.intentName != "navigate_to" ||
            route is QuickIntentRouter.RouteResult.NeedsSlot && route.intent.intentName != "navigate_to" ||
            route is QuickIntentRouter.RouteResult.Clauses

    @Test
    fun `round 3 - natural commands, a command the router reads runs and never becomes the destination`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()
        val failures = mutableListOf<String>()
        val unread = mutableListOf<String>()
        for (phrase in ROUND3_NATURAL_COMMANDS) {
            val route = contractRouter.route(phrase)
            slotFillerManager.dropQuestion(convId)
            advanceUntilIdle()
            vm.onInputChanged("take me to $tooLong")
            vm.sendMessage()
            advanceUntilIdle()
            executed.clear()
            vm.onInputChanged(phrase)
            vm.sendMessage()
            advanceUntilIdle()
            val asPlace = executed.any { it.contains("dest=$phrase") || it.startsWith("run_intent intent=navigate_to") }
            val openPlace = slotFillerManager.pendingRequestFor(convId)?.let { isPlaceSlot(it.missingSlot.name) } == true
            if (placeReplyRunsOtherCommandWithoutLookup(phrase, route, "navigate_to", "destination")) {
                if (openPlace || asPlace) failures += "'$phrase' (${kind(route)}) openPlace=$openPlace executed=$executed"
            } else if (isCommandRoute(route)) {
                unread += "'$phrase' (${kind(route)}) kept as the place by the shape rule"
            } else {
                unread += "'$phrase' (${kind(route)}) executed=$executed"
            }
        }
        println("ROUND3 natural read=${ROUND3_NATURAL_COMMANDS.size - unread.size} unread=${unread.size}")
        unread.forEach { println("ROUND3 UNREAD $it") }
        println("ROUND3 natural failures=${failures.size} $failures")
        assertTrue(failures.isEmpty(), "commands the router reads that were kept as a place or left open: $failures")
    }

    @Test
    fun `round 4 - the commands that must run run in chat, and no destination is navigated`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()
        val failures = mutableListOf<String>()
        for (command in ROUND4_MUST_RUN) {
            slotFillerManager.dropQuestion(convId)
            advanceUntilIdle()
            vm.onInputChanged("take me to $tooLong")
            vm.sendMessage()
            advanceUntilIdle()
            executed.clear()
            vm.onInputChanged(command)
            vm.sendMessage()
            advanceUntilIdle()
            val openPlace = slotFillerManager.pendingRequestFor(convId)?.let { isPlaceSlot(it.missingSlot.name) } == true
            if (openPlace || executed.any { it.startsWith("navigate_to") || it.contains("dest=$command") }) {
                failures += "'$command' executed=$executed"
            }
        }
        assertTrue(failures.isEmpty(), "commands that must run were taken as the place: $failures")
    }

    @Test
    fun `round 3 - placeless names, each is recorded with what it runs`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()
        for (name in ROUND3_PLACELESS_NAMES) {
            val route = contractRouter.route(name)
            slotFillerManager.dropQuestion(convId)
            advanceUntilIdle()
            vm.onInputChanged("take me to $tooLong")
            vm.sendMessage()
            advanceUntilIdle()
            executed.clear()
            vm.onInputChanged(name)
            vm.sendMessage()
            advanceUntilIdle()
            val open = slotFillerManager.pendingRequestFor(convId)?.missingSlot?.name
            println("ROUND3 NAME '$name' route=${kind(route)} open=$open executed=$executed")
        }
    }
    @Test
    fun `round 3 - probe, delete mum alone as the destination reply`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()
        vm.onInputChanged("take me to $tooLong")
        vm.sendMessage()
        advanceUntilIdle()
        executed.clear()
        vm.onInputChanged("delete mum")
        vm.sendMessage()
        advanceUntilIdle()
        println("ROUND3 PROBE delete mum executed=$executed open=${slotFillerManager.pendingRequestFor(convId)?.missingSlot?.name}")
    }
}

/** #2979 round 3: natural replies to a place question. Commands the router reads must run; others are reported. */
internal val ROUND3_NATURAL_COMMANDS: List<String> = listOf(
    "text mum I'm running late", "ring the doctor", "add milk to the shopping list", "what's the time", "stop the music",
    "turn the lights off in the lounge", "call dad", "message Sam happy birthday", "set an alarm for 6:30", "wake me up at 7",
    "remind me to call the bank tomorrow", "what's the weather tomorrow", "turn on the heater", "open Spotify",
    "play some jazz", "pause the music", "delete my 6am alarm", "cancel the timer", "set a timer for ten minutes",
    "how long is the timer", "remember I parked on level 3", "email Jo the agenda", "send a text to Mum",
    "what's on my calendar today", "add dentist to my calendar on Friday", "switch on the fan", "shut the blinds",
    "make a note to buy eggs", "create a list called pantry", "add eggs to groceries", "read my messages",
    "what's my next meeting", "call the pharmacy", "text Dad where are you", "turn the TV off", "lock the front door",
    "dim the lights to 50", "what time is sunset", "what's the temperature outside", "tell me a joke", "good morning",
    "turn on the torch", "turn on the lights in the kitchen", "open the camera", "take a photo", "delete all my alarms",
    "call mum", "set a timer for 5 minutes", "text mum", "delete mum", "turn on Spotify", "text all my alarms",
    "ring the plumber at work", "turn on the heater at home",
)

/** #2979 round 3: names with no place word. Recorded, not asserted; each one's outcome goes in the report. */
internal val ROUND3_PLACELESS_NAMES: List<String> = listOf(
    "Play It Again Sports", "Pause Yoga", "Take Note Ponsonby", "Call Me Maybe Karaoke", "Ring o' Bells", "Dial-a-Pizza",
    "Text Books Plus", "Remember Me Florist", "Delete That", "Stop and Shop", "Save On Foods", "Open Air Gym",
    "Message Board Games", "Wake Up Records", "Lock and Key Locksmiths", "Mute Swan Gallery", "Share Smart",
    "Read Books Plus", "Start Smart", "Set Free", "Kill Bill", "Cancel Culture", "Turn Left", "Note Taker",
    "Phone Repairs Plus", "Alarm Systems Ltd", "Weather Works", "Torch Books", "Time Out Gym", "Timer Tailors",
    "Email Me Designs", "Text Me Books", "Ring Ring Pizza", "Call Me Sam", "Play Time Toys", "Pause and Play",
    "Delete Me Records", "Take Two Hair", "Turn It Up Music", "Sing It Karaoke", "Stop Thief Pizza",
    "Dial Tone Records", "Remember Me Music", "Read Between Lines Books",
)

/** #2979 round 4: commands that must run when a place question is open. */
internal val ROUND4_MUST_RUN: List<String> = listOf(
    "call home", "ring work", "call the school", "ring the hospital", "lights off", "heater off", "set a timer",
    "turn on the torch", "turn on the heater at home", "delete all my alarms",
)
