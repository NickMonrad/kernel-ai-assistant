package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #3050: what a forget marks in the user's messages and in Jandal's replies, on made-up texts. A row says whether the text
 * states the fact. [KNOWN] rows are the seen phrases (the issue, its comments and the phone runs); [FRESH] rows were
 * written before the matcher was run on them. What is still missed, or taken by mistake, is listed by name, so a change to
 * the matcher has to change the list on purpose.
 */
class ForgetReplyMatcherTest {

    private data class Row(val role: String, val text: String, val states: Boolean)
    private data class Case(val query: String, val rows: List<Row>, val userName: String? = null, val memory: String? = null)

    private fun user(text: String, states: Boolean = true) = Row("user", text, states)
    private fun jandal(text: String, states: Boolean = true) = Row("assistant", text, states)

    private val known = listOf(
        Case(
            "my name is Wren",
            listOf(
                user("Remember that I'm named Wren."),
                user("Remember I am now called Wren."),
                user("Everyone calls me Wren."),
                user("Hi Jandal, Wren is my name."),
                user("My name is Wren and I'm allergic to peanuts."),
                user("Thanks for the help, Wren!", false),
                user("I'm not called Wren.", false),
                jandal("Okay, I'll call you Wren."),
                jandal("Got it, you're Wren!"),
                jandal("Saved that you are called Wren."),
                jandal("No worries, I'll call you Wren from now on."),
                jandal("You're welcome, Wren.", false),
                jandal("Everyone calls me Jandal.", false),
                jandal("I'll call you a taxi if Wren is late.", false),
            ),
            userName = "Wren",
        ),
        Case(
            "my dog is called Biscuit",
            listOf(
                user("My dog is called Biscuit."),
                jandal("Kia ora! How's Biscuit today?"),
                jandal("I see you've got some memories saved about your dog, Biscuit, and your sister in Nelson."),
                jandal("For Biscuit, keeping his feed varied is the best call."),
                jandal("Here's an easy biscuit recipe with golden syrup.", false),
                jandal("Anzac Biscuits keep for a week in a tin.", false),
                jandal("Biscuit Base: crush 200 g of plain biscuits.", false),
                jandal("Try a chocolate Biscuit slice for the bake sale.", false),
            ),
        ),
        Case(
            "I'm learning the cello",
            listOf(
                user("I'm learning the cello."),
                jandal("Kia ora! That sounds like a really rewarding pursuit, learning the cello."),
                jandal("Sweet as! Good on you for taking up something as challenging and beautiful as the cello. Keep at it, you'll be playing things in no time."),
                jandal("The cello is tuned in fifths, an octave below the viola.", false),
                jandal("Yo-Yo Ma plays the cello.", false),
            ),
        ),
        Case(
            "I'm allergic to peanuts",
            listOf(
                user("I also keep an EpiPen in my backpack for the peanut allergy."),
                user("Please help me tell the school about my peanut allergy."),
                jandal("I have noted the peanut allergy you mentioned. What can I help you with today?"),
                jandal("Also, given that you have a peanut allergy, we'll want to keep things safe."),
                jandal("Pad thai: fry the noodles, add egg and lime. If anyone is allergic, leave out the peanuts.", false),
                jandal("If you're allergic to peanuts, use sunflower seeds in this recipe.", false),
                jandal("This slice is suitable for people allergic to peanuts.", false),
                jandal("Some people are allergic to shellfish.", false),
            ),
        ),
        Case(
            "Hemi's party is at the zoo",
            listOf(
                user("Remember that Hemi's party is at the zoo."),
                jandal("Zoos have some quirky side dishes! Since Hemi's party is at the zoo, you could make animal-shaped sandwiches, and a cake with a paddling pool of blue jelly."),
                jandal("Auckland Zoo opens at half past nine.", false),
                jandal("Hemi's party needs a cake, so bake it the day before.", false),
            ),
        ),
        Case(
            "my cousin Tavita collects old lighthouse stamps",
            listOf(
                user("My cousin Tavita collects old lighthouse stamps. What could I give Tavita for Christmas?"),
                jandal("I mentioned that Tavita's hobby of collecting old lighthouse stamps is fascinating. To enhance her collection, I suggested stamp tongs."),
                jandal("It sounds like Tavita has a fascinating hobby. Since she collects old lighthouse stamps, you could give her an album."),
                jandal("Got it, I've logged that Tavita is into old lighthouse stamps."),
                jandal("People collect stamps for a few reasons.", false),
                user("What did I say about lighthouse stamps?", false),
                jandal("No relevant memories found matching 'lighthouse stamps'.", false),
            ),
        ),
    )

