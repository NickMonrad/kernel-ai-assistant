package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.natives.ForgetDateRequest.Reading
import com.kernel.ai.core.skills.natives.ForgetDateRequest.Voice
import com.kernel.ai.core.skills.natives.ForgetDateRequest.Voice.JANDAL
import com.kernel.ai.core.skills.natives.ForgetDateRequest.Voice.MEMORY
import com.kernel.ai.core.skills.natives.ForgetDateRequest.Voice.USER
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/** #2958: whose birthday a request and a text name. The user is called Nick. */
internal class ForgetDateRequestTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `a text is found only for the person it is about`(case: Case) {
        val asked = assertInstanceOf(Reading.Asked::class.java, ForgetDateRequest.read(case.query, setOf("nick")))
        assertEquals(case.isFound, asked.request.mentionsIn(case.text, case.voice, setOf("nick")).isNotEmpty())
    }

    @ParameterizedTest
    @ValueSource(strings = ["her birthday", "his birthday is 5 May", "birthdays", "the anniversary", "someone's birthday", "all birthdays", "her mum's birthday"])
    fun `a request that does not say whose is unclear`(query: String) {
        assertEquals(Reading.Unclear(ForgetMemoryReplies.WHOSE_DAY), ForgetDateRequest.read(query))
    }

    @ParameterizedTest
    @ValueSource(strings = ["Bubbles", "Kiri's birthday party", "my old job"])
    fun `anything else is not about a day`(query: String) = assertEquals(Reading.Other, ForgetDateRequest.read(query))

    data class Case(val query: String, val voice: Voice, val text: String, val isFound: Boolean) {
        override fun toString() = "$query: $text"
    }

    companion object {
        @JvmStatic
        fun cases() = listOf(
            Case("mum's birthday", USER, "it's mum's birthday on 3 June", true),
            Case("mum's birthday", USER, "remember mums birthday is 3 june", true),
            Case("mum's birthday", JANDAL, "Got it! Your mum's birthday is on June 3.", true),
            Case("mum's birthday", JANDAL, "I'll remember Nick's mum's birthday is 3 June.", true),
            Case("mum's birthday", MEMORY, "Nick's mum was born on 3 June 1960", true),
            Case("mum's birthday", MEMORY, "The user's mother's birthday is 3 June.", true),
            Case("mum's birthday", USER, "Sam's mum's birthday is 4 June", false),
            Case("mum's birthday", USER, "My stepmum's birthday is 4 June", false),
            Case("mum's birthday", USER, "My mum Sue's birthday is 3 June", true),
            Case("mum's birthday", USER, "My mum and dad's birthday is 3 June", false),
            Case("mum's birthday", USER, "Dave's mum was born on 4 June", false),
            Case("mum's birthday", USER, "My mum’s birthday is June 3rd and my dad’s birthday is 9 August", true),
            Case("Dave Smith's birthday", USER, "Remember Dave Smith's birthday is 3 June", true),
            Case("Dave Smith's birthday", USER, "remember dave smith's birthday is 3 june", true),
            Case("Dave Smith's birthday", USER, "remember sarah smith's birthday is 3 june", false),
            Case("Dave Smith's birthday", USER, "My mate Dave Smith's birthday is 3 June", true),
            Case("Dave Smith's birthday", USER, "Dave's birthday is 3 June", false),
            Case("Dave Smith's birthday", USER, "Dave Smith was born on 3 June", true),
            Case("Dave Smith's birthday", USER, "Sarah Smith was born on 3 June", false),
            Case("Dave Smith's birthday", USER, "Smith's birthday is 3 June", false),
            Case("Dave Smith's birthday", USER, "Sarah and Dave Smith's birthday is 3 June", false),
            Case("Dave's birthday", USER, "Celebrating Dave's birthday on 3 June", true),
            Case("Dave's birthday", USER, "I love Dave's birthday, 3 June", true),
            Case("Dave's birthday", USER, "Dave Smith's birthday is 3 June", true),
            Case("Dave's birthday", USER, "Uncle Dave's birthday is 3 June", true),
            Case("Dave's birthday", USER, "Dave's son's birthday is 3 June", false),
            Case("Dave's birthday", USER, "Dave's birthday party is 3 June", false),
            Case("Dave's birthday", USER, "My son Dave's 30th birthday is 3 June", true),
            Case("Dave's birthday", USER, "My friend Dave's birthday is the 3rd of June", true),
            Case("my birthday", USER, "my birthday is 5 May", true),
            Case("my birthday", USER, "My wife's birthday is 5 May", false),
            Case("my birthday", USER, "I was born on 5 May 1990", true),
            Case("my birthday", JANDAL, "Your birthday is 5 May", true),
            Case("my birthday", JANDAL, "My birthday is 5 May", false),
            Case("my birthday", MEMORY, "Nick Smith's birthday is 5 May", false),
            Case("my birthday", MEMORY, "Nick celebrates their birthday on 5 May", true),
            Case("my birthday", MEMORY, "Nick's birthday is in May", true),
            Case("my birthday", MEMORY, "Birthday: 5 May", true),
            Case("my birthday", MEMORY, "The user's wife was born on 5 May", false),
            Case("my birthday", USER, "Nick's birthday is 5 May", true),
            Case("my birthday", USER, "Your birthday is 5 May", false),
            Case("my wife's birthday", MEMORY, "Nick's wife Jo's birthday is 5 May", true),
            Case("my wife's birthday", MEMORY, "Nick's ex-wife's birthday is 5 May", false),
            Case("my wife's birthday", MEMORY, "Nick's ex wife's birthday is 5 May", false),
            Case("my wife's birthday", MEMORY, "Jo's birthday is 5 May", false),
            Case("our anniversary", USER, "Our wedding anniversary is 1 March", true),
            Case("our anniversary", MEMORY, "Nick and Jo's anniversary is 1 March", true),
            Case("my mother in law's birthday", USER, "my mother in law's birthday is 5 may", true),
            Case("my mother in law's birthday", USER, "my mother-in-law was born on 5 May", true),
            Case("my mother in law's birthday", USER, "my father in law's birthday is 5 may", false),
            Case("my mother in law's birthday", USER, "my mother's birthday is 5 may", false),
            Case("our birthdays", USER, "my birthday is 5 May", true),
            Case("my kids' birthdays", USER, "My kid's birthday is 5 May", true),
            Case("Kate and Sam's birthdays", USER, "Kate's birthday is 5 May", true),
            Case("wiremu's birthday is on the 5th of may", USER, "Wiremu's birthday is 5 May", true),
            Case("wiremu's birthday is on the 5th of may", USER, "Wiremu's birthday is 6 May", true),
            Case("the birthday of my mum", USER, "My mum's birthday is 5 May", true),
            Case("my birthday, it's wrong", USER, "my birthday is 5 May", true),
        )
    }
}
