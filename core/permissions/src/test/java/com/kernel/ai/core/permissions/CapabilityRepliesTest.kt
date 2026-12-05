package com.kernel.ai.core.permissions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CapabilityRepliesTest {

    @Test
    fun everyCapabilityHasSpeakableReplyEndingInFullStop() {
        CapabilityKey.entries.forEach { key ->
            val reply = key.requiredReply()
            assertTrue(reply.endsWith("."), "$key reply must end with a full stop: $reply")
            assertFalse(reply.contains("_"), "$key reply must not contain an id: $reply")
            assertFalse(reply.contains("Open Settings"), "$key reply must name the screen: $reply")
        }
    }

    @Test
    fun replyPointsAtAppPermissionsOnlyWhenRepairIsARowThere() {
        CapabilityKey.entries.forEach { key ->
            assertEquals(
                key.repairsInAppPermissions,
                key.requiredReply().contains("under App Permissions."),
                "$key: reply and repair location disagree",
            )
        }
    }

    @Test
    fun dndReplyNamesDoNotDisturbAndTheScreen() {
        assertEquals(
            "I need Do Not Disturb access to do that. Turn it on in Jandal Settings, under App Permissions.",
            CapabilityKey.DoNotDisturbControl.requiredReply(),
        )
    }
}