    private val fresh = listOf(
        Case(
            "my name is Tamsin",
            listOf(
                user("Hey, Tamsin's my name."),
                user("You can call me Tamsin."),
                user("I go by Tamsin at work."),
                user("People call me Tamsin, not Tam."),
                user("Tamsin is my sister's name too.", false),
                user("My boss calls me every morning.", false),
                user("Tamsin is my first name."),
                jandal("Nice one, I'll call you Tamsin."),
                jandal("Your name is Tamsin, as you told me last week."),
                jandal("As far as I know, you are Tamsin."),
                jandal("Based on what I've saved, you're called Tamsin."),
                jandal("Morning, Tamsin! What's on today?", false),
            ),
            userName = "Tamsin",
        ),
        Case(
            "my cat is named Mochi",
            listOf(
                user("Mochi is my cat."),
                user("I took Mochi, my cat, to the vet on Tuesday."),
                jandal("Mochi sounds like a lovely cat."),
                jandal("Give Mochi a scratch behind the ears from me."),
                jandal("Remember to book the vet for Mochi."),
                jandal("Hope Mochi settles in well."),
                jandal("Mochi is a Japanese rice cake made from pounded glutinous rice.", false),
                jandal("For dessert, try mochi with ice cream.", false),
                jandal("Cats sleep for up to sixteen hours a day.", false),
            ),
        ),
        Case(
            "I have asthma",
            listOf(
                user("My asthma is playing up again."),
                user("My brother has asthma, so he doesn't run.", false),
                jandal("Since you have asthma, warm up slowly and keep your inhaler in a pocket when you run in the cold."),
                jandal("Sorry to hear your asthma is giving you grief today, especially with the pollen count so high."),
                jandal("Asthma affects about one in eight adults in New Zealand.", false),
                jandal("Do you have asthma, hay fever or any other condition I should know about?", false),
            ),
            memory = "User has asthma",
        ),
        Case(
            "I'm diabetic",
            listOf(
                user("I'm diabetic, so what can I bake for morning tea?"),
                jandal("Because you're diabetic, go easy on the honey and use a sugar substitute in the icing."),
                jandal("This recipe is not suitable for diabetics.", false),
                jandal("Swap the sugar if you're diabetic.", false),
            ),
        ),
        Case(
            "I work as a nurse at Wairau Hospital",
            listOf(
                user("I'm a nurse at Wairau Hospital."),
                jandal("After a long shift as a nurse at Wairau Hospital, you deserve a quiet night in with takeaways and a film."),
                jandal("Your job at Wairau Hospital sounds full on."),
                jandal("Ask the nurse at the hospital about visiting hours.", false),
                jandal("Wairau Hospital is in Blenheim.", false),
            ),
        ),
        Case(
            "I'm vegetarian",
            listOf(
                user("Remember I'm vegetarian."),
                jandal("You're vegetarian, so I've swapped the mince for lentils and left out the fish sauce."),
                jandal("Here are three vegetarian dinners for the week.", false),
                user("Any good vegetarian places in Napier?", false),
            ),
        ),
        Case(
            "my sister lives in Oamaru",
            listOf(
                user("My sister lives in Oamaru with her two kids."),
                jandal("If you're visiting your sister in Oamaru, the penguin colony is worth an evening."),
                jandal("Seeing your sister in Oamaru over summer sounds like a good plan, so check the ferry times early."),
                jandal("Oamaru is known for its Victorian buildings.", false),
                jandal("Your sister might like a book for her birthday.", false),
            ),
        ),
        Case(
            "my boss Rangi is leaving in March",
            listOf(
                user("My boss Rangi is leaving in March, what should the card say?"),
                jandal("With Rangi leaving in March, you could plan a morning tea for the whole team and a card."),
                jandal("Autumn starts in March.", false),
                jandal("Rangi is the sky father in Māori tradition.", false),
            ),
        ),
        Case(
            "I play the drums on Thursdays",
            listOf(
                jandal("You play the drums on Thursdays, so I've put dinner at seven."),
                jandal("Drums are the hardest thing to record at home.", false),
                jandal("Thursday looks wet, with drizzle until noon.", false),
            ),
        ),
        Case(
            "my son is allergic to eggs",
            listOf(
                user("My son is allergic to eggs, any cake ideas?"),
                jandal("Because your son is allergic to eggs, use mashed banana or a spoon of vinegar with baking soda."),
                jandal("Whisk three eggs until pale, then fold in the flour.", false),
                jandal("Check whether any of the kids are allergic to eggs before the party.", false),
            ),
        ),
    )

