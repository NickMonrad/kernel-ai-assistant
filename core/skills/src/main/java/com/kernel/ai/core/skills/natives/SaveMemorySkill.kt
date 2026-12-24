package com.kernel.ai.core.skills.natives

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.memory.repository.MemoryOrigin
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillOutcomeEvents
import com.kernel.ai.core.skills.SkillParameter
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "KernelAI"

/** Whose words a save_memory text is (#1828): the model writes its own, every other route passes on the user's. */
internal fun savedMemoryOrigin(route: IntentRoute): String =
    if (route == IntentRoute.LLM_TOOL) MemoryOrigin.MODEL_EXTRACTED else MemoryOrigin.USER_STATED

/**
 * Shown when the model's text is not supported by the user's own words (#2452). It must never read as a save. The wording also
 * passes the chat's checks for false claims ("saved that", "I'll save it"), which would otherwise replace the reply.
 */
const val SAVE_NOT_SUPPORTED =
    "That isn't saved, because I couldn't match it to what you've said in this chat. " +
        "Tell me the whole fact in one message so I can save it."

/** The same, when another memory was saved in the turn. */
const val REST_NOT_SUPPORTED =
    "The rest isn't saved, because I couldn't match it to what you've said in this chat. " +
        "Tell me the whole fact in one message so I can save it."

private const val SAVE_NOT_SUPPORTED_DETAIL = "Nothing was saved: the text is not supported by the user's messages in this chat."

/**
 * Skill that saves an important fact or preference to the user's long-term core memory.
 * Embeds the content synchronously so the vector is immediately available for search.
 */
