package com.kernel.ai.core.memory

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.mockk.every
import io.mockk.mockk
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * #2881: the update to Room 67, on real SQLite, from the exported schemas. 62 is the version of 0.1.29, the build on Google
 * Play. KernelDatabaseMigration66To67Test does the same on a phone, and opens the result with Room. Made-up data only.
 */
class ChatSummaryMigrationTest {

    @Test
    fun `66 to 67 only adds the empty summary table and touches no row`() {
        BundledSQLiteDriver().open(":memory:").let { db ->
            db.create(66)
            db.seed()
            val before = db.tables()

            db.migrate(66, 67)

            assertEquals(before + ("chat_summaries" to emptyList()), db.tables())
            assertEquals(schemaOf(67), db.schema())
            db.close()
        }
    }

    @Test
    fun `from the live build's 62 every row survives with its values`() {
        BundledSQLiteDriver().open(":memory:").let { db ->
            db.create(62)
            db.seed()
            val before = db.tables()

            db.migrate(62, 67)

            val after = db.tables()
            for ((table, rows) in before) {
                assertEquals(rows, after.getValue(table).mapIndexed { i, row -> row.filterKeys { it in rows[i] } }, table)
            }
            assertEquals(setOf("chat_summaries", "memory_sources"), after.keys - before.keys)
            assertTrue((after.keys - before.keys).all { after.getValue(it).isEmpty() })
            assertEquals(schemaOf(67), db.schema())
            db.close()
        }
    }

    @Test
    fun `after the update a summary goes with its chat, and its row id is not used again`() {
        BundledSQLiteDriver().open(":memory:").let { db ->
            db.create(62)
            db.seed()
            db.migrate(62, 67)
            db.execSQL("PRAGMA foreign_keys = ON")
            val insert = "INSERT INTO chat_summaries (conversation_id, first_message_id, last_message_id, generation, schema_version, " +
                "text, created_at, vectorized) VALUES ('id1', 'id1', 'id1', 1, 1, 'text', 1, 0)"
            db.execSQL(insert)
            db.execSQL("DELETE FROM conversations WHERE id = 'id1'")
            assertEquals(emptyList<Any>(), db.tables().getValue("chat_summaries"))

            db.execSQL("INSERT INTO conversations (id, createdAt, updatedAt, pinned, sort_order) VALUES ('id1', 1, 1, 0, 0)")
            db.execSQL(insert)
            assertEquals(listOf("2"), db.tables().getValue("chat_summaries").map { it["row_id"] })
            db.close()
        }
    }

    private fun entities(version: Int): List<JSONObject> {
        val file = File("schemas/com.kernel.ai.core.memory.KernelDatabase/$version.json")
        return JSONObject(file.readText()).getJSONObject("database").getJSONArray("entities").let { list -> List(list.length(), list::getJSONObject) }
    }

    private fun SQLiteConnection.create(version: Int) = entities(version).forEach { entity ->
        val name = entity.getString("tableName")
        execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", name))
        entity.optJSONArray("indices")?.let { list -> List(list.length(), list::getJSONObject) }.orEmpty()
            .forEach { execSQL(it.getString("createSql").replace("\${TABLE_NAME}", name)) }
    }

    /** The app's own list of migrations, as Room would run them. */
    private fun SQLiteConnection.migrate(from: Int, to: Int) {
        val support = mockk<SupportSQLiteDatabase> { every { execSQL(any<String>()) } answers { this@migrate.execSQL(firstArg()) } }
        val steps = KernelDatabase.ALL_MIGRATIONS.filter { it.startVersion >= from && it.endVersion <= to }.sortedBy { it.startVersion }
        assertEquals((from until to).toList(), steps.map { it.startVersion })
        steps.forEach { it.migrate(support) }
    }

    /** Two rows in every table, with a value in every column. A text column holds "id1", so the links between tables hold too. */
    private fun SQLiteConnection.seed() {
        execSQL("PRAGMA foreign_keys = OFF")
        for (table in tableNames()) {
            val columns = query("PRAGMA table_info(`$table`)").map { it.getValue("name")!! to it.getValue("type")!! }
            for (n in 1..2) {
                val values = columns.joinToString { (_, type) -> if (type == "TEXT") "'id$n'" else "$n" }
                execSQL("INSERT INTO `$table` (${columns.joinToString { "`${it.first}`" }}) VALUES ($values)")
            }
        }
    }

    private fun SQLiteConnection.tableNames(): List<String> =
        query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").map { it.getValue("name")!! }

    private fun SQLiteConnection.tables() = tableNames().associateWith { query("SELECT * FROM `$it` ORDER BY rowid") }

    /** What Room checks after a migration: columns, foreign keys and indices. Defaults are left out, as Room allows them. */
    private fun SQLiteConnection.schema(): Map<String, Any> = tableNames().associateWith { table ->
        listOf(
            query("PRAGMA table_info(`$table`)").map { it - "cid" - "dflt_value" }.toSet(),
            query("PRAGMA foreign_key_list(`$table`)").map { it - "id" }.toSet(),
            query("SELECT name, sql FROM sqlite_master WHERE type = 'index' AND tbl_name = '$table' AND sql IS NOT NULL")
                .map { it.getValue("name") to it.getValue("sql")!!.replace("IF NOT EXISTS ", "") }.toSet(),
        )
    }

    private fun schemaOf(version: Int): Map<String, Any> = BundledSQLiteDriver().open(":memory:").let { fresh ->
        fresh.create(version)
        fresh.schema().also { fresh.close() }
    }

    private fun SQLiteConnection.query(sql: String): List<Map<String, String?>> = prepare(sql).let { row ->
        buildList {
            while (row.step()) add((0 until row.getColumnCount()).associate { row.getColumnName(it) to if (row.isNull(it)) null else row.getText(it) })
        }.also { row.close() }
    }
}