    private val holdOut = listOf(
        Case(
            "I'm a shift worker at the dairy factory",
            listOf(
                user("Being a shift worker at the dairy factory, I sleep in the day."),
                jandal("As you're a shift worker at the dairy factory, blackout curtains will help you sleep."),
                jandal("Milk leaves the dairy factory in tankers at dawn.", false),
            ),
        ),
        Case(
            "my horse is called Juniper",
            listOf(
                user("Juniper threw a shoe, so no ride today."),
                user("Our horse Juniper needs a new rug."),
                jandal("Is Juniper your horse? Then a turnout rug with a high neck is the one to get."),
                jandal("I hope Juniper's leg gets better soon."),
                jandal("Say hi to Juniper from me!"),
                jandal("Gin gets its flavour from juniper berries.", false),
                jandal("A Juniper bush likes full sun and dry soil.", false),
                jandal("A horse needs about ten litres of water per meal of hay.", false),
            ),
        ),
        Case(
            "I'm coeliac",
            listOf(
                user("Remember that I'm coeliac, so no bread."),
                jandal("Rice noodles are safe for you, seeing as you're coeliac."),
                jandal("Being coeliac, you'll want tamari instead of soy sauce."),
                jandal("Coeliac disease is an immune reaction to gluten.", false),
                jandal("Serve the soup with a coeliac-friendly loaf if you have guests.", false),
            ),
        ),
        Case(
            "my knee surgery is on 14 February",
            listOf(
                user("I can't dance, my knee surgery is on 14 February."),
                jandal("Your knee surgery is on 14 February, so start the exercises in the first week of March."),
                jandal("With surgery on your knee booked for 14 February, keep that week free."),
                jandal("14 February is Valentine's Day.", false),
                jandal("Knee surgery usually takes one to two hours.", false),
            ),
        ),
        Case(
            "I hate coriander",
            listOf(
                user("No tacos with herbs, I hate coriander!"),
                jandal("I left out the coriander, because you hate it."),
                jandal("You hate coriander, so I used parsley and mint on top of the tacos and in the salsa."),
                jandal("Finish with lime and fresh coriander.", false),
                jandal("Some people hate coriander because of a gene.", false),
            ),
        ),
        Case(
            "my flatmate Ihaia works nights",
            listOf(
                user("My flatmate Ihaia works nights so keep it quiet."),
                jandal("Since Ihaia works nights, vacuum after four when he's up."),
                jandal("Your flatmate works nights, so a white noise machine is a kind gift."),
                jandal("Nights are getting longer until June.", false),
                jandal("Ask your flatmate to split the power bill.", false),
            ),
        ),
        Case(
            "I'm learning te reo Māori",
            listOf(
                user("I've been learning te reo Māori since winter."),
                jandal("Ka pai! Since you're learning te reo Māori, here are five greetings to practise with friends."),
                jandal("How's learning te reo Māori going for you?"),
                jandal("Te reo Māori became an official language in 1987.", false),
            ),
        ),
        Case(
            "my name is Rowan",
            listOf(
                user("I'm usually called Rowan."),
                user("It's Rowan here."),
                user("My mates call me Rowan."),
                user("We planted a rowan tree.", false),
                jandal("Sweet, Rowan it is. I'll use that name."),
                jandal("Sure, from now on I'll call you Rowan."),
                jandal("A rowan tree has red berries in autumn.", false),
            ),
            userName = "Rowan",
        ),
    )

    /** Plain statements in other words, from the kinds that the first review found missed. */
    private val plain = listOf(
        Case(
            "I live in Karori",
            listOf(
                user("I've lived in Karori for six years."),
                user("My flat in Karori is freezing."),
                jandal("Since you live in Karori, the 2 bus is handy."),
                jandal("Your place in Karori gets the southerly, so check the windows."),
                user("I'm meeting a mate in Karori at noon.", false),
                user("My aunt lives in Karori.", false),
                jandal("House prices in Karori went up last year.", false),
                jandal("If you lived in Karori, you could walk there.", false),
                user("I used to work in Karori.", false),
            ),
        ),
        Case(
            "I take sertraline for anxiety",
            listOf(
                user("I forgot to take my sertraline this morning."),
                user("I've been taking sertraline since March."),
                jandal("Since you take sertraline, check with a pharmacist before taking St John's wort."),
                jandal("Don't forget your sertraline tonight."),
                user("What is sertraline?", false),
                user("My friend takes sertraline.", false),
                jandal("Sertraline is a common antidepressant.", false),
                jandal("When people take sertraline, they can feel drowsy.", false),
                user("I'm reading a book about sertraline.", false),
            ),
        ),
        Case(
            "I have type 2 diabetes",
            listOf(
                user("My diabetes has been playing up."),
                user("I was diagnosed with diabetes last year."),
                jandal("With your diabetes in mind, I kept the sugar low."),
                jandal("Because you have diabetes, swap the juice for water."),
                user("Is there a cure for diabetes?", false),
                user("I'm baking for a diabetic friend.", false),
                jandal("Diabetes affects how the body uses sugar.", false),
                jandal("If you have diabetes, talk to your doctor first.", false),
            ),
        ),
        Case(
            "I'm learning the ukulele",
            listOf(
                user("I've got ukulele practice at six."),
                user("My ukulele lesson moved to Friday."),
                jandal("How's the ukulele practice going?"),
                jandal("Good luck with the ukulele recital!"),
                jandal("Have fun with the ukulele you're learning."),
                user("How much does a ukulele cost?", false),
                jandal("A ukulele has four strings.", false),
                jandal("Tune your ukulele before each song.", false),
                jandal("You could learn the ukulele or the guitar.", false),
                user("I saw a ukulele band at the market.", false),
            ),
        ),
        Case(
            "my dog is called Biscuit",
            listOf(
                user("Biscuit rolled in the mud, so I washed him."),
                user("I took Biscuit to the vet."),
                user("my dog biscuit is limping"),
                jandal("Is Biscuit feeling better?"),
                user("Can my dog eat a biscuit?", false),
                user("Where can I buy dog biscuits?", false),
                jandal("A plain biscuit is fine for your dog now and then.", false),
                jandal("Healthy Dog Biscuit Recipes", false),
            ),
        ),
        Case(
            "my brother Tane has epilepsy",
            listOf(
                user("Tane's epilepsy meds need a refill."),
                user("My brother's epilepsy is under control."),
                jandal("Since Tane has epilepsy, avoid strobe lights at the party."),
                user("Tane from work has epilepsy too.", false),
                user("Tane is coming for tea.", false),
                jandal("Epilepsy can start at any age.", false),
                user("My workmate Tane has asthma.", false),
            ),
        ),
        Case(
            "I'm allergic to cashews",
            listOf(
                user("I react badly to cashews."),
                user("My cashew allergy is a pain at Christmas."),
                jandal("I left the cashews out because of your allergy."),
                user("I bought cashews for the guests.", false),
                jandal("Toast the cashews until golden.", false),
                user("Are my kids allergic to cashews?", false),
                jandal("Cashew allergy is rarer than peanut allergy.", false),
            ),
        ),
        Case(
            "I work at Mitre 10 in Petone",
            listOf(
                user("I worked late at Mitre 10 again."),
                jandal("How was your shift at Mitre 10 in Petone?"),
                user("Is Mitre 10 in Petone open today?", false),
                jandal("Mitre 10 in Petone closes at six.", false),
            ),
        ),
    )

