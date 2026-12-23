package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** #3031: which "call …" targets are an emergency number or service, with wordings that the issue does not list. */
class EmergencyCallTest {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "111|111", "111!|111", "111?|111", "one one one|111", "One, one, one.|111", "1 11|111", "triple one, now|111", "double one one|111",
            "oh oh oh|000", "nine nine nine there's smoke|999", "111 111|111", "111 2 people are hurt|111", "111. 5 Main Street, quick|111",
            "111 - it's my dad|111", "111 and tell them we're at the beach|111", "the emergency number 111|111", "the ambulance on 111|111",
            "111 kia tere|111", "111 don't wait|111",
            // As the voice normaliser writes them.
            "triple 1|111", "triple 1 now|111", "triple 0|000", "1 double 1|111", "double 1 1|111", "1:11|111", "1:11 he's choking|111", "9:11|911",
            "one eleven|111", "double 1:01|111", "nine eleven|911", "bloody 111|111", "+64 111|111", "+64 1 1 1|111", "+64111|111", "0064 111|111", "00 64 111 now|111",
            "+61 000|000", "+1 911|911", "plus 64 111|111",
        ],
    )
    fun `an emergency number is found with words around it`(contact: String, number: String) = assertEquals(number, EmergencyCall.target(contact))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "", "Mum", "111 2345", "111-2345 please", "111 22 33 44", "09 111 2222", "0111", "1111", "1112", "11", "+111", "021 911 000 now",
            "0800 111 222", "105", "one", "One NZ", "O'Brien", "two one one one", "Aroha 111", "Mum on 111 2222", "flat 111",
            "Police Station", "the police station", "the police on 105", "the police college", "Ambulance Bay Cafe", "Fire Brigade Museum",
            "triple 11", "+64 9 111 2222", "+64 111 2345", "+6421111222", "0064 21 111 222", "+64 9 111", "eleven", "hundred and eleven eggs",
            "fire engine museum", "the paramedic course", "emergency plumbers", "the emergency number for the vet", "the police or the council", "Bloody Mary",
            "Emergency Vet", "the emergency vet", "police sergeant Hemi", "voicemail", "Polly", "ambulances",
            // #3126: a person or another thing named after a service.
            "Ambo Dave", "ambo dave please", "ambo dave's mobile", "Paramedic Pete", "Firefighter Jo", "Copper Mike", "the ambulance service desk", "the police vetting service",
            "ambulance membership", "St John shop", "the police if he comes back", "the police back", "the police on 105 please",
        ],
    )
    fun `another number or name is not an emergency`(contact: String) = assertNull(EmergencyCall.target(contact))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "an ambulance|an ambulance", "ambulance|ambulance", "the ambulance service|the ambulance service", "for an ambulance|an ambulance",
            "the police right now|the police", "police, he has a knife|police", "the cops|the cops", "the fire department because it's burning|the fire department",
            "the fire  brigade!|the fire  brigade", "emergency services|emergency services", "an ambulance for my nana|an ambulance",
            "Fire and Emergency|Fire and Emergency", "Fire and Emergency New Zealand|Fire and Emergency New Zealand", "the fire engine|the fire engine",
            "a fire truck now|a fire truck", "the firefighters|the firefighters", "the fire fighters!|the fire fighters", "the firemen|the firemen",
            "paramedics|paramedics", "the police or an ambulance|the police", "an ambulance and the police|an ambulance", "emergency|emergency",
            "NZ emergency|NZ emergency", "the bloody police|the police",
            // #3126: only the service is kept, whatever follows it.
            "an ambulance dad's collapsed|an ambulance", "the ambos he fell|the ambos", "the firies|the firies", "ambulence at 5 Main Street|ambulence",
            "the police station is on fire|the police", "ambo dave's collapsed|ambo", "an ambo dave|an ambo", "the police if you can|the police",
        ],
    )
    fun `a service is kept as it was said`(contact: String, service: String) = assertEquals(service, EmergencyCall.target(contact))

    @Test
    fun `a slot answer with an emergency number is accepted however long it is`() {
        val registry = SlotValidationRegistry()
        assertTrue(registry.validate("make_call", "contact", "111 he's choking on a piece of steak and going blue").isValid)
        assertTrue(!registry.validate("make_call", "contact", "well I was thinking about whether to ask him").isValid)
    }
}
