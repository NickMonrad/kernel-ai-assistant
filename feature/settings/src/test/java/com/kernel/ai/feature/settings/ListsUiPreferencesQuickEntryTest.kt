package com.kernel.ai.feature.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val QE_START_MS = 1_700_000_000_000L
private const val QE_DAY_MS = 24L * 60 * 60 * 1000

/** Persisted quick-entry hint state: the dismissal and the idle clock it shares with the occasion count. */
@OptIn(ExperimentalCoroutinesApi::class)
class ListsUiPreferencesQuickEntryTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val store = FakePreferencesDataStore()
    private var now = QE_START_MS
    private val preferences = testListsUiPreferences(dispatcher, store).apply { clock = { now } }

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun hintRetired(): Boolean = runBlocking { preferences.observeQuickEntryHintRetired().first() }

    @Test
    fun dismissedHintComesBackAfterThirtyOneIdleDays() {
        runBlocking { preferences.dismissQuickEntryHint() }

        now += 29 * QE_DAY_MS
        assertTrue(hintRetired())

        now += 2 * QE_DAY_MS
        assertFalse(hintRetired())
    }

    @Test
    fun dismissalLongAfterTheLastAddStillHidesTheHint() {
        runBlocking { preferences.recordQuickEntryAdd(countsAsOccasion = true) }
        now += 40 * QE_DAY_MS

        runBlocking { preferences.dismissQuickEntryHint() }

        assertTrue(hintRetired())
    }

    @Test
    fun anAddAfterTheIdleResetClearsTheOldDismissal() {
        runBlocking { preferences.dismissQuickEntryHint() }
        now += 31 * QE_DAY_MS

        runBlocking { preferences.recordQuickEntryAdd(countsAsOccasion = false) }
        now += 1

        assertFalse(hintRetired())
    }
}