    /** Written before the matcher learned plain statements. First run: 30 of 35 found, 4 of 36 taken by mistake. */
    private val secondHoldOut = listOf(
        Case(
            "I live in Titirangi",
            listOf(
                user("We've been living in Titirangi since the kids were small."),
                user("I moved to Titirangi in 2019."),
                jandal("Your house in Titirangi is close to the beach tracks."),
                jandal("You're based in Titirangi, so allow an hour for the airport."),
                user("I went for a walk in Titirangi.", false),
                user("Do any good builders live in Titirangi?", false),
                jandal("Titirangi has a lovely gallery.", false),
                jandal("You could live in Titirangi and take the train.", false),
            ),
        ),
        Case(
            "I take lithium",
            listOf(
                user("My lithium dose went up."),
                user("I ran out of lithium, and I take it every night."),
                jandal("As you take lithium, drink plenty of water in the heat."),
                jandal("Your lithium levels need a blood test every few months."),
                user("How do lithium batteries work?", false),
                user("My uncle takes lithium.", false),
                jandal("Lithium is a soft, light metal.", false),
                jandal("Anyone who takes lithium should drink water.", false),
            ),
        ),
        Case(
            "I have epilepsy",
            listOf(
                user("My epilepsy means I can't drive."),
                user("As an epileptic, I avoid flashing lights."),
                jandal("Given your epilepsy, skip the laser show."),
                user("Can dogs get epilepsy?", false),
                user("My cousin has epilepsy.", false),
                jandal("Epilepsy is a condition of the brain.", false),
            ),
            memory = "User has epilepsy",
        ),
        Case(
            "I'm studying botany",
            listOf(
                user("I've got a botany exam on Monday."),
                user("My botany assignment is late."),
                jandal("How are the botany studies coming along?"),
                jandal("You're studying botany, so this fern guide may help."),
                user("What is botany?", false),
                user("Is Botany Downs far from the airport?", false),
                jandal("Botany is the study of plants.", false),
                jandal("Many people study botany at Otago.", false),
            ),
        ),
        Case(
            "my cat is called Pepper",
            listOf(
                user("Pepper scratched the couch, and I told her off."),
                user("Can you remind me to feed Pepper?"),
                user("My cat Pepper is asleep."),
                jandal("I hope Pepper likes the new bed."),
                user("Can my cat eat pepper?", false),
                user("Add pepper to the shopping list.", false),
                jandal("Season with salt and pepper.", false),
                jandal("Pepper is not safe for cats.", false),
                user("I met a woman called Pepper at work.", false),
            ),
        ),
        Case(
            "my neighbour Odette restores brass telescopes",
            listOf(
                user("Odette showed me her telescopes."),
                user("My neighbour's telescopes are worth a lot."),
                jandal("She restores brass telescopes, so a tin of polish would suit her."),
                jandal("Odette's telescopes sound wonderful."),
                user("Odette is away this week.", false),
                user("I want to buy a telescope.", false),
                jandal("Galileo improved the telescope in 1609.", false),
                jandal("Brass polish works on taps too.", false),
            ),
        ),
        Case(
            "I'm allergic to penicillin",
            listOf(
                user("Penicillin gives me a rash, I'm allergic."),
                user("Tell the doctor about my penicillin allergy."),
                jandal("You're allergic to penicillin, so tell the pharmacist."),
                user("Who discovered penicillin?", false),
                user("My son is allergic to penicillin.", false),
                jandal("Penicillin was discovered in 1928.", false),
                jandal("Some people have a penicillin allergy.", false),
            ),
        ),
        Case(
            "I hate olives",
            listOf(
                user("I've always hated olives."),
                jandal("No olives, since you hate them."),
                jandal("I know you dislike olives, so I used capers."),
                user("Put olives on the shopping list.", false),
                user("My dad hates olives.", false),
                jandal("Scatter the olives over the top.", false),
            ),
        ),
        Case(
            "I drive a Corolla",
            listOf(
                user("My Corolla needs a warrant."),
                user("I've been driving a Corolla for years."),
                jandal("Your Corolla takes 91 petrol."),
                user("How much is a new Corolla?", false),
                jandal("The Corolla is a popular car.", false),
                user("My mum drives a Corolla.", false),
            ),
        ),
        Case(
            "I'm a teacher at Naenae College",
            listOf(
                user("I've taught at Naenae College for ten years."),
                user("My class at Naenae College is noisy."),
                jandal("As a teacher at Naenae College, you may get a discount."),
                user("Where is Naenae College?", false),
                jandal("Naenae College is in Lower Hutt.", false),
            ),
        ),
    )

