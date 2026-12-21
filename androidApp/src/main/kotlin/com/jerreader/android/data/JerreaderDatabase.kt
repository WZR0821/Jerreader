package com.jerreader.android.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        BookEntity::class,
        WordLookupEntity::class,
        GrammarNoteEntity::class,
        TranslationFavoriteEntity::class,
        WordEncounterEntity::class,
        ReadingBookmarkEntity::class,
        ReadingAnnotationEntity::class,
        TranslationCacheEntity::class,
        AIUsageDailyEntity::class,
        AIUsageEventEntity::class,
        AIUsageEventExtra::class,
        AIUsageDayExtra::class,
        ReadSentenceEntity::class,
        LearningItemEntity::class,
        LearningItemSourceEntity::class,
        GrammarLevelCacheEntity::class,
        QuizSetEntity::class,
        QuizQuestionEntity::class,
        QuizAnswerEntity::class,
        FsrsStateEntity::class,
        LearningReceipt::class, LearningLink::class,
        LearningTaskEntity::class
    ],
    version = 14,
    exportSchema = true
)
abstract class JerreaderDatabase : RoomDatabase() {
    abstract fun sessionDao(): LearningSessionDao
    abstract fun bookDao(): BookDao
    abstract fun learningDao(): LearningDao
    abstract fun readerRecordDao(): ReaderRecordDao
    abstract fun translationCacheDao(): TranslationCacheDao
    abstract fun aiUsageDao(): AIUsageDao
    abstract fun learningAiDao(): LearningAIDao

