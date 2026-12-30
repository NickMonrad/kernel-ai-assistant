package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.skills.slot.SlotSpec

/**
 * Central registry of [IntentContract]s that defines the required and optional slots
 * for every intent known to the system.
 *
 * This replaces the private [QuickIntentRouter.slotContracts] map so that the
 * [IntentRecoveryOrchestrator], [SlotFillerManager], and slot extractors can all
 * reference the same slot specifications without coupling to router internals.
 *
 * The registry is a `@Singleton` provided via Hilt.
 */
class IntentContractRegistry {

    private val contracts: Map<String, IntentContract> = CONTRACTS
        .flatMap { listOf(it.intentName to it) + it.aliases.map { alias -> alias to it } }
        .toMap()

    /** Returns the [IntentContract] for [intentName], or null if unknown. */
    fun get(intentName: String): IntentContract? = contracts[intentName]

    /** Returns just the required [SlotSpec] map for [intentName], or empty map if unknown. */
    fun requiredSlots(intentName: String): Map<String, SlotSpec> =
        contracts[intentName]?.requiredSlots ?: emptyMap()

    /** The names of every contracted intent at [level] (ADR-0023 D7 and frame 4: HIGH risk never runs from a frame). */
    fun intentsWithRisk(level: IntentRiskLevel): Set<String> =
        CONTRACTS.filter { it.riskLevel == level }.map { it.intentName }.toSet()

    /**
     * Returns the [IntentRiskLevel] for [intentName]. An intent with no contract counts as HIGH (#2673): the gate
     * never runs an unlabelled action from a frame, or on a locked phone without a spoken yes.
     */
    fun riskLevel(intentName: String): IntentRiskLevel =
        contracts[intentName]?.riskLevel ?: IntentRiskLevel.HIGH

    /**
     * True when running [intentName] changes something: from its contract, else from [RouterIntentClassifications]. An
     * intent in neither counts as mutating, so a framed turn refuses it (fail closed, ADR 0023 PR 2a).
     */
    fun mutates(intentName: String): Boolean =
        contracts[intentName]?.mutates ?: RouterIntentClassifications.map[intentName]?.mutates ?: true

    /** The [IntentKind] of [intentName], or null when it has no contract. */
    fun kindOf(intentName: String): IntentKind? =
        contracts[intentName]?.kind ?: RouterIntentClassifications.map[intentName]?.kind

    /**
     * Finds the first required slot that is missing (null or blank) in [params].
     * Returns null when all required slots are present.
     */
    fun nextMissingSlot(
        intentName: String,
        params: Map<String, String>,
    ): SlotSpec? = missingRequiredSlot(requiredSlots(intentName), params)

    /**
     * Returns the names of all intents that have contracts registered.
     */
    val knownIntentNames: Set<String> get() = contracts.keys

