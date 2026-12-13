package com.budgetpilot.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.budgetpilot.app.engine.AnalyticsEngine
import com.budgetpilot.app.engine.FinanceEngine
import com.budgetpilot.app.notifications.CardAlertParser
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

class BudgetPilotDbHelper(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "budgetpilot.db"
        private const val DB_VERSION = 9
        private val TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        @Volatile
        private var instance: BudgetPilotDbHelper? = null

        fun getInstance(context: Context): BudgetPilotDbHelper =
            instance ?: synchronized(this) {
                instance ?: BudgetPilotDbHelper(context).also { instance = it }
            }

        val defaultBudgets = listOf(
            CategoryBudget("Housing & Rent", 1800.0, "essential"),
            CategoryBudget("Utilities", 175.0, "essential"),
            CategoryBudget("Groceries", 450.0, "essential"),
            CategoryBudget("Transportation", 220.0, "essential"),
            CategoryBudget("Healthcare", 100.0, "essential"),
            CategoryBudget("Insurance", 150.0, "essential"),
            CategoryBudget("Dining Out", 220.0, "discretionary"),
            CategoryBudget("Delivery & Coffee", 100.0, "discretionary"),
            CategoryBudget("Shopping", 150.0, "discretionary"),
            CategoryBudget("Entertainment", 90.0, "discretionary"),
            CategoryBudget("Subscriptions", 65.0, "discretionary"),
            CategoryBudget("Travel & Rideshare", 80.0, "discretionary"),
            CategoryBudget("Personal Care", 60.0, "discretionary"),
            CategoryBudget("Other", 75.0, "discretionary"),
        )
    }

    private fun nowTs(): String = LocalDateTime.now().format(TS_FMT)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS profile (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                pay_type TEXT NOT NULL DEFAULT 'salary',
                gross_annual REAL NOT NULL DEFAULT 135000.0,
                hourly_rate REAL NOT NULL DEFAULT 64.9,
                hours_per_week REAL NOT NULL DEFAULT 40.0,
                pay_frequency TEXT NOT NULL DEFAULT 'biweekly',
                filing_status TEXT NOT NULL DEFAULT 'single',
                state TEXT NOT NULL DEFAULT 'CA',
                local_tax_pct REAL NOT NULL DEFAULT 0.0,
                retirement_401k_pct REAL NOT NULL DEFAULT 0.0,
                health_per_paycheck REAL NOT NULL DEFAULT 0.0,
                hsa_per_paycheck REAL NOT NULL DEFAULT 0.0,
                posttax_per_paycheck REAL NOT NULL DEFAULT 0.0,
                target_city TEXT NOT NULL DEFAULT 'California',
                candidate_rent REAL NOT NULL DEFAULT 1800.0,
                utilities_monthly REAL NOT NULL DEFAULT 175.0,
                non_rent_essentials REAL NOT NULL DEFAULT 800.0,
                extra_debt_payment REAL NOT NULL DEFAULT 1500.0,
                debt_strategy TEXT NOT NULL DEFAULT 'avalanche',
                annual_inflation_pct REAL NOT NULL DEFAULT 3.0,
                is_demo_data INTEGER NOT NULL DEFAULT 0
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS goals (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                target_amount REAL NOT NULL,
                saved_amount REAL NOT NULL DEFAULT 0.0,
                target_date TEXT NOT NULL
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS debts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                category TEXT NOT NULL DEFAULT 'Credit Card',
                balance REAL NOT NULL,
                apr REAL NOT NULL,
                min_payment REAL NOT NULL,
                due_day INTEGER NOT NULL DEFAULT 15
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS budgets (
                category TEXT PRIMARY KEY,
                monthly_limit REAL NOT NULL,
                kind TEXT NOT NULL DEFAULT 'discretionary'
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS transactions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                date TEXT NOT NULL,
                merchant TEXT NOT NULL,
                category TEXT NOT NULL,
                amount REAL NOT NULL,
                tx_type TEXT NOT NULL DEFAULT 'expense',
                source TEXT NOT NULL DEFAULT 'manual',
                notes TEXT NOT NULL DEFAULT ''
            );
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tx_date ON transactions(date DESC);")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS chat_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                model TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL,
                widget_json TEXT NOT NULL DEFAULT '',
                actions_applied TEXT NOT NULL DEFAULT '',
                artifacts_json TEXT NOT NULL DEFAULT ''
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS daily_summaries (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                summary_date TEXT NOT NULL,
                content TEXT NOT NULL,
                model TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS alert_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                message TEXT NOT NULL,
                priority TEXT NOT NULL DEFAULT 'default',
                source TEXT NOT NULL DEFAULT 'app',
                created_at TEXT NOT NULL
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS processed_alerts (
                dedup_key TEXT PRIMARY KEY,
                kind TEXT NOT NULL,
                summary TEXT NOT NULL,
                created_at TEXT NOT NULL
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
            """.trimIndent()
        )
        createMultiPlaidTables(db)

        seedCleanInitialState(db)
        seedDefaultSettings(db)
    }

    private fun createMultiPlaidTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS plaid_items (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                institution_name TEXT NOT NULL,
                item_type TEXT NOT NULL DEFAULT 'bank',
                access_token TEXT NOT NULL UNIQUE,
                cursor TEXT NOT NULL DEFAULT '',
                last_synced TEXT NOT NULL DEFAULT ''
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS investments (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_name TEXT NOT NULL,
                institution_name TEXT NOT NULL DEFAULT '',
                account_type TEXT NOT NULL DEFAULT 'brokerage',
                balance REAL NOT NULL DEFAULT 0.0,
                cost_basis REAL NOT NULL DEFAULT 0.0,
                holdings_count INTEGER NOT NULL DEFAULT 0,
                updated_at TEXT NOT NULL
            );
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.delete("transactions", "source = 'demo'", null)
            db.delete("debts", "name LIKE '%(Sample)%'", null)
            db.delete("daily_summaries", null, null)
            db.execSQL("UPDATE profile SET is_demo_data = 0 WHERE id = 1")
            db.execSQL(
                "UPDATE settings SET value = 'gemini-4-hydrogen' WHERE key = 'gemini_model' AND value IN ('gemini-2.5-flash', 'gemini-2.5-pro', 'gemini-2.0-flash', 'gemini-3.8-flash')"
            )
            seedDefaultSettings(db)
        }
        if (oldVersion < 3) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS goals (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    target_amount REAL NOT NULL,
                    saved_amount REAL NOT NULL DEFAULT 0.0,
                    target_date TEXT NOT NULL
                );
                """.trimIndent()
            )
            runCatching { db.execSQL("ALTER TABLE profile ADD COLUMN annual_inflation_pct REAL NOT NULL DEFAULT 3.0") }
            runCatching { db.execSQL("ALTER TABLE chat_messages ADD COLUMN widget_json TEXT NOT NULL DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE chat_messages ADD COLUMN actions_applied TEXT NOT NULL DEFAULT ''") }
        }
        if (oldVersion < 4) {
            createMultiPlaidTables(db)
            // Preserve existing Chase Plaid connection in plaid_items
            val tok = db.rawQuery("SELECT value FROM settings WHERE key = 'plaid_access_token'", null).use {
                if (it.moveToFirst()) it.getString(0).trim() else ""
            }
            if (tok.isNotBlank()) {
                val inst = db.rawQuery("SELECT value FROM settings WHERE key = 'plaid_institution_name'", null).use {
                    if (it.moveToFirst()) it.getString(0).trim().ifBlank { "Chase" } else "Chase"
                }
                val cur = db.rawQuery("SELECT value FROM settings WHERE key = 'plaid_cursor'", null).use {
                    if (it.moveToFirst()) it.getString(0).trim() else ""
                }
                db.execSQL(
                    "INSERT OR IGNORE INTO plaid_items (institution_name, item_type, access_token, cursor, last_synced) VALUES (?, 'bank', ?, ?, '')",
                    arrayOf(inst, tok, cur),
                )
            }
        }
        if (oldVersion < 5) {
            db.execSQL(
                "DELETE FROM debts WHERE LOWER(name) IN ('credit card 5238', 'credit card 4765', 'chase sapphire card', 'amex everyday card', 'personal consolidation loan', 'auto loan')"
            )
        }
        if (oldVersion < 6) {
            db.execSQL("DELETE FROM transactions WHERE source = 'email_alert' OR LOWER(notes) LIKE '%balance is%'")
            db.execSQL("UPDATE transactions SET merchant = 'Chase Interest / Fee' WHERE LOWER(TRIM(merchant)) = 'null' OR TRIM(merchant) = ''")
            db.delete("daily_summaries", null, null)
        }
        if (oldVersion < 7) {
            // Purge email-alert rows (including previously CDC-replicated ones) and deduplicate plaid vs server_cdc duplicates
            db.execSQL("DELETE FROM transactions WHERE source = 'email_alert' OR LOWER(notes) LIKE '%email alert%' OR LOWER(notes) LIKE '%balance is%'")
            db.execSQL(
                """
                DELETE FROM transactions
                WHERE id NOT IN (
                    SELECT MIN(id) FROM transactions
                    GROUP BY date, LOWER(TRIM(merchant)), ROUND(amount, 2), tx_type
                )
                """.trimIndent()
            )
            db.delete("daily_summaries", null, null)
        }
        if (oldVersion < 8) {
            // Move Daikoku server off colliding port 8765 to dedicated persistent port 8790
            db.execSQL(
                "UPDATE settings SET value = REPLACE(value, ':8765', ':8790') WHERE key = 'cdc_server_url' AND value LIKE '%:8765%'"
            )
            db.execSQL(
                "INSERT OR IGNORE INTO settings (key, value) VALUES ('cdc_server_url', '${ServerClient.DEFAULT_MAGIC_DNS_URL}')"
            )
            db.execSQL(
                "INSERT OR REPLACE INTO settings (key, value) VALUES ('cdc_enabled', '1')"
            )
        }
        if (oldVersion < 9) {
            runCatching {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN artifacts_json TEXT NOT NULL DEFAULT ''")
            }
        }
    }

    private fun seedDefaultSettings(db: SQLiteDatabase) {
        val defaults = mapOf(
            "gemini_api_key" to "",
            "gemini_model" to "gemini-4-hydrogen",
            "gemini_thinking_level" to "AUTO",
            "local_alerts_enabled" to "1",
            "alert_mode" to "every_purchase",
            "daily_summary_enabled" to "1",
            "plaid_env" to "production",
            "plaid_client_id" to "",
            "plaid_secret" to "",
            "plaid_access_token" to "",
            "plaid_link_token" to "",
            "plaid_cursor" to "",
            "plaid_institution_name" to "",
            "email_enabled" to "0",
            "email_imap_host" to "imap.gmail.com",
            "email_username" to "",
            "email_password" to "",
            "email_lookback_days" to "7",
            "email_sender_filter" to "chase,americanexpress,amex,capitalone,bankofamerica,citi,discover,wellsfargo,alerts",
        )
        for ((k, v) in defaults) {
            db.execSQL("INSERT OR IGNORE INTO settings (key, value) VALUES (?, ?)", arrayOf(k, v))
        }
    }

    private fun seedCleanInitialState(db: SQLiteDatabase) {
        // Real $135,000 CA Single biweekly salary — zero dummy debts or fake transactions
        val profCv = ContentValues().apply {
            put("id", 1)
            put("pay_type", "salary")
            put("gross_annual", 135000.0)
            put("hourly_rate", 64.9)
            put("hours_per_week", 40.0)
            put("pay_frequency", "biweekly")
            put("filing_status", "single")
            put("state", "CA")
            put("local_tax_pct", 0.0)
            put("retirement_401k_pct", 0.0)
            put("health_per_paycheck", 0.0)
            put("hsa_per_paycheck", 0.0)
            put("posttax_per_paycheck", 0.0)
            put("target_city", "California")
            put("candidate_rent", 1800.0)
            put("utilities_monthly", 175.0)
            put("non_rent_essentials", 800.0)
            put("extra_debt_payment", 1800.0)
            put("debt_strategy", "avalanche")
            put("is_demo_data", 0)
        }
        db.insertWithOnConflict("profile", null, profCv, SQLiteDatabase.CONFLICT_REPLACE)

        db.delete("budgets", null, null)
        for (b in defaultBudgets) {
            db.insert("budgets", null, ContentValues().apply {
                put("category", b.category)
                put("monthly_limit", b.monthlyLimit)
                put("kind", b.kind)
            })
        }
    }

    fun pruneLightweightCache(keepDays: Int = 35) {
        val cutoff = LocalDate.now().minusDays(keepDays.toLong()).toString()
        val db = writableDatabase
        db.delete("transactions", "date < ?", arrayOf(cutoff))
        db.execSQL("DELETE FROM alert_logs WHERE id NOT IN (SELECT id FROM alert_logs ORDER BY id DESC LIMIT 30)")
        db.execSQL("DELETE FROM daily_summaries WHERE id NOT IN (SELECT id FROM daily_summaries ORDER BY id DESC LIMIT 7)")
    }

    fun clearAllUserData() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("transactions", null, null)
            db.delete("debts", null, null)
            db.delete("chat_messages", null, null)
            db.delete("daily_summaries", null, null)
            db.delete("alert_logs", null, null)
            db.delete("processed_alerts", null, null)
            db.execSQL("UPDATE profile SET is_demo_data = 0 WHERE id = 1")
            db.execSQL("UPDATE settings SET value = '' WHERE key IN ('plaid_cursor')")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getProfile(): UserProfile {
        readableDatabase.rawQuery("SELECT * FROM profile WHERE id = 1", null).use { c ->
            if (!c.moveToFirst()) return UserProfile()
            return UserProfile(
                payType = c.getString(c.getColumnIndexOrThrow("pay_type")),
                grossAnnual = c.getDouble(c.getColumnIndexOrThrow("gross_annual")),
                hourlyRate = c.getDouble(c.getColumnIndexOrThrow("hourly_rate")),
                hoursPerWeek = c.getDouble(c.getColumnIndexOrThrow("hours_per_week")),
                payFrequency = c.getString(c.getColumnIndexOrThrow("pay_frequency")),
                filingStatus = c.getString(c.getColumnIndexOrThrow("filing_status")),
                state = c.getString(c.getColumnIndexOrThrow("state")),
                localTaxPct = c.getDouble(c.getColumnIndexOrThrow("local_tax_pct")),
                retirement401kPct = c.getDouble(c.getColumnIndexOrThrow("retirement_401k_pct")),
                healthPerPaycheck = c.getDouble(c.getColumnIndexOrThrow("health_per_paycheck")),
                hsaPerPaycheck = c.getDouble(c.getColumnIndexOrThrow("hsa_per_paycheck")),
                posttaxPerPaycheck = c.getDouble(c.getColumnIndexOrThrow("posttax_per_paycheck")),
                targetCity = c.getString(c.getColumnIndexOrThrow("target_city")),
                candidateRent = c.getDouble(c.getColumnIndexOrThrow("candidate_rent")),
                utilitiesMonthly = c.getDouble(c.getColumnIndexOrThrow("utilities_monthly")),
                nonRentEssentials = c.getDouble(c.getColumnIndexOrThrow("non_rent_essentials")),
                extraDebtPayment = c.getDouble(c.getColumnIndexOrThrow("extra_debt_payment")),
                debtStrategy = c.getString(c.getColumnIndexOrThrow("debt_strategy")),
                annualInflationPct = c.getColumnIndex("annual_inflation_pct").let { if (it >= 0) c.getDouble(it) else 3.0 },
                isDemoData = c.getInt(c.getColumnIndexOrThrow("is_demo_data")) == 1,
            )
        }
    }

    fun saveProfile(p: UserProfile) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("id", 1)
            put("pay_type", p.payType)
            put("gross_annual", p.grossAnnual)
            put("hourly_rate", p.hourlyRate)
            put("hours_per_week", p.hoursPerWeek)
            put("pay_frequency", p.payFrequency)
            put("filing_status", p.filingStatus)
            put("state", p.state)
            put("local_tax_pct", p.localTaxPct)
            put("retirement_401k_pct", p.retirement401kPct)
            put("health_per_paycheck", p.healthPerPaycheck)
            put("hsa_per_paycheck", p.hsaPerPaycheck)
            put("posttax_per_paycheck", p.posttaxPerPaycheck)
            put("target_city", p.targetCity)
            put("candidate_rent", p.candidateRent)
            put("utilities_monthly", p.utilitiesMonthly)
            put("non_rent_essentials", p.nonRentEssentials)
            put("extra_debt_payment", p.extraDebtPayment)
            put("debt_strategy", p.debtStrategy)
            put("annual_inflation_pct", p.annualInflationPct.coerceIn(0.0, 25.0))
            put("is_demo_data", if (p.isDemoData) 1 else 0)
        }
        db.insertWithOnConflict("profile", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        db.execSQL("UPDATE budgets SET monthly_limit = ? WHERE category = 'Housing & Rent'", arrayOf(p.candidateRent))
        db.execSQL("UPDATE budgets SET monthly_limit = ? WHERE category = 'Utilities'", arrayOf(p.utilitiesMonthly))
    }

    fun listGoals(): List<FinancialGoal> {
        val out = mutableListOf<FinancialGoal>()
        readableDatabase.rawQuery("SELECT * FROM goals ORDER BY target_date ASC", null).use { c ->
            while (c.moveToNext()) {
                out += FinancialGoal(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    targetAmount = c.getDouble(c.getColumnIndexOrThrow("target_amount")),
                    savedAmount = c.getDouble(c.getColumnIndexOrThrow("saved_amount")),
                    targetDate = c.getString(c.getColumnIndexOrThrow("target_date")),
                )
            }
        }
        return out
    }

    fun addGoal(name: String, targetAmount: Double, savedAmount: Double, targetDate: String): Long {
        return writableDatabase.insert("goals", null, ContentValues().apply {
            put("name", name.trim().ifBlank { "Savings Goal" })
            put("target_amount", kotlin.math.max(1.0, targetAmount))
            put("saved_amount", kotlin.math.max(0.0, savedAmount))
            put("target_date", targetDate.take(10))
        })
    }

    fun updateGoalSaved(id: Long, newSaved: Double) {
        writableDatabase.execSQL(
            "UPDATE goals SET saved_amount = ? WHERE id = ?",
            arrayOf<Any>(kotlin.math.max(0.0, newSaved), id),
        )
    }

    fun deleteGoal(id: Long) {
        writableDatabase.delete("goals", "id = ?", arrayOf(id.toString()))
    }

    fun listDebts(): List<DebtAccount> {
        val out = mutableListOf<DebtAccount>()
        readableDatabase.rawQuery("SELECT * FROM debts ORDER BY apr DESC, balance ASC", null).use { c ->
            while (c.moveToNext()) {
                out += DebtAccount(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    category = c.getString(c.getColumnIndexOrThrow("category")),
                    balance = c.getDouble(c.getColumnIndexOrThrow("balance")),
                    apr = c.getDouble(c.getColumnIndexOrThrow("apr")),
                    minPayment = c.getDouble(c.getColumnIndexOrThrow("min_payment")),
                    dueDay = c.getInt(c.getColumnIndexOrThrow("due_day")),
                )
            }
        }
        return out
    }

    fun addDebt(d: DebtAccount): Long {
        val db = writableDatabase
        val id = db.insert("debts", null, ContentValues().apply {
            put("name", d.name.trim().ifBlank { "Debt" })
            put("category", d.category)
            put("balance", kotlin.math.max(0.0, d.balance))
            put("apr", kotlin.math.max(0.0, d.apr))
            put("min_payment", kotlin.math.max(0.0, d.minPayment))
            put("due_day", d.dueDay.coerceIn(1, 31))
        })
        db.execSQL("UPDATE profile SET is_demo_data = 0 WHERE id = 1")
        return id
    }

    fun updateDebtBalance(id: Long, newBalance: Double) {
        writableDatabase.execSQL(
            "UPDATE debts SET balance = ? WHERE id = ?",
            arrayOf<Any>(kotlin.math.max(0.0, newBalance), id),
        )
    }

    fun deleteDebt(id: Long) {
        writableDatabase.delete("debts", "id = ?", arrayOf(id.toString()))
    }

    fun listBudgets(): List<CategoryBudget> {
        val out = mutableListOf<CategoryBudget>()
        readableDatabase.rawQuery("SELECT * FROM budgets ORDER BY kind DESC, monthly_limit DESC", null).use { c ->
            while (c.moveToNext()) {
                out += CategoryBudget(
                    category = c.getString(c.getColumnIndexOrThrow("category")),
                    monthlyLimit = c.getDouble(c.getColumnIndexOrThrow("monthly_limit")),
                    kind = c.getString(c.getColumnIndexOrThrow("kind")),
                )
            }
        }
        return out
    }

    fun upsertBudget(category: String, monthlyLimit: Double, kind: String = "discretionary") {
        val cv = ContentValues().apply {
            put("category", category.trim())
            put("monthly_limit", kotlin.math.max(0.0, monthlyLimit))
            put("kind", kind)
        }
        writableDatabase.insertWithOnConflict("budgets", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun hasTransaction(date: String, merchant: String, amount: Double): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM transactions WHERE date = ? AND LOWER(TRIM(merchant)) = LOWER(TRIM(?)) AND ABS(amount - ?) < 0.01 LIMIT 1",
            arrayOf(date.take(10), merchant, amount.toString()),
        ).use { c ->
            return c.moveToFirst()
        }
    }

    fun hasSimilarTransaction(dateStr: String, amount: Double, windowDays: Int = 3): Boolean {
        val dt = runCatching { LocalDate.parse(dateStr.take(10)) }.getOrElse { LocalDate.now() }
        val lo = dt.minusDays(windowDays.toLong()).toString()
        val hi = dt.plusDays(windowDays.toLong()).toString()
        readableDatabase.rawQuery(
            "SELECT 1 FROM transactions WHERE date >= ? AND date <= ? AND ABS(amount - ?) < 0.01 LIMIT 1",
            arrayOf(lo, hi, kotlin.math.abs(amount).toString()),
        ).use { c ->
            return c.moveToFirst()
        }
    }

    fun reconcileOrInsertServerTransaction(
        txDate: String,
        merchant: String,
        category: String,
        amount: Double,
        txType: String,
        source: String,
        notes: String,
    ): TransactionItem? {
        val dt = runCatching { LocalDate.parse(txDate.take(10)) }.getOrElse { LocalDate.now() }
        val lo = dt.minusDays(4).toString()
        val hi = dt.plusDays(4).toString()
        val absAmt = kotlin.math.abs(amount)
        // If a temporary alert row matches this settled Plaid amount within ±4 days, upgrade it in-place
        val existingAlertId = readableDatabase.rawQuery(
            """
            SELECT id FROM transactions
            WHERE date >= ? AND date <= ? AND ABS(amount - ?) < 0.01
              AND LOWER(source) IN ('live_alert', 'email_alert', 'notification')
            ORDER BY id DESC LIMIT 1
            """.trimIndent(),
            arrayOf(lo, hi, absAmt.toString()),
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

        if (existingAlertId != null) {
            writableDatabase.update(
                "transactions",
                ContentValues().apply {
                    put("date", dt.toString())
                    put("merchant", merchant)
                    put("category", category)
                    put("source", source)
                    put("notes", notes)
                },
                "id = ?",
                arrayOf(existingAlertId.toString()),
            )
            return TransactionItem(existingAlertId, dt.toString(), merchant, category, absAmt, txType, source, notes)
        }
        if (hasSimilarTransaction(dt.toString(), absAmt, windowDays = 2)) return null
        return addTransaction(
            TransactionItem(
                date = dt.toString(),
                merchant = merchant,
                category = category,
                amount = absAmt,
                txType = txType,
                source = source,
                notes = notes,
            )
        )
    }

    fun updateTransaction(id: Long, merchant: String, category: String) {
        val cv = ContentValues().apply {
            if (merchant.isNotBlank()) put("merchant", merchant.trim())
            if (category.isNotBlank()) put("category", category.trim())
        }
        if (cv.size() > 0) {
            writableDatabase.update("transactions", cv, "id = ?", arrayOf(id.toString()))
        }
    }

    fun listTransactions(limit: Int = 500): List<TransactionItem> {
        val out = mutableListOf<TransactionItem>()
        readableDatabase.rawQuery("SELECT * FROM transactions ORDER BY date DESC, id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                out += TransactionItem(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    date = c.getString(c.getColumnIndexOrThrow("date")),
                    merchant = c.getString(c.getColumnIndexOrThrow("merchant")),
                    category = c.getString(c.getColumnIndexOrThrow("category")),
                    amount = c.getDouble(c.getColumnIndexOrThrow("amount")),
                    txType = c.getString(c.getColumnIndexOrThrow("tx_type")),
                    source = c.getString(c.getColumnIndexOrThrow("source")),
                    notes = c.getString(c.getColumnIndexOrThrow("notes")),
                )
            }
        }
        return out
    }

    fun addTransaction(tx: TransactionItem): TransactionItem {
        val db = writableDatabase
        val resolvedCat = if (tx.category.isBlank() || tx.category == "Auto") {
            CardAlertParser.inferCategory("${tx.merchant} ${tx.notes}")
        } else tx.category
        db.execSQL(
            "INSERT OR IGNORE INTO budgets (category, monthly_limit, kind) VALUES (?, 100.0, 'discretionary')",
            arrayOf(resolvedCat),
        )
        val id = db.insert("transactions", null, ContentValues().apply {
            put("date", tx.date.ifBlank { LocalDate.now().toString() }.take(10))
            put("merchant", tx.merchant.trim().ifBlank { "Purchase" })
            put("category", resolvedCat)
            put("amount", kotlin.math.abs(tx.amount))
            put("tx_type", tx.txType)
            put("source", tx.source)
            put("notes", tx.notes)
        })
        return tx.copy(id = id, category = resolvedCat)
    }

    fun deleteTransaction(id: Long) {
        writableDatabase.delete("transactions", "id = ?", arrayOf(id.toString()))
    }

    fun listChatMessages(limit: Int = 60): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        readableDatabase.rawQuery(
            "SELECT * FROM (SELECT * FROM chat_messages ORDER BY id DESC LIMIT ?) ORDER BY id ASC",
            arrayOf(limit.toString()),
        ).use { c ->
            val wIdx = c.getColumnIndex("widget_json")
            val aIdx = c.getColumnIndex("actions_applied")
            val artIdx = c.getColumnIndex("artifacts_json")
            while (c.moveToNext()) {
                out += ChatMessage(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    role = c.getString(c.getColumnIndexOrThrow("role")),
                    content = c.getString(c.getColumnIndexOrThrow("content")),
                    model = c.getString(c.getColumnIndexOrThrow("model")),
                    createdAt = c.getString(c.getColumnIndexOrThrow("created_at")),
                    widgetJson = if (wIdx >= 0) c.getString(wIdx).orEmpty() else "",
                    actionsApplied = if (aIdx >= 0) c.getString(aIdx).orEmpty() else "",
                    artifactsJson = if (artIdx >= 0) c.getString(artIdx).orEmpty() else "",
                )
            }
        }
        return out
    }

    fun addChatMessage(
        role: String,
        content: String,
        model: String = "",
        widgetJson: String = "",
        actionsApplied: String = "",
        artifactsJson: String = "",
    ) {
        writableDatabase.insert("chat_messages", null, ContentValues().apply {
            put("role", role)
            put("content", content)
            put("model", model)
            put("created_at", nowTs())
            put("widget_json", widgetJson)
            put("actions_applied", actionsApplied)
            put("artifacts_json", artifactsJson)
        })
    }

    fun hasChatMessage(role: String, content: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM chat_messages WHERE LOWER(role) = LOWER(?) AND TRIM(content) = TRIM(?) LIMIT 1",
            arrayOf(role.trim(), content.trim()),
        ).use { c ->
            return c.moveToFirst()
        }
    }

    fun addSyncedChatMessage(
        role: String,
        content: String,
        model: String = "",
        createdAt: String = "",
    ): Boolean {
        val cleanRole = role.trim().lowercase()
        val cleanContent = content.trim()
        if (cleanRole !in listOf("user", "assistant") || cleanContent.isBlank()) return false
        if (hasChatMessage(cleanRole, cleanContent)) return false
        writableDatabase.insert("chat_messages", null, ContentValues().apply {
            put("role", cleanRole)
            put("content", cleanContent)
            put("model", model)
            put("created_at", createdAt.ifBlank { nowTs() })
            put("widget_json", "")
            put("actions_applied", "")
        })
        return true
    }

    fun syncChatMessagesFromServer(chatArr: JSONArray): Int {
        // Mirror Mac server's canonical chat thread 1:1 so Desktop & Mobile stay bit-for-bit identical
        val db = writableDatabase
        var count = 0
        db.beginTransaction()
        try {
            db.delete("chat_messages", null, null)
            for (i in 0 until chatArr.length()) {
                val m = chatArr.optJSONObject(i) ?: continue
                val role = m.optString("role").trim().lowercase()
                val content = m.optString("content").trim()
                if (role !in listOf("user", "assistant") || content.isBlank()) continue
                db.insert("chat_messages", null, ContentValues().apply {
                    put("role", role)
                    put("content", content)
                    put("model", m.optString("model", "synced"))
                    put("created_at", m.optString("created_at", "").ifBlank { nowTs() })
                    put("widget_json", "")
                    put("actions_applied", "")
                    put("artifacts_json", m.optString("artifacts_json", ""))
                })
                count++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return count
    }

    fun clearChat() {
        writableDatabase.delete("chat_messages", null, null)
    }

    fun listDailySummaries(limit: Int = 20): List<DailySummary> {
        val out = mutableListOf<DailySummary>()
        readableDatabase.rawQuery("SELECT * FROM daily_summaries ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                out += DailySummary(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    summaryDate = c.getString(c.getColumnIndexOrThrow("summary_date")),
                    content = c.getString(c.getColumnIndexOrThrow("content")),
                    model = c.getString(c.getColumnIndexOrThrow("model")),
                    createdAt = c.getString(c.getColumnIndexOrThrow("created_at")),
                )
            }
        }
        return out
    }

    fun addDailySummary(summaryDate: String, content: String, model: String) {
        writableDatabase.insert("daily_summaries", null, ContentValues().apply {
            put("summary_date", summaryDate); put("content", content); put("model", model); put("created_at", nowTs())
        })
    }

    fun logAlert(title: String, message: String, priority: String, source: String) {
        writableDatabase.insert("alert_logs", null, ContentValues().apply {
            put("title", title); put("message", message); put("priority", priority)
            put("source", source); put("created_at", nowTs())
        })
    }

    fun listAlertLogs(limit: Int = 25): List<AlertLog> {
        val out = mutableListOf<AlertLog>()
        readableDatabase.rawQuery("SELECT * FROM alert_logs ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                out += AlertLog(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    title = c.getString(c.getColumnIndexOrThrow("title")),
                    message = c.getString(c.getColumnIndexOrThrow("message")),
                    priority = c.getString(c.getColumnIndexOrThrow("priority")),
                    source = c.getString(c.getColumnIndexOrThrow("source")),
                    createdAt = c.getString(c.getColumnIndexOrThrow("created_at")),
                )
            }
        }
        return out
    }

    fun isAlertProcessed(dedupKey: String): Boolean {
        readableDatabase.rawQuery("SELECT 1 FROM processed_alerts WHERE dedup_key = ? LIMIT 1", arrayOf(dedupKey)).use { c ->
            return c.moveToFirst()
        }
    }

    fun markAlertProcessed(dedupKey: String, kind: String, summary: String) {
        writableDatabase.insertWithOnConflict(
            "processed_alerts",
            null,
            ContentValues().apply {
                put("dedup_key", dedupKey); put("kind", kind); put("summary", summary); put("created_at", nowTs())
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    fun getSettings(): AppSettings {
        val map = mutableMapOf<String, String>()
        readableDatabase.rawQuery("SELECT key, value FROM settings", null).use { c ->
            while (c.moveToNext()) map[c.getString(0)] = c.getString(1)
        }
        return AppSettings(
            geminiApiKey = map["gemini_api_key"] ?: "",
            geminiModel = map["gemini_model"] ?: "gemini-4-hydrogen",
            geminiThinkingLevel = map["gemini_thinking_level"] ?: "AUTO",
            localAlertsEnabled = (map["local_alerts_enabled"] ?: "1") == "1",
            alertMode = map["alert_mode"] ?: "every_purchase",
            dailySummaryEnabled = (map["daily_summary_enabled"] ?: "1") == "1",
            plaidEnv = map["plaid_env"] ?: "production",
            plaidClientId = map["plaid_client_id"] ?: "",
            plaidSecret = map["plaid_secret"] ?: "",
            plaidAccessToken = map["plaid_access_token"] ?: "",
            plaidLinkToken = map["plaid_link_token"] ?: "",
            plaidCursor = map["plaid_cursor"] ?: "",
            plaidInstitutionName = map["plaid_institution_name"] ?: "",
            cdcEnabled = (map["cdc_enabled"] ?: "1") == "1",
            cdcServerUrl = map["cdc_server_url"] ?: ServerClient.DEFAULT_MAGIC_DNS_URL,
            cdcToken = map["cdc_token"] ?: "",
            cdcLastSeq = (map["cdc_last_seq"] ?: "0").toLongOrNull() ?: 0L,
            emailEnabled = (map["email_enabled"] ?: "0") == "1",
            emailImapHost = map["email_imap_host"] ?: "imap.gmail.com",
            emailUsername = map["email_username"] ?: "",
            emailPassword = map["email_password"] ?: "",
            emailLookbackDays = (map["email_lookback_days"] ?: "7").toIntOrNull() ?: 7,
            emailSenderFilter = map["email_sender_filter"] ?: "chase,americanexpress,amex,capitalone,bankofamerica,citi,discover,wellsfargo,alerts",
        )
    }

    fun saveSettings(s: AppSettings) {
        val db = writableDatabase
        val pairs = mapOf(
            "gemini_api_key" to s.geminiApiKey.trim(),
            "gemini_model" to s.geminiModel.trim().ifBlank { "gemini-4-hydrogen" },
            "gemini_thinking_level" to s.geminiThinkingLevel.trim().uppercase().ifBlank { "AUTO" },
            "local_alerts_enabled" to if (s.localAlertsEnabled) "1" else "0",
            "alert_mode" to s.alertMode,
            "daily_summary_enabled" to if (s.dailySummaryEnabled) "1" else "0",
            "plaid_env" to s.plaidEnv.trim().ifBlank { "production" },
            "plaid_client_id" to s.plaidClientId.trim(),
            "plaid_secret" to s.plaidSecret.trim(),
            "plaid_access_token" to s.plaidAccessToken.trim(),
            "plaid_link_token" to s.plaidLinkToken.trim(),
            "plaid_cursor" to s.plaidCursor.trim(),
            "plaid_institution_name" to s.plaidInstitutionName.trim(),
            "cdc_enabled" to if (s.cdcEnabled) "1" else "0",
            "cdc_server_url" to s.cdcServerUrl.trim(),
            "cdc_token" to s.cdcToken.trim(),
            "cdc_last_seq" to s.cdcLastSeq.toString(),
            "email_enabled" to if (s.emailEnabled) "1" else "0",
            "email_imap_host" to s.emailImapHost.trim(),
            "email_username" to s.emailUsername.trim(),
            "email_password" to s.emailPassword.trim(),
            "email_lookback_days" to s.emailLookbackDays.coerceIn(1, 30).toString(),
            "email_sender_filter" to s.emailSenderFilter.trim(),
        )
        db.beginTransaction()
        try {
            for ((k, v) in pairs) {
                db.insertWithOnConflict(
                    "settings", null,
                    ContentValues().apply { put("key", k); put("value", v) },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getSavedPayoffPlanJson(): String {
        readableDatabase.rawQuery(
            "SELECT value FROM settings WHERE key = 'payoff_plan_json' LIMIT 1",
            null,
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        }
    }

    fun savePayoffPlanJson(json: String) {
        writableDatabase.insertWithOnConflict(
            "settings",
            null,
            ContentValues().apply {
                put("key", "payoff_plan_json")
                put("value", json)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun listPlaidItems(): List<PlaidItem> {
        val out = mutableListOf<PlaidItem>()
        readableDatabase.rawQuery(
            "SELECT id, institution_name, item_type, access_token, cursor, last_synced FROM plaid_items ORDER BY id ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out += PlaidItem(
                    id = c.getLong(0),
                    institutionName = c.getString(1),
                    itemType = c.getString(2),
                    accessToken = c.getString(3),
                    cursor = c.getString(4),
                    lastSynced = c.getString(5),
                )
            }
        }
        return out
    }

    fun upsertPlaidItem(
        institutionName: String,
        itemType: String,
        accessToken: String,
        cursor: String = "",
    ): Long {
        val cleanToken = accessToken.trim()
        val cleanType = itemType.trim().lowercase().let {
            if (it in listOf("bank", "student_loans", "brokerage")) it else "bank"
        }
        val cleanInst = institutionName.trim().ifBlank { "Connected Institution" }
        val db = writableDatabase
        val existingId = db.rawQuery(
            "SELECT id FROM plaid_items WHERE access_token = ? LIMIT 1",
            arrayOf(cleanToken),
        ).use { if (it.moveToFirst()) it.getLong(0) else null }

        return if (existingId != null) {
            db.update(
                "plaid_items",
                ContentValues().apply {
                    put("institution_name", cleanInst)
                    put("item_type", cleanType)
                    if (cursor.isNotBlank()) put("cursor", cursor)
                },
                "id = ?",
                arrayOf(existingId.toString()),
            )
            existingId
        } else {
            db.insert(
                "plaid_items",
                null,
                ContentValues().apply {
                    put("institution_name", cleanInst)
                    put("item_type", cleanType)
                    put("access_token", cleanToken)
                    put("cursor", cursor)
                    put("last_synced", "")
                },
            )
        }
    }

    fun updatePlaidItemSync(id: Long, cursor: String) {
        writableDatabase.update(
            "plaid_items",
            ContentValues().apply {
                put("cursor", cursor)
                put("last_synced", nowTs())
            },
            "id = ?",
            arrayOf(id.toString()),
        )
    }

    fun deletePlaidItem(id: Long) {
        writableDatabase.delete("plaid_items", "id = ?", arrayOf(id.toString()))
    }

    fun listInvestments(): List<InvestmentAccount> {
        val out = mutableListOf<InvestmentAccount>()
        readableDatabase.rawQuery(
            "SELECT id, account_name, institution_name, account_type, balance, cost_basis, holdings_count, updated_at FROM investments ORDER BY balance DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out += InvestmentAccount(
                    id = c.getLong(0),
                    accountName = c.getString(1),
                    institutionName = c.getString(2),
                    accountType = c.getString(3),
                    balance = c.getDouble(4),
                    costBasis = c.getDouble(5),
                    holdingsCount = c.getInt(6),
                    updatedAt = c.getString(7),
                )
            }
        }
        return out
    }

    fun upsertInvestment(
        accountName: String,
        institutionName: String,
        accountType: String,
        balance: Double,
        costBasis: Double = 0.0,
        holdingsCount: Int = 0,
    ) {
        val db = writableDatabase
        val cleanName = accountName.trim().ifBlank { "Brokerage" }
        val cleanInst = institutionName.trim()
        val cv = ContentValues().apply {
            put("account_name", cleanName)
            put("institution_name", cleanInst)
            put("account_type", accountType.trim().ifBlank { "brokerage" })
            put("balance", balance)
            put("cost_basis", costBasis)
            put("holdings_count", holdingsCount)
            put("updated_at", nowTs())
        }
        val existingId = db.rawQuery(
            "SELECT id FROM investments WHERE LOWER(account_name) = LOWER(?) AND LOWER(institution_name) = LOWER(?) LIMIT 1",
            arrayOf(cleanName, cleanInst),
        ).use { if (it.moveToFirst()) it.getLong(0) else null }
        if (existingId != null) {
            db.update("investments", cv, "id = ?", arrayOf(existingId.toString()))
        } else {
            db.insert("investments", null, cv)
        }
    }

    fun applyServerFullSync(
        profileJson: JSONObject?,
        budgetsArr: JSONArray?,
        debtsArr: JSONArray?,
        txArr: JSONArray?,
        latestCdcSeq: Long,
        investmentsArr: JSONArray? = null,
        chatArr: JSONArray? = null,
    ): Int {
        var txAdded = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (profileJson != null) {
                val cur = getProfile()
                saveProfile(
                    cur.copy(
                        payType = profileJson.optString("pay_type", cur.payType),
                        grossAnnual = profileJson.optDouble("gross_annual", cur.grossAnnual),
                        hourlyRate = profileJson.optDouble("hourly_rate", cur.hourlyRate),
                        hoursPerWeek = profileJson.optDouble("hours_per_week", cur.hoursPerWeek),
                        payFrequency = profileJson.optString("pay_frequency", cur.payFrequency),
                        filingStatus = profileJson.optString("filing_status", cur.filingStatus),
                        state = profileJson.optString("state", cur.state),
                        localTaxPct = profileJson.optDouble("local_tax_pct", cur.localTaxPct),
                        retirement401kPct = profileJson.optDouble("retirement_401k_pct", cur.retirement401kPct),
                        healthPerPaycheck = profileJson.optDouble("health_insurance_per_paycheck", cur.healthPerPaycheck),
                        hsaPerPaycheck = profileJson.optDouble("hsa_per_paycheck", cur.hsaPerPaycheck),
                        posttaxPerPaycheck = profileJson.optDouble("posttax_per_paycheck", cur.posttaxPerPaycheck),
                        targetCity = profileJson.optString("target_city", cur.targetCity),
                        candidateRent = profileJson.optDouble("candidate_rent", cur.candidateRent),
                        utilitiesMonthly = profileJson.optDouble("utilities_monthly", cur.utilitiesMonthly),
                        nonRentEssentials = profileJson.optDouble("non_rent_essentials", cur.nonRentEssentials),
                        extraDebtPayment = profileJson.optDouble("extra_debt_payment", cur.extraDebtPayment),
                        debtStrategy = profileJson.optString("debt_strategy", cur.debtStrategy),
                        isDemoData = false,
                    )
                )
            }

            if (budgetsArr != null) {
                for (i in 0 until budgetsArr.length()) {
                    val b = budgetsArr.optJSONObject(i) ?: continue
                    val cat = b.optString("category").trim()
                    if (cat.isBlank()) continue
                    db.insertWithOnConflict(
                        "budgets",
                        null,
                        ContentValues().apply {
                            put("category", cat)
                            put("monthly_limit", b.optDouble("monthly_limit", 0.0))
                            put("kind", b.optString("kind", "discretionary"))
                        },
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                }
            }

            if (debtsArr != null) {
                // Mac server (Plaid + Nelnet CSV) is the single source of truth for debts
                db.delete("debts", null, null)
                for (i in 0 until debtsArr.length()) {
                    val d = debtsArr.optJSONObject(i) ?: continue
                    val name = d.optString("name").trim()
                    if (name.isBlank()) continue
                    db.insert(
                        "debts",
                        null,
                        ContentValues().apply {
                            put("name", name)
                            put("category", d.optString("category", "Credit Card"))
                            put("balance", d.optDouble("balance", 0.0))
                            put("apr", d.optDouble("apr", 0.0))
                            put("min_payment", d.optDouble("min_payment", 25.0))
                            put("due_day", d.optInt("due_day", 15))
                        },
                    )
                }
            }

            if (txArr != null) {
                // Replace local 35-day rolling cache from canonical Mac server Plaid transactions
                db.delete("transactions", null, null)
                for (i in 0 until txArr.length()) {
                    val t = txArr.optJSONObject(i) ?: continue
                    val dt = t.optString("date").trim().take(10)
                    val rawMerch = t.optString("merchant").trim()
                    val merchant = if (rawMerch.equals("null", ignoreCase = true) || rawMerch.isBlank()) "Chase Interest / Fee" else rawMerch
                    val amount = t.optDouble("amount", 0.0)
                    val notes = t.optString("notes", "").trim()
                    val src = t.optString("source", "server").trim()
                    val notesL = notes.lowercase()
                    if ("balance is" in notesL || "statement balance" in notesL || "available credit" in notesL || "payment received" in notesL) continue
                    if (dt.isBlank() || amount <= 0.0) continue
                    val cat = t.optString("category", "Auto").let {
                        if (it.isBlank() || it == "Auto") CardAlertParser.inferCategory(merchant) else it
                    }
                    db.insert(
                        "transactions",
                        null,
                        ContentValues().apply {
                            put("date", dt)
                            put("merchant", merchant)
                            put("category", cat)
                            put("amount", amount)
                            put("tx_type", t.optString("tx_type", "expense"))
                            put("source", src)
                            put("notes", notes)
                        },
                    )
                    txAdded++
                }
            }

            if (investmentsArr != null) {
                for (i in 0 until investmentsArr.length()) {
                    val inv = investmentsArr.optJSONObject(i) ?: continue
                    val name = inv.optString("account_name").trim()
                    if (name.isBlank()) continue
                    upsertInvestment(
                        accountName = name,
                        institutionName = inv.optString("institution_name", ""),
                        accountType = inv.optString("account_type", "brokerage"),
                        balance = inv.optDouble("balance", 0.0),
                        costBasis = inv.optDouble("cost_basis", 0.0),
                        holdingsCount = inv.optInt("holdings_count", 0),
                    )
                }
            }

            if (chatArr != null) {
                db.delete("chat_messages", null, null)
                for (i in 0 until chatArr.length()) {
                    val m = chatArr.optJSONObject(i) ?: continue
                    val role = m.optString("role").trim().lowercase()
                    val content = m.optString("content").trim()
                    if (role !in listOf("user", "assistant") || content.isBlank()) continue
                    db.insert(
                        "chat_messages",
                        null,
                        ContentValues().apply {
                            put("role", role)
                            put("content", content)
                            put("model", m.optString("model", "synced"))
                            put("created_at", m.optString("created_at", nowTs()))
                            put("widget_json", "")
                            put("actions_applied", "")
                        },
                    )
                }
            }

            if (latestCdcSeq > 0L) {
                val curSeq = getSettings().cdcLastSeq
                if (latestCdcSeq > curSeq) {
                    db.insertWithOnConflict(
                        "settings",
                        null,
                        ContentValues().apply {
                            put("key", "cdc_last_seq")
                            put("value", latestCdcSeq.toString())
                        },
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                }
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        pruneLightweightCache(35)
        return txAdded
    }

    fun buildSnapshot(): DashboardSnapshot {
        val profile = getProfile()
        val debts = listDebts()
        val rawGoals = listGoals()
        val enrichedGoals = FinanceEngine.enrichGoals(rawGoals, profile.annualInflationPct)
        val monthlyGoalConstraint = enrichedGoals.sumOf { it.monthlyRequired }
        val budgets = listBudgets()
        val transactions = listTransactions(500)
        val paycheck = FinanceEngine.calculatePaycheck(profile)
        val debtCmp = FinanceEngine.compareDebtStrategies(debts, profile.extraDebtPayment, profile.annualInflationPct)
        val discBudget = budgets.filter { it.kind == "discretionary" }.sumOf { it.monthlyLimit }.takeIf { it > 0 } ?: 450.0
        val rent = FinanceEngine.calculateRentAffordability(
            paycheck = paycheck,
            debts = debts,
            candidateRent = profile.candidateRent,
            utilitiesMonthly = profile.utilitiesMonthly,
            nonRentEssentials = profile.nonRentEssentials,
            discretionaryBudget = discBudget,
            monthlyGoalConstraint = monthlyGoalConstraint,
        )
        val analytics = AnalyticsEngine.runAnalytics(transactions, budgets, debts, profile, enrichedGoals)
        return DashboardSnapshot(
            profile = profile,
            paycheck = paycheck,
            rent = rent,
            debts = debts,
            debtComparison = debtCmp,
            goals = enrichedGoals,
            budgets = budgets,
            analytics = analytics,
            transactions = transactions,
            chatMessages = listChatMessages(60),
            dailySummaries = listDailySummaries(15),
            alertLogs = listAlertLogs(25),
            settings = getSettings(),
            plaidItems = listPlaidItems(),
            investments = listInvestments(),
        )
    }
}