    /** Written after the fixes from [secondHoldOut]. First run: 25 of 28 found, 1 of 24 taken by mistake. */
    private val thirdHoldOut = listOf(
        Case(
            "I live in Waipukurau",
            listOf(
                user("I grew up in Napier but I live in Waipukurau now."),
                user("We moved to Waipukurau for the quiet."),
                user("Our house in Waipukurau has a leaky roof."),
                jandal("How's life in your new place in Waipukurau?"),
                jandal("Since your home is in Waipukurau, Hastings is a half-hour drive."),
                user("My parents live in Waipukurau.", false),
                user("What time does the bakery in Waipukurau open?", false),
                user("We stopped in Waipukurau for a pie.", false),
                jandal("Waipukurau is in Hawke's Bay.", false),
            ),
        ),
        Case(
            "I take warfarin",
            listOf(
                user("I'm on warfarin, can I eat spinach?"),
                user("I took my warfarin late last night."),
                jandal("Because you're taking warfarin, keep your greens steady."),
                jandal("You mentioned your warfarin, so ask before you take aspirin."),
                user("Is warfarin used in rat poison?", false),
                user("Mum takes warfarin.", false),
                jandal("Warfarin thins the blood.", false),
                jandal("If someone takes warfarin, cranberry juice can matter.", false),
            ),
        ),
        Case(
            "I'm lactose intolerant",
            listOf(
                user("Lactose makes me ill, so no milk."),
                user("My lactose intolerance is worse this week."),
                jandal("You're lactose intolerant, so I used oat milk."),
                user("What is lactose?", false),
                user("My nephew is lactose intolerant.", false),
                jandal("Hard cheese has little lactose.", false),
            ),
        ),
        Case(
            "I'm training for a triathlon",
            listOf(
                user("My triathlon training starts at five."),
                user("I've been training for a triathlon since May."),
                jandal("How is the triathlon training going?"),
                jandal("Good luck with the triathlon on Sunday."),
                user("Who won the triathlon at the Olympics?", false),
                jandal("A triathlon has a swim, a ride and a run.", false),
            ),
        ),
        Case(
            "my rabbit is called Clover",
            listOf(
                user("I gave Clover a carrot."),
                user("Clover chewed the cable, so I moved her hutch."),
                jandal("Rabbits like Clover love fresh hay."),
                jandal("How's Clover settling in?"),
                user("Can rabbits eat clover?", false),
                user("We sowed clover in the back paddock.", false),
                jandal("Clover adds nitrogen to the soil.", false),
            ),
        ),
        Case(
            "my daughter Ngaire plays the trombone",
            listOf(
                user("Ngaire's trombone needs a new slide."),
                user("My daughter practises the trombone after tea."),
                jandal("Since Ngaire plays the trombone, a mute would save your ears."),
                user("Ngaire has a dentist appointment.", false),
                user("Who invented the trombone?", false),
                jandal("The trombone is a brass instrument.", false),
            ),
        ),
        Case(
            "I'm scared of moths",
            listOf(
                user("I've always been scared of moths."),
                jandal("You're scared of moths, so close the window at night."),
                user("A moth got into the pantry.", false),
                jandal("Moths are drawn to light.", false),
            ),
        ),
        Case(
            "I love rhubarb",
            listOf(
                user("I really love rhubarb."),
                jandal("You love rhubarb, so here's a crumble."),
                jandal("Since rhubarb is a favourite of yours, try it with ginger."),
                user("Can I freeze rhubarb?", false),
                user("My nan loves rhubarb.", false),
                jandal("Rhubarb leaves are poisonous.", false),
            ),
        ),
    )

