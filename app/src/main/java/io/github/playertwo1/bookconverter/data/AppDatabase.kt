package io.github.playertwo1.bookconverter.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(indices = [Index(value = ["sha256"], unique = true)])
data class Book(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val author: String?,
    val language: String?,
    val format: String, // "EPUB" in the V1; MOBI/AZW3 arrive in D1
    val sha256: String,
    val privatePath: String, // app-private copy; the picked URI is not kept
    val sourceName: String,
    val sizeBytes: Long,
    val importedAt: Long,
    val seriesId: Long? = null,
    val isbn: String? = null,
    val publisher: String? = null,
    val publishedDate: String? = null,
    val summary: String? = null,
    val seriesPosition: String? = null,
    val openLibraryKey: String? = null,
    val wikidataQid: String? = null,
    val hardcoverId: String? = null,
    val metadataSourcesJson: String? = null,
    val charactersJson: String? = null,
    val locationsJson: String? = null,
    val coverPath: String? = null,
    val coverSource: String? = null,
    val enrichmentStatus: String = "LOCAL_ONLY",
    val metadataRevision: Int = 1,
    val fieldSourcesJson: String? = null,
    val pendingReviewJson: String? = null,
    val titleIsProvisional: Boolean = false,
)

@Dao
interface BookDao {
    @Query("SELECT * FROM Book ORDER BY importedAt DESC")
    fun all(): Flow<List<Book>>

    @Query("SELECT * FROM Book WHERE id = :id")
    suspend fun byId(id: Long): Book?

    @Query("SELECT * FROM Book WHERE id = :id")
    fun observeById(id: Long): Flow<Book?>

    @Query("SELECT * FROM Book WHERE sha256 = :sha256")
    suspend fun bySha(sha256: String): Book?

    @Insert
    suspend fun insert(book: Book): Long

    @Update
    suspend fun updateBook(book: Book): Int

    @Transaction
    suspend fun updateMetadataIfUnchanged(expected: Book, transform: suspend (Book) -> Book?): Book? {
        val current = byId(expected.id) ?: return null
        if (current != expected) return null
        val updated = transform(current) ?: return null
        return updated.takeIf { updateBook(it) == 1 }
    }

    @Query("UPDATE Book SET seriesId = :seriesId WHERE id = :bookId")
    suspend fun setSeries(bookId: Long, seriesId: Long?)

    @Query("SELECT * FROM Book WHERE seriesId = :seriesId ORDER BY importedAt DESC")
    fun observeBySeries(seriesId: Long): Flow<List<Book>>

    @Query("SELECT * FROM Book WHERE seriesId = :seriesId ORDER BY importedAt DESC")
    suspend fun booksInSeries(seriesId: Long): List<Book>

    @Query("DELETE FROM Book WHERE id = :bookId")
    suspend fun deleteById(bookId: Long): Int
}

