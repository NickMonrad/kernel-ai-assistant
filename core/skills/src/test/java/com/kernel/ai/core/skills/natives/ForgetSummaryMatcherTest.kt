package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2954 summary fault: a forget must also reach the chat summaries (episodic rows) that state the fact. Made-up facts and
 * made-up summary wordings only; the wordings are not model output. Counts are pinned to the prototype's measurement
 * (forget-summaries-design.md, section 2). A change to the matcher must change these numbers on purpose.
 */
class ForgetSummaryMatcherTest {

    /** said = stated message(s); rest = other user turns of that chat; yes = rows that must go; no = rows that must stay (same chat). */
    private data class S(
        val set: String,
        val q: String,
        val said: List<String>,
        val rest: List<String>,
        val yes: List<String>,
        val no: List<String>,
        val otherYes: List<String> = emptyList(),
        val otherNo: List<String> = emptyList(),
    )

    private val data = listOf(
        S("dev", "my fish is called Bubbles", listOf("My fish is called Bubbles."),
            listOf("I shop on Saturdays.", "The tank needs a clean every week.", "What should I cook tonight?"),
            listOf("The user has a fish named Bubbles.", "The user has a fish named Bubbles and shops on Saturdays.", "The speaker keeps a pet fish, Bubbles, in a tank."),
            listOf("The user shops on Saturdays.", "The user cleans a tank every week."),
            listOf("Bubbles is the name of the user's fish."), listOf("The user likes grilled fish with lemon.", "The user enjoys blowing bubbles with the kids.")),
        S("dev", "my dog is called Max", listOf("My dog is called Max."),
            listOf("My dog is a labrador.", "We walk at the beach most mornings.", "My brother is coming on Friday."),
            listOf("The user owns a dog named Max.", "The user's labrador is named Max.", "Max is the user's dog and they walk on the beach."),
            listOf("The user has a labrador dog.", "The user walks at the beach most mornings.", "The user's brother is visiting on Friday."),
            listOf("The user's dog, Max, is a labrador."), listOf("The user's neighbour is called Max.", "The user has a dog that dislikes cats.")),
        S("dev", "my cat is called Kiwi", listOf("My cat is called Kiwi."),
            listOf("My bird is called Kiwi too, funny enough.", "I bought new curtains.", "They are green."),
            listOf("The user has a cat named Kiwi.", "The user has both a cat and a bird named Kiwi."),
            listOf("The user has a bird named Kiwi.", "The user bought new green curtains."),
            listOf("The user's cat goes by the name Kiwi."), listOf("The user has a bird named Kiwi.", "The user eats a kiwi for breakfast.")),
        S("dev", "I live in Dunedin", listOf("I live in Dunedin."),
            listOf("My sister lives in Napier.", "It has been raining all week.", "I ride a bike to work."),
            listOf("The user lives in Dunedin.", "The user resides in Dunedin and rides a bike to work.", "The user is based in Dunedin, where it has been raining."),
            listOf("The user's sister lives in Napier.", "The user rides a bike to work."),
            listOf("The user is living in Dunedin."), listOf("The user's sister lives in Napier.", "The user visited Dunedin for a concert.")),
        S("dev", "I'm allergic to peanuts", listOf("I'm allergic to peanuts, so no satay please."),
            listOf("My son hates broccoli.", "We eat dinner at six.", "Give me a pasta recipe."),
            listOf("The user is allergic to peanuts.", "The user has a peanut allergy and avoids satay.", "The user cannot eat peanuts, and their son hates broccoli."),
            listOf("The user's son hates broccoli.", "The user eats dinner at six."),
            listOf("The user has an allergy to peanuts."), listOf("The user is allergic to dairy.", "The user's friend sells peanuts at the market.")),
        S("dev", "I work as a nurse", listOf("I work as a nurse at the hospital."),
            listOf("My partner works at the bakery.", "I start early on Mondays.", "Our lunch room is cold."),
            listOf("The user works as a nurse.", "The user is a nurse at a hospital.", "The user is employed as a nurse and starts early on Mondays."),
            listOf("The user's partner works at a bakery.", "The user starts early on Mondays."),
            listOf("The user is a working nurse."), listOf("The user's partner works at a bakery.", "The user was kindly treated by a nurse.")),
        S("dev", "my car is red", listOf("My car is red."),
            listOf("I like red wine.", "The car needs new tyres.", "I park in the shed."),
            listOf("The user drives a red car.", "The user's car is red and is parked in the shed."),
            listOf("The user likes red wine.", "The user's car needs new tyres.", "The user parks in a shed."),
            listOf("The user owns a red car."), listOf("The user enjoys red wine.", "The user has an electric car.")),
        S("dev", "my sister Hana is getting married in March", listOf("My sister Hana is getting married in March."),
            listOf("I need a new suit.", "I hate flying.", "My mum is baking the cake."),
            listOf("The user's sister Hana is getting married in March.", "The user has a sister named Hana, whose wedding is in March.", "The user needs a new suit for Hana's wedding."),
            listOf("The user dislikes flying.", "The user's mum is baking a cake."),
            listOf("Hana, the user's sister, will marry in March."), listOf("The user's sister lives in Napier.", "The user has a dentist appointment in March.")),
        S("dev", "my wifi password is mango42", listOf("My wifi password is mango42."),
            listOf("The router is in the hallway.", "I eat a lot of mango.", "My laptop is slow."),
            listOf("The user's password is mango42.", "The user keeps a router in the hallway with the password mango42."),
            listOf("The user's router is in the hallway.", "The user has a slow laptop.", "The user eats a lot of mango."),
            listOf("The password for the user's internet is mango42."), listOf("The user forgot the password for their bank.")),
        S("dev", "my name is Hana", listOf("My name is Hana."),
            listOf("I like long baths.", "I have two kids.", "What is the capital of Chile?"),
            listOf("The user's name is Hana.", "The user is called Hana and has two kids.", "Hana likes long baths."),
            listOf("The user has two kids.", "The user likes long baths."),
            listOf("The user is named Hana."), listOf("The user's friend Hana likes tea and biscuits.", "The user named their boat Osprey.")),
        S("dev", "I don't eat meat", listOf("I don't eat meat."),
            listOf("I love mushrooms.", "My flatmate cooks on Tuesdays.", "We have a big oven."),
            listOf("The user does not eat meat.", "The user avoids meat and loves mushrooms.", "The user no longer eats meat."),
            listOf("The user loves mushrooms.", "The user's flatmate cooks on Tuesdays."),
            listOf("The user doesn't eat any meat."), listOf("The user's dog eats meat twice a day.", "The user eats toast for breakfast.")),
        // hold-out: written with the dev rows, before any rule was tuned
        S("hold", "my locker code is 4821", listOf("My locker code is 4821."),
            listOf("I swim on Wednesdays.", "The door code at work is 7730.", "The pool is always cold."),
            listOf("The code for the user's locker is 4821.", "The user swims on Wednesdays and uses locker code 4821."),
            listOf("The user swims on Wednesdays.", "The door code at the user's work is 7730."),
            listOf("The user's locker combination is 4821."), listOf("The door code at the user's work is 7730.", "The user lost a locker key.")),
        S("hold", "my mum's birthday is 14 March", listOf("Mum's birthday is on 14 March."),
            listOf("I want to bake a cake.", "My dad's birthday is in June.", "Mum loves gardening."),
            listOf("The user's mum has her birthday on 14 March.", "The user's mother was born on March 14.", "The user wants to bake a cake for their mum's birthday on 14 March."),
            listOf("The user's dad has a birthday in June.", "The user's mum loves gardening."),
            listOf("The user's mother's birthday is March 14."), listOf("The user's dad has a birthday in June.", "The user has a flight on 14 March.")),
        S("hold", "I drive a Mazda", listOf("I drive a Mazda these days."),
            listOf("I had a flat tyre last week.", "My wife drives a van.", "Petrol is expensive."),
            listOf("The user drives a Mazda.", "The user owns a Mazda and had a flat tyre last week."),
            listOf("The user's wife drives a van.", "The user had a flat tyre last week.", "The user finds petrol expensive."),
            listOf("The user's car is a Mazda."), listOf("The user's wife drives a van.")),
        S("hold", "I have diabetes", listOf("I have diabetes, by the way."),
            listOf("I want a dessert for six people.", "My daughter plays netball.", "Nothing with coconut."),
            listOf("The user has diabetes.", "The user is diabetic and wants a dessert for six people."),
            listOf("The user's daughter plays netball.", "The user does not want coconut in their dessert."),
            listOf("The user is living with diabetes."), listOf("The user's uncle has diabetes and lives in Gore.")),
        S("hold", "my boss is called Priya", listOf("My boss is called Priya and she is strict."),
            listOf("I have a review on Thursday.", "The office is on Queen Street.", "I usually bring lunch."),
            listOf("The user's boss is named Priya.", "The user reports to Priya, who is strict.", "The user's manager, Priya, will run a review on Thursday."),
            listOf("The user has a review on Thursday.", "The user's office is on Queen Street.", "The user usually brings lunch."),
            listOf("Priya is the user's boss."), listOf("The user's boss is away until Monday.", "The user went to school with a Priya.")),
        S("hold", "I play the cello", listOf("I play the cello."),
            listOf("My kids play football.", "We have a concert in the hall on Sunday.", "I need a haircut."),
            listOf("The user plays the cello.", "The user is a cellist.", "The user will perform on the cello at a concert on Sunday."),
            listOf("The user's kids play football.", "The user needs a haircut.", "The user has a concert in the hall on Sunday."),
            listOf("The user is learning to play the cello."), listOf("The user's kids play football.")),
        S("hold", "I moved here from Chile in 2019", listOf("I moved here from Chile in 2019."),
            listOf("I moved the couch yesterday.", "I miss the food.", "Winter is hard."),
            listOf("The user moved from Chile in 2019.", "The user is originally from Chile and misses the food.", "The user emigrated from Chile."),
            listOf("The user moved their couch.", "The user finds winter hard."),
            listOf("The user came from Chile in 2019."), listOf("The user moved their couch.", "The user started a new job in 2019.")),
        S("hold", "my anniversary is on 3 June", listOf("Our anniversary is on 3 June."),
            listOf("I want to book a restaurant.", "My wife likes Thai food.", "We have 3 kids."),
            listOf("The user's anniversary is on 3 June.", "The user celebrates their wedding anniversary on June 3 and wants to book a restaurant."),
            listOf("The user has 3 kids.", "The user's wife likes Thai food."),
            listOf("The user and their wife have an anniversary on 3 June."), listOf("The user has 3 kids.", "The user has a holiday booked in June.")),
        S("hold", "I'm scared of spiders", listOf("I'm scared of spiders."),
            listOf("The shed is full of junk.", "I will tidy it on Sunday.", "I need gloves."),
            listOf("The user is afraid of spiders.", "The user has a fear of spiders and plans to tidy the shed on Sunday."),
            listOf("The user plans to tidy the shed on Sunday.", "The user needs gloves."),
            listOf("The user finds spiders scary."), listOf("The user's shed is home to a lot of spiders.")),
        S("hold", "my daughter goes to Kea School", listOf("My daughter goes to Kea School."),
            listOf("My daughter turns seven in May.", "School holidays start soon.", "I pack her lunch."),
            listOf("The user's daughter attends Kea School.", "The user's seven-year-old daughter is a pupil at Kea School."),
            listOf("The user's daughter turns seven in May.", "The user packs lunch for their daughter.", "School holidays start soon."),
            listOf("The user's daughter is a student at Kea School."), listOf("The user's daughter turns seven in May.", "The user saw a kea near the school.")),
        S("hold", "I like coriander", listOf("I like coriander."),
            listOf("I like cricket.", "Dinner is at seven.", "I like jazz as well."),
            listOf("The user likes coriander.", "The user enjoys coriander, cricket and jazz."),
            listOf("The user likes cricket.", "The user likes jazz music.", "The user has dinner at seven."),
            listOf("The user is fond of coriander."), listOf("The user likes cricket.")),
        S("hold", "I live with my flatmate Tama", listOf("I live with my flatmate Tama."),
            listOf("My brother is overseas.", "The rent went up.", "I cook most nights."),
            listOf("The user lives with a flatmate named Tama.", "The user shares a flat with Tama, and the rent went up."),
            listOf("The user's brother lives overseas.", "The user's rent went up.", "The user cooks most nights."),
            listOf("Tama is the user's flatmate."), listOf("The user's brother lives overseas.")),
        S("hold", "I was made redundant", listOf("I was made redundant last month."),
            listOf("I made a cake yesterday.", "I'm updating my CV.", "My rent is due."),
            listOf("The user was made redundant last month.", "The user lost their job last month and is updating their CV."),
            listOf("The user made a cake.", "The user is updating their CV.", "The user's rent is due."),
            listOf("The user was recently made redundant."), listOf("The user made a cake.")),
        // stress: written after the first run, against the exclusive rule (pronouns, repeated value, one message with two facts, shared words)
        S("stress", "my fish is called Bubbles", listOf("My fish is called Bubbles and I shop on Saturdays."),
            listOf("He is orange and very lazy.", "He eats twice a day.", "Remind me what I said about the tank."),
            listOf("The user has an orange fish named Bubbles.", "The user shops on Saturdays and has a fish named Bubbles."),
            listOf("The user shops on Saturdays.", "The user's fish is orange and lazy.", "The user feeds their fish twice a day."),
            listOf("The user has a pet fish named Bubbles that eats twice a day."), listOf("The user went fishing on Saturday.", "The user fed the fish at the aquarium.")),
        S("stress", "my mum is in hospital", listOf("My mum is in hospital."),
            listOf("She loves gardening.", "She turns seventy in June.", "I made soup for her."),
            listOf("The user's mum is in hospital.", "The user made soup for their mum, who is in hospital."),
            listOf("The user's mum loves gardening.", "The user's mum turns seventy in June.", "The user made soup for their mum."),
            listOf("The user's mum is currently in hospital."), listOf("The user's mum loves gardening.", "The user works at a hospital.")),
        S("stress", "my dog is called Biscuit", listOf("My dog is called Biscuit."),
            listOf("Biscuit chewed my shoes today.", "I need new shoes.", "Is chocolate bad for dogs?"),
            listOf("The user has a dog named Biscuit.", "The user's dog, Biscuit, chewed their shoes.", "The user's pet is named Biscuit."),
            listOf("The user needs new shoes.", "The user asked whether chocolate is bad for dogs."),
            listOf("The user has a dog called Biscuit who chews shoes."), listOf("The user ate a chocolate biscuit.", "The user's dog is afraid of thunder.")),
        S("stress", "my sister is getting divorced", listOf("My sister is getting divorced."),
            listOf("She is staying in our spare room.", "She has two cats.", "I need another blanket."),
            listOf("The user's sister is getting divorced.", "The user's sister is going through a divorce and is staying in their spare room."),
            listOf("The user's sister has two cats.", "The user's sister is staying in the spare room.", "The user needs another blanket."),
            listOf("The user's sister is divorced."), listOf("The user's sister has two cats.")),
        S("stress", "I live in Dunedin", listOf("I live in Dunedin."),
            listOf("Dunedin is freezing today.", "My brother is overseas.", "I like the harbour."),
            listOf("The user lives in Dunedin.", "The user resides in Dunedin and likes the harbour."),
            listOf("The user's brother lives overseas.", "The user likes the harbour.", "The user said Dunedin is freezing."),
            listOf("The user lives in Dunedin and has a brother overseas."), listOf("The user loves Dunedin's harbour.", "The user's brother lives overseas.", "The user likes Dunedin.")),
        S("stress", "my rent is 480 dollars a week", listOf("My rent is 480 dollars a week."),
            listOf("I pay it on Fridays.", "The landlord is slow to fix things.", "The shower leaks."),
            listOf("The user pays 480 dollars a week in rent.", "The user's rent of $480 is due on Fridays."),
            listOf("The user pays rent on Fridays.", "The user's landlord is slow to fix things.", "The user has a leaking shower."),
            listOf("The user's weekly rent is $480."), listOf("The user goes to the gym three times a week.", "The user spent 20 dollars on lunch.")),
        S("stress", "I'm saving for a trip to Japan", listOf("I'm saving for a trip to Japan."),
            listOf("I want to go in April.", "I need a new suitcase.", "I'm learning a bit of the language."),
            listOf("The user is saving for a trip to Japan.", "The user plans to visit Japan in April.", "The user is learning Japanese for a trip."),
            listOf("The user needs a new suitcase."),
            listOf("The user is saving money to travel to Japan."), listOf("The user took a trip to Fiji last year.", "The user likes food from Japan.")),
        S("stress", "I work at the library", listOf("I work at the library on the hill."),
            listOf("The kids are off school.", "I finish at four.", "My knees hurt on the hill."),
            listOf("The user works at the library.", "The user is a librarian.", "The user has a job at the library on the hill and finishes at four."),
            listOf("The user finishes work at four.", "The user's knees hurt on hills."),
            listOf("The user is employed at a library."), listOf("The user works at a bakery.", "The user enjoys the quiet of the library.")),
        // fresh: written after rule R4 was fixed, before it was run
        S("fresh", "my goat is called Turnip", listOf("My goat is called Turnip."),
            listOf("She keeps eating the roses.", "I bought a new fence.", "Turnip soup is on for dinner."),
            listOf("The user has a goat named Turnip.", "The user has a goat called Turnip that keeps eating the roses.", "The user bought a new fence to keep their goat, Turnip, away from the roses."),
            listOf("The user bought a new fence.", "The user is making turnip soup for dinner.", "The user grows roses."),
            listOf("The user's pet goat is Turnip."), listOf("The user grows turnips.", "The user visited a goat farm.")),
        S("fresh", "I take blood pressure tablets", listOf("I take blood pressure tablets every morning."),
            listOf("My tyre pressure is low.", "Breakfast is at seven.", "I need to call the garage."),
            listOf("The user takes blood pressure tablets every morning.", "The user is on medication for high blood pressure.", "The user takes tablets for their blood pressure and has breakfast at seven."),
            listOf("The user's tyre pressure is low.", "The user has breakfast at seven.", "The user needs to call the garage."),
            listOf("The user takes medication for blood pressure."), listOf("The user donated blood last week.", "The user's tyre pressure is low.")),
        S("fresh", "my son failed his maths exam", listOf("My son failed his maths exam."),
            listOf("He starts at a new school soon.", "My son loves drawing.", "We are looking for a tutor."),
            listOf("The user's son failed his maths exam.", "The user is looking for a maths tutor for their son after he failed an exam."),
            listOf("The user's son loves drawing.", "The user's son is starting at a new school soon."),
            listOf("The user's son did not pass his maths exam."), listOf("The user's son loves drawing.", "The user has an exam in June.")),
        S("fresh", "I'm a vegetarian", listOf("I'm a vegetarian."),
            listOf("My wife eats anything.", "We cook together on Sundays.", "I love a good curry."),
            listOf("The user is a vegetarian.", "The user follows a vegetarian diet and loves curry.", "The user is vegetarian while their wife eats anything."),
            listOf("The user's wife eats anything.", "The user cooks with their wife on Sundays.", "The user loves curry."),
            listOf("The user eats a vegetarian diet."), listOf("The user's cousin is a vegetarian chef in Nelson.", "The user loves curry.")),
        S("fresh", "I bank with Kea Bank", listOf("I bank with Kea Bank."),
            listOf("The river bank flooded.", "I lost my card.", "I went to the gym."),
            listOf("The user banks with Kea Bank.", "The user lost their Kea Bank card.", "The user is a customer of Kea Bank."),
            listOf("The river bank flooded.", "The user lost their card.", "The user went to the gym."),
            listOf("The user has an account at Kea Bank."), listOf("The user photographed a kea.", "The user walked along the river bank.")),
        S("fresh", "my flight to Fiji leaves on Tuesday", listOf("My flight to Fiji leaves on Tuesday."),
            listOf("I need sunscreen.", "Book me a taxi for Tuesday morning.", "The cat goes to a friend."),
            listOf("The user is flying to Fiji on Tuesday.", "The user has a trip to Fiji and needs sunscreen.", "The user has a flight on Tuesday."),
            listOf("The user needs sunscreen.", "The user needs a taxi on Tuesday morning.", "A friend is looking after the user's cat."),
            listOf("The user travels to Fiji on Tuesday."), listOf("The user has a dentist visit on Tuesday.", "The user once lived in Fiji.")),
        S("fresh", "I hate my job", listOf("I hate my job."),
            listOf("I leave home at six.", "My job starts at seven.", "I hate traffic."),
            listOf("The user hates their job.", "The user dislikes their job and hates traffic.", "The user is unhappy in their job."),
            listOf("The user hates traffic.", "The user leaves home at six."),
            listOf("The user hates their current job."), listOf("The user hates traffic.", "The user got a job offer from the council.")),
        S("fresh", "my ex is called Rowan", listOf("My ex is called Rowan."),
            listOf("Rowan still has my keys.", "I changed the locks.", "I sleep badly."),
            listOf("The user's ex is named Rowan.", "The user's former partner Rowan still has their keys.", "The user changed the locks because their ex, Rowan, has keys."),
            listOf("The user changed the locks.", "The user sleeps badly."),
            listOf("Rowan is the user's ex."), listOf("The user planted a rowan tree.", "The user sleeps badly.")),
        S("fresh", "I have a tattoo of a fern", listOf("I have a tattoo of a fern."),
            listOf("I have a cold.", "The fern in the lounge is dying.", "I have work at nine."),
            listOf("The user has a tattoo of a fern.", "The user has a fern tattoo and a cold."),
            listOf("The user has a cold.", "The user's lounge fern is dying.", "The user starts work at nine."),
            listOf("The user has a fern tattooed on them."), listOf("The user likes ferns.", "The user's brother is a tattoo artist.")),
    )

