package com.pp.payspeak.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.pp.payspeak.model.AnnouncedPayment
import com.pp.payspeak.model.CapturedMessage
import com.pp.payspeak.model.PendingFeedbackReport
import kotlinx.coroutines.flow.Flow

@Dao
interface AnnouncedPaymentDao {
    @Insert
    suspend fun insertAnnouncedPayment(payment: AnnouncedPayment)

    @Query("SELECT * FROM announced_payments WHERE timestamp > :sinceTimeMillis ORDER BY timestamp DESC")
    suspend fun getRecentPayments(sinceTimeMillis: Long): List<AnnouncedPayment>

    @Query("SELECT * FROM announced_payments WHERE reportedFalse = 0 ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecentPayments(limit: Int): Flow<List<AnnouncedPayment>>

    @Query("SELECT * FROM announced_payments WHERE reportedFalse = 0 ORDER BY timestamp DESC")
    fun observeAllPayments(): Flow<List<AnnouncedPayment>>

    @Query("SELECT * FROM announced_payments WHERE reportedFalse = 0 AND timestamp >= :startMs AND timestamp < :endMs ORDER BY timestamp DESC")
    fun observePaymentsInRange(startMs: Long, endMs: Long): Flow<List<AnnouncedPayment>>

    @Query("SELECT * FROM announced_payments WHERE reportedFalse = 0 ORDER BY timestamp DESC LIMIT 1")
    fun observeLastPayment(): Flow<AnnouncedPayment?>

    @Query("SELECT * FROM announced_payments WHERE reportedFalse = 0 ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLastPaymentSnapshot(): AnnouncedPayment?

    @Query(
        "SELECT * FROM announced_payments WHERE reportedFalse = 0 AND amount = :amount " +
            "AND transactionType = :txnType AND currency = :currency AND source = 'SMS' AND timestamp >= :sinceMs " +
            "ORDER BY timestamp DESC LIMIT 1"
    )
    suspend fun findRecentSmsForUpgrade(
        amount: Long,
        txnType: String,
        sinceMs: Long,
        currency: String = "INR"
    ): AnnouncedPayment?

    @Query(
        "UPDATE announced_payments SET appName = :appName, sender = :sender, rawText = :rawText, " +
            "source = 'NOTIFICATION', sourceIdentifier = :sourceIdentifier, sourcePackage = :sourcePackage, " +
            "confidence = :confidence, currency = :currency WHERE id = :id"
    )
    suspend fun upgradeSmsToNotification(
        id: Long,
        appName: String,
        sender: String,
        rawText: String,
        sourceIdentifier: String,
        sourcePackage: String,
        confidence: Float,
        currency: String = "INR"
    )

    @Query("SELECT COALESCE(SUM(amount), 0) FROM announced_payments WHERE timestamp >= :startOfDayMs AND reportedFalse = 0 AND transactionType = 'CREDIT' AND currency = 'INR'")
    suspend fun getTodayCreditTotalPaiseSnapshot(startOfDayMs: Long): Long

    @Query("SELECT COUNT(*) FROM announced_payments WHERE timestamp >= :startOfDayMs AND reportedFalse = 0 AND transactionType = 'CREDIT' AND currency = 'INR'")
    suspend fun getTodayCreditCountSnapshot(startOfDayMs: Long): Int

    @Query("SELECT COALESCE(SUM(amount), 0) FROM announced_payments WHERE timestamp >= :startOfDayMs AND reportedFalse = 0 AND transactionType = 'DEBIT' AND currency = 'INR'")
    suspend fun getTodayDebitTotalPaiseSnapshot(startOfDayMs: Long): Long

    @Query("SELECT COUNT(*) FROM announced_payments WHERE timestamp >= :startOfDayMs AND reportedFalse = 0 AND transactionType = 'DEBIT' AND currency = 'INR'")
    suspend fun getTodayDebitCountSnapshot(startOfDayMs: Long): Int

    @Query("SELECT COALESCE(SUM(amount), 0) FROM announced_payments WHERE timestamp >= :startOfDayMs AND reportedFalse = 0 AND transactionType = 'CREDIT' AND currency = 'INR'")
    fun observeTodayTotalPaise(startOfDayMs: Long): Flow<Long>

    @Query("SELECT COUNT(*) FROM announced_payments WHERE timestamp >= :startOfDayMs AND reportedFalse = 0 AND transactionType = 'CREDIT' AND currency = 'INR'")
    fun observeTodayCount(startOfDayMs: Long): Flow<Int>

    @Query("SELECT COALESCE(SUM(amount), 0) FROM announced_payments WHERE timestamp >= :startOfDayMs AND reportedFalse = 0 AND transactionType = 'DEBIT' AND currency = 'INR'")
    fun observeTodayDebitTotalPaise(startOfDayMs: Long): Flow<Long>

    @Query("SELECT COUNT(*) FROM announced_payments WHERE timestamp >= :startOfDayMs AND reportedFalse = 0 AND transactionType = 'DEBIT' AND currency = 'INR'")
    fun observeTodayDebitCount(startOfDayMs: Long): Flow<Int>

    @Query("SELECT COALESCE(SUM(amount), 0) FROM announced_payments WHERE timestamp >= :startMs AND timestamp < :endMs AND reportedFalse = 0 AND transactionType = 'CREDIT' AND currency = 'INR'")
    fun observeCreditTotalInRange(startMs: Long, endMs: Long): Flow<Long>

    @Query("SELECT COALESCE(SUM(amount), 0) FROM announced_payments WHERE timestamp >= :startMs AND timestamp < :endMs AND reportedFalse = 0 AND transactionType = 'DEBIT' AND currency = 'INR'")
    fun observeDebitTotalInRange(startMs: Long, endMs: Long): Flow<Long>

    @Query("SELECT COUNT(*) FROM announced_payments WHERE reportedFalse = 0")
    fun observeTotalCount(): Flow<Int>

    @Query("SELECT * FROM announced_payments WHERE reportedFalse = 0 ORDER BY timestamp DESC")
    suspend fun getAllPaymentsSnapshot(): List<AnnouncedPayment>

    @Query("UPDATE announced_payments SET reportedFalse = 1 WHERE id = :paymentId")
    suspend fun markReportedFalse(paymentId: Long)

    @Query("UPDATE announced_payments SET amount = :newAmountPaise WHERE id = :paymentId")
    suspend fun updateCorrectedAmount(paymentId: Long, newAmountPaise: Long)

    @Query("UPDATE announced_payments SET transactionType = :newType WHERE id = :paymentId")
    suspend fun updateTransactionType(paymentId: Long, newType: String)

    @Query("DELETE FROM announced_payments")
    suspend fun clearAllPayments()

    @Query("DELETE FROM announced_payments WHERE timestamp < :beforeTimeMillis")
    suspend fun deleteOldPayments(beforeTimeMillis: Long)

    @Query("SELECT COUNT(*) FROM announced_payments WHERE amount = :amount AND sender = :sender AND timestamp > :sinceTimeMillis")
    suspend fun countDuplicates(amount: Long, sender: String, sinceTimeMillis: Long): Int
}

@Dao
interface CapturedMessageDao {
    @Insert
    suspend fun insertCaptured(message: CapturedMessage)

    @Query("SELECT * FROM captured_messages ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecentCaptured(limit: Int = 50): Flow<List<CapturedMessage>>

    @Query("SELECT * FROM captured_messages ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentCaptured(limit: Int = 50): List<CapturedMessage>

    @Query("UPDATE captured_messages SET reportedMissed = 1 WHERE id = :messageId")
    suspend fun markReportedMissed(messageId: Long)

    @Query("DELETE FROM captured_messages WHERE id NOT IN (SELECT id FROM captured_messages ORDER BY timestamp DESC LIMIT :maxRows)")
    suspend fun pruneToMaxRows(maxRows: Int = 50)

    @Query("DELETE FROM captured_messages WHERE timestamp < :beforeTimeMillis")
    suspend fun deleteOlderThan(beforeTimeMillis: Long)
}

@Dao
interface PendingFeedbackDao {
    @Insert
    suspend fun insert(report: PendingFeedbackReport): Long

    @Query("SELECT * FROM pending_feedback_reports ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getPending(limit: Int = 25): List<PendingFeedbackReport>

    @Query("DELETE FROM pending_feedback_reports WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE pending_feedback_reports SET retryCount = retryCount + 1 WHERE id = :id")
    suspend fun incrementRetry(id: Long)

    @Query("DELETE FROM pending_feedback_reports WHERE retryCount >= :maxRetries")
    suspend fun dropExhausted(maxRetries: Int = 8)

    @Query("SELECT COUNT(*) FROM pending_feedback_reports")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM pending_feedback_reports")
    suspend fun getPendingCount(): Int

    @Query("DELETE FROM pending_feedback_reports WHERE subReason LIKE 'AUTO_%'")
    suspend fun deleteAutoTelemetryReports()
}

@Database(
    entities = [
        AnnouncedPayment::class,
        CapturedMessage::class,
        PendingFeedbackReport::class
    ],
    version = 4
)
abstract class PaySpeakDatabase : RoomDatabase() {
    abstract fun announcedPaymentDao(): AnnouncedPaymentDao
    abstract fun capturedMessageDao(): CapturedMessageDao
    abstract fun pendingFeedbackDao(): PendingFeedbackDao

    companion object {
        @Volatile
        private var INSTANCE: PaySpeakDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE announced_payments ADD COLUMN rawText TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE announced_payments ADD COLUMN source TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE announced_payments ADD COLUMN sourceIdentifier TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE announced_payments ADD COLUMN confidence REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE announced_payments ADD COLUMN modelVersion TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE announced_payments ADD COLUMN reportedFalse INTEGER NOT NULL DEFAULT 0")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `captured_messages` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `rawText` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `sourceIdentifier` TEXT NOT NULL,
                        `appName` TEXT NOT NULL,
                        `rejectionReason` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `reportedMissed` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pending_feedback_reports` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `reportType` TEXT NOT NULL,
                        `subReason` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `sourceIdentifier` TEXT NOT NULL,
                        `appName` TEXT NOT NULL,
                        `scrubbedText` TEXT NOT NULL,
                        `detectedAmountPaise` INTEGER NOT NULL,
                        `expectedAmountPaise` INTEGER NOT NULL,
                        `expectedSender` TEXT NOT NULL,
                        `modelVersion` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `retryCount` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE announced_payments ADD COLUMN transactionType TEXT NOT NULL DEFAULT 'CREDIT'")
                db.execSQL("ALTER TABLE announced_payments ADD COLUMN sourcePackage TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE announced_payments ADD COLUMN currency TEXT NOT NULL DEFAULT 'INR'")
            }
        }

        fun getInstance(context: Context): PaySpeakDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    PaySpeakDatabase::class.java,
                    "payspeak_database"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