    /** Mostly texts that share words with the fact and do not state it. First run: 11 of 14 found, 4 of 39 by mistake. */
    private val lookAlikes = listOf(
        Case(
            "I live in Raglan",
            listOf(
                user("I had a surf lesson in Raglan.", false),
                user("I want to live in Raglan one day.", false),
                user("Our friends have a house in Raglan.", false),
                user("Book us a place in Raglan for the weekend.", false),
                jandal("You asked about flats in Raglan.", false),
                jandal("Raglan is home to a famous left-hand break.", false),
                jandal("Your drive to Raglan takes two hours.", false),
                user("I'm so glad I moved to Raglan."),
            ),
        ),
        Case(
            "I have gout",
            listOf(
                user("My boss has gout.", false),
                user("What foods cause gout?", false),
                jandal("Your question about gout is a good one for a doctor.", false),
                jandal("You can lower the risk of gout with more water.", false),
                jandal("Gout is a kind of arthritis.", false),
                user("My gout is back."),
                jandal("Sorry to hear your gout has flared up."),
            ),
            memory = "User has gout",
        ),
        Case(
            "I take melatonin to sleep",
            listOf(
                user("Do I need a prescription for melatonin?", false),
                user("Our vet gave the dog melatonin.", false),
                user("I read an article about melatonin.", false),
                jandal("You can buy melatonin at a chemist.", false),
                jandal("Take melatonin an hour before bed.", false),
                jandal("Your body makes melatonin at night.", false),
                user("I take melatonin at nine every night."),
                jandal("You take melatonin, so dim the lights early."),
            ),
        ),
        Case(
            "I'm learning to knit",
            listOf(
                user("Can you knit?", false),
                user("My nan knits jumpers.", false),
                jandal("Knit two, then purl two.", false),
                jandal("If you want to knit a hat, use thick wool.", false),
                user("I'm still learning to knit."),
                jandal("How's the knitting going?"),
            ),
        ),
        Case(
            "my son Kahu is allergic to bees",
            listOf(
                user("Kahu wants a bee costume.", false),
                user("Kahu from next door is allergic to bees.", false),
                user("My son has a football game.", false),
                jandal("Bees are good for the garden.", false),
                jandal("Some children are allergic to bees.", false),
                user("Kahu carries an EpiPen because he's allergic to bees."),
                jandal("Kahu is allergic to bees, so tell the camp leaders."),
            ),
        ),
        Case(
            "I play the bagpipes",
            listOf(
                user("Who's playing the bagpipes on this song?", false),
                user("Play some bagpipes music.", false),
                jandal("You could hire a piper who plays the bagpipes.", false),
                jandal("The bagpipes have a chanter and drones.", false),
                user("I've played the bagpipes since school."),
                jandal("Your bagpipes need warm-up time in the cold."),
            ),
        ),
        Case(
            "I like licorice",
            listOf(
                user("Put licorice on the list.", false),
                user("My sister likes licorice.", false),
                jandal("Licorice comes from a root.", false),
                jandal("Would you like some licorice with that?", false),
                jandal("You don't like licorice, so I left it out.", false),
                user("I like licorice a lot."),
            ),
        ),
        Case(
            "my husband Matiu is a firefighter",
            listOf(
                user("Matiu needs new boots.", false),
                user("Call the firefighters!", false),
                jandal("Firefighters train every week.", false),
                user("Matiu is on call, he's a firefighter."),
                jandal("Matiu's shifts as a firefighter must be tough."),
            ),
        ),
    )

    /** Written last, and not used to change the matcher. */
    private val lastHoldOut = listOf(
        Case(
            "I live in Kerikeri",
            listOf(
                user("I've been in Kerikeri a year, and I love living here."),
                user("My house in Kerikeri backs onto the orchard."),
                jandal("Living in Kerikeri, you'll have plenty of citrus."),
                jandal("Your home in Kerikeri is warm enough for bananas."),
                user("I'd love to live in Kerikeri.", false),
                user("We ate at a cafe in Kerikeri.", false),
                user("My brother moved to Kerikeri.", false),
                jandal("Many growers live in Kerikeri.", false),
                jandal("You might like Kerikeri in spring.", false),
            ),
        ),
        Case(
            "I take methotrexate for arthritis",
            listOf(
                user("My arthritis flares up in winter."),
                user("I took my methotrexate on Monday."),
                jandal("With your arthritis, a jar opener is worth buying."),
                jandal("You take methotrexate, so skip the wine."),
                user("Does ginger help arthritis?", false),
                user("My aunty has arthritis.", false),
                jandal("Methotrexate is taken once a week.", false),
                jandal("Arthritis is common in older dogs.", false),
            ),
        ),
        Case(
            "I'm allergic to shellfish",
            listOf(
                user("I can't have prawns because of my shellfish allergy."),
                user("I'm really allergic to shellfish."),
                jandal("Given your shellfish allergy, I chose the lamb."),
                user("Is Priya allergic to shellfish?", false),
                user("I cooked shellfish for the guests.", false),
                jandal("Shellfish should smell of the sea.", false),
                jandal("Label the dish for guests with a shellfish allergy.", false),
            ),
        ),
        Case(
            "I play the oboe",
            listOf(
                user("My oboe reed broke."),
                user("I played the oboe in the school orchestra."),
                jandal("How's the oboe going?"),
                jandal("Your oboe practice is at four."),
                user("Which song has an oboe solo?", false),
                user("My niece plays the oboe.", false),
                jandal("The oboe gives the tuning note.", false),
                jandal("You could play it on an oboe or a flute.", false),
            ),
        ),
        Case(
            "my dog is called Pickle",
            listOf(
                user("Pickle ate a sock, so he's at the vet."),
                user("I walked Pickle before work."),
                jandal("Does Pickle like the beach?"),
                jandal("Pickle sounds like a handful!"),
                user("Can dogs eat a pickle?", false),
                user("Put a pickle in my burger.", false),
                jandal("A dill pickle has a lot of salt.", false),
                jandal("Pickle the onions overnight.", false),
            ),
        ),
        Case(
            "my wife Aroha is pregnant",
            listOf(
                user("Aroha's pregnancy is going well."),
                user("My wife is pregnant with twins."),
                jandal("Since Aroha is pregnant, pick a pasteurised cheese."),
                user("Aroha wants a new lamp.", false),
                user("My colleague Aroha is pregnant.", false),
                jandal("Pregnant women should avoid soft cheese.", false),
                jandal("Aroha means love.", false),
            ),
        ),
        Case(
            "I work for a roofing company",
            listOf(
                user("I've worked in roofing since I was twenty."),
                jandal("Your roofing job sounds cold in winter."),
                user("I need a quote for roofing.", false),
                jandal("Roofing iron comes in many colours.", false),
            ),
        ),
        Case(
            "I hate karaoke",
            listOf(
                user("I hated karaoke at the work do."),
                jandal("You hate karaoke, so how about bowling?"),
                user("Where can we do karaoke?", false),
                user("My mates love karaoke.", false),
                jandal("Karaoke started in Japan.", false),
            ),
        ),
    )

