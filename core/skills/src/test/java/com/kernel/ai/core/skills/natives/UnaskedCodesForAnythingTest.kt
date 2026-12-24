package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #3162: a code for anything counts, except for a few harmless kinds, and so does one said before "Remember X". All values are made up. */
class UnaskedCodesForAnythingTest {

    private val router = QuickIntentRouter()

    private fun kept(said: String) = UnaskedSecrets.without(said, listOf(UnaskedSecrets.Said(byUser = true, said)))

    private fun saved(said: String) = (router.routeTurn(said) as? QuickIntentRouter.RouteResult.RegexMatch)
        ?.intent?.takeIf { it.intentName == "save_memory" }?.params?.get("content")

    private val codes = listOf(
        "My caravan code is 5160.",
        "My boat code is 5160.",
        "My cabin code is 5160.",
        "My ute code is 5160.",
        "My trailer code is 5160.",
        "My van code is 5160.",
        "The school code is 5160.",
        "My letterbox code is 5160.",
        "The combination for my bike is 5160.",
        "My bike lock combo is 5160.",
        "My streaming login is mango55.",
        "The code for the caravan is 5160.",
        "The code for school is 5160.",
        "The code to get into the cabin is 5160.",
        "My camper van code is 5160.",
        "The code for our boat at the lake is 5160.",
        "My tractor code is K51L60.",
        "The chicken coop code is 5160.",
        "Our marina code is 516.",
        "The kids' playhouse code is 5160.",
        "My storage unit code is 5160.",
        "My toolbox combination is 51-60-22.",
        "The sauna code is 5160.",
        "5160 is the caravan code.",
        "5160 is my old camper van code.",
        "Caravan code: 5160",
        "The greenhouse code changed, it's 5160 now.",
        "My sister's boat code is 5160.",
        "The car park code is 5160.",
        "My booking code is K7X2P.",
        "My drone code is five one six zero.",
        "The church hall code is 5160.",
        "My scooter code is 5160 and I like it.",
        "The ferry terminal code is 5160.",
        "My workshop code is still 5160.",
        "The code for the woodshed is 5160.",
        "The clubrooms code is 5160#.",
        "My jet ski code is 5160.",
        "The code at the campground is 5160.",
        "My piano code is 5160, is that a good one?",
        "My hut code is 5160.",
        "The kennel code is 5160.",
    )

    private val facts = listOf(
        "The dress code is black tie.",
        "My area code is 0800.",
        "The postcode is 4500.",
        "The error code is 404.",
        "The discount code is KEA20.",
        "I enjoy writing code.",
        "My favourite dress code is 1920s.",
        "My postal code is 6011.",
        "My dialling code is 0064.",
        "My course code is COMP101.",
        "My flight code is NZ1234.",
        "My paint code is 45BG.",
        "My car's colour code is 040W.",
        "My son learned to code in 2019.",
        "I write code for work and my shift is 1830.",
        "My promo code is TUI50.",
        "The code for the discount is KEA20.",
        "Use code KEA20 at checkout.",
        "My bus stop code is 5160.",
        "My caravan code is too hard to remember.",
        "My boat is 5160 kilos.",
        "My caravan is from 1985.",
        "My trailer number is 14B.",
        "My favourite number is 5160.",
        "My login time is 0830.",
        "My school is at 1200 Rimu Road.",
        "I read code for fun.",
        "My product code is AB1234.",
        "My tax code is SB51.",
        "My combination skin is getting better.",
        "My van is a 2015 Hiace.",
        "My source code is on GitHub.",
        "My zip code is 90210.",
        "My car's part code is 51607.",
        "My letterbox is number 516.",
        "My morse code is rusty.",
        "I can code in Kotlin since 2017.",
        "My favourite combo is fish and chips.",
        "The highway code is 160 pages.",
        "My error code is E204.",
    )

    private val asked = listOf(
        "Remember my caravan code is 5160.",
        "Remember the code for the caravan is 5160.",
        "My caravan code is 5160. Remember that.",
        "My caravan code is 5160, remember that.",
        "Save my camper van code 5160.",
        "Save code 5160.",
        "Remember code 5160.",
        "Here's a code to remember: 5160.",
        "Please keep the boat code for me, 5160.",
        "Remember the combination for my bike is 5160.",
        "Remember my streaming login is mango55.",
        "Remember that the code to get into the cabin is 5160.",
        "Remember caravan code 5160.",
        "The code for the van is 5160, don't forget it.",
        "Can you remember the trailer code? It's 5160.",
    )

