package com.kernel.ai.core.skills.natives

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.SkillResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3031 device check with Android's own Intent and Uri. The Context only records what would be started and passes nothing on, so
 * no dialler opens and nothing is called.
 *
 * Run with am instrument, never a Gradle connected task (see .docs/agents/validation.md).
 */
@RunWith(AndroidJUnit4::class)
class EmergencyDiallerDeviceTest {

    private class RecordingContext(base: Context, private val error: RuntimeException? = null) : ContextWrapper(base) {
        val started = mutableListOf<Intent>()

        override fun startActivity(intent: Intent) {
            error?.let { throw it }
            started += intent
        }

        override fun startActivity(intent: Intent, options: Bundle?) = startActivity(intent)
    }

    private val app: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun theDiallerGetsTheNumberAndNothingIsCalled() {
        val context = RecordingContext(app)
        val result = EmergencyDialler(context).open("111")
        val intent = context.started.single()
        assertEquals(Intent.ACTION_DIAL, intent.action)
        assertEquals("tel:111", intent.dataString)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(result is SkillResult.DirectReply)
    }

    @Test
    fun noDiallerGivesTheNumber() {
        val context = RecordingContext(app, ActivityNotFoundException())
        val result = EmergencyDialler(context).open("111")
        assertEquals("I couldn't open the phone app. Ring 111 yourself.", (result as SkillResult.Failure).error)
        assertTrue(context.started.isEmpty())
    }

    /** #3064: the country names that the time zone fallback relies on. Reads a table, opens nothing. */
    @Test
    fun timeZonesNameTheirCountry() {
        val regions = mapOf("Pacific/Auckland" to "NZ", "Australia/Sydney" to "AU", "America/New_York" to "US", "UTC" to "001")
        for ((zone, region) in regions) assertEquals(zone, region, android.icu.util.TimeZone.getRegion(zone))
    }
}
