package com.kernel.ai.core.memory

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.kernel.ai.core.memory.dao.ContactAliasDao
import com.kernel.ai.core.memory.dao.ConversionHistoryDao
import com.kernel.ai.core.memory.dao.ChatSummaryDao
import com.kernel.ai.core.memory.dao.ConversationDao
import com.kernel.ai.core.memory.dao.CoreMemoryDao
import com.kernel.ai.core.memory.dao.CurrencyFavouriteDao
import com.kernel.ai.core.memory.dao.FavouriteShortcutDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.ImportantDateDao
import com.kernel.ai.core.memory.dao.KiwiMemoryDao
import com.kernel.ai.core.memory.dao.ListItemDao
import com.kernel.ai.core.memory.dao.NextcloudCollectionBindingDao
import com.kernel.ai.core.memory.dao.NextcloudItemBindingDao
import com.kernel.ai.core.memory.dao.RecentShortcutDao
import com.kernel.ai.core.memory.dao.ListNameDao
import com.kernel.ai.core.memory.dao.ListCheckpointDao
import com.kernel.ai.core.memory.dao.ListActorStateDao
import com.kernel.ai.core.memory.dao.ListAppliedChangeDao
import com.kernel.ai.core.memory.dao.ListChangeDao
import com.kernel.ai.core.memory.dao.ListSourceSequenceDao
import com.kernel.ai.core.memory.dao.NoteDao
import com.kernel.ai.core.memory.dao.MealPlanDayDao
import com.kernel.ai.core.memory.dao.MealPlanFavouriteRecipeDao
import com.kernel.ai.core.memory.dao.MealPlanGroceryItemDao
import com.kernel.ai.core.memory.dao.MealPlanProjectionWriteDao
import com.kernel.ai.core.memory.dao.MealPlanRecipeVersionDao
import com.kernel.ai.core.memory.dao.MealPlanSessionDao
import com.kernel.ai.core.memory.dao.MemorySourceDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.dao.ModelSettingsDao
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.dao.ScheduledAlarmDao
import com.kernel.ai.core.memory.dao.StopwatchDao
import com.kernel.ai.core.memory.dao.UserProfileDao
import com.kernel.ai.core.memory.dao.WorldClockDao
import com.kernel.ai.core.memory.entity.ContactAliasEntity
import com.kernel.ai.core.memory.entity.ChatSummaryEntity
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.ConversionHistoryEntity
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.CurrencyFavouriteEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.entity.ImportantDateEntity
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.entity.NextcloudCollectionBindingEntity
import com.kernel.ai.core.memory.entity.NextcloudItemBindingEntity
import com.kernel.ai.core.memory.entity.ListCheckpointEntity
import com.kernel.ai.core.memory.entity.FavouriteShortcutEntity
import com.kernel.ai.core.memory.entity.ListNameEntity
import com.kernel.ai.core.memory.entity.ListActorStateEntity
import com.kernel.ai.core.memory.entity.ListAppliedChangeEntity
import com.kernel.ai.core.memory.entity.ListChangeEntity
import com.kernel.ai.core.memory.entity.ListSourceSequenceEntity
import com.kernel.ai.core.memory.entity.NoteEntity
import com.kernel.ai.core.memory.entity.RecentShortcutEntity
import com.kernel.ai.core.memory.entity.MealPlanDayEntity
import com.kernel.ai.core.memory.entity.MealPlanFavouriteRecipeEntity
import com.kernel.ai.core.memory.entity.MealPlanGroceryItemEntity
import com.kernel.ai.core.memory.entity.MealPlanProjectionWriteEntity
import com.kernel.ai.core.memory.entity.MealPlanRecipeVersionEntity
import com.kernel.ai.core.memory.entity.MealPlanSessionEntity
import com.kernel.ai.core.memory.entity.MemorySourceEntity
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.memory.entity.ScheduledAlarmEntity
import com.kernel.ai.core.memory.entity.StopwatchLapEntity
import com.kernel.ai.core.memory.entity.StopwatchStateEntity
import com.kernel.ai.core.memory.entity.UserProfileEntity
import com.kernel.ai.core.memory.entity.WorldClockEntity
import java.time.ZoneId

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        MessageEmbeddingEntity::class,
        ChatSummaryEntity::class,
        UserProfileEntity::class,
        EpisodicMemoryEntity::class,
        CoreMemoryEntity::class,
        MemorySourceEntity::class,
        KiwiMemoryEntity::class,
        ModelSettingsEntity::class,
        QuickActionEntity::class,
        ScheduledAlarmEntity::class,
        WorldClockEntity::class,
        StopwatchStateEntity::class,
        StopwatchLapEntity::class,
        ContactAliasEntity::class,
        NextcloudCollectionBindingEntity::class,
        NextcloudItemBindingEntity::class,
        ListItemEntity::class,
        ListNameEntity::class,
        ListCheckpointEntity::class,
        ListActorStateEntity::class,
        ListAppliedChangeEntity::class,
        ListChangeEntity::class,
        ListSourceSequenceEntity::class,
        ImportantDateEntity::class,
        ConversionHistoryEntity::class,
        CurrencyFavouriteEntity::class,
        MealPlanSessionEntity::class,
        MealPlanDayEntity::class,
        MealPlanRecipeVersionEntity::class,
        MealPlanGroceryItemEntity::class,
        MealPlanProjectionWriteEntity::class,
        MealPlanFavouriteRecipeEntity::class,
        NoteEntity::class,
        FavouriteShortcutEntity::class,
        RecentShortcutEntity::class,
    ],
    version = 67,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 3, to = 4),
    ],
)
abstract class KernelDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun messageEmbeddingDao(): MessageEmbeddingDao
    abstract fun chatSummaryDao(): ChatSummaryDao
    abstract fun userProfileDao(): UserProfileDao
    abstract fun episodicMemoryDao(): EpisodicMemoryDao
    abstract fun coreMemoryDao(): CoreMemoryDao
    abstract fun memorySourceDao(): MemorySourceDao
    abstract fun modelSettingsDao(): ModelSettingsDao
    abstract fun quickActionDao(): QuickActionDao
    abstract fun scheduledAlarmDao(): ScheduledAlarmDao
    abstract fun worldClockDao(): WorldClockDao
    abstract fun stopwatchDao(): StopwatchDao
    abstract fun contactAliasDao(): ContactAliasDao
    abstract fun importantDateDao(): ImportantDateDao
    abstract fun listItemDao(): ListItemDao
    abstract fun listNameDao(): ListNameDao
    abstract fun nextcloudCollectionBindingDao(): NextcloudCollectionBindingDao
    abstract fun nextcloudItemBindingDao(): NextcloudItemBindingDao
    abstract fun listCheckpointDao(): ListCheckpointDao
    abstract fun listActorStateDao(): ListActorStateDao
    abstract fun listAppliedChangeDao(): ListAppliedChangeDao
    abstract fun listChangeDao(): ListChangeDao
    abstract fun listSourceSequenceDao(): ListSourceSequenceDao
    abstract fun kiwiMemoryDao(): KiwiMemoryDao
    abstract fun conversionHistoryDao(): ConversionHistoryDao
    abstract fun currencyFavouriteDao(): CurrencyFavouriteDao
    abstract fun mealPlanSessionDao(): MealPlanSessionDao
    abstract fun mealPlanDayDao(): MealPlanDayDao
    abstract fun mealPlanRecipeVersionDao(): MealPlanRecipeVersionDao
    abstract fun mealPlanGroceryItemDao(): MealPlanGroceryItemDao
    abstract fun mealPlanProjectionWriteDao(): MealPlanProjectionWriteDao
    abstract fun favouriteShortcutDao(): FavouriteShortcutDao
    abstract fun recentShortcutDao(): RecentShortcutDao
    abstract fun mealPlanFavouriteRecipeDao(): MealPlanFavouriteRecipeDao
    abstract fun noteDao(): NoteDao

    companion object {
        /** Adds lastDistilledAt to conversations (#165) and lastAccessedAt to episodic_memories (#167). */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN lastDistilledAt INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE episodic_memories ADD COLUMN lastAccessedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE episodic_memories SET lastAccessedAt = createdAt")
            }
        }

        /** Creates model_settings table for user-configurable inference parameters (#46). */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS model_settings (
                        modelId TEXT NOT NULL PRIMARY KEY,
                        contextWindowSize INTEGER NOT NULL,
                        temperature REAL NOT NULL,
                        topP REAL NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        /** Adds toolCallJson column to messages for Gemma-4 native tool calling (#197). */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN toolCallJson TEXT DEFAULT NULL")
            }
        }

        /** Creates quick_actions table for action history (#actions). */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS quick_actions (
                        id TEXT NOT NULL PRIMARY KEY,
                        userQuery TEXT NOT NULL,
                        skillName TEXT DEFAULT NULL,
                        resultText TEXT NOT NULL,
                        isSuccess INTEGER NOT NULL,
                        timestamp INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        /** Adds vectorized column to core_memories and episodic_memories (#284). */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE core_memories ADD COLUMN vectorized INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episodic_memories ADD COLUMN vectorized INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Adds category column to core_memories for NZ knowledge separation (#367). */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE core_memories ADD COLUMN category TEXT NOT NULL DEFAULT 'user'")
                db.execSQL("UPDATE core_memories SET category = 'agent_identity' WHERE source = 'jandal_persona'")
            }
        }

        /** Adds structuredJson column to user_profile for structured YAML profile (#374). */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE user_profile ADD COLUMN structuredJson TEXT DEFAULT NULL")
            }
        }

        /** Adds topK and showThinkingProcess columns to model_settings (#342/#343). */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE model_settings ADD COLUMN topK INTEGER NOT NULL DEFAULT 40")
                db.execSQL("ALTER TABLE model_settings ADD COLUMN showThinkingProcess INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** Creates scheduled_alarms table for exact AlarmManager scheduling (#327). */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS scheduled_alarms (
                        id TEXT NOT NULL PRIMARY KEY,
                        triggerAtMillis INTEGER NOT NULL,
                        label TEXT,
                        createdAt INTEGER NOT NULL,
                        fired INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
            }
        }

        /** Creates contact_aliases table for relationship-name to contact mapping (#355). */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `contact_aliases` (`alias` TEXT NOT NULL, `displayName` TEXT NOT NULL, `contactId` TEXT NOT NULL, `phoneNumber` TEXT NOT NULL, PRIMARY KEY(`alias`))")
            }
        }

        /** Creates list_items table for add_to_list skill persistence (#315). */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `list_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `listName` TEXT NOT NULL,
                        `item` TEXT NOT NULL,
                        `addedAt` INTEGER NOT NULL,
                        `checked` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        /** Corrects topK default from 40 → 64 per Gemma 4 model card. */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE model_settings SET topK = 64 WHERE topK = 40")
            }
        }

        /** Creates lists table so list names persist independently of their items (#477). */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `lists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
                )
            }
        }


        /** Adds enabled flag to scheduled_alarms for per-alarm toggle (#479). */
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN enabled INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** Adds entry_type, duration_ms, started_at_ms to scheduled_alarms for timer registry (#525). */
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN entry_type TEXT NOT NULL DEFAULT 'ALARM'")
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN duration_ms INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN started_at_ms INTEGER DEFAULT NULL")
            }
        }

        /** Deduplicates list names and adds unique index to prevent future duplicates crashing LazyColumn. */
        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM lists WHERE id NOT IN (SELECT MIN(id) FROM lists GROUP BY name)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_lists_name ON lists(name)")
            }
        }

        /** Adds NZ truth structured fields to core_memories for vibe-aware RAG (#635). */
        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE core_memories ADD COLUMN term TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE core_memories ADD COLUMN definition TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE core_memories ADD COLUMN triggerContext TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE core_memories ADD COLUMN vibeLevel INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE core_memories ADD COLUMN metadataJson TEXT NOT NULL DEFAULT '{}'")
            }
        }

        /** Creates kiwi_memories table for NZ/Jandal corpus entries (#500). */
        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `kiwi_memories` (
                        `rowId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `id` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `lastAccessedAt` INTEGER NOT NULL,
                        `accessCount` INTEGER NOT NULL DEFAULT 0,
                        `source` TEXT NOT NULL,
                        `vectorized` INTEGER NOT NULL DEFAULT 0,
                        `category` TEXT NOT NULL DEFAULT 'agent_identity',
                        `term` TEXT NOT NULL DEFAULT '',
                        `definition` TEXT NOT NULL DEFAULT '',
                        `triggerContext` TEXT NOT NULL DEFAULT '',
                        `vibeLevel` INTEGER NOT NULL DEFAULT 1,
                        `metadataJson` TEXT NOT NULL DEFAULT '{}'
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_kiwi_memories_id ON kiwi_memories (id)")
            }
        }

        /** Adds presentationJson to quick_actions for rich tool result UI (#222). */
        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE quick_actions ADD COLUMN presentationJson TEXT DEFAULT NULL")
            }
        }

        /** Adds owner_id to scheduled_alarms so reminder events can point at their owning clock item (#720). */
        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN owner_id TEXT DEFAULT NULL")
                db.execSQL("UPDATE scheduled_alarms SET owner_id = id WHERE owner_id IS NULL")
            }
        }

        /** Adds completed_at_ms to scheduled_alarms so fired timers can appear in recent history (#737). */
        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN completed_at_ms INTEGER DEFAULT NULL")
            }
        }

        /** Adds repeating-alarm fields to scheduled_alarms for first-class alarms UI (#739). */
        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val systemZoneId = ZoneId.systemDefault().id
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN alarm_hour INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN alarm_minute INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN repeat_type TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN repeat_days_mask INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN one_off_date_epoch_day INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN time_zone_id TEXT DEFAULT NULL")
                db.execSQL(
                    """
                    UPDATE scheduled_alarms
                    SET alarm_hour = CAST(strftime('%H', triggerAtMillis / 1000, 'unixepoch', 'localtime') AS INTEGER),
                        alarm_minute = CAST(strftime('%M', triggerAtMillis / 1000, 'unixepoch', 'localtime') AS INTEGER),
                        repeat_type = 'ONE_OFF',
                        one_off_date_epoch_day = CAST(julianday(date(triggerAtMillis / 1000, 'unixepoch', 'localtime')) - julianday('1970-01-01') AS INTEGER),
                        time_zone_id = '$systemZoneId'
                    WHERE entry_type = 'ALARM'
                    """.trimIndent(),
                )
            }
        }

        /** Creates world_clocks for first-class world clock favorites (#742). */
        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `world_clocks` (
                        `id` TEXT NOT NULL,
                        `zone_id` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `sort_order` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_world_clocks_zone_id` ON `world_clocks` (`zone_id`)")
            }
        }

        /** Creates stopwatch state + lap tables for first-class stopwatch UI (#745). */
        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `stopwatch_state` (
                        `id` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `accumulated_elapsed_ms` INTEGER NOT NULL,
                        `running_since_elapsed_realtime_ms` INTEGER,
                        `running_since_wall_clock_ms` INTEGER,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `stopwatch_laps` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `stopwatch_id` TEXT NOT NULL,
                        `lap_number` INTEGER NOT NULL,
                        `elapsed_ms` INTEGER NOT NULL,
                        `split_ms` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        FOREIGN KEY(`stopwatch_id`) REFERENCES `stopwatch_state`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_stopwatch_laps_stopwatch_id` ON `stopwatch_laps` (`stopwatch_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_stopwatch_laps_stopwatch_id_lap_number` ON `stopwatch_laps` (`stopwatch_id`, `lap_number`)")
            }
        }

        /** Adds snoozed_until_ms to scheduled_alarms for alert-time snooze handling (#752). */
        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN snoozed_until_ms INTEGER DEFAULT NULL")
            }
        }

        /** Adds sound_uri to scheduled_alarms for custom alarm sounds (#757). */
        val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scheduled_alarms ADD COLUMN sound_uri TEXT DEFAULT NULL")
            }
        }

        /** Adds speculativeDecodingEnabled to model_settings for MTP (#772). */
        val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE model_settings ADD COLUMN speculativeDecodingEnabled INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Creates important_dates table for taught recurring personal dates (#632). */
        val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `important_dates` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `label` TEXT NOT NULL,
                        `normalized_label` TEXT NOT NULL,
                        `month` INTEGER NOT NULL,
                        `day` INTEGER NOT NULL,
                        `year` INTEGER DEFAULT NULL,
                        `created_at` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_important_dates_normalized_label` ON `important_dates` (`normalized_label`)",
                )
            }
        }

        /** Creates conversion_history and currency_favourites tables for the Converter screen (#858). */
        val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `conversion_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `type` TEXT NOT NULL,
                        `input_amount` TEXT NOT NULL,
                        `from_label` TEXT NOT NULL,
                        `to_label` TEXT NOT NULL,
                        `output_amount` TEXT NOT NULL,
                        `created_at` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `currency_favourites` (
                        `id` TEXT PRIMARY KEY NOT NULL,
                        `from_code` TEXT NOT NULL,
                        `to_code` TEXT NOT NULL,
                        `sort_order` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        /** Creates canonical meal-planner tables for deterministic workflow state (#859). */
        val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meal_plan_sessions` (
                        `id` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `peopleCount` INTEGER,
                        `daysCount` INTEGER,
                        `dietaryRestrictionsJson` TEXT NOT NULL,
                        `proteinPreferencesJson` TEXT NOT NULL,
                        `optionalSlotsJson` TEXT NOT NULL,
                        `activeDayIndex` INTEGER,
                        `pendingGenerationKind` TEXT,
                        `pendingGenerationDayIndex` INTEGER,
                        `pendingGenerationStartedAt` INTEGER,
                        `planVersion` INTEGER NOT NULL,
                        `finalSummaryWritten` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `completedAt` INTEGER,
                        `cancelledAt` INTEGER,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meal_plan_sessions_conversationId` ON `meal_plan_sessions` (`conversationId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meal_plan_sessions_status` ON `meal_plan_sessions` (`status`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meal_plan_days` (
                        `id` TEXT NOT NULL,
                        `mealPlanSessionId` TEXT NOT NULL,
                        `dayIndex` INTEGER NOT NULL,
                        `title` TEXT,
                        `summary` TEXT,
                        `proteinTagsJson` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `currentRecipeVersion` INTEGER,
                        `attemptCount` INTEGER NOT NULL,
                        `lastErrorCode` TEXT,
                        `lastErrorMessage` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`mealPlanSessionId`) REFERENCES `meal_plan_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meal_plan_days_mealPlanSessionId_dayIndex` ON `meal_plan_days` (`mealPlanSessionId`, `dayIndex`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meal_plan_recipe_versions` (
                        `id` TEXT NOT NULL,
                        `mealPlanSessionId` TEXT NOT NULL,
                        `mealPlanDayId` TEXT NOT NULL,
                        `version` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `servings` INTEGER NOT NULL,
                        `ingredientsJson` TEXT NOT NULL,
                        `methodStepsJson` TEXT NOT NULL,
                        `rawModelJson` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`mealPlanDayId`) REFERENCES `meal_plan_days`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meal_plan_recipe_versions_mealPlanDayId_version` ON `meal_plan_recipe_versions` (`mealPlanDayId`, `version`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meal_plan_grocery_items` (
                        `id` TEXT NOT NULL,
                        `mealPlanSessionId` TEXT NOT NULL,
                        `mealPlanDayId` TEXT NOT NULL,
                        `recipeVersionId` TEXT NOT NULL,
                        `ingredientIndex` INTEGER NOT NULL,
                        `displayText` TEXT NOT NULL,
                        `originalText` TEXT NOT NULL,
                        `quantity` TEXT,
                        `unit` TEXT,
                        `ingredientName` TEXT,
                        `note` TEXT,
                        `normalizationStatus` TEXT NOT NULL,
                        `mergeKey` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`recipeVersionId`) REFERENCES `meal_plan_recipe_versions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meal_plan_grocery_items_recipeVersionId_ingredientIndex` ON `meal_plan_grocery_items` (`recipeVersionId`, `ingredientIndex`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meal_plan_projection_writes` (
                        `id` TEXT NOT NULL,
                        `mealPlanSessionId` TEXT NOT NULL,
                        `targetKind` TEXT NOT NULL,
                        `targetName` TEXT NOT NULL,
                        `sourceKey` TEXT NOT NULL,
                        `sourceVersion` INTEGER NOT NULL,
                        `listItemId` INTEGER,
                        `projectedAt` INTEGER NOT NULL,
                        `supersededAt` INTEGER,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meal_plan_projection_writes_mealPlanSessionId` ON `meal_plan_projection_writes` (`mealPlanSessionId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meal_plan_projection_writes_targetKind_targetName_sourceKey_sourceVersion` ON `meal_plan_projection_writes` (`targetKind`, `targetName`, `sourceKey`, `sourceVersion`)")
            }
        }
        /** Adds updatedAt + pinned to lists; migrates list_items from listName string FK to listId integer FK (#887). */
        val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Add updatedAt and pinned to the lists table
                db.execSQL("ALTER TABLE lists ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE lists ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")

                // 2. Create the new list_items table with listId FK and new columns
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `list_items_new` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `listId` INTEGER NOT NULL,
                        `text` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `checked` INTEGER NOT NULL DEFAULT 0,
                        `dueAt` INTEGER DEFAULT NULL,
                        `isFavourite` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`listId`) REFERENCES `lists`(`id`) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )

                // 3. Populate: join old listName string to lists.id to resolve the FK.
                //    Use LEFT JOIN + WHERE to intentionally drop orphaned items (items whose
                //    listName no longer has a matching lists row) rather than silently losing
                //    them via INNER JOIN.
                db.execSQL(
                    """
                    INSERT INTO list_items_new (id, listId, text, createdAt, updatedAt, checked)
                    SELECT li.id, l.id, li.item, li.addedAt, li.addedAt, COALESCE(li.checked, 0)
                    FROM list_items li
                    LEFT JOIN lists l ON li.listName = l.name
                    WHERE l.id IS NOT NULL
                    """.trimIndent(),
                )

                // 4. Drop old table and rename new table
                db.execSQL("DROP TABLE list_items")
                db.execSQL("ALTER TABLE list_items_new RENAME TO list_items")

                // 5. Add index for the FK column
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_list_items_listId` ON `list_items` (`listId`)")
            }
        }
        /** Adds displayOrder to lists for drag-and-drop manual reorder (#897). */
        val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lists ADD COLUMN displayOrder INTEGER NOT NULL DEFAULT 0")
                // Initialise existing rows to a stable order (by id)
                db.execSQL("UPDATE lists SET displayOrder = id")
            }
        }

        /** Adds archivedAt to lists for archive feature (#903). */
        val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lists ADD COLUMN archivedAt INTEGER DEFAULT NULL")
            }
        }

        /** Adds notificationTime to list_items for due-date notifications (#901). */
        val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE list_items ADD COLUMN notificationTime INTEGER DEFAULT NULL")
            }
        }

        /** Adds displayOrder to list_items for drag-to-reorder (#917). */
        val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE list_items ADD COLUMN displayOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE list_items SET displayOrder = id")
            }
        }

        /** Adds notificationEnabled to important_dates for day-of notifications (#902). */
        val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE important_dates ADD COLUMN notification_enabled INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** Adds per-event notification_hour/minute to important_dates (#902). */
        val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE important_dates ADD COLUMN notification_hour INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE important_dates ADD COLUMN notification_minute INTEGER DEFAULT NULL")
            }
        }

        /** Adds archivedAt to conversations for archive feature (#905). */
        val MIGRATION_41_42 = object : Migration(41, 42) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN archivedAt INTEGER DEFAULT NULL")
            }
        }

        /** Adds pinned to conversations for pin feature (#905). */
        val MIGRATION_42_43 = object : Migration(42, 43) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Adds sort_order to conversations for drag-to-reorder (#905). */
        val MIGRATION_43_44 = object : Migration(43, 44) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Adds stable friendly display codes to meal-plan sessions (#913). */
        val MIGRATION_44_45 = object : Migration(44, 45) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE meal_plan_sessions ADD COLUMN displayCode INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    UPDATE meal_plan_sessions
                    SET displayCode = (
                        SELECT COUNT(*)
                        FROM meal_plan_sessions older
                        WHERE older.createdAt < meal_plan_sessions.createdAt
                           OR (older.createdAt = meal_plan_sessions.createdAt AND older.id <= meal_plan_sessions.id)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_meal_plan_sessions_displayCode ON meal_plan_sessions(displayCode)")
            }
        }

        /** Adds favourite recipe support for deterministic meal planning (#882). */
        val MIGRATION_45_46 = object : Migration(45, 46) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE meal_plan_sessions ADD COLUMN favouriteRecipeMode TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL("ALTER TABLE meal_plan_recipe_versions ADD COLUMN recipeKey TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meal_plan_favourite_recipes` (
                        `recipeKey` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `summary` TEXT,
                        `proteinTagsJson` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`recipeKey`)
                    )
                    """.trimIndent(),
                )
            }
        }

        /** Removes the grounded-facts repair toggle from model_settings; the heuristic itself is retired. */
        val MIGRATION_46_47 = object : Migration(46, 47) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `model_settings_new` (
                        `modelId` TEXT NOT NULL,
                        `contextWindowSize` INTEGER NOT NULL,
                        `temperature` REAL NOT NULL,
                        `topP` REAL NOT NULL,
                        `topK` INTEGER NOT NULL,
                        `showThinkingProcess` INTEGER NOT NULL,
                        `speculativeDecodingEnabled` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`modelId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO `model_settings_new` (
                        `modelId`,
                        `contextWindowSize`,
                        `temperature`,
                        `topP`,
                        `topK`,
                        `showThinkingProcess`,
                        `speculativeDecodingEnabled`,
                        `updatedAt`
                    )
                    SELECT
                        `modelId`,
                        `contextWindowSize`,
                        `temperature`,
                        `topP`,
                        `topK`,
                        `showThinkingProcess`,
                        `speculativeDecodingEnabled`,
                        `updatedAt`
                    FROM `model_settings`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `model_settings`")
                db.execSQL("ALTER TABLE `model_settings_new` RENAME TO `model_settings`")
            }
        }
        /** Adds persisted cuisine preferences to meal-plan sessions. */
        val MIGRATION_47_48 = object : Migration(47, 48) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `meal_plan_sessions` ADD COLUMN `cuisinePreferencesJson` TEXT NOT NULL DEFAULT '[]'")
            }
        }

        /** Adds notes table for voice memo/note-taking skill. */
        val MIGRATION_48_49 = object : Migration(48, 49) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `notes` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL," +
                    "`title` TEXT," +
                    "`content` TEXT NOT NULL," +
                    "`created_at` INTEGER NOT NULL," +
                    "`updated_at` INTEGER NOT NULL" +
                    ")")
            }
        }
        /** Adds pinned, archivedAt, displayOrder, smartTitleGenerated to notes table. */
        val MIGRATION_49_50 = object : Migration(49, 50) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `notes` ADD COLUMN `pinned` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `notes` ADD COLUMN `archived_at` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `notes` ADD COLUMN `display_order` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `notes` ADD COLUMN `smart_title_generated` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_archived_at` ON `notes` (`archived_at`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_pinned_display_order` ON `notes` (`pinned`, `display_order`)")
            }
        }

        /** Creates favourite_shortcuts and recent_shortcuts tables for drawer shortcuts (#1233). */
        val MIGRATION_50_51 = object : Migration(50, 51) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `favourite_shortcuts` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `sort_order` INTEGER NOT NULL,
                        `added_at` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `recent_shortcuts` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `opened_at` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        /** Adds stable Lists identities, Lamport metadata, source sequences, and tombstone-safe FKs. */
        val MIGRATION_51_52 = object : Migration(51, 52) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `collectionId` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `canonicalTitle` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `localDisplayAlias` TEXT")
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `lifecycle` TEXT NOT NULL DEFAULT 'ACTIVE'")
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `titleLogicalClock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `titleStampActorId` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `lifecycleLogicalClock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `lifecycleStampActorId` TEXT NOT NULL DEFAULT ''")
                db.query("SELECT id, name FROM `lists`").use { cursor ->
                    val id = cursor.getColumnIndexOrThrow("id")
                    val name = cursor.getColumnIndexOrThrow("name")
                    while (cursor.moveToNext()) {
                        val listId = cursor.getLong(id)
                        val title = cursor.getString(name)
                        db.execSQL(
                            "UPDATE `lists` SET collectionId = ?, canonicalTitle = ? WHERE id = ?",
                            arrayOf(java.util.UUID.randomUUID().toString(), title, listId),
                        )
                    }
                }
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_lists_collectionId` ON `lists` (`collectionId`)")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `itemId` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `collectionId` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `parentItemId` TEXT")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `orderKey` TEXT NOT NULL DEFAULT '0'")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `textLogicalClock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `textStampActorId` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `checkedLogicalClock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `checkedStampActorId` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `dueAtLogicalClock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `dueAtStampActorId` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `placementLogicalClock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `placementStampActorId` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `lifecycle` TEXT NOT NULL DEFAULT 'ACTIVE'")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `lifecycleLogicalClock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `lifecycleStampActorId` TEXT NOT NULL DEFAULT ''")
                db.query("SELECT li.id, li.displayOrder, l.collectionId FROM `list_items` li INNER JOIN `lists` l ON li.listId = l.id").use { cursor ->
                    val id = cursor.getColumnIndexOrThrow("id")
                    val displayOrder = cursor.getColumnIndexOrThrow("displayOrder")
                    val collectionId = cursor.getColumnIndexOrThrow("collectionId")
                    while (cursor.moveToNext()) {
                        val itemRowId = cursor.getLong(id)
                        db.execSQL(
                            "UPDATE `list_items` SET itemId = ?, collectionId = ?, orderKey = ? WHERE id = ?",
                            arrayOf(java.util.UUID.randomUUID().toString(), cursor.getString(collectionId), cursor.getLong(displayOrder).toString(), itemRowId),
                        )
                    }
                }
                db.execSQL(
                    "CREATE TABLE `list_items_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `listId` INTEGER NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `checked` INTEGER NOT NULL, `dueAt` INTEGER, `isFavourite` INTEGER NOT NULL, `notificationTime` INTEGER, `displayOrder` INTEGER NOT NULL, `itemId` TEXT NOT NULL, `collectionId` TEXT NOT NULL, `parentItemId` TEXT, `orderKey` TEXT NOT NULL, `textLogicalClock` INTEGER NOT NULL, `textStampActorId` TEXT NOT NULL, `checkedLogicalClock` INTEGER NOT NULL, `checkedStampActorId` TEXT NOT NULL, `dueAtLogicalClock` INTEGER NOT NULL, `dueAtStampActorId` TEXT NOT NULL, `placementLogicalClock` INTEGER NOT NULL, `placementStampActorId` TEXT NOT NULL, `lifecycle` TEXT NOT NULL, `lifecycleLogicalClock` INTEGER NOT NULL, `lifecycleStampActorId` TEXT NOT NULL, FOREIGN KEY(`listId`) REFERENCES `lists`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION)"
                )
                db.execSQL("INSERT INTO `list_items_new` SELECT `id`, `listId`, `text`, `createdAt`, `updatedAt`, `checked`, `dueAt`, `isFavourite`, `notificationTime`, `displayOrder`, `itemId`, `collectionId`, `parentItemId`, `orderKey`, `textLogicalClock`, `textStampActorId`, `checkedLogicalClock`, `checkedStampActorId`, `dueAtLogicalClock`, `dueAtStampActorId`, `placementLogicalClock`, `placementStampActorId`, `lifecycle`, `lifecycleLogicalClock`, `lifecycleStampActorId` FROM `list_items`")
                db.execSQL("DROP TABLE `list_items`")
                db.execSQL("ALTER TABLE `list_items_new` RENAME TO `list_items`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_list_items_listId` ON `list_items` (`listId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_list_items_itemId` ON `list_items` (`itemId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_list_items_collectionId` ON `list_items` (`collectionId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `list_actor_state` (`actorId` TEXT NOT NULL, `logicalClock` INTEGER NOT NULL, PRIMARY KEY(`actorId`))")
                db.execSQL("INSERT INTO `list_actor_state` (`actorId`, `logicalClock`) VALUES (?, 0)", arrayOf(java.util.UUID.randomUUID().toString()))
                db.execSQL("CREATE TABLE IF NOT EXISTS `list_checkpoints` (`collectionId` TEXT NOT NULL, `actorId` TEXT NOT NULL, `highestContiguousSourceSequence` INTEGER NOT NULL, PRIMARY KEY(`collectionId`, `actorId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `list_changes` (`changeId` TEXT NOT NULL, `formatVersion` INTEGER NOT NULL, `collectionId` TEXT NOT NULL, `targetId` TEXT NOT NULL, `actorId` TEXT NOT NULL, `sourceSequence` INTEGER NOT NULL, `logicalClock` INTEGER NOT NULL, `stampActorId` TEXT NOT NULL, `operation` TEXT NOT NULL, `payload` TEXT NOT NULL, `isPending` INTEGER NOT NULL, PRIMARY KEY(`changeId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_list_changes_collectionId` ON `list_changes` (`collectionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_list_changes_isPending` ON `list_changes` (`isPending`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `list_applied_changes` (`changeId` TEXT NOT NULL, `collectionId` TEXT NOT NULL, `actorId` TEXT NOT NULL, `sourceSequence` INTEGER NOT NULL, PRIMARY KEY(`changeId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `list_source_sequences` (`actorId` TEXT NOT NULL, `collectionId` TEXT NOT NULL, `sourceSequence` INTEGER NOT NULL, PRIMARY KEY(`actorId`, `collectionId`))")
            }
        }
        /** Adds provider metadata for explicit Nextcloud collection/item bindings (#1539). */
        val MIGRATION_52_53 = object : Migration(52, 53) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `nextcloud_collection_bindings` (
                        `collectionId` TEXT NOT NULL PRIMARY KEY,
                        `remoteHref` TEXT NOT NULL,
                        `remoteTitle` TEXT NOT NULL,
                        `remoteEtag` TEXT,
                        `remoteLogicalClock` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_nextcloud_collection_bindings_remoteHref` ON `nextcloud_collection_bindings` (`remoteHref`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `nextcloud_item_bindings` (
                        `itemId` TEXT NOT NULL PRIMARY KEY,
                        `collectionId` TEXT NOT NULL,
                        `remoteUid` TEXT NOT NULL,
                        `remoteHref` TEXT NOT NULL,
                        `etag` TEXT,
                        `rawVtodo` TEXT NOT NULL,
                        `remoteLogicalClock` INTEGER NOT NULL,
                        `deletedRemotely` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_nextcloud_item_bindings_collectionId` ON `nextcloud_item_bindings` (`collectionId`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_nextcloud_item_bindings_collectionId_remoteUid` ON `nextcloud_item_bindings` (`collectionId`, `remoteUid`)",
                )
            }
        }
        /** Adds per-list sync lifecycle state to Nextcloud bindings (#1551). */
        val MIGRATION_53_54 = object : Migration(53, 54) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `nextcloud_collection_bindings` ADD COLUMN `syncEnabled` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `nextcloud_collection_bindings` ADD COLUMN `lastFailureCode` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `nextcloud_collection_bindings` ADD COLUMN `lastFailureAt` INTEGER DEFAULT NULL")
            }
        }
        /** Adds independent item descriptions and their sync stamps (#1579). */
        val MIGRATION_54_55 = object : Migration(54, 55) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `description` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `descriptionLogicalClock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `list_items` ADD COLUMN `descriptionStampActorId` TEXT NOT NULL DEFAULT ''")
            }
        }
        /** Persists server-enforced read-only state for bound Nextcloud collections (#1548). */
        val MIGRATION_55_56 = object : Migration(55, 56) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `nextcloud_collection_bindings` ADD COLUMN `remoteWritable` INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * Persists discovered loss of provider access and stranded local work for shared Nextcloud
         * lists (#1548): an unavailable collection (share removed) and quarantined unsynced changes.
         */
        val MIGRATION_56_57 = object : Migration(56, 57) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `nextcloud_collection_bindings` ADD COLUMN `remoteAvailable` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `nextcloud_collection_bindings` ADD COLUMN `blockedUnsyncedAt` INTEGER")
            }
        }
        /** Records a recipe projection's initial Manual item-sort default so generated recipe lists open in canonical order (#1549). */
        val MIGRATION_57_58 = object : Migration(57, 58) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `defaultItemSort` TEXT DEFAULT NULL")
            }
        }
        /** Adds spokenSummary to quick_actions so card read-aloud speaks the skill's summary (#1026). */
        val MIGRATION_58_59 = object : Migration(58, 59) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `quick_actions` ADD COLUMN `spokenSummary` TEXT DEFAULT NULL")
            }
        }
        /**
         * 59 -> 60 (#1961): raise the E-2B MID_RANGE default to 7000. Rewrites only rows still at an old
         * default: 3072 (LiteRT rejected the ~3.4k-token tool-path prefill) and 4096 (the pre-#186 fallback,
         * where the load_skill budget is zero). Values the user chose are kept. 4000 is the slider minimum and
         * is not rewritten, so 4000 rows saved while 4000 was the default (9143816b to 809d4f62) are also kept:
         * they cannot be told apart from a deliberate choice.
         */
        val MIGRATION_59_60 = object : Migration(59, 60) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE `model_settings` SET `contextWindowSize` = 7000 " +
                        "WHERE `contextWindowSize` IN (3072, 4096)",
                )
            }
        }
        /** 60 -> 61 (#2389): durable in-flight reply marker on the conversation row, so restore sees it after process death. */
        val MIGRATION_60_61 = object : Migration(60, 61) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversations` ADD COLUMN `pendingReplyUserMsgId` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `conversations` ADD COLUMN `pendingReplyProcessToken` TEXT DEFAULT NULL")
            }
        }

        /** Adds engine_content to messages: a framed user message's hand-off text (ADR 0023, #2668). Existing rows keep null. */
        val MIGRATION_61_62 = object : Migration(61, 62) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `engine_content` TEXT DEFAULT NULL")
            }
        }

        /** #2939: a forgotten or forget-command message is kept visible but never indexed, distilled or replayed. */
        val MIGRATION_62_63 = object : Migration(62, 63) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `forget_state` TEXT DEFAULT NULL")
            }
        }

        /** #2880: native tokens of an exchange, on its reply. Existing rows keep null and are costed from their text. */
        val MIGRATION_63_64 = object : Migration(63, 64) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `exchange_tokens` INTEGER DEFAULT NULL")
            }
        }

        /** #2988: chat's decision not to index a message. Existing rows keep 0, so nothing that is searchable today is lost. */
        val MIGRATION_64_65 = object : Migration(64, 65) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `index_excluded` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * #1828: the facts about a memory that cannot be filled in later: its state, dates, origin and source messages.
         * Existing memories are active, with an unknown origin, no said date and no sources: nothing recorded those. The one
         * thing that is known is which messages a finished distillation covered, from the chat's own stamp.
         */
        val MIGRATION_65_66 = object : Migration(65, 66) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (table in listOf("core_memories", "episodic_memories")) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `status` TEXT NOT NULL DEFAULT 'active'")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `superseded_by` TEXT")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `said_at` INTEGER")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `valid_to` INTEGER")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `origin` TEXT NOT NULL DEFAULT 'unknown'")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `last_confirmed_at` INTEGER")
                }
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `memory_sources` (`row_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`core_memory_id` TEXT, `episodic_memory_id` TEXT, `message_id` TEXT NOT NULL, " +
                        "`conversation_id` TEXT NOT NULL, `said_at` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`core_memory_id`) REFERENCES `core_memories`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                        "FOREIGN KEY(`episodic_memory_id`) REFERENCES `episodic_memories`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_memory_sources_core_memory_id_message_id` ON `memory_sources` (`core_memory_id`, `message_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_memory_sources_episodic_memory_id_message_id` ON `memory_sources` (`episodic_memory_id`, `message_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_sources_message_id` ON `memory_sources` (`message_id`)")

                db.execSQL("ALTER TABLE `messages` ADD COLUMN `distilled_at` INTEGER")
                // One pass over messages with a primary-key lookup of the chat. The run reads messages newer than the stamp.
                db.execSQL(
                    "UPDATE `messages` SET `distilled_at` = (SELECT c.`lastDistilledAt` FROM `conversations` c " +
                        "WHERE c.`id` = `messages`.`conversationId` AND `messages`.`timestamp` <= c.`lastDistilledAt`)",
                )
            }
        }

        /** #2881: summaries of a chat's earlier messages. Only a new, empty table: no existing row is read or changed. */
        val MIGRATION_66_67 = object : Migration(66, 67) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `chat_summaries` (`row_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`conversation_id` TEXT NOT NULL, `first_message_id` TEXT NOT NULL, `last_message_id` TEXT NOT NULL, " +
                        "`generation` INTEGER NOT NULL, `schema_version` INTEGER NOT NULL, `text` TEXT NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, `vectorized` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`conversation_id`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_summaries_conversation_id` ON `chat_summaries` (`conversation_id`)")
            }
        }

        /** Every hand-written migration, oldest first. The app and the full-chain test both use this list. */
        val ALL_MIGRATIONS: Array<Migration>
            get() = arrayOf(
                MIGRATION_4_5,
                MIGRATION_5_6,
                MIGRATION_6_7,
                MIGRATION_7_8,
                MIGRATION_8_9,
                MIGRATION_9_10,
                MIGRATION_10_11,
                MIGRATION_11_12,
                MIGRATION_12_13,
                MIGRATION_13_14,
                MIGRATION_14_15,
                MIGRATION_15_16,
                MIGRATION_16_17,
                MIGRATION_17_18,
                MIGRATION_18_19,
                MIGRATION_19_20,
                MIGRATION_20_21,
                MIGRATION_21_22,
                MIGRATION_22_23,
                MIGRATION_23_24,
                MIGRATION_24_25,
                MIGRATION_25_26,
                MIGRATION_26_27,
                MIGRATION_27_28,
                MIGRATION_28_29,
                MIGRATION_29_30,
                MIGRATION_30_31,
                MIGRATION_31_32,
                MIGRATION_32_33,
                MIGRATION_33_34,
                MIGRATION_34_35,
                MIGRATION_35_36,
                MIGRATION_36_37,
                MIGRATION_37_38,
                MIGRATION_38_39,
                MIGRATION_39_40,
                MIGRATION_40_41,
                MIGRATION_41_42,
                MIGRATION_42_43,
                MIGRATION_43_44,
                MIGRATION_44_45,
                MIGRATION_45_46,
                MIGRATION_46_47,
                MIGRATION_47_48,
                MIGRATION_48_49,
                MIGRATION_49_50,
                MIGRATION_50_51,
                MIGRATION_51_52,
                MIGRATION_52_53,
                MIGRATION_53_54,
                MIGRATION_54_55,
                MIGRATION_55_56,
                MIGRATION_56_57,
                MIGRATION_57_58,
                MIGRATION_58_59,
                MIGRATION_59_60,
                MIGRATION_60_61,
                MIGRATION_61_62,
                MIGRATION_62_63,
                MIGRATION_63_64,
                MIGRATION_64_65,
                MIGRATION_65_66,
                MIGRATION_66_67,
            )
    }
}