    companion object {
        /** Threshold below which a FallThrough bestGuess is not actionable. */
        const val SOFT_FALLBACK_THRESHOLD = 0.55f

        private val CONTRACTS: List<IntentContract> = listOf(
            // ── HIGH RISK (require confirmation before actioning) ─────────────
            IntentContract(
                intentName = "make_call",
                capability = "Make Call",
                requiredSlots = mapOf(
                    "contact" to SlotSpec(
                        name = "contact",
                        promptTemplate = "Who would you like to call?",
                    ),
                ),
                riskLevel = IntentRiskLevel.HIGH,
                mutates = true,
                kind = IntentKind.PEOPLE,
            ),
            IntentContract(
                intentName = "send_sms",
                capability = "Send SMS",
                requiredSlots = mapOf(
                    "contact" to SlotSpec(
                        name = "contact",
                        promptTemplate = "Who do you want to send a message to?",
                    ),
                    "message" to SlotSpec(
                        name = "message",
                        promptTemplate = "What would you like to say to {contact}?",
                    ),
                ),
                riskLevel = IntentRiskLevel.HIGH,
                mutates = true,
                kind = IntentKind.PEOPLE,
            ),
            IntentContract(
                intentName = "send_email",
                capability = "Send Email",
                requiredSlots = mapOf(
                    "contact" to SlotSpec(
                        name = "contact",
                        promptTemplate = "Who would you like to email?",
                    ),
                    "subject" to SlotSpec(
                        name = "subject",
                        promptTemplate = "What's the subject of your email to {contact}?",
                    ),
                    "body" to SlotSpec(
                        name = "body",
                        promptTemplate = "What would you like the email to say?",
                    ),
                ),
                riskLevel = IntentRiskLevel.HIGH,
                mutates = true,
                kind = IntentKind.PEOPLE,
            ),
            IntentContract(
                intentName = "remove_important_date",
                capability = "Remove Important Date",
                requiredSlots = mapOf(
                    "label" to SlotSpec(
                        name = "label",
                        promptTemplate = "Which important date should I remove?",
                    ),
                ),
                riskLevel = IntentRiskLevel.HIGH,
                mutates = true,
                kind = IntentKind.CONTENT,
            ),

            // ── MEDIUM RISK ────────────────────────────────────────────────────
            IntentContract(
                intentName = "create_calendar_event",
                aliases = listOf("create_event"),
                capability = "Create Calendar Event",
                requiredSlots = mapOf(
                    "title" to SlotSpec(
                        name = "title",
                        promptTemplate = "What should I call the event?",
                    ),
                    "date" to SlotSpec(
                        name = "date",
                        promptTemplate = "What day is {title} for?",
                    ),
                ),
                riskLevel = IntentRiskLevel.MEDIUM,
                mutates = true,
                kind = IntentKind.CLOCK,
            ),
            IntentContract(
                intentName = "add_reminder",
                capability = "Add Reminder",
                requiredSlots = mapOf(
                    "item" to SlotSpec(
                        name = "item",
                        promptTemplate = "What would you like me to remind you about?",
                    ),
                    "time" to SlotSpec(
                        name = "time",
                        promptTemplate = "What time should I remind you {join} {item}?",
                    ),
                ),
                riskLevel = IntentRiskLevel.MEDIUM,
                mutates = true,
                kind = IntentKind.CLOCK,
            ),
            IntentContract(
                intentName = "save_important_date",
                capability = "Save Important Date",
                requiredSlots = mapOf(
                    "label" to SlotSpec(
                        name = "label",
                        promptTemplate = "What important date should I save?",
                    ),
                    "date" to SlotSpec(
                        name = "date",
                        promptTemplate = "What date is {label}?",
                    ),
                ),
                riskLevel = IntentRiskLevel.MEDIUM,
                mutates = true,
                kind = IntentKind.CONTENT,
            ),

            // ── LOW RISK (alarms — time required, day optional) ───────────
            IntentContract(
                intentName = "set_alarm",
                capability = "Set Alarm",
                requiredSlots = mapOf(
                    "time" to SlotSpec(
                        name = "time",
                        promptTemplate = "What time would you like the alarm set for?",
                    ),
                ),
                optionalSlots = mapOf(
                    "day" to SlotSpec(
                        name = "day",
                        promptTemplate = "Which day should the alarm be for?",
                    ),
                ),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.CLOCK,
            ),
            IntentContract(
                intentName = "set_timer",
                capability = "Set Timer",
                requiredSlots = mapOf(
                    "duration_seconds" to SlotSpec(
                        name = "duration_seconds",
                        promptTemplate = "How long would you like the timer for?",
                    ),
                ),
                optionalSlots = mapOf(
                    "label" to SlotSpec(
                        name = "label",
                        promptTemplate = "What should I call this timer?",
                    ),
                ),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.CLOCK,
            ),
            IntentContract(
                intentName = "open_app",
                capability = "Open App",
                requiredSlots = mapOf(
                    "app_name" to SlotSpec(
                        name = "app_name",
                        promptTemplate = "Which app would you like to open?",
                    ),
                ),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.DEVICE,
            ),

            // ── LOW RISK (safe to execute with slots filled) ──────────────────
            IntentContract(
                intentName = "add_to_list",
                capability = "Add to List",
                requiredSlots = mapOf(
                    "item" to SlotSpec(
                        name = "item",
                        promptTemplate = "What would you like to add?",
                    ),
                    "list_name" to SlotSpec(
                        name = "list_name",
                        promptTemplate = "Which list should I add it to?",
                    ),
                ),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.CONTENT,
            ),
            IntentContract(
                intentName = "create_list",
                capability = "Create List",
                requiredSlots = mapOf(
                    "list_name" to SlotSpec(
                        name = "list_name",
                        promptTemplate = "What would you like to call the list?",
                    ),
                ),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.CONTENT,
            ),
            IntentContract(
                intentName = "save_memory",
                capability = "Save Memory",
                requiredSlots = mapOf(
                    "content" to SlotSpec(
                        name = "content",
                        promptTemplate = "What would you like me to remember?",
                    ),
                ),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.CONTENT,
            ),
            IntentContract(
                intentName = "create_note",
                capability = "Create Note",
                requiredSlots = mapOf(
                    "content" to SlotSpec(
                        name = "content",
                        promptTemplate = "What would you like me to write down?",
                    ),
                ),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.CONTENT,
            ),

            // ── LOW RISK (#2979: a refused destination or place opens its question, as any contracted slot does) ──
            IntentContract(
                intentName = "navigate_to",
                capability = "Navigate To",
                requiredSlots = mapOf(
                    "destination" to SlotSpec(
                        name = "destination",
                        promptTemplate = "Where would you like to go?",
                    ),
                ),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.DEVICE,
            ),
            // The location is optional: "what's the weather" with no place still runs. Only a refused place asks.
            IntentContract(
                intentName = "get_weather",
                capability = "Get Weather",
                requiredSlots = emptyMap(),
                optionalSlots = mapOf(
                    "location" to SlotSpec(
                        name = "location",
                        promptTemplate = "Which city or area would you like the weather for?",
                    ),
                ),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.INFO,
            ),
        ) + POLICY_CONTRACTS
    }

    private fun missingRequiredSlot(
        requiredSlots: Map<String, SlotSpec>,
        params: Map<String, String>,
    ): SlotSpec? = com.kernel.ai.core.skills.slot.firstMissingSlot(requiredSlots, params)
}
