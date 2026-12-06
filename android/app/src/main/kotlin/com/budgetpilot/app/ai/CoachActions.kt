package com.budgetpilot.app.ai

import com.budgetpilot.app.data.BudgetPilotDbHelper
import com.budgetpilot.app.data.DebtAccount
import com.budgetpilot.app.data.TransactionItem
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

data class ParsedCoachOutput(
    val cleanText: String,
    val rawActions: List<String>,
    val widgetJson: String,
)

object CoachActionEngine {

    private val actionBlockRegex = Regex("""<APP_ACTION>\s*(\{[\s\S]*?\}|\[[\s\S]*?\])\s*</APP_ACTION>""", RegexOption.IGNORE_CASE)
    private val widgetBlockRegex = Regex("""<UI_WIDGET>\s*(\{[\s\S]*?\})\s*</UI_WIDGET>""", RegexOption.IGNORE_CASE)

    fun parseModelResponse(raw: String): ParsedCoachOutput {
        val actions = actionBlockRegex.findAll(raw).map { it.groupValues[1].trim() }.toList()
        val widgetJson = widgetBlockRegex.find(raw)?.groupValues?.get(1)?.trim().orEmpty()
        val clean = raw
            .replace(actionBlockRegex, "")
            .replace(widgetBlockRegex, "")
            .trim()
        return ParsedCoachOutput(clean, actions, widgetJson)
    }

    /** Execute a single structured app-modification action against on-device SQLite. Returns human-readable confirmation. */
    fun executeAction(db: BudgetPilotDbHelper, obj: JSONObject): String? {
        val kind = obj.optString("action").lowercase().trim()
        return when (kind) {
            "set_budget_cap" -> {
                val cat = obj.optString("category").trim()
                val lim = obj.optDouble("monthly_limit", -1.0)
                if (cat.isBlank() || lim < 0.0 || lim.isNaN()) return null
                val existing = db.listBudgets().firstOrNull { it.category.equals(cat, ignoreCase = true) }
                db.upsertBudget(existing?.category ?: cat, lim, existing?.kind ?: "discretionary")
                "Set ${existing?.category ?: cat} cap to $${lim.toInt()}/mo"
            }
            "add_goal" -> {
                val name = obj.optString("name").trim().ifBlank { "Financial Goal" }
                val target = obj.optDouble("target_amount", 0.0)
                val saved = obj.optDouble("saved_amount", 0.0).takeIf { !it.isNaN() } ?: 0.0
                val targetDate = obj.optString("target_date").ifBlank { LocalDate.now().plusMonths(12).toString() }
                if (target <= 0.0 || target.isNaN()) return null
                db.addGoal(name, target, saved, targetDate)
                "Added goal '$name' ($${target.toInt()} by ${targetDate.take(7)})"
            }
            "set_candidate_rent" -> {
                val rent = obj.optDouble("rent", -1.0)
                if (rent < 0.0 || rent.isNaN()) return null
                val p = db.getProfile()
                db.saveProfile(p.copy(candidateRent = rent))
                "Updated target rent to $${rent.toInt()}/mo"
            }
            "set_extra_debt_payment" -> {
                val amt = obj.optDouble("amount", -1.0)
                if (amt < 0.0 || amt.isNaN()) return null
                val p = db.getProfile()
                db.saveProfile(p.copy(extraDebtPayment = amt))
                "Set extra debt payment to $${amt.toInt()}/mo"
            }
            "set_inflation_rate" -> {
                val pct = obj.optDouble("annual_pct", -1.0)
                if (pct < 0.0 || pct > 25.0 || pct.isNaN()) return null
                val p = db.getProfile()
                db.saveProfile(p.copy(annualInflationPct = pct))
                "Set inflation assumption to ${"%.1f".format(pct)}%/yr"
            }
            "log_purchase" -> {
                val merchant = obj.optString("merchant").trim().ifBlank { "Purchase" }
                val amt = obj.optDouble("amount", 0.0)
                val cat = obj.optString("category").ifBlank { "Auto" }
                if (amt <= 0.0 || amt.isNaN()) return null
                val tx = db.addTransaction(
                    TransactionItem(
                        date = LocalDate.now().toString(),
                        merchant = merchant,
                        category = cat,
                        amount = amt,
                        source = "coach",
                    )
                )
                "Logged $${"%.2f".format(tx.amount)} at ${tx.merchant} (${tx.category})"
            }
            "add_debt" -> {
                val name = obj.optString("name").trim().ifBlank { "Debt" }
                val bal = obj.optDouble("balance", 0.0)
                val apr = obj.optDouble("apr", 20.0).takeIf { !it.isNaN() } ?: 20.0
                val minP = obj.optDouble("min_payment", 50.0).takeIf { !it.isNaN() } ?: 50.0
                if (bal <= 0.0 || bal.isNaN()) return null
                db.addDebt(DebtAccount(0, name, "Credit Card", bal, apr, minP))
                "Added debt '$name' ($${bal.toInt()} @ $apr% APR)"
            }
            else -> null
        }
    }

    fun executeRawActions(db: BudgetPilotDbHelper, rawActions: List<String>): List<String> {
        val applied = mutableListOf<String>()
        for (raw in rawActions) {
            runCatching {
                if (raw.startsWith("[")) {
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        executeAction(db, arr.getJSONObject(i))?.let { applied += it }
                    }
                } else {
                    executeAction(db, JSONObject(raw))?.let { applied += it }
                }
            }
        }
        return applied
    }
}
