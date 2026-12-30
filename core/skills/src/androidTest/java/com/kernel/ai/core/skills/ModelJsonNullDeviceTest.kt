package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.mealplan.MealPlanJsonParser
import com.kernel.ai.core.skills.mealplan.MealPlanValidationException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Android's `org.json` gives the text "null" for a JSON null, the one in JVM tests does not (#3159). */
@RunWith(AndroidJUnit4::class)
class ModelJsonNullDeviceTest {

    @Test
    fun nullArgumentIsLeftOut() {
        assertEquals(mapOf("title" to "Dentist", "hour" to "7"), JSONObject("""{"title":"Dentist","location":null,"hour":7}""").toolArguments())
    }

    @Test
    fun nullRecipeTitleIsNoTitle() {
        assertThrows(MealPlanValidationException::class.java) {
            MealPlanJsonParser().parseRecipeDraft("""{"title":null,"servings":2,"ingredients":["1 onion"],"method_steps":["Chop","Fry"]}""", 2)
        }
    }
}
