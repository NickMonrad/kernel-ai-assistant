package com.kernel.ai.core.memory.vector

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.repository.MemoryRepositoryImpl
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #1827: deleting a core memory must remove its vector from core_memories_vec, so a kNN
 * search no longer returns its rowId. Uses an in-memory Room database and a real
 * [SqliteVecStore]; no embedding model is loaded.
 */
@RunWith(AndroidJUnit4::class)
class CoreMemoryVectorDeleteAndroidTest {

    private lateinit var database: KernelDatabase
    private lateinit var store: SqliteVecStore
    private lateinit var repository: MemoryRepositoryImpl

    private val table = "core_memories_vec"

    @Before
    fun setUp(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = SqliteVecStore(context)
        store.dropTable(table)

        // The index identity is already current and no row is unvectorized, so
        // ensureCurrent() returns true without probing the embedding engine.
        val prefs = ModelPreferences(context)
        prefs.setEmbeddingIndexIdentity(EmbeddingIndexMigration.INDEX_IDENTITY)
        val migration = EmbeddingIndexMigration(
            embeddingEngine = unusedEmbeddingEngine,
            vectorStore = store,
            messageDao = database.messageDao(),
            messageEmbeddingDao = database.messageEmbeddingDao(),
            coreMemoryDao = database.coreMemoryDao(),
            episodicMemoryDao = database.episodicMemoryDao(),
            kiwiMemoryDao = database.kiwiMemoryDao(),
            chatSummaryDao = database.chatSummaryDao(),
            modelPreferences = prefs,
            context = context,
        )
        repository = MemoryRepositoryImpl(
            database.episodicMemoryDao(),
            database.coreMemoryDao(),
            database.kiwiMemoryDao(),
            migration,
            store,
            database,
            database.messageDao(),
            database.messageEmbeddingDao(),
        )
    }

    @After
    fun tearDown() {
        store.dropTable(table)
        database.close()
    }

    @Test
    fun forgettingACoreMemory_removesVectorFromKnnSearch() = runBlocking {
        val vector = unitVector(0)
        val id = repository.addCoreMemory(content = "likes green tea", embeddingVector = vector)
        val rowId = database.coreMemoryDao().getRowIdById(id)!!
        assertTrue(store.search(table, vector, k = 5).any { it.rowId == rowId })

        repository.forgetMemoriesAndMessages(listOf(id), emptyList(), emptyList())

        assertFalse(store.search(table, vector, k = 5).any { it.rowId == rowId })
    }

    @Test
    fun deleteAllCoreMemoriesBySource_removesVectorsOfDeletedRowsOnly() = runBlocking {
        val persona = unitVector(1)
        val user = unitVector(2)
        val personaId = repository.addCoreMemory(
            content = "persona line one", source = "jandal_persona", embeddingVector = persona,
        )
        val personaId2 = repository.addCoreMemory(
            content = "persona line two", source = "jandal_persona", embeddingVector = persona,
        )
        val userId = repository.addCoreMemory(content = "user fact", source = "user", embeddingVector = user)
        val personaRowIds = listOf(personaId, personaId2).map { database.coreMemoryDao().getRowIdById(it)!! }
        val userRowId = database.coreMemoryDao().getRowIdById(userId)!!

        repository.deleteAllCoreMemoriesBySource("jandal_persona")

        val remaining = store.search(table, persona, k = 10).map { it.rowId }
        personaRowIds.forEach { assertFalse(remaining.contains(it)) }
        assertTrue(store.search(table, user, k = 5).any { it.rowId == userRowId })
    }

    /** A 768-dim vector with a single non-zero component, so each call gives a distinct direction. */
    private fun unitVector(index: Int): FloatArray =
        FloatArray(EmbeddingIndexMigration.DIMENSIONS).also { it[index] = 1f }

    private val unusedEmbeddingEngine = object : EmbeddingEngine {
        override val dimensions: Int = EmbeddingIndexMigration.DIMENSIONS
        override suspend fun embedQuery(text: String): FloatArray = error("not used in this test")
        override suspend fun embedDocument(text: String): FloatArray = error("not used in this test")
        override fun close() = Unit
    }
}