    companion object {
        fun build(context: Context): JerreaderDatabase = Room.databaseBuilder(
            context.applicationContext,
            JerreaderDatabase::class.java,
            "jerreader-library.db"
        ).addMigrations(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14
        ).build()

        internal val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val counters = "adjustment INTEGER NOT NULL, tools INTEGER NOT NULL, unknownTokens INTEGER NOT NULL, " +
                    "conflicts INTEGER NOT NULL, cancelled INTEGER NOT NULL, responses INTEGER NOT NULL, " +
                    "answers INTEGER NOT NULL, measured INTEGER NOT NULL"
                db.execSQL(
                    "CREATE TABLE ai_usage_event_extra (eventId INTEGER NOT NULL PRIMARY KEY, " +
                        "providerTotalTokens INTEGER, " + counters + ")"
                )
                db.execSQL(
                    "CREATE TABLE ai_usage_day_extra (day TEXT NOT NULL, providerId TEXT NOT NULL, " +
                        "model TEXT NOT NULL, feature TEXT NOT NULL, " + counters +
                        ", PRIMARY KEY(day, providerId, model, feature))"
                )
            }
        }

        internal val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_receipts (`key` TEXT NOT NULL PRIMARY KEY, applied INTEGER NOT NULL, pending INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_links (`key` TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
            }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN sourceFormat TEXT NOT NULL DEFAULT 'epub'")
                db.execSQL("ALTER TABLE books ADD COLUMN sourceFingerprint TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE books ADD COLUMN lastReadProgress REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE books ADD COLUMN totalReadingSeconds REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE books ADD COLUMN category TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE books ADD COLUMN series TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE books ADD COLUMN tagsText TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE books SET sourceFingerprint = fingerprint WHERE sourceFingerprint = ''")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_books_sourceFingerprint ON books(sourceFingerprint)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS word_lookup_records (
                        lookupKey TEXT NOT NULL PRIMARY KEY,
                        surfaceForm TEXT NOT NULL,
                        lemma TEXT,
                        reading TEXT,
                        language TEXT NOT NULL,
                        partOfSpeech TEXT,
                        definitionsText TEXT NOT NULL,
                        inflectionNote TEXT,
                        usageNote TEXT,
                        aiAnalysis TEXT,
                        aiProviderIdentifier TEXT,
                        sentenceContext TEXT,
                        sourceBookId TEXT,
                        sourceBookTitle TEXT,
                        providerIdentifier TEXT NOT NULL,
                        lookupCount INTEGER NOT NULL,
                        createdAtEpochMillis INTEGER NOT NULL,
                        lastLookedUpAtEpochMillis INTEGER NOT NULL,
                        isFavorite INTEGER NOT NULL,
                        isInHistory INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_word_lookup_records_lastLookedUpAtEpochMillis ON word_lookup_records(lastLookedUpAtEpochMillis)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS translation_favorites (
                        favoriteKey TEXT NOT NULL PRIMARY KEY,
                        sourceText TEXT NOT NULL,
                        translatedText TEXT NOT NULL,
                        sourceLanguage TEXT NOT NULL,
                        targetLanguage TEXT NOT NULL,
                        providerIdentifier TEXT NOT NULL,
                        bookId TEXT,
                        bookTitle TEXT,
                        locatorJson TEXT,
                        createdAtEpochMillis INTEGER NOT NULL,
                        updatedAtEpochMillis INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_translation_favorites_updatedAtEpochMillis ON translation_favorites(updatedAtEpochMillis)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS reading_bookmarks (
                        id TEXT NOT NULL PRIMARY KEY,
                        bookmarkKey TEXT NOT NULL,
                        bookId TEXT NOT NULL,
                        bookTitle TEXT NOT NULL,
                        locatorJson TEXT NOT NULL,
                        chapterTitle TEXT NOT NULL,
                        excerpt TEXT,
                        progress REAL NOT NULL,
                        createdAtEpochMillis INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_reading_bookmarks_bookId ON reading_bookmarks(bookId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_reading_bookmarks_bookmarkKey ON reading_bookmarks(bookmarkKey)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS reading_annotations (
                        id TEXT NOT NULL PRIMARY KEY,
                        annotationKey TEXT NOT NULL,
                        bookId TEXT NOT NULL,
                        bookTitle TEXT NOT NULL,
                        locatorJson TEXT NOT NULL,
                        selectedText TEXT NOT NULL,
                        noteText TEXT NOT NULL,
                        color TEXT NOT NULL,
                        chapterTitle TEXT NOT NULL,
                        progress REAL NOT NULL,
                        createdAtEpochMillis INTEGER NOT NULL,
                        updatedAtEpochMillis INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_reading_annotations_bookId ON reading_annotations(bookId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_reading_annotations_annotationKey ON reading_annotations(annotationKey)")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS translation_cache (
                        cacheKey TEXT NOT NULL PRIMARY KEY,
                        normalizedSourceText TEXT NOT NULL,
                        sourceLanguage TEXT NOT NULL,
                        targetLanguage TEXT NOT NULL,
                        serviceNamespace TEXT NOT NULL,
                        translatedText TEXT NOT NULL,
                        providerIdentifier TEXT NOT NULL,
                        createdAtEpochMillis INTEGER NOT NULL,
                        lastAccessedAtEpochMillis INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_translation_cache_serviceNamespace ON translation_cache(serviceNamespace)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_translation_cache_lastAccessedAtEpochMillis ON translation_cache(lastAccessedAtEpochMillis)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Book-scoped learning and reader records are deleted explicitly
                // by the repository. Indexes keep that cleanup bounded for large
                // local libraries without changing the imported book bytes.
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_word_lookup_records_sourceBookId " +
                        "ON word_lookup_records(sourceBookId)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_translation_favorites_bookId " +
                        "ON translation_favorites(bookId)"
                )
            }
        }

        /**
         * 2.10.0 R3 地基: nine new tables (notes/R3-schema.md 第 1-9 节), nothing existing changes. The
         * statements are the ones Room writes into 12.json; `LearningAISchemaTest` compares them with it.
         */
        internal val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_11_12_STATEMENTS.forEach(db::execSQL)
            }
        }

        internal val MIGRATION_11_12_STATEMENTS: List<String> = listOf(
            "CREATE TABLE IF NOT EXISTS `read_sentences` (`id` TEXT NOT NULL, `sentenceKey` TEXT NOT NULL, `bookId` TEXT, " +
                "`bookTitle` TEXT, `sourceKind` TEXT NOT NULL, `origin` TEXT NOT NULL, `sourceText` TEXT NOT NULL, " +
                "`translatedText` TEXT NOT NULL, `sourceLanguage` TEXT NOT NULL, `targetLanguage` TEXT NOT NULL, " +
                "`providerIdentifier` TEXT NOT NULL, `locatorJson` TEXT, `pageIndex` INTEGER, `regionJson` TEXT, " +
                "`cropFileName` TEXT, `firstReadAtEpochMillis` INTEGER NOT NULL, `lastReadAtEpochMillis` INTEGER NOT NULL, " +
                "`seenCount` INTEGER NOT NULL, `unknownOrigin` INTEGER NOT NULL, `organizedAtEpochMillis` INTEGER, PRIMARY KEY(`id`))",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_read_sentences_sentenceKey` ON `read_sentences` (`sentenceKey`)",
            "CREATE INDEX IF NOT EXISTS `index_read_sentences_bookId` ON `read_sentences` (`bookId`)",
            "CREATE INDEX IF NOT EXISTS `index_read_sentences_organizedAtEpochMillis_firstReadAtEpochMillis` ON `read_sentences` (`organizedAtEpochMillis`, `firstReadAtEpochMillis`)",
            "CREATE TABLE IF NOT EXISTS `learning_items` (`id` TEXT NOT NULL, `itemKey` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                "`language` TEXT NOT NULL, `canonical` TEXT NOT NULL, `surface` TEXT NOT NULL, `reading` TEXT, " +
                "`meaning` TEXT NOT NULL, `level` TEXT, `levelSource` TEXT, `dictConfirmed` INTEGER NOT NULL, " +
                "`isHomograph` INTEGER NOT NULL, `status` TEXT NOT NULL, `lookupKey` TEXT, `grammarNoteIdsJson` TEXT, " +
                "`sourceCount` INTEGER NOT NULL, `createdAtEpochMillis` INTEGER NOT NULL, `updatedAtEpochMillis` INTEGER NOT NULL, " +
                "PRIMARY KEY(`id`))",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_learning_items_itemKey` ON `learning_items` (`itemKey`)",
            "CREATE INDEX IF NOT EXISTS `index_learning_items_kind_status` ON `learning_items` (`kind`, `status`)",
            "CREATE INDEX IF NOT EXISTS `index_learning_items_kind_level` ON `learning_items` (`kind`, `level`)",
            "CREATE TABLE IF NOT EXISTS `learning_item_sources` (`id` TEXT NOT NULL, `itemKey` TEXT NOT NULL, " +
                "`sentenceKey` TEXT NOT NULL, `fragment` TEXT NOT NULL, `senseNote` TEXT NOT NULL, " +
                "`createdAtEpochMillis` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_learning_item_sources_itemKey_sentenceKey` ON `learning_item_sources` (`itemKey`, `sentenceKey`)",
            "CREATE INDEX IF NOT EXISTS `index_learning_item_sources_sentenceKey` ON `learning_item_sources` (`sentenceKey`)",
            "CREATE TABLE IF NOT EXISTS `grammar_level_cache` (`grammarKey` TEXT NOT NULL, `level` TEXT NOT NULL, " +
                "`source` TEXT NOT NULL, `model` TEXT, `estimatedAtEpochMillis` INTEGER NOT NULL, PRIMARY KEY(`grammarKey`))",
            "CREATE TABLE IF NOT EXISTS `quiz_sets` (`id` TEXT NOT NULL, `createdAtEpochMillis` INTEGER NOT NULL, " +
                "`scopeJson` TEXT NOT NULL, `status` TEXT NOT NULL, `questionCount` INTEGER NOT NULL, `prepared` INTEGER NOT NULL, " +
                "`providerId` TEXT, `model` TEXT, `finishedAtEpochMillis` INTEGER, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `quiz_questions` (`id` TEXT NOT NULL, `setId` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                "`type` TEXT NOT NULL, `itemKey` TEXT, `sentenceKey` TEXT, `payloadJson` TEXT NOT NULL, " +
                "`questionHash` TEXT NOT NULL, `status` TEXT NOT NULL, `createdAtEpochMillis` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE INDEX IF NOT EXISTS `index_quiz_questions_setId` ON `quiz_questions` (`setId`)",
            "CREATE INDEX IF NOT EXISTS `index_quiz_questions_questionHash` ON `quiz_questions` (`questionHash`)",
            "CREATE TABLE IF NOT EXISTS `quiz_answers` (`id` TEXT NOT NULL, `questionId` TEXT NOT NULL, `setId` TEXT NOT NULL, " +
                "`answeredAtEpochMillis` INTEGER NOT NULL, `correct` INTEGER NOT NULL, `usedHint` INTEGER NOT NULL, " +
                "`grade` TEXT NOT NULL, `chosenJson` TEXT, `elapsedMs` INTEGER, `explanationText` TEXT, `explanationNote` TEXT, " +
                "PRIMARY KEY(`id`))",
            "CREATE INDEX IF NOT EXISTS `index_quiz_answers_questionId` ON `quiz_answers` (`questionId`)",
            "CREATE INDEX IF NOT EXISTS `index_quiz_answers_setId` ON `quiz_answers` (`setId`)",
            "CREATE TABLE IF NOT EXISTS `fsrs_states` (`stateKey` TEXT NOT NULL, `itemKind` TEXT NOT NULL, `itemKey` TEXT NOT NULL, " +
                "`state` TEXT NOT NULL, `step` INTEGER, `stability` REAL, `difficulty` REAL, `dueAtEpochMillis` INTEGER NOT NULL, " +
                "`lastReviewAtEpochMillis` INTEGER, `reps` INTEGER NOT NULL, `lapses` INTEGER NOT NULL, " +
                "`migratedFromLegacy` INTEGER NOT NULL, `updatedAtEpochMillis` INTEGER NOT NULL, PRIMARY KEY(`stateKey`))",
            "CREATE INDEX IF NOT EXISTS `index_fsrs_states_itemKind_dueAtEpochMillis` ON `fsrs_states` (`itemKind`, `dueAtEpochMillis`)",
            "CREATE TABLE IF NOT EXISTS `learning_tasks` (`id` TEXT NOT NULL, `kind` TEXT NOT NULL, `dedupeKey` TEXT NOT NULL, " +
                "`payloadJson` TEXT NOT NULL, `auto` INTEGER NOT NULL, `state` TEXT NOT NULL, `attempts` INTEGER NOT NULL, " +
                "`lastError` TEXT, `createdAtEpochMillis` INTEGER NOT NULL, `updatedAtEpochMillis` INTEGER NOT NULL, " +
                "`startedAtEpochMillis` INTEGER, `finishedAtEpochMillis` INTEGER, PRIMARY KEY(`id`))",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_learning_tasks_dedupeKey` ON `learning_tasks` (`dedupeKey`)"
        )

        /** 2.7.0: encounters of words, and review state plus comic source for saved translations. */
        /**
         * 2.9.0 AI 用量: two new tables, nothing else changes. The statements are
         * the ones Room writes into 11.json for the entities, so the schema check on
         * opening finds no difference.
         */
        internal val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ai_usage_daily` (`day` TEXT NOT NULL, `providerId` TEXT NOT NULL, " +
                        "`providerName` TEXT NOT NULL, `model` TEXT NOT NULL, `feature` TEXT NOT NULL, " +
                        "`requests` INTEGER NOT NULL, `failures` INTEGER NOT NULL, `estimatedRequests` INTEGER NOT NULL, " +
                        "`inputTokens` INTEGER NOT NULL, `cachedInputTokens` INTEGER NOT NULL, " +
                        "`outputTokens` INTEGER NOT NULL, `reasoningTokens` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`day`, `providerId`, `model`, `feature`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ai_usage_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`timeMillis` INTEGER NOT NULL, `day` TEXT NOT NULL, `providerId` TEXT NOT NULL, " +
                        "`providerName` TEXT NOT NULL, `model` TEXT NOT NULL, `feature` TEXT NOT NULL, " +
                        "`inputTokens` INTEGER NOT NULL, `cachedInputTokens` INTEGER, `outputTokens` INTEGER NOT NULL, " +
                        "`reasoningTokens` INTEGER, `estimated` INTEGER NOT NULL, `success` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ai_usage_events_timeMillis` ON `ai_usage_events` (`timeMillis`)")
            }
        }

        internal val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `word_encounters` (`id` TEXT NOT NULL, `encounterKey` TEXT NOT NULL, " +
                        "`lookupKey` TEXT NOT NULL, `bookId` TEXT, `bookTitle` TEXT, `sourceKind` TEXT NOT NULL, " +
                        "`isSoundEffect` INTEGER NOT NULL, `sentence` TEXT, `translation` TEXT, `locatorJson` TEXT, " +
                        "`pageIndex` INTEGER, `regionJson` TEXT, `cropFileName` TEXT, " +
                        "`firstSeenAtEpochMillis` INTEGER NOT NULL, `lastSeenAtEpochMillis` INTEGER NOT NULL, " +
                        "`seenCount` INTEGER NOT NULL, `surface` TEXT, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_word_encounters_encounterKey` ON `word_encounters` (`encounterKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_word_encounters_lookupKey` ON `word_encounters` (`lookupKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_word_encounters_bookId` ON `word_encounters` (`bookId`)")
                db.execSQL("ALTER TABLE translation_favorites ADD COLUMN reviewJson TEXT")
                db.execSQL("ALTER TABLE translation_favorites ADD COLUMN sourceKind TEXT NOT NULL DEFAULT 'book'")
                db.execSQL("ALTER TABLE translation_favorites ADD COLUMN pageIndex INTEGER")
                db.execSQL("ALTER TABLE translation_favorites ADD COLUMN regionJson TEXT")
                db.execSQL("ALTER TABLE translation_favorites ADD COLUMN cropFileName TEXT")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN activityJson TEXT")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS grammar_notes (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, sentence TEXT NOT NULL, explanation TEXT NOT NULL, language TEXT NOT NULL, tags TEXT NOT NULL, bookId TEXT, bookTitle TEXT, locatorJson TEXT, updatedAt INTEGER NOT NULL)")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE translation_favorites ADD COLUMN practiceJson TEXT")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE word_lookup_records ADD COLUMN reviewJson TEXT")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE reading_annotations ADD COLUMN geometryJson TEXT"
                )
            }
        }
    }
}