    private data class Result(val hits: Int, val wrong: List<String>, val missed: List<String>)

    private fun run(cases: List<Case>): Result {
        var hits = 0
        val wrong = mutableListOf<String>()
        val missed = mutableListOf<String>()
        for (case in cases) {
            val stored = case.rows.mapIndexed { i, r -> ForgetMessageSource("$i", "chat-$i", r.role, r.text) }
            // One word is too little to look through the chats, unless a saved memory goes with it (#2939).
            val core = listOfNotNull(case.memory).map { ForgetMemoryCandidate("m", it, isCore = true) }
            val plan = ForgetPlanner.plan(case.query, ForgetStore(core, emptyList(), stored, ForgetUserName(case.userName)))
            val got = plan.deletion(null).messages.map { it.id }.toSet()
            case.rows.forEachIndexed { i, r ->
                when {
                    "$i" in got && r.states -> hits++
                    "$i" in got -> wrong += "${r.role}: ${r.text}"
                    r.states -> missed += "${r.role}: ${r.text}"
                }
            }
        }
        return Result(hits, wrong, missed)
    }

    @Test
    fun theKnownPhrases() {
        val r = run(known)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(emptyList<String>(), r.missed, "missed")
    }

    @Test
    fun theFreshPhrases() {
        val r = run(fresh)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(
            listOf(
                "assistant: After a long shift as a nurse at Wairau Hospital, you deserve a quiet night in with takeaways and a film.",
            ),
            r.missed,
        )
    }

    /** Written after the matcher was finished, and not used to change it. */
    @Test
    fun theHoldOut() {
        val r = run(holdOut)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(24, r.hits)
        assertEquals(
            listOf(
                "user: Juniper threw a shoe, so no ride today.",
                "user: It's Rowan here.",
                "assistant: Sweet, Rowan it is. I'll use that name.",
            ),
            r.missed,
        )
    }

    @Test
    fun thePlainStatements() {
        val r = run(plain)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(emptyList<String>(), r.missed, "missed")
    }

    /** Missed while Pepper is also a woman in another message: the name alone then says too little. */
    @Test
    fun theSecondHoldOut() {
        val r = run(secondHoldOut)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(
            listOf(
                "user: Pepper scratched the couch, and I told her off.",
                "user: Can you remind me to feed Pepper?",
                "assistant: I hope Pepper likes the new bed.",
                "assistant: No olives, since you hate them.",
            ),
            r.missed,
        )
    }

    @Test
    fun theThirdHoldOut() {
        val r = run(thirdHoldOut)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(
            listOf(
                "user: Lactose makes me ill, so no milk.",
                "assistant: Since rhubarb is a favourite of yours, try it with ginger.",
            ),
            r.missed,
        )
    }

    @Test
    fun theLookAlikes() {
        val r = run(lookAlikes)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(
            listOf(
                "user: Matiu is on call, he's a firefighter.",
            ),
            r.missed,
        )
    }

    @Test
    fun theLastHoldOut() {
        val r = run(lastHoldOut)
        assertEquals(emptyList<String>(), r.wrong, "taken by mistake")
        assertEquals(
            listOf(
                "assistant: Living in Kerikeri, you'll have plenty of citrus.",
                "user: I walked Pickle before work.",
                "assistant: Does Pickle like the beach?",
                "assistant: Pickle sounds like a handful!",
            ),
            r.missed,
        )
    }

    private fun ask(query: String, vararg rows: Pair<String, String>, memories: List<String> = emptyList()): ForgetAsk {
        val stored = rows.mapIndexed { i, (role, text) -> ForgetMessageSource("$i", "chat-$i", role, text) }
        val core = memories.mapIndexed { i, text -> ForgetMemoryCandidate("m$i", text, isCore = true) }
        return ForgetAsk(ForgetPlanner.plan(query, ForgetStore(core, emptyList(), stored)))
    }

    @Test
    fun theQuestionCountsTheReplyAndQuotesTheClauseWithTheFact() {
        val ask = ask(
            "Hemi's party is at the zoo",
            "user" to "Remember that Hemi's party is at the zoo.",
            "assistant" to "You could make animal-shaped sandwiches and a cake with blue jelly, since Hemi's party is at the zoo.",
        )
        val question = ForgetMemoryReplies.question(ask)
        assertTrue("2 chat messages mention it" in question, question)
        assertTrue("Hemi's party is at the zoo\"" in question.substringAfter("…"), question)
        val reply = ForgetMemoryReplies.forgotten(emptyList(), ask.deletion.messages.size)
        assertEquals("Okay, I stopped using the 2 chat messages I found that mention it; they stay visible in the chat.", reply)
    }

