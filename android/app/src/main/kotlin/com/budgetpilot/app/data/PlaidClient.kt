package com.budgetpilot.app.data

import com.budgetpilot.app.notifications.CardAlertParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import kotlin.math.abs

data class PlaidLinkSession(
    val linkToken: String,
    val hostedLinkUrl: String,
)

data class PlaidExchangeResult(
    val accessToken: String,
    val institutionName: String,
)

data class PlaidSyncResult(
    val ok: Boolean,
    val accountsSynced: Int,
    val transactionsAdded: Int,
    val newCursor: String,
    val message: String,
)

object PlaidClient {

    private fun baseUrl(env: String): String = when (env.lowercase().trim()) {
        "sandbox" -> "https://sandbox.plaid.com"
        else -> "https://production.plaid.com"
    }

    private fun postJson(
        env: String,
        endpoint: String,
        body: JSONObject,
        timeoutMs: Int = 25_000,
    ): Pair<JSONObject?, String> {
        return try {
            val url = URL(baseUrl(env) + endpoint)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("PLAID-VERSION", "2020-09-14")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            conn.disconnect()

            val json = JSONObject(raw)
            if (code in 200..299) {
                json to ""
            } else {
                val errMsg = json.optString("display_message").ifBlank {
                    json.optString("error_message").ifBlank { "Plaid HTTP $code" }
                }
                null to errMsg
            }
        } catch (e: Exception) {
            null to "Plaid network error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Create a Plaid Hosted Link session URL (supports Bank/Cards, Student Loans, and Brokerages). */
    fun createHostedLink(
        clientId: String,
        secret: String,
        env: String,
        itemType: String = "bank",
    ): Result<PlaidLinkSession> {
        if (clientId.isBlank() || secret.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter your Plaid Client ID and Secret first."))
        }
        val cleanType = itemType.trim().lowercase()
        val products = when (cleanType) {
            "brokerage" -> JSONArray().put("investments")
            "student_loans" -> JSONArray().put("liabilities")
            else -> JSONArray().put("transactions")
        }
        val optionalProducts = when (cleanType) {
            "brokerage" -> null
            "student_loans" -> JSONArray().put("transactions")
            else -> JSONArray().put("liabilities")
        }
        val req = JSONObject().apply {
            put("client_id", clientId.trim())
            put("secret", secret.trim())
            put("client_name", "Daikoku")
            put("language", "en")
            put("country_codes", JSONArray().put("US"))
            put("user", JSONObject().put("client_user_id", "budgetpilot-android-user"))
            put("products", products)
            if (optionalProducts != null) put("optional_products", optionalProducts)
            put("hosted_link", JSONObject())
        }
        val (resp, err) = postJson(env, "/link/token/create", req)
        if (resp == null) return Result.failure(RuntimeException(err))

        val linkToken = resp.optString("link_token")
        val hostedUrl = resp.optString("hosted_link_url")
        if (linkToken.isBlank() || hostedUrl.isBlank()) {
            return Result.failure(RuntimeException("Plaid did not return a hosted_link_url. Ensure Hosted Link is enabled in your Plaid Dashboard."))
        }
        return Result.success(PlaidLinkSession(linkToken, hostedUrl))
    }

    /** Poll /link/token/get after user completes Plaid Hosted Link, then exchange public_token -> access_token. */
    fun completeHostedLink(
        clientId: String,
        secret: String,
        env: String,
        linkToken: String,
    ): Result<PlaidExchangeResult> {
        if (linkToken.isBlank()) {
            return Result.failure(IllegalArgumentException("Tap 'Connect Bank' first to start a Plaid Link session."))
        }
        val getReq = JSONObject().apply {
            put("client_id", clientId.trim())
            put("secret", secret.trim())
            put("link_token", linkToken.trim())
        }
        val (getResp, getErr) = postJson(env, "/link/token/get", getReq)
        if (getResp == null) return Result.failure(RuntimeException(getErr))

        val sessions = getResp.optJSONArray("link_sessions") ?: JSONArray()
        var publicToken = ""
        var instName = "Connected Bank"
        for (i in sessions.length() - 1 downTo 0) {
            val sess = sessions.getJSONObject(i)
            val results = sess.optJSONObject("results") ?: continue
            val itemAdds = results.optJSONArray("item_add_results") ?: continue
            if (itemAdds.length() > 0) {
                val first = itemAdds.getJSONObject(0)
                publicToken = first.optString("public_token", "")
                instName = first.optJSONObject("institution")?.optString("name").orEmpty().ifBlank { instName }
                if (publicToken.isNotBlank()) break
            }
        }
        if (publicToken.isBlank()) {
            return Result.failure(RuntimeException("Bank connection not completed yet. Finish linking in your browser, then tap 'Complete & Sync'."))
        }
        return exchangePublicToken(clientId, secret, env, publicToken, instName)
    }

    /** Quick 1-tap Sandbox bank connection (for testing Plaid before switching to Production). */
    fun connectSandboxInstant(clientId: String, secret: String): Result<PlaidExchangeResult> {
        if (clientId.isBlank() || secret.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter your Plaid Client ID and Sandbox Secret first."))
        }
        val req = JSONObject().apply {
            put("client_id", clientId.trim())
            put("secret", secret.trim())
            put("institution_id", "ins_109508")
            put("initial_products", JSONArray().put("transactions").put("liabilities"))
        }
        val (resp, err) = postJson("sandbox", "/sandbox/public_token/create", req)
        if (resp == null) return Result.failure(RuntimeException(err))
        val pubToken = resp.optString("public_token")
        if (pubToken.isBlank()) return Result.failure(RuntimeException("Plaid Sandbox returned no public_token."))
        return exchangePublicToken(clientId, secret, "sandbox", pubToken, "Plaid Sandbox Bank")
    }

    private fun exchangePublicToken(
        clientId: String,
        secret: String,
        env: String,
        publicToken: String,
        institutionName: String,
    ): Result<PlaidExchangeResult> {
        val exReq = JSONObject().apply {
            put("client_id", clientId.trim())
            put("secret", secret.trim())
            put("public_token", publicToken.trim())
        }
        val (exResp, exErr) = postJson(env, "/item/public_token/exchange", exReq)
        if (exResp == null) return Result.failure(RuntimeException(exErr))
        val accessToken = exResp.optString("access_token")
        if (accessToken.isBlank()) return Result.failure(RuntimeException("Plaid returned no access_token."))
        return Result.success(PlaidExchangeResult(accessToken, institutionName))
    }

    /** Sync ALL linked Plaid institutions (banks/cards, student loans, and brokerages). */
    fun syncAllItems(db: BudgetPilotDbHelper, settings: AppSettings): PlaidSyncResult {
        if (settings.plaidClientId.isBlank() || settings.plaidSecret.isBlank()) {
            return PlaidSyncResult(false, 0, 0, settings.plaidCursor, "Enter your Plaid Client ID and Secret first.")
        }
        var items = db.listPlaidItems()
        if (items.isEmpty() && settings.plaidAccessToken.isNotBlank()) {
            db.upsertPlaidItem(
                institutionName = settings.plaidInstitutionName.ifBlank { "Chase" },
                itemType = "bank",
                accessToken = settings.plaidAccessToken,
                cursor = settings.plaidCursor,
            )
            items = db.listPlaidItems()
        }
        if (items.isEmpty()) {
            return PlaidSyncResult(false, 0, 0, settings.plaidCursor, "Connect an institution with Plaid first.")
        }

        val env = settings.plaidEnv
        var totalDebts = 0
        var totalInvestments = 0
        var totalTx = 0
        var lastCursor = settings.plaidCursor
        val errors = mutableListOf<String>()

        for (item in items) {
            val baseAuth = {
                JSONObject().apply {
                    put("client_id", settings.plaidClientId.trim())
                    put("secret", settings.plaidSecret.trim())
                    put("access_token", item.accessToken.trim())
                }
            }

            if (item.itemType == "brokerage") {
                val (invResp, invErr) = postJson(env, "/investments/holdings/get", baseAuth())
                if (invResp != null) {
                    val holdings = invResp.optJSONArray("holdings") ?: JSONArray()
                    val costByAcct = mutableMapOf<String, Double>()
                    val countByAcct = mutableMapOf<String, Int>()
                    for (i in 0 until holdings.length()) {
                        val h = holdings.getJSONObject(i)
                        val aid = h.optString("account_id")
                        val cb = h.optDouble("cost_basis", 0.0).takeIf { !it.isNaN() } ?: 0.0
                        costByAcct[aid] = (costByAcct[aid] ?: 0.0) + cb
                        countByAcct[aid] = (countByAcct[aid] ?: 0) + 1
                    }
                    val accts = invResp.optJSONArray("accounts") ?: JSONArray()
                    for (i in 0 until accts.length()) {
                        val acct = accts.getJSONObject(i)
                        val aid = acct.optString("account_id")
                        val mask = acct.optString("mask")
                        val rawName = acct.optString("name", "Brokerage")
                        val displayName = if (mask.isNotBlank() && mask !in rawName) "$rawName $mask" else rawName
                        val bal = acct.optJSONObject("balances")?.optDouble("current", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
                        val subtype = acct.optString("subtype").ifBlank { acct.optString("type", "brokerage") }
                        db.upsertInvestment(
                            accountName = displayName,
                            institutionName = item.institutionName,
                            accountType = subtype,
                            balance = bal,
                            costBasis = costByAcct[aid] ?: 0.0,
                            holdingsCount = countByAcct[aid] ?: 0,
                        )
                        totalInvestments++
                    }
                } else {
                    val (balResp, balErr) = postJson(env, "/accounts/balance/get", baseAuth())
                    if (balResp != null) {
                        val accts = balResp.optJSONArray("accounts") ?: JSONArray()
                        for (i in 0 until accts.length()) {
                            val acct = accts.getJSONObject(i)
                            val mask = acct.optString("mask")
                            val rawName = acct.optString("name", "Brokerage")
                            val displayName = if (mask.isNotBlank() && mask !in rawName) "$rawName $mask" else rawName
                            val bal = acct.optJSONObject("balances")?.optDouble("current", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
                            val subtype = acct.optString("subtype").ifBlank { acct.optString("type", "brokerage") }
                            db.upsertInvestment(displayName, item.institutionName, subtype, bal, 0.0, 0)
                            totalInvestments++
                        }
                    } else {
                        errors += "${item.institutionName}: ${invErr.ifBlank { balErr }}"
                    }
                }
                db.updatePlaidItemSync(item.id, item.cursor)
                continue
            }

            // Bank / Credit Cards / Student Loans
            val aprByAccountId = mutableMapOf<String, Double>()
            val minPayByAccountId = mutableMapOf<String, Double>()
            val studentIds = mutableSetOf<String>()

            val (liabResp, _) = postJson(env, "/liabilities/get", baseAuth())
            if (liabResp != null) {
                val liab = liabResp.optJSONObject("liabilities")
                val cards = liab?.optJSONArray("credit") ?: JSONArray()
                for (i in 0 until cards.length()) {
                    val c = cards.getJSONObject(i)
                    val acctId = c.optString("account_id")
                    val minPay = c.optDouble("minimum_payment_amount", 0.0).takeIf { !it.isNaN() && it > 0 } ?: 0.0
                    if (minPay > 0) minPayByAccountId[acctId] = minPay
                    val aprs = c.optJSONArray("aprs") ?: JSONArray()
                    for (j in 0 until aprs.length()) {
                        val a = aprs.getJSONObject(j)
                        if (a.optString("apr_type") == "purchase_apr" || j == 0) {
                            val pct = a.optDouble("apr_percentage", 0.0)
                            if (!pct.isNaN() && pct > 0) aprByAccountId[acctId] = pct
                        }
                    }
                }
                val loans = liab?.optJSONArray("student") ?: JSONArray()
                for (i in 0 until loans.length()) {
                    val l = loans.getJSONObject(i)
                    val acctId = l.optString("account_id")
                    studentIds += acctId
                    val pct = l.optDouble("interest_rate_percentage", 0.0)
                    val minPay = l.optDouble("minimum_payment_amount", 0.0)
                    if (!pct.isNaN() && pct > 0) aprByAccountId[acctId] = pct
                    if (!minPay.isNaN() && minPay > 0) minPayByAccountId[acctId] = minPay
                }
            }

            val (balResp, balErr) = postJson(env, "/accounts/balance/get", baseAuth())
            if (balResp != null) {
                val accounts = balResp.optJSONArray("accounts") ?: JSONArray()
                val existingDebts = db.listDebts()
                for (i in 0 until accounts.length()) {
                    val acct = accounts.getJSONObject(i)
                    val type = acct.optString("type").lowercase()
                    val subtype = acct.optString("subtype").lowercase()
                    val acctId = acct.optString("account_id")
                    val mask = acct.optString("mask")
                    val rawName = acct.optString("name", "Account")
                    val displayName = if (mask.isNotBlank() && mask !in rawName) "$rawName $mask" else rawName
                    val balance = acct.optJSONObject("balances")?.optDouble("current", 0.0)?.takeIf { !it.isNaN() } ?: 0.0

                    if (type == "investment") {
                        db.upsertInvestment(displayName, item.institutionName, subtype.ifBlank { "brokerage" }, balance, 0.0, 0)
                        totalInvestments++
                        continue
                    }
                    if (type != "credit" && type != "loan") continue

                    val isStudent = acctId in studentIds || "student" in subtype || "student" in rawName.lowercase() || item.itemType == "student_loans"
                    val cat = if (isStudent) "Student Loan" else if (type == "credit") "Credit Card" else "Loan"
                    val apr = aprByAccountId[acctId] ?: if (isStudent) 6.0 else if (type == "credit") 22.99 else 7.5
                    val minPay = minPayByAccountId[acctId] ?: kotlin.math.max(25.0, kotlin.math.round(balance * if (isStudent) 0.011 else 0.025))

                    val existing = existingDebts.firstOrNull {
                        it.name.equals(displayName, ignoreCase = true) || (mask.isNotBlank() && mask in it.name)
                    }
                    if (existing != null) {
                        db.updateDebtBalance(existing.id, balance)
                    } else if (balance > 0.01) {
                        db.addDebt(DebtAccount(0, displayName, cat, balance, apr, minPay))
                    }
                    totalDebts++
                }
            } else if (balErr.isNotBlank()) {
                errors += "${item.institutionName}: $balErr"
            }

            var cursor = item.cursor
            if (item.itemType == "bank") {
                var hasMore = true
                var pages = 0
                while (hasMore && pages < 5) {
                    pages++
                    val txReq = baseAuth().apply {
                        if (cursor.isNotBlank()) put("cursor", cursor)
                        put("count", 100)
                    }
                    val (txResp, txErr) = postJson(env, "/transactions/sync", txReq)
                    if (txResp == null) {
                        errors += "${item.institutionName}: $txErr"
                        break
                    }
                    val added = txResp.optJSONArray("added") ?: JSONArray()
                    for (i in 0 until added.length()) {
                        val tx = added.getJSONObject(i)
                        val plaidTxId = tx.optString("transaction_id")
                        val dedupKey = "plaid:$plaidTxId"
                        if (plaidTxId.isNotBlank() && db.isAlertProcessed(dedupKey)) continue

                        val amt = tx.optDouble("amount", 0.0)
                        if (amt.isNaN() || amt <= 0.01) continue
                        val rawM = tx.optString("merchant_name").takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                        val rawN = tx.optString("name").takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                        val merchant = rawM ?: rawN ?: "Chase Purchase"
                        val pfc = tx.optJSONObject("personal_finance_category")?.optString("primary").orEmpty()
                        val category = mapPlaidCategory(pfc, merchant)
                        val txDate = tx.optString("date", LocalDate.now().toString()).take(10)

                        db.addTransaction(
                            TransactionItem(
                                date = txDate,
                                merchant = merchant.take(60),
                                category = category,
                                amount = abs(amt),
                                txType = "expense",
                                source = "plaid",
                                notes = pfc.ifBlank { "Plaid (${item.institutionName})" },
                            )
                        )
                        if (plaidTxId.isNotBlank()) {
                            db.markAlertProcessed(dedupKey, "plaid_tx", "$$amt at $merchant")
                        }
                        totalTx++
                    }
                    cursor = txResp.optString("next_cursor", cursor)
                    hasMore = txResp.optBoolean("has_more", false)
                }
                lastCursor = cursor
            }
            db.updatePlaidItemSync(item.id, cursor)
        }

        val summaryParts = mutableListOf<String>()
        if (totalDebts > 0) summaryParts += "$totalDebts debt"
        if (totalInvestments > 0) summaryParts += "$totalInvestments investment"
        if (totalTx > 0) summaryParts += "+$totalTx tx"
        val msg = if (errors.isNotEmpty() && summaryParts.isEmpty()) {
            errors.joinToString("; ")
        } else {
            val detail = if (summaryParts.isEmpty()) "up to date" else summaryParts.joinToString(", ")
            "Synced ${items.size} institution(s): $detail"
        }
        return PlaidSyncResult(
            ok = errors.size < items.size,
            accountsSynced = totalDebts + totalInvestments,
            transactionsAdded = totalTx,
            newCursor = lastCursor,
            message = msg,
        )
    }

    /** Backwards-compatible wrapper that syncs all linked Plaid institutions. */
    fun syncBankData(db: BudgetPilotDbHelper, settings: AppSettings): PlaidSyncResult =
        syncAllItems(db, settings)

    private fun mapPlaidCategory(primary: String, merchant: String): String {
        return when (primary.uppercase()) {
            "FOOD_AND_DRINK" -> {
                val inferred = CardAlertParser.inferCategory(merchant)
                if (inferred in setOf("Groceries", "Delivery & Coffee", "Dining Out")) inferred else "Dining Out"
            }
            "GENERAL_MERCHANDISE" -> "Shopping"
            "TRANSPORTATION" -> "Transportation"
            "TRAVEL" -> "Travel & Rideshare"
            "ENTERTAINMENT" -> "Entertainment"
            "RENT_AND_UTILITIES" -> if ("rent" in merchant.lowercase()) "Housing & Rent" else "Utilities"
            "MEDICAL" -> "Healthcare"
            "PERSONAL_CARE" -> "Personal Care"
            else -> CardAlertParser.inferCategory(merchant)
        }
    }
}