    @Test
    fun `no code is kept unasked, whatever it is for`() {
        assertEquals(emptyList<String>(), codes.filter { kept(it) == it || saved(it) != null })
    }

    @Test
    fun `an ordinary fact is kept as it is`() {
        assertEquals(emptyList<String>(), facts.filter { kept(it) != it })
        assertEquals(emptyList<String>(), facts.filter { it.startsWith("My ") && " is " in it && saved(it) != it })
    }

    @Test
    fun `a code that is asked for is kept`() {
        assertEquals(emptyList<String>(), asked.filter { kept(it) != it })
    }

    @Test
    fun `a possessive thing needs no longer code than the thing itself`() {
        val said = listOf("My caravan's code is 516.", "The bach's code is 516.", "My uncle's code is 516.", "The sauna's combination is 516.")
        assertEquals(emptyList<String>(), said.filter { kept(it) == it || saved(it) != null })
        assertEquals("That's code 516.", kept("That's code 516."))
    }

    @Test
    fun `only the last word after for makes a code harmless`() {
        val said = listOf("The code for the paint shed is 5160.", "The code for the old blue colour lab is 5160.", "The code for the checkout office is 516.")
        assertEquals(emptyList<String>(), said.filter { kept(it) == it })
        val harmless = listOf("The code for the discount is KEA20.", "The code for the blue paint, 5160, is on the tin.", "The code for the voucher KEA20 still works.")
        assertEquals(emptyList<String>(), harmless.filter { kept(it) != it })
    }

    @Test
    fun `an error on a device is no secret`() {
        val shown = listOf(
            "My oven shows code E204.", "The dryer says code 516.", "The dishwasher is flashing code 5160.", "Our heat pump gives code U4-01.", "The printer gives me code 5160.",
            "My fridge keeps displaying code E204.", "The washing machine just stopped and it says code 516.", "It's flashing code E204.",
        )
        assertEquals(emptyList<String>(), shown.filter { kept(it) != it })
        val told = listOf(
            "Mum says code 5160.", "My neighbour says code 5160.", "The caretaker gives me code 5160.", "The keypad is showing code 5160.", "Dad was in the car and says code 5160.",
            "Mum gave me the code 5160.", "My phone shows the code 5160.", "He showed me the caravan code 5160.")
        assertEquals(emptyList<String>(), told.filter { kept(it) == it })
    }

    @Test
    fun `other harmless kinds, and a gift code is not one`() {
        val said = listOf("My occupation code is 5160.", "My tracking code is NZ5160.", "My project code is 5160.", "My code editor is VS2022.")
        assertEquals(emptyList<String>(), said.filter { kept(it) != it || saved(it) != it })
        assertEquals("", kept("My gift code is KOWH5160."))
    }

    @Test
    fun `a code is kept only for a clear request`() {
        val refusals = listOf(
            "don't save that", "please don't remember that", "do not store it", "never save that", "no need to remember that", "you don't have to save it", "I don't want you to keep that",
            "I don't want that saved", "don't save or remember that", "don't go and save it", "I'd rather you did not note that", "forget it", "it's not for you to remember", "you must never write that down",
        )
        val said = listOf("My gate code is 7719", "The caravan code is 5160").flatMap { code -> refusals.flatMap { listOf("$code, $it", "$code. $it.", "$code $it") } }
        assertEquals(emptyList<String>(), said.filter { "7719" in kept(it) || "5160" in kept(it) || saved(it) != null })
        val clear = listOf(
            "I don't have a pen, remember my gate code is 7719", "I don't have a pen can you remember my gate code is 7719", "My gate code is 7719, don't you ever forget it", "Remember my gate code is 7719 in case I forget",
        )
        assertEquals(emptyList<String>(), clear.filter { "7719" !in kept(it) })
    }

    @Test
    fun `a comma after don't does not hide the refusal`() {
        val said = listOf("don't, um, save that", "please don't, save it", "do not, please, remember that", "don't, um, please save that").flatMap {
            listOf("My gate code is 7719, $it", "My gate code is 7719. $it.", "The caravan code is 7719. ${it.replaceFirstChar(Char::uppercase)}")
        }
        assertEquals(emptyList<String>(), said.filter { "7719" in kept(it) || saved(it) != null })
    }