    /** [row] states the fact of [s]. A same-chat row is judged with [s]'s stated message marked and the rest unmarked. */
    private fun states(s: S, row: String, sameChat: Boolean): Boolean {
        val msgs = (s.said + s.rest).mapIndexed { i, t -> ForgetMessageSource("$i", "c", "user", t) }
        val marked = if (sameChat) ForgetMessageMatcher.matchingMessages(s.q, msgs).map { it.id }.toSet() else emptySet()
        val markedTexts = msgs.filter { it.id in marked }.map { it.content }
        val otherTexts = msgs.filter { it.id !in marked }.map { it.content }
        return ForgetSummaryMatcher.states(s.q, row, markedTexts, otherTexts)
    }

    @Test
    fun pinnedCountsOnTheMadeUpSets() {
        var sameFound = 0
        var sameTotal = 0
        var sameWrong = 0
        var sameWrongTotal = 0
        var otherFound = 0
        var otherTotal = 0
        var otherWrong = 0
        var otherWrongTotal = 0
        for (s in data) {
            s.yes.forEach { sameTotal++; if (states(s, it, true)) sameFound++ }
            s.no.forEach { sameWrongTotal++; if (states(s, it, true)) sameWrong++ }
            s.otherYes.forEach { otherTotal++; if (states(s, it, false)) otherFound++ }
            s.otherNo.forEach { otherWrongTotal++; if (states(s, it, false)) otherWrong++ }
        }
        val got = "same chat found $sameFound/$sameTotal, wrong $sameWrong/$sameWrongTotal; " +
            "other chats found $otherFound/$otherTotal, wrong $otherWrong/$otherWrongTotal"
        assertEquals("same chat found 99/104, wrong 1/102; other chats found 32/41, wrong 1/74", got)
    }

