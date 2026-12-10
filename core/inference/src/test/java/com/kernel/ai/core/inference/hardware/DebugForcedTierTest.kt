package com.kernel.ai.core.inference.hardware

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Debug-only tier override (#2426). Release builds are not debuggable, so the file is ignored there. */
class DebugForcedTierTest {

    @TempDir
    lateinit var dir: File

    private fun write(text: String): File = File(dir, DEBUG_FORCE_TIER_FILE).also { it.writeText(text) }

    @Test
    fun `debuggable build honours the named tier`() {
        assertEquals(HardwareTier.LOW_POWER, debugForcedTier(true, write("LOW_POWER\n")))
        assertEquals(HardwareTier.MID_RANGE, debugForcedTier(true, write("  MID_RANGE ")))
    }

    @Test
    fun `release build ignores the file`() {
        assertNull(debugForcedTier(false, write("LOW_POWER")))
    }

    @Test
    fun `missing, blank or unknown names return null`() {
        assertNull(debugForcedTier(true, File(dir, "absent")))
        assertNull(debugForcedTier(true, write("")))
        assertNull(debugForcedTier(true, write("low_power")))
        assertNull(debugForcedTier(true, write("TINY")))
    }
}