@Singleton
class SaveMemorySkill @Inject constructor(
    private val memoryRepository: MemoryRepository,
    private val embeddingEngine: EmbeddingEngine,
    private val userProfileRepository: UserProfileRepository,
    private val nativeIntentHandler: NativeIntentHandler,
    private val savedMemoryCheck: SavedMemoryCheck,
) : Skill {

    /** #2516 — one router for the dictated-list guard, created on first use (the router holds no mutable state). */
    private val listRouter: QuickIntentRouter by lazy { QuickIntentRouter() }

    override val name = "save_memory"
    override val description =
        "Saves an important fact or preference about the user to long-term core memory " +
            "for future conversations. Use when the user wants to store a personal fact or preference " +
            "(e.g. 'remember that Sarah is vegetarian', 'note that I like dark mode'). " +
            "NOT for scheduling, calendar events, alarms, timers, or device actions " +
            "— use run_intent for those. Always call this tool — never just say you saved it."
    override val schema = SkillSchema(
        parameters = mapOf(
            "content" to SkillParameter(
                type = "string",
                description = "The fact or preference to remember, written in third person using the user's name. " +
                    "Convert first-person pronouns: 'I' → user's name, 'my' → user's name + 's', 'I'm' → user's name + ' is'. " +
                    "e.g. if the user says 'I like dark mode', store 'Nick likes dark mode'. " +
                    "NEVER store as 'I like dark mode' or use a meta-summary like 'User wants to save a preference'."
            )
        ),
        required = listOf("content"),
    )

    override val fullInstructions = """
save_memory: Save an important fact or preference to the user's long-term memory.

Parameters:
- content (required, string): The fact in THIRD PERSON using the user's actual name from context.
  Convert first-person before storing:
    "I like dark mode"           → "Nick likes dark mode"
    "my mum's name is Susan"     → "Nick's mum's name is Susan"
    "I'm vegetarian"             → "Nick is vegetarian"
    "I prefer tea over coffee"   → "Nick prefers tea over coffee"
  WRONG: storing "I like dark mode" or "my mum's name is Susan" verbatim.
  WRONG: meta-descriptions like "The user wants to remember their preference".

Memory rule: whenever the user says 'remember', 'note that', 'don't forget',
'keep that in mind', 'remember that', or asks you to keep something in mind —
you MUST immediately call saveMemory. NEVER output 'Got it', 'I'll remember that',
or any confirmation text without calling the tool first.

If 'remember it', 'remember this', or 'remember that' has no clear personal fact
from the user's CURRENT message, ask: "What would you like me to remember?" —
do NOT infer from system instructions or tool-use format descriptions.

If the only content you can name is a short label like "the pancakes recipe" or a
meta-summary like "Nick wants to remember that this is important", ask a
clarifying question instead of saving the label or paraphrase as a fact.

NEVER use save_memory to add items to a shopping list, grocery list, to-do list, or
any other named list — use run_intent with add_to_list (single item) or
bulk_add_to_list (two or more items) for that instead.
    """.trimIndent()

    /**
     * True when the check refuses [modelContent], so that the tool set can answer the model without ending the turn (#2452). A text that
     * [execute] answers with a question or adds to a list is not refused.
     */
    suspend fun refuses(modelContent: String, conversationId: String?): Boolean = withContext(Dispatchers.IO) {
        val userName = userProfileRepository.getName()
        val content = factToSave(modelContent, conversationId, userName)
        clarificationPromptForSaveMemory(content, userName) == null &&
            dictatedListIntent(listRouter, content, userName) == null &&
            savedMemoryCheck.verdict(normaliseSaveContent(content, userName), conversationId, userName) != SavedMemoryVerdict.SUPPORTED
    }

    /** The fact in the model's text, or the user's own statement before "save that". Empty when there is neither, so Jandal asks (#3103). */
    private suspend fun factToSave(modelContent: String, conversationId: String?, userName: String?): String {
        val reading = SaveThat.read(modelContent, userName)
        if (!reading.mayUseStatement) return reading.text
        return savedMemoryCheck.statementBeforeSaveThat(conversationId)?.takeIf(reading::fits) ?: reading.text
    }

    /**
     * Answers "save that" without the model (#3143): the user's clear statement before it is saved, or Jandal says that nothing is when
     * there is nothing to save. Null when the message before may hold a fact that only the model can read.
     */
    suspend fun saveThat(request: String, conversationId: String, sourceMessageIds: List<String>): SkillResult? {
        val hasStatement = withContext(Dispatchers.IO) { savedMemoryCheck.statementBeforeSaveThat(conversationId) } != null
        if (!hasStatement) {
            if (!withContext(Dispatchers.IO) { savedMemoryCheck.nothingBeforeSaveThat(conversationId) }) return null
            return SkillResult.Failure(name, SAVE_NOT_SUPPORTED, technicalDetail = SAVE_NOT_SUPPORTED_DETAIL)
        }
        // [execute] reads the statement again from [request], with every check of a model's call.
        return SkillOutcomeEvents.execute(
            this, SkillCall(name, mapOf("content" to request), route = IntentRoute.LLM_TOOL, sourceMessageIds = sourceMessageIds, conversationId = conversationId),
        )
    }

    override suspend fun execute(call: SkillCall): SkillResult {
        val givenContent = call.arguments["content"]
            ?: return SkillResult.Failure(name, "Missing 'content' argument")
        return withContext(Dispatchers.IO) {
            try {
                val userName = userProfileRepository.getName()
                val rawContent = if (call.route == IntentRoute.LLM_TOOL) factToSave(givenContent, call.conversationId, userName) else givenContent
                clarificationPromptForSaveMemory(rawContent, userName)?.let { prompt ->
                    return@withContext SkillResult.DirectReply(prompt)
                }
                // #2516 — on the LLM tool path only, a dictated list is never saved as a memory: a named list is added
                // through the same add_to_list handler the router uses; an unnamed one is asked about, with the items.
                if (call.route == IntentRoute.LLM_TOOL) {
                    dictatedListIntent(listRouter, rawContent, userName)?.let { intent ->
                        val listNamed = intent.params["list_name"]?.isNotBlank() == true
                        return@withContext if (listNamed) {
                            nativeIntentHandler.handle("add_to_list", intent.params, IntentRoute.LLM_TOOL)
                        } else {
                            SkillResult.DirectReply(dictatedListQuestion(intent.params["item"].orEmpty()))
                        }
                    }
                }
                // Defense-in-depth: normalise first-person pronouns even if E4B didn't convert
                // them (e.g. "my mum's name is Susan" → "Nick's mum's name is Susan").
                val content = normaliseSaveContent(rawContent, userName)
                // #2452 — text the model chose must rest on what the user said in this chat. The user's own "remember that ..."
                // takes the router's path and is not checked.
                if (call.route == IntentRoute.LLM_TOOL && !call.alreadyChecked) {
                    val verdict = savedMemoryCheck.verdict(content, call.conversationId, userName)
                    if (verdict != SavedMemoryVerdict.SUPPORTED) {
                        Log.i(TAG, "SaveMemorySkill: not saved, verdict=$verdict")
                        return@withContext SkillResult.Failure(name, SAVE_NOT_SUPPORTED, technicalDetail = SAVE_NOT_SUPPORTED_DETAIL)
                    }
                }
                val vector = embeddingEngine.embedDocument(content).takeIf { it.isNotEmpty() }
                if (vector == null) {
                    Log.w(TAG, "SaveMemorySkill: embedding engine not ready — saving without vector")
                }
                memoryRepository.addCoreMemory(
                    content = content,
                    source = "agent",
                    embeddingVector = vector ?: floatArrayOf(),
                    origin = savedMemoryOrigin(call.route),
                    sourceMessageIds = call.sourceMessageIds,
                    statesFact = sourceCheck(call.route, content, userName),
                )
                Log.d(TAG, "SaveMemorySkill: stored core memory (len=${content.length})")
                // Success: action result — LLM narration appropriate
                SkillResult.Success("✓ Saved: \"${content.take(100)}\".")
            } catch (e: Exception) {
                Log.e(TAG, "SaveMemorySkill failed: ${e.javaClass.simpleName}")
                SkillResult.Failure(name, e.message ?: "Failed to save memory")
            }
        }
    }
}