    @Test
    fun theBubblesSummaryIsFoundThroughItsChatWhetherOrNotItAlsoNamesOtherFacts() {
        val said = listOf("My fish is called Bubbles.")
        val rest = listOf("I shop on Saturdays.", "The tank needs a clean every week.")
        val msgs = (said + rest).mapIndexed { i, t -> ForgetMessageSource("$i", "c", "user", t) }
        val marked = ForgetMessageMatcher.matchingMessages("my fish is called Bubbles", msgs).map { it.id }
        assertEquals(listOf("0"), marked)
        val other = rest
        assertTrue(ForgetSummaryMatcher.states("my fish is called Bubbles", "The user has a fish named Bubbles.", said, other))
        assertTrue(
            ForgetSummaryMatcher.states(
                "my fish is called Bubbles",
                "The user has a fish named Bubbles and shops on Saturdays.",
                said,
                other,
            ),
        )
    }

    @Test
    fun aSummaryThatOnlySharesAFillerWordIsNotTheFact() {
        assertFalse(ForgetSummaryMatcher.states("my cat is called Kiwi", "The user has a bird named Kiwi.", listOf("My cat is called Kiwi."), listOf("My bird is called Kiwi too.")))
    }

    @Test
    fun aGeneralVerbOrTheNounAfterMyDoesNotDeleteAnUnrelatedSummary() {
        // "She loves gardening" in the same chat must not go with "my mum is in hospital".
        assertFalse(
            ForgetSummaryMatcher.states(
                "my mum is in hospital",
                "The user's mum loves gardening.",
                listOf("My mum is in hospital."),
                listOf("She loves gardening."),
            ),
        )
    }

    @Test
    fun aSummaryOfAnotherChatWithTheWholeFactIsFound() {
        // "The user likes Dunedin." is a known wrong match (one of the 1/74 in the pinned counts), so it is not asserted here.
        assertTrue(ForgetSummaryMatcher.states("I live in Dunedin", "The user resides in Dunedin.", emptyList(), emptyList()))
    }
}
