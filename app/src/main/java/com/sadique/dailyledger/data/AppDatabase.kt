package com.sadique.dailyledger.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.sadique.dailyledger.security.DatabaseEncryption
import com.sadique.dailyledger.security.EncryptedOpenHelperFactory

@Database(
    entities = [
        PaymentProofEntity::class, PaymentProofChunkEntity::class,
        AiLearningEntity::class,
        ProfileBackupEntity::class,
        TransactionEntity::class,
        LoanEntity::class,
        LoanPaymentEntity::class,
        CommitteeEntity::class,
        CommitteePaymentEntity::class,
        CommitteeReceiptEntity::class,
        CommitteeMemberEntity::class,
        OrganizerCircleEntity::class,
        OrganizerMemberEntity::class,
        OrganizerCollectionEntity::class,
        OrganizerPayoutEntity::class,
        SavingEntity::class,
        CreditPurchaseEntity::class,
        CreditPaymentEntity::class,
        LedgerCycleEntity::class,
        LedgerArchiveEntity::class,
    ],
    version = 12,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    internal var backupContext: Context? = null
    abstract fun ledgerDao(): LedgerDao

    companion object {
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Archives now store the net money lent that their closing balance
                // already includes. Older rows keep 0 here; restore reconciles them
                // from the loan entries instead of guessing in a migration.
                val exists = db.query("PRAGMA table_info(ledger_archives)").use { cursor ->
                    val column = cursor.getColumnIndexOrThrow("name"); var found = false
                    while (cursor.moveToNext()) if (cursor.getString(column) == "lentNetMinor") found = true
                    found
                }
                if (!exists) db.execSQL("ALTER TABLE ledger_archives ADD COLUMN lentNetMinor INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS payment_proofs (id TEXT NOT NULL, ownerId TEXT NOT NULL, paymentId TEXT NOT NULL, kind TEXT NOT NULL, mimeType TEXT NOT NULL, data TEXT NOT NULL, sizeBytes INTEGER NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE TABLE IF NOT EXISTS payment_proof_chunks (proofId TEXT NOT NULL, part INTEGER NOT NULL, ownerId TEXT NOT NULL, data TEXT NOT NULL, PRIMARY KEY(proofId,part))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_payment_proof_chunks_ownerId ON payment_proof_chunks(ownerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_payment_proofs_ownerId ON payment_proofs(ownerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_payment_proofs_paymentId ON payment_proofs(paymentId)")
            }
        }
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE committees ADD COLUMN shares INTEGER NOT NULL DEFAULT 1")
                db.execSQL("CREATE TABLE IF NOT EXISTS committee_receipts (id TEXT NOT NULL, ownerId TEXT NOT NULL, committeeId TEXT NOT NULL, amountMinor INTEGER NOT NULL, date TEXT, note TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_committee_receipts_ownerId ON committee_receipts(ownerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_committee_receipts_committeeId ON committee_receipts(committeeId)")
                db.execSQL("INSERT INTO committee_receipts (id, ownerId, committeeId, amountMinor, date, note, createdAt) SELECT id || '-payout', ownerId, id, monthlyAmountMinor * totalInstallments, NULL, 'Earlier received status', createdAt FROM committees WHERE received = 1")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE loans ADD COLUMN phone TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE loans ADD COLUMN whatsapp TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE loan_payments ADD COLUMN method TEXT NOT NULL DEFAULT 'Cash'")
                db.execSQL("ALTER TABLE committees ADD COLUMN organizerPhone TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE committees ADD COLUMN memberSchedule TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE committee_payments ADD COLUMN method TEXT NOT NULL DEFAULT 'Cash'")
                db.execSQL("ALTER TABLE committee_receipts ADD COLUMN method TEXT NOT NULL DEFAULT 'Cash'")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS committee_members (
                        id TEXT NOT NULL,
                        ownerId TEXT NOT NULL,
                        committeeId TEXT NOT NULL,
                        name TEXT NOT NULL,
                        phone TEXT NOT NULL DEFAULT '',
                        whatsapp TEXT NOT NULL DEFAULT '',
                        turnNumber INTEGER NOT NULL,
                        turnMonth TEXT NOT NULL,
                        isMe INTEGER NOT NULL DEFAULT 0,
                        received INTEGER NOT NULL DEFAULT 0,
                        receivedDate TEXT,
                        note TEXT NOT NULL DEFAULT '',
                        createdAt INTEGER NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_committee_members_ownerId ON committee_members(ownerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_committee_members_committeeId ON committee_members(committeeId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_committee_members_turnMonth ON committee_members(turnMonth)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS credit_purchases (
                        id TEXT NOT NULL,
                        ownerId TEXT NOT NULL,
                        creditor TEXT NOT NULL,
                        item TEXT NOT NULL,
                        amountMinor INTEGER NOT NULL,
                        category TEXT NOT NULL,
                        purchaseDate TEXT NOT NULL,
                        dueDate TEXT,
                        note TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        closed INTEGER NOT NULL DEFAULT 0,
                        phone TEXT NOT NULL DEFAULT '',
                        whatsapp TEXT NOT NULL DEFAULT '',
                        PRIMARY KEY(id)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_credit_purchases_ownerId ON credit_purchases(ownerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_credit_purchases_purchaseDate ON credit_purchases(purchaseDate)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_credit_purchases_dueDate ON credit_purchases(dueDate)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS credit_payments (
                        id TEXT NOT NULL,
                        ownerId TEXT NOT NULL,
                        creditId TEXT NOT NULL,
                        amountMinor INTEGER NOT NULL,
                        date TEXT NOT NULL,
                        note TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        method TEXT NOT NULL DEFAULT 'Cash',
                        PRIMARY KEY(id)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_credit_payments_ownerId ON credit_payments(ownerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_credit_payments_creditId ON credit_payments(creditId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_credit_payments_date ON credit_payments(date)")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS ledger_cycles (ownerId TEXT NOT NULL, startAt INTEGER NOT NULL, openingBalanceMinor INTEGER NOT NULL, PRIMARY KEY(ownerId))")
                db.execSQL("CREATE TABLE IF NOT EXISTS ledger_archives (id TEXT NOT NULL, ownerId TEXT NOT NULL, archiveKey TEXT NOT NULL, label TEXT NOT NULL, startAt INTEGER NOT NULL, endAt INTEGER NOT NULL, salaryMinor INTEGER NOT NULL, otherIncomeMinor INTEGER NOT NULL, expensesMinor INTEGER NOT NULL, committeeMinor INTEGER NOT NULL, savingsMinor INTEGER NOT NULL, openingBalanceMinor INTEGER NOT NULL, closingBalanceMinor INTEGER NOT NULL, archivedAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_ledger_archives_ownerId_archiveKey ON ledger_archives(ownerId, archiveKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_ledger_archives_ownerId ON ledger_archives(ownerId)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE committees ADD COLUMN sharesHalfUnits INTEGER NOT NULL DEFAULT 2")
                db.execSQL("UPDATE committees SET sharesHalfUnits = shares * 2")
                db.execSQL("ALTER TABLE committee_members ADD COLUMN shareHalfUnits INTEGER NOT NULL DEFAULT 2")
                db.execSQL("ALTER TABLE committee_receipts ADD COLUMN memberId TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE TABLE IF NOT EXISTS organizer_circles (id TEXT NOT NULL PRIMARY KEY, ownerId TEXT NOT NULL, name TEXT NOT NULL, fullMonthlyMinor INTEGER NOT NULL, totalSlots INTEGER NOT NULL, startMonth TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_organizer_circles_ownerId ON organizer_circles(ownerId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS organizer_members (id TEXT NOT NULL PRIMARY KEY, ownerId TEXT NOT NULL, circleId TEXT NOT NULL, name TEXT NOT NULL, phone TEXT NOT NULL, whatsapp TEXT NOT NULL, halfUnits INTEGER NOT NULL, turnNumber INTEGER NOT NULL, createdAt INTEGER NOT NULL, drawMethod TEXT NOT NULL, drawnAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_organizer_members_ownerId ON organizer_members(ownerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_organizer_members_circleId ON organizer_members(circleId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS organizer_collections (id TEXT NOT NULL PRIMARY KEY, ownerId TEXT NOT NULL, circleId TEXT NOT NULL, memberId TEXT NOT NULL, month TEXT NOT NULL, amountMinor INTEGER NOT NULL, date TEXT NOT NULL, method TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_organizer_collections_ownerId ON organizer_collections(ownerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_organizer_collections_circleId ON organizer_collections(circleId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_organizer_collections_memberId ON organizer_collections(memberId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS organizer_payouts (id TEXT NOT NULL PRIMARY KEY, ownerId TEXT NOT NULL, circleId TEXT NOT NULL, memberId TEXT NOT NULL, turnNumber INTEGER NOT NULL, amountMinor INTEGER NOT NULL, date TEXT NOT NULL, method TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_organizer_payouts_ownerId ON organizer_payouts(ownerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_organizer_payouts_circleId ON organizer_payouts(circleId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_organizer_payouts_memberId ON organizer_payouts(memberId)")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                listOf("account TEXT NOT NULL DEFAULT 'Cash'", "quantity TEXT NOT NULL DEFAULT ''", "unit TEXT NOT NULL DEFAULT ''",
                    "unitPriceMinor INTEGER NOT NULL DEFAULT 0", "refundOf TEXT NOT NULL DEFAULT ''", "privateEntry INTEGER NOT NULL DEFAULT 0").forEach {
                    val name=it.substringBefore(' ')
                    val exists=db.query("PRAGMA table_info(transactions)").use { cursor ->
                        val column=cursor.getColumnIndexOrThrow("name"); var found=false
                        while(cursor.moveToNext())if(cursor.getString(column)==name)found=true
                        found
                    }
                    if(!exists)db.execSQL("ALTER TABLE transactions ADD COLUMN $it")
                }
            }
        }
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS profile_backup (ownerId TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(ownerId))")
            }
        }
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS ai_learning (ownerId TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(ownerId))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transactions_owner_date_created ON transactions(ownerId, date DESC, createdAt DESC)")
            }
        }

        @Volatile private var INSTANCE: AppDatabase? = null

        fun get(context: Context): AppDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: run {
                val file = context.getDatabasePath("daily-ledger.db")
                val password = DatabaseEncryption.password(context.applicationContext, file)
                DatabaseEncryption.migrate(file, password)
                Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "daily-ledger.db")
                    .openHelperFactory(EncryptedOpenHelperFactory(password))
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)
                    .build().also { it.backupContext = context.applicationContext; INSTANCE = it }
            }
        }
    }
}
