package com.kernel.ai.core.memory

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.kernel.ai.core.memory.dao.ContactAliasDao
import com.kernel.ai.core.memory.dao.ConversionHistoryDao
import com.kernel.ai.core.memory.dao.ConversationDao
import com.kernel.ai.core.memory.dao.CoreMemoryDao
import com.kernel.ai.core.memory.dao.CurrencyFavouriteDao
import com.kernel.ai.core.memory.dao.FavouriteShortcutDao
import com.kernel.ai.core.memory.dao.RecentShortcutDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.ImportantDateDao
import com.kernel.ai.core.memory.dao.KiwiMemoryDao
import com.kernel.ai.core.memory.dao.ListItemDao
import com.kernel.ai.core.memory.dao.NextcloudCollectionBindingDao
import com.kernel.ai.core.memory.dao.NextcloudItemBindingDao
import com.kernel.ai.core.memory.dao.ListNameDao
import com.kernel.ai.core.memory.dao.MealPlanDayDao
import com.kernel.ai.core.memory.dao.ListActorStateDao
import com.kernel.ai.core.memory.dao.ListAppliedChangeDao
import com.kernel.ai.core.memory.dao.ListCheckpointDao
import com.kernel.ai.core.memory.dao.ListChangeDao
import com.kernel.ai.core.memory.dao.ListSourceSequenceDao
import com.kernel.ai.core.memory.dao.MealPlanFavouriteRecipeDao
import com.kernel.ai.core.memory.dao.MealPlanGroceryItemDao
import com.kernel.ai.core.memory.dao.MealPlanProjectionWriteDao
import com.kernel.ai.core.memory.dao.MealPlanRecipeVersionDao
import com.kernel.ai.core.memory.dao.MealPlanSessionDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.dao.ModelSettingsDao
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.dao.ScheduledAlarmDao
import com.kernel.ai.core.memory.dao.StopwatchDao
import com.kernel.ai.core.memory.dao.UserProfileDao
import com.kernel.ai.core.memory.dao.NoteDao
import com.kernel.ai.core.memory.nextcloud.CalDavTransport
import com.kernel.ai.core.memory.nextcloud.NextcloudCredentialStore
import com.kernel.ai.core.memory.nextcloud.NextcloudAccountStore
import com.kernel.ai.core.memory.nextcloud.NextcloudSharingOperations
import com.kernel.ai.core.memory.nextcloud.NextcloudSyncAdapter
import com.kernel.ai.core.memory.nextcloud.OkHttpCalDavTransport
import com.kernel.ai.core.memory.dao.WorldClockDao
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.ClockRepositoryImpl
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.MemoryRepositoryImpl
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepositoryImpl
import com.kernel.ai.core.memory.vector.SqliteVecStore
import com.kernel.ai.core.memory.vector.VectorStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class MemoryModule {

    @Binds
    @Singleton
    abstract fun bindVectorStore(impl: SqliteVecStore): VectorStore

    @Binds
    @Singleton
    abstract fun bindMemoryRepository(impl: MemoryRepositoryImpl): MemoryRepository

    @Binds
    @Singleton
    abstract fun bindClockRepository(impl: ClockRepositoryImpl): ClockRepository

    @Binds
    @Singleton
    abstract fun bindNextcloudTransport(impl: OkHttpCalDavTransport): CalDavTransport

    @Binds
    @Singleton
    abstract fun bindNextcloudCredentialStore(impl: NextcloudAccountStore): NextcloudCredentialStore
    @Binds
    @Singleton
    abstract fun bindNextcloudSharingOperations(impl: NextcloudSyncAdapter): NextcloudSharingOperations
    @Binds
    @Singleton
    abstract fun bindModelSettingsRepository(impl: ModelSettingsRepositoryImpl): ModelSettingsRepository

    companion object {

        @Provides
        @Singleton
        fun provideKernelDatabase(@ApplicationContext context: Context): KernelDatabase =
            Room.databaseBuilder(context, KernelDatabase::class.java, "kernel_db")
                .addMigrations(
                    KernelDatabase.MIGRATION_4_5,
                    KernelDatabase.MIGRATION_5_6,
                    KernelDatabase.MIGRATION_6_7,
                    KernelDatabase.MIGRATION_7_8,
                    KernelDatabase.MIGRATION_8_9,
                    KernelDatabase.MIGRATION_9_10,
                    KernelDatabase.MIGRATION_10_11,
                    KernelDatabase.MIGRATION_11_12,
                    KernelDatabase.MIGRATION_12_13,
                    KernelDatabase.MIGRATION_13_14,
                    KernelDatabase.MIGRATION_14_15,
                    KernelDatabase.MIGRATION_15_16,
                    KernelDatabase.MIGRATION_16_17,
                    KernelDatabase.MIGRATION_17_18,
                    KernelDatabase.MIGRATION_18_19,
                    KernelDatabase.MIGRATION_19_20,
                    KernelDatabase.MIGRATION_20_21,
                    KernelDatabase.MIGRATION_21_22,
                    KernelDatabase.MIGRATION_22_23,
                    KernelDatabase.MIGRATION_23_24,
                    KernelDatabase.MIGRATION_24_25,
                    KernelDatabase.MIGRATION_25_26,
                    KernelDatabase.MIGRATION_26_27,
                    KernelDatabase.MIGRATION_27_28,
                    KernelDatabase.MIGRATION_28_29,
                    KernelDatabase.MIGRATION_29_30,
                    KernelDatabase.MIGRATION_30_31,
                    KernelDatabase.MIGRATION_31_32,
                    KernelDatabase.MIGRATION_32_33,
                    KernelDatabase.MIGRATION_33_34,
                    KernelDatabase.MIGRATION_34_35,
                    KernelDatabase.MIGRATION_35_36,
                    KernelDatabase.MIGRATION_36_37,
                    KernelDatabase.MIGRATION_37_38,
                    KernelDatabase.MIGRATION_38_39,
                    KernelDatabase.MIGRATION_39_40,
                    KernelDatabase.MIGRATION_40_41,
                    KernelDatabase.MIGRATION_41_42,
                    KernelDatabase.MIGRATION_42_43,
                    KernelDatabase.MIGRATION_43_44,
                    KernelDatabase.MIGRATION_44_45,
                    KernelDatabase.MIGRATION_45_46,
                    KernelDatabase.MIGRATION_46_47,
                    KernelDatabase.MIGRATION_47_48,
                    KernelDatabase.MIGRATION_48_49,
                    KernelDatabase.MIGRATION_49_50,
                    KernelDatabase.MIGRATION_50_51,
                    KernelDatabase.MIGRATION_51_52,
                    KernelDatabase.MIGRATION_52_53,
                    KernelDatabase.MIGRATION_53_54,
                    KernelDatabase.MIGRATION_54_55,
                    KernelDatabase.MIGRATION_55_56,
                    KernelDatabase.MIGRATION_56_57,
                    KernelDatabase.MIGRATION_57_58,
                    KernelDatabase.MIGRATION_58_59,
                    KernelDatabase.MIGRATION_59_60,
                    KernelDatabase.MIGRATION_60_61,
                    KernelDatabase.MIGRATION_61_62,
                    KernelDatabase.MIGRATION_62_63,
                    KernelDatabase.MIGRATION_63_64,
                    KernelDatabase.MIGRATION_64_65,
                )
                .addCallback(object : RoomDatabase.Callback() {
                    // SQLite disables FK enforcement by default; enable it per connection.
                    // Tombstoned list rows use NO ACTION so history remains available.
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        db.execSQL("PRAGMA foreign_keys = ON")
                    }
                })
                .build()

        @Provides
        fun provideConversationDao(db: KernelDatabase): ConversationDao = db.conversationDao()

        @Provides
        fun provideMessageDao(db: KernelDatabase): MessageDao = db.messageDao()

        @Provides
        fun provideMessageEmbeddingDao(db: KernelDatabase): MessageEmbeddingDao = db.messageEmbeddingDao()

        @Provides
        fun provideUserProfileDao(db: KernelDatabase): UserProfileDao = db.userProfileDao()

        @Provides
        fun provideEpisodicMemoryDao(db: KernelDatabase): EpisodicMemoryDao = db.episodicMemoryDao()

        @Provides
        fun provideCoreMemoryDao(db: KernelDatabase): CoreMemoryDao = db.coreMemoryDao()

        @Provides
        fun provideModelSettingsDao(db: KernelDatabase): ModelSettingsDao = db.modelSettingsDao()

        @Provides
        fun provideQuickActionDao(db: KernelDatabase): QuickActionDao = db.quickActionDao()

        @Provides
        fun provideScheduledAlarmDao(db: KernelDatabase): ScheduledAlarmDao = db.scheduledAlarmDao()

        @Provides
        fun provideWorldClockDao(db: KernelDatabase): WorldClockDao = db.worldClockDao()

        @Provides
        fun provideStopwatchDao(db: KernelDatabase): StopwatchDao = db.stopwatchDao()

        @Provides
        fun provideContactAliasDao(db: KernelDatabase): ContactAliasDao = db.contactAliasDao()

        @Provides
        fun provideImportantDateDao(db: KernelDatabase): ImportantDateDao = db.importantDateDao()

        @Provides
        fun provideListItemDao(db: KernelDatabase): ListItemDao = db.listItemDao()

        @Provides
        fun provideListNameDao(db: KernelDatabase): ListNameDao = db.listNameDao()
        @Provides
        fun provideNextcloudCollectionBindingDao(db: KernelDatabase): NextcloudCollectionBindingDao =
            db.nextcloudCollectionBindingDao()

        @Provides
        fun provideNextcloudItemBindingDao(db: KernelDatabase): NextcloudItemBindingDao =
            db.nextcloudItemBindingDao()
        @Provides
        fun provideListActorStateDao(db: KernelDatabase): ListActorStateDao = db.listActorStateDao()

        @Provides
        fun provideListAppliedChangeDao(db: KernelDatabase): ListAppliedChangeDao = db.listAppliedChangeDao()

        @Provides
        fun provideListCheckpointDao(db: KernelDatabase): ListCheckpointDao = db.listCheckpointDao()

        @Provides
        fun provideListChangeDao(db: KernelDatabase): ListChangeDao = db.listChangeDao()

        @Provides
        fun provideListSourceSequenceDao(db: KernelDatabase): ListSourceSequenceDao = db.listSourceSequenceDao()

        @Provides
        @Singleton
        fun provideKiwiMemoryDao(db: KernelDatabase): KiwiMemoryDao = db.kiwiMemoryDao()

        @Provides
        @Singleton
        fun provideContactAliasRepository(dao: ContactAliasDao): ContactAliasRepository =
            ContactAliasRepository(dao)

        @Provides
        fun provideConversionHistoryDao(db: KernelDatabase): ConversionHistoryDao = db.conversionHistoryDao()

        @Provides
        fun provideCurrencyFavouriteDao(db: KernelDatabase): CurrencyFavouriteDao = db.currencyFavouriteDao()

        @Provides
        fun provideFavouriteShortcutDao(db: KernelDatabase): FavouriteShortcutDao = db.favouriteShortcutDao()

        @Provides
        fun provideRecentShortcutDao(db: KernelDatabase): RecentShortcutDao = db.recentShortcutDao()

        @Provides
        fun provideMealPlanSessionDao(db: KernelDatabase): MealPlanSessionDao = db.mealPlanSessionDao()

        @Provides
        fun provideMealPlanDayDao(db: KernelDatabase): MealPlanDayDao = db.mealPlanDayDao()

        @Provides
        fun provideMealPlanRecipeVersionDao(db: KernelDatabase): MealPlanRecipeVersionDao = db.mealPlanRecipeVersionDao()

        @Provides
        fun provideMealPlanGroceryItemDao(db: KernelDatabase): MealPlanGroceryItemDao = db.mealPlanGroceryItemDao()

        @Provides
        fun provideMealPlanProjectionWriteDao(db: KernelDatabase): MealPlanProjectionWriteDao = db.mealPlanProjectionWriteDao()

        @Provides
        fun provideMealPlanFavouriteRecipeDao(db: KernelDatabase): MealPlanFavouriteRecipeDao = db.mealPlanFavouriteRecipeDao()

        @Provides
        fun provideNoteDao(db: KernelDatabase): NoteDao = db.noteDao()
    }
}
