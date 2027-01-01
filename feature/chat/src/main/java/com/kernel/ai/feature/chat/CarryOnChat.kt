package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.memory.prefs.LastExchange
import com.kernel.ai.core.memory.prefs.LastExchangeStore
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/** Chooses the chat for words said to "Hey Jandal", the assistant key or a microphone outside a chat (#3389). */
@Singleton
class CarryOnChat @Inject constructor(
    val exchanges: LastExchangeStore,
    private val conversations: ConversationRepository,
    private val mealPlans: MealPlanSessionRepository,
) {
    sealed interface Choice {
        /** The words go on in this chat. */
        data class Same(val chatId: String) : Choice
        data object New : Choice
        /** A new chat, because the last one has an unlocked turn and the phone is locked now. The user is told. */
        data object NewWhileLocked : Choice
    }

    /** The chat for spoken words. [onScreen] is the chat that was showing when they came in. In doubt it is a new chat. */
    suspend fun forSpokenWords(onScreen: String?): Choice = orNull {
        val last = exchanges.last()
        chatForSpokenWords(
            onScreen = onScreen,
            last = last,
            isRecent = last != null && exchanges.isRecent(last),
            isLocked = LockedActionGate.isLockedNow(),
            personalAllowed = LockedActionGate.personalReadsAllowed(),
            exists = ::exists,
            hasOpenMealPlan = mealPlans::hasActiveSessionForConversation,
        )
    } ?: Choice.New

    /** Asked again when the chat opens: it can be deleted, or the phone locked, since [forSpokenWords]. */
    suspend fun mayOpen(chatId: String): Boolean = orNull {
        // The record is read first: after a restart of the process nothing else has loaded it.
        exchanges.last()
        exists(chatId) && !mealPlans.hasActiveSessionForConversation(chatId) &&
            (LockedActionGate.personalReadsAllowed() || exchanges.isAllLocked(chatId))
    } ?: false

    private suspend fun exists(chatId: String): Boolean = conversations.getConversation(chatId)?.let { it.archivedAt == null } ?: false

    private suspend fun <T : Any> orNull(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("KernelAI", "CarryOnChat: starting a new chat after ${e.javaClass.simpleName}")
        null
    }
}

/**
 * The rule of [CarryOnChat]. Unlocked: the chat on the screen, at any age, or the last chat while it is recent. Locked: the
 * last chat while it is recent, when this phone may say personal things aloud, or when all of that chat was said locked.
 * A chat with an unfinished meal plan never goes on: the planner takes every message there as an answer to it.
 */
internal suspend fun chatForSpokenWords(
    onScreen: String?,
    last: LastExchange?,
    isRecent: Boolean,
    isLocked: Boolean,
    personalAllowed: Boolean,
    exists: suspend (String) -> Boolean,
    hasOpenMealPlan: suspend (String) -> Boolean,
): CarryOnChat.Choice {
    if (onScreen != null && !isLocked && exists(onScreen)) {
        return if (hasOpenMealPlan(onScreen)) CarryOnChat.Choice.New else CarryOnChat.Choice.Same(onScreen)
    }
    if (last == null || !isRecent || !exists(last.chatId) || hasOpenMealPlan(last.chatId)) return CarryOnChat.Choice.New
    return if (personalAllowed || last.allLocked) CarryOnChat.Choice.Same(last.chatId) else CarryOnChat.Choice.NewWhileLocked
}

private val PUNCTUATION = Regex("[^\\p{L}\\p{N}' ]")

/** True for a yes, false for a no, null for words that are more than that ("Yes, and add milk"). */
internal fun bareYesNo(text: String): Boolean? {
    val words = text.replace('\u2019', '\'').replace(PUNCTUATION, " ").trim().replace(Regex(" +"), " ").lowercase()
    return when {
        words in QuickIntentRouter.NEGATIONS || LockedActionPolicy.isNo(words) -> false
        words in QuickIntentRouter.AFFIRMATIONS || LockedActionPolicy.isYes(words) -> true
        else -> null
    }
}