// Every version bump needs a Migration plus a step in MigrationTest; there is no destructive fallback on purpose.
@Database(
    entities = [
        Book::class,
        TranslationJob::class,
        TranslationChunk::class,
        Series::class,
        GlossaryEntry::class,
        SeriesMemoryEntry::class,
        TranslationCacheEntry::class,
        DriveUploadTask::class,
        BookAuthor::class,
    ],
    version = 16,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun books(): BookDao
    abstract fun translations(): TranslationDao
    abstract fun series(): SeriesDao
    abstract fun driveUploads(): DriveUploadDao
    abstract fun bookAuthors(): BookAuthorDao

    companion object {
        const val NAME = "bookconverter.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `TranslationJob` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `bookId` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `provider` TEXT NOT NULL,
                        `modelId` TEXT NOT NULL,
                        `effort` TEXT,
                        `tokenBudget` INTEGER,
                        `blockTotal` INTEGER NOT NULL,
                        `blockDone` INTEGER NOT NULL,
                        `inputTokens` INTEGER NOT NULL,
                        `outputTokens` INTEGER NOT NULL,
                        `failureReason` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`bookId`) REFERENCES `Book`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_TranslationJob_bookId` ON `TranslationJob` (`bookId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_TranslationJob_status` ON `TranslationJob` (`status`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `TranslationChunk` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `jobId` INTEGER NOT NULL,
                        `chunkIndex` INTEGER NOT NULL,
                        `spineIndex` INTEGER NOT NULL,
                        `startBlockIndex` INTEGER NOT NULL,
                        `endBlockIndex` INTEGER NOT NULL,
                        `blockCount` INTEGER NOT NULL,
                        `sourceText` TEXT NOT NULL,
                        `translatedText` TEXT,
                        `status` TEXT NOT NULL,
                        `attemptCount` INTEGER NOT NULL,
                        `inputTokens` INTEGER NOT NULL,
                        `outputTokens` INTEGER NOT NULL,
                        `errorMessage` TEXT,
                        `updatedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`jobId`) REFERENCES `TranslationJob`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_TranslationChunk_jobId_chunkIndex` ON `TranslationChunk` (`jobId`, `chunkIndex`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_TranslationChunk_jobId_status` ON `TranslationChunk` (`jobId`, `status`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `Series` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `styleNotes` TEXT NOT NULL,
                        `glossaryVersion` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `GlossaryEntry` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `seriesId` INTEGER NOT NULL,
                        `sourceTerm` TEXT NOT NULL,
                        `targetTerm` TEXT NOT NULL,
                        `notes` TEXT,
                        `updatedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`seriesId`) REFERENCES `Series`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_GlossaryEntry_seriesId` ON `GlossaryEntry` (`seriesId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_GlossaryEntry_seriesId_sourceTerm` ON `GlossaryEntry` (`seriesId`, `sourceTerm`)")

                db.execSQL("ALTER TABLE `Book` ADD COLUMN `seriesId` INTEGER DEFAULT NULL")

                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `seriesId` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `glossaryVersion` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `glossarySnapshot` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `styleNotesSnapshot` TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `SeriesMemoryEntry` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `seriesId` INTEGER NOT NULL,
                        `category` TEXT NOT NULL,
                        `sourceTerm` TEXT NOT NULL,
                        `targetTerm` TEXT NOT NULL,
                        `notes` TEXT,
                        `excerpt` TEXT NOT NULL,
                        `sourceBookTitle` TEXT NOT NULL,
                        `conflictWarning` TEXT,
                        `status` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`seriesId`) REFERENCES `Series`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_SeriesMemoryEntry_seriesId` ON `SeriesMemoryEntry` (`seriesId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_SeriesMemoryEntry_seriesId_status` ON `SeriesMemoryEntry` (`seriesId`, `status`)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `executionMode` TEXT NOT NULL DEFAULT 'SYNC'")
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `remoteBatchId` TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `Series` ADD COLUMN `author` TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `isbn` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `publisher` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `publishedDate` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `summary` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `seriesPosition` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `openLibraryKey` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `wikidataQid` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `hardcoverId` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `metadataSourcesJson` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `charactersJson` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `locationsJson` TEXT DEFAULT NULL")

                db.execSQL("ALTER TABLE `Series` ADD COLUMN `summary` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Series` ADD COLUMN `openLibraryKey` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Series` ADD COLUMN `wikidataQid` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Series` ADD COLUMN `hardcoverId` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Series` ADD COLUMN `metadataSourcesJson` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Series` ADD COLUMN `charactersJson` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Series` ADD COLUMN `locationsJson` TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `customInstructionsSnapshot` TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `TranslationCacheEntry` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `cacheKey` TEXT NOT NULL,
                        `bookId` INTEGER NOT NULL,
                        `sourceTextHash` TEXT NOT NULL,
                        `contextFingerprint` TEXT NOT NULL,
                        `translatedText` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`bookId`) REFERENCES `Book`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_TranslationCacheEntry_cacheKey` ON `TranslationCacheEntry` (`cacheKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_TranslationCacheEntry_bookId` ON `TranslationCacheEntry` (`bookId`)")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_TranslationCacheEntry_updatedAt` ON `TranslationCacheEntry` (`updatedAt`)")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `TranslationCacheEntry` ADD COLUMN `byteSize` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `TranslationCacheEntry` SET `byteSize` = LENGTH(CAST(`translatedText` AS BLOB))")
                db.execSQL("DROP INDEX IF EXISTS `index_TranslationCacheEntry_updatedAt`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_TranslationCacheEntry_updatedAt_id_byteSize` " +
                        "ON `TranslationCacheEntry` (`updatedAt`, `id`, `byteSize`)",
                )
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `useSlidingWindowContext` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `slidingWindowParagraphLimit` INTEGER NOT NULL DEFAULT 3")
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `DriveUploadTask` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `jobId` INTEGER NOT NULL,
                        `bookId` INTEGER NOT NULL,
                        `bookTitle` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `outputRevisionKey` TEXT NOT NULL,
                        `accountEmail` TEXT NOT NULL,
                        `targetFolderId` TEXT NOT NULL,
                        `targetFolderName` TEXT NOT NULL,
                        `remoteFileId` TEXT,
                        `status` TEXT NOT NULL,
                        `attemptCount` INTEGER NOT NULL,
                        `lastError` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`jobId`) REFERENCES `TranslationJob`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_DriveUploadTask_accountEmail_jobId_outputRevisionKey` " +
                        "ON `DriveUploadTask` (`accountEmail`, `jobId`, `outputRevisionKey`)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_DriveUploadTask_jobId` ON `DriveUploadTask` (`jobId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_DriveUploadTask_status` ON `DriveUploadTask` (`status`)")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `BookAuthor` (
                        `bookId` INTEGER NOT NULL,
                        `authorOrder` INTEGER NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `normalizedName` TEXT NOT NULL,
                        PRIMARY KEY(`bookId`, `authorOrder`),
                        FOREIGN KEY(`bookId`) REFERENCES `Book`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_BookAuthor_normalizedName` ON `BookAuthor` (`normalizedName`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_BookAuthor_bookId` ON `BookAuthor` (`bookId`)")

                db.execSQL("ALTER TABLE `Book` ADD COLUMN `coverPath` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `coverSource` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `enrichmentStatus` TEXT NOT NULL DEFAULT 'LOCAL_ONLY'")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `metadataRevision` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `fieldSourcesJson` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `pendingReviewJson` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `Book` ADD COLUMN `titleIsProvisional` INTEGER NOT NULL DEFAULT 0")

                db.query("SELECT `id`, `author` FROM `Book` WHERE `author` IS NOT NULL AND TRIM(`author`) != ''").use { cursor ->
                    while (cursor.moveToNext()) {
                        val bookId = cursor.getLong(0)
                        val rawAuthor = cursor.getString(1)?.trim().orEmpty()
                        if (rawAuthor.isNotEmpty()) {
                            db.execSQL(
                                "INSERT OR IGNORE INTO `BookAuthor` (`bookId`, `authorOrder`, `displayName`, `normalizedName`) VALUES (?, 0, ?, ?)",
                                arrayOf<Any>(bookId, rawAuthor, normalizeAuthorName(rawAuthor)),
                            )
                        }
                    }
                }
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `costBudget` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `pricingCurrency` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `inputPricePerMillion` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `outputPricePerMillion` REAL DEFAULT NULL")
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `temperature` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `TranslationJob` ADD COLUMN `topP` REAL DEFAULT NULL")
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, NAME)
                .addMigrations(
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
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16,
                )
                .build()
                .also { instance = it }
        }

        fun closeInstance() {
            synchronized(this) {
                instance?.close()
                instance = null
            }
        }
    }
}