    @Test
    fun `not another number is no refusal`() {
        val said = listOf("My gate code is 7719 not 7718, remember that", "Remember my gate code is 7719, not 7718.", "The gate code is 7719 not 7718 remember that", "7719 not 7718 is my gate code, remember that")
        assertEquals(emptyList<String>(), said.filter { "7719" !in kept(it) })
        assertEquals("My gate code is 7719 not 7718", saved("My gate code is 7719 not 7718, remember that"))
    }

    @Test
    fun `a remembered code is taken back with actually no don't, and a fact is as before`() {
        listOf("Actually no, don't.", "No wait, don't.", "Actually, no, don't, sorry.").forEach { back ->
            val route = router.route("Remember my caravan code is 5160. $back") as? QuickIntentRouter.RouteResult.Clauses
            assertEquals("my caravan code is 5160", route?.takenBack, back)
            assertEquals(0, route?.clauses?.size, back)
            assertEquals(null, (router.route("Remember my dog is called Max. $back") as? QuickIntentRouter.RouteResult.Clauses)?.takenBack, back)
        }
        // Said to someone in the room, or about the thing.
        listOf("Don't bother.", "Cancel it.").forEach { said ->
            assertEquals(null, (router.route("Remember my caravan code is 5160. $said") as? QuickIntentRouter.RouteResult.Clauses)?.takenBack, said)
        }
    }

    private fun takenBack(said: String) = (router.route(said) as? QuickIntentRouter.RouteResult.Clauses)?.takeIf { it.clauses.isEmpty() }?.takenBack

    @Test
    fun `a comma in place of the full stop still takes the code back`() {
        listOf("Remember my caravan code is 5160, actually no, don't", "Remember my caravan code is 5160, no, don't. Thanks.").forEach { assertEquals("my caravan code is 5160", takenBack(it), it) }
        assertEquals(null, takenBack("Remember my dog is called Max, actually no, don't"))
    }

    @Test
    fun `oh wait, don't takes the code back`() {
        listOf("Remember my caravan code is 5160. Oh wait, don't.", "Remember my caravan code is 5160, oh wait, don't").forEach { assertEquals("my caravan code is 5160", takenBack(it), it) }
        assertEquals(null, takenBack("Remember my dog is called Max. Oh wait, don't."))
    }

    @Test
    fun `more about the code after a comma is still saved`() {
        val rows = listOf(
            "Remember my gate code is 7719, actually it's for the shed" to "my gate code is 7719, actually it's for the shed",
            "Remember my gate code is 7719, wait, don't use the old one" to "my gate code is 7719, wait, don't use the old one",
        )
        assertEquals(rows, rows.map { (said, _) -> said to (router.route(said) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params?.get("content") })
    }

    @Test
    fun `an ordinary fact is saved as before`() {
        val said = listOf("My dog is called Max and I don't want to keep the farm", "My plan is to sell, I don't want to keep the farm.", "My dog's name is Max, never forget it")
        assertEquals(said, said.map(::saved))
    }

    @Test
    fun `asking for one code does not keep another`() {
        val said = "My caravan code is 5160. My boat code is 3302."
        val chat = listOf(said, "Save the boat code.").map { UnaskedSecrets.Said(byUser = true, it) }
        assertEquals("My boat code is 3302.", UnaskedSecrets.without(said, chat))
    }

    @Test
    fun `a code said before Remember is saved only when that points back to it`() {
        val rows = listOf(
            "My gate code is 7719. Remember I'm allergic to nuts." to "I'm allergic to nuts",
            "My gate code is 7719. Remember that my dog is called Max." to "my dog is called Max",
            "The caravan code is 5160. Remember that my dog is called Max." to "my dog is called Max",
            "My caravan code is 5160. My boat code is 3302. Remember I'm allergic to nuts." to "I'm allergic to nuts",
            "My gate code is 7719. Remember I'm allergic to nuts. My shed code is 3302." to "I'm allergic to nuts. My shed code is 3302",
            "My gate code is 7719. Remember that." to "My gate code is 7719.",
            "My gate code is 7719. Please remember it." to "My gate code is 7719.",
            "My gate code is 7719, remember that." to "My gate code is 7719",
            "Remember my dog is called Max. My gate code is 7719." to "my dog is called Max. My gate code is 7719",
            "The bus is late. Remember I'm allergic to nuts." to "The bus is late. I'm allergic to nuts",
        )
        assertEquals(rows, rows.map { (said, _) -> said to saved(said) })
    }
}
