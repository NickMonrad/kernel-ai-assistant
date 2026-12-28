package com.kernel.ai.memoryeval

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The evaluation app is its own package with its own data, no network and nothing that starts by itself. Needs no models. */
@RunWith(AndroidJUnit4::class)
class MemoryEvalIsolationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    @Test
    fun ownPackageAndOwnData() {
        assertEquals("ai.jandal.assistant.debug.memoryeval", context.packageName)
        assertTrue(context.getDatabasePath("kernel_db").path.contains("/ai.jandal.assistant.debug.memoryeval/"))
        assertTrue(checkNotNull(context.getExternalFilesDir("models")).path.contains("/ai.jandal.assistant.debug.memoryeval/"))
    }

    @Test
    fun onlyForegroundServicePermissions() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS or PackageManager.GET_RECEIVERS,
        )
        val android = info.requestedPermissions.orEmpty().filter { it.startsWith("android.permission.") }.toSet()
        assertEquals(
            setOf("android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_SPECIAL_USE"),
            android,
        )
        assertTrue(info.providers.isNullOrEmpty())
        assertTrue(info.receivers.isNullOrEmpty())
    }
}