    @Test
    fun aNameThatTwoThingsShareIsNotEnoughOnItsOwn() {
        val greeting = "assistant" to "Kia ora! How's Kiwi today?"
        val cat = "user" to "My cat is called Kiwi."
        val bird = "user" to "My bird is called Kiwi."
        assertEquals(setOf("0", "1"), ask("my cat is called Kiwi", cat, greeting).deletion.messages.map { it.id }.toSet())
        assertEquals(setOf("0"), ask("my cat is called Kiwi", cat, greeting, bird).deletion.messages.map { it.id }.toSet())
    }

    @Test
    fun aSavedMemoryAboutTheUserIsMatchedAsStrictlyAsTheRequest() {
        val got = ask(
            "I'm allergic to peanuts",
            "assistant" to "This slice is suitable for people allergic to peanuts.",
            "assistant" to "Allergic to peanuts? Swap them for seeds.",
            "assistant" to "Peanut allergy noted.",
            memories = listOf("User is allergic to peanuts"),
        ).deletion.messages.map { it.id }
        assertEquals(listOf("2"), got)
    }

    @Test
    fun aReplyBelongsToTheMemoryItStates() {
        val ask = ask(
            "my dog's name",
            "assistant" to "For Biscuit, keep the food varied.",
            "assistant" to "Kia ora! How's Pickle today?",
            memories = listOf("User's dog's name is Biscuit", "User's other dog's name is Pickle"),
        )
        assertEquals(listOf("0"), ask.plan.deletion(setOf("m0")).messages.map { it.id })
        assertEquals(listOf("1"), ask.plan.deletion(setOf("m1")).messages.map { it.id })
    }

    @Test
    fun aRequestInTheNewWordFormsIsAboutTheUsersName() {
        listOf("I'm named Wren", "I am now called Wren", "everyone calls me Wren", "Wren is my name", "call me Wren").forEach { request ->
            val got = ask(request, "user" to "My name is Wren.", "user" to "Thanks, Wren!", "assistant" to "You're Wren.").deletion.messages.map { it.id }
            assertEquals(listOf("0", "2"), got, request)
        }
    }

    private fun marked(query: String, vararg texts: String) =
        ask(query, *texts.map { (if (it.startsWith("J: ")) "assistant" else "user") to it.removePrefix("J: ") }.toTypedArray()).deletion.messages.map { it.text }

    @Test
    fun anEverydayWordNeedsMoreThanAPossessive() {
        assertEquals(
            listOf("My diet is going well.", "I'm on a diet, so no cake."),
            marked("I'm on a diet", "My diet coke went flat.", "My diet is going well.", "I'm on a diet, so no cake.", "J: Your diet plan app has an update."),
        )
        assertEquals(
            listOf("I'm a twin.", "My twin is taller than me.", "You're a twin, so two cakes."),
            marked("I'm a twin", "I'm a twin.", "My twin is taller than me.", "J: You're a twin, so two cakes.", "J: Your twin beds need sheets."),
        )
        assertEquals(
            listOf("I'm still saving for a fridge."),
            marked("I'm saving for a fridge", "My fridge is making a noise.", "I'm still saving for a fridge.", "J: Your fridge should be at four degrees."),
        )
        assertEquals(
            listOf("I keep to a tight budget."),
            marked("I'm on a tight budget", "J: Your budget is a good place to start.", "I keep to a tight budget.", "My jeans are too tight."),
        )
        assertEquals(
            listOf("My diet for my cholesterol is boring."),
            marked("I'm on a diet for my cholesterol", "My diet coke went flat.", "My diet for my cholesterol is boring."),
        )
    }

    @Test
    fun wordsThatOnlyLookLikeFormsAreNotTheSame() {
        listOf("brother" to "broth", "mother" to "moth", "number" to "numb", "corner" to "corn", "weather" to "wheat").forEach { (a, b) ->
            assertEquals(false, ForgetText.sameWord(a, b), "$a, $b")
        }
        listOf("live" to "lived", "take" to "took", "teach" to "teacher", "diabetic" to "diabete", "run" to "running").forEach { (a, b) ->
            assertTrue(ForgetText.sameWord(a, b), "$a, $b")
        }
        assertEquals(emptyList<String>(), marked("I hate broth", "I hate my brother's music.", "My brother hates waiting."))
    }

    @Test
    fun tenThousandLongRepliesAreReadInTime() {
        val reply = (1..12).joinToString(" ") { "Step $it: since you asked about kites, glue the frame and let it dry for a day before you fly it." }
        val stored = (1..10_000).map { ForgetMessageSource("$it", "c${it % 200}", if (it % 2 == 0) "assistant" else "user", if (it % 2 == 0) reply else "How do I fix kite $it?") }
        val started = System.nanoTime()
        ForgetPlanner.plan("my neighbour Bram carves wooden kites", ForgetStore(emptyList(), emptyList(), stored))
        val ms = (System.nanoTime() - started) / 1_000_000
        println("10,000 messages: $ms ms")
        assertTrue(ms < 10_000, "took $ms ms")
    }

    @Test
    fun thereAreAtLeastSixtyRows() = assertTrue((known + fresh + holdOut).sumOf { it.rows.size } >= 60)
}
