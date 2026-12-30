package com.kernel.ai.core.skills.js

import android.content.Context
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class JsSkillRunnerRefusalTest {

    private val runner = JsSkillRunner(mockk<Context>(relaxed = true))

    @Test
    fun `execute refuses names outside the bundled list before any WebView is made`() = runTest {
        // Off the main thread and with no WebView: the require fails first, so these run on the JVM.
        for (name in listOf("", "../x", "..", "/", "query-wikipedia/", "unknown-skill")) {
            val error = runCatching { runner.execute(name, emptyMap()) }.exceptionOrNull()
            assertInstanceOf(IllegalArgumentException::class.java, error, name)
        }
    }
}
