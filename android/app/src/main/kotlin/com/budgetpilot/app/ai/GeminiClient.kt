package com.budgetpilot.app.ai

import com.budgetpilot.app.data.AppSettings
import com.budgetpilot.app.data.ChatMessage
import com.budgetpilot.app.data.DashboardSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object GeminiClient {

    val defaultModels = listOf(
        "gemini-4-hydrogen" to "Gemini 4 Hydrogen (Fast Everyday)",
        "gemini-4-neon" to "Gemini 4 Neon (Frontier)",
        "gemini-4-carbon" to "Gemini 4 Carbon (Deep Reasoning)",
    )

    fun thinkingLevelsForModel(modelId: String): List<Pair<String, String>> {
        val m = modelId.lowercase().trim()
        return when {
            m.startsWith("gemini-4-carbon") -> listOf(
                "AUTO" to "Auto (Default)",
                "LOW" to "Low",
                "MEDIUM" to "Medium",
                "HIGH" to "High",
            )
            else -> listOf(
                "AUTO" to "Auto (Default)",
                "LOW" to "Low",
                "MEDIUM" to "Medium",
                "HIGH" to "High",
                "XHIGH" to "XHigh (Extended)",
            )
        }
    }

    private fun buildContextSnapshot(snap: DashboardSnapshot): String {
        val pc = snap.paycheck
        val r = snap.rent
        val dc = snap.debtComparison
        val an = snap.analytics
        val sb = StringBuilder()
        sb.appendLine("=== LIVE ON-DEVICE FINANCIAL SNAPSHOT ===")
        sb.appendLine("Data Mode: ${if (snap.profile.isDemoData) "DEMO SAMPLE DATA" else "USER REAL NUMBERS"}")
        sb.appendLine("Date: ${an.asOf} (Day ${an.dayOfMonth}/${an.daysInMonth}, ${an.daysRemaining}d left)")
        sb.appendLine("Paycheck: Gross $${"%.0f".format(pc.grossAnnual)}/yr (${snap.profile.state}, ${snap.profile.filingStatus}, ${snap.profile.payFrequency}) -> Net $${"%.2f".format(pc.netPerPaycheck)}/check, Base Monthly Net $${"%.2f".format(pc.monthlyNetBudgetBase)}/mo (Eff Tax ${pc.effectiveTaxRatePct}%)")
        sb.appendLine("Rent Tiers: Debt-Crusher $${r.debtCrusherRent.toInt()}/mo | Balanced $${r.balancedRent.toInt()}/mo | Hard Ceiling $${r.hardCeilingRent.toInt()}/mo | Candidate $${r.candidateRent.toInt()}/mo -> ${r.verdictLabel}")
        sb.appendLine("Debt: Total $${"%.2f".format(dc.totalDebt)} (Nominal APR ${dc.weightedAprPct}%, Real Inflation-Adjusted APR ${dc.realWeightedAprPct}%, Interest burn $${"%.2f".format(dc.monthlyInterestBurn)}/mo). Extra payment: $${dc.extraMonthly.toInt()}/mo -> Avalanche debt-free ${dc.avalanche.payoffDate} (${dc.avalanche.months} mos, nominal interest $${"%.0f".format(dc.avalanche.totalInterest)}, real PV interest $${"%.0f".format(dc.inflationAdjustedInterestAvalanche)}).")
        snap.debts.take(8).forEach {
            sb.appendLine("  * ${it.name}: $${"%.2f".format(it.balance)} @ ${it.apr}% APR, min $${it.minPayment.toInt()}/mo")
        }
        sb.appendLine("Financial Goals (Constraint: $${"%.0f".format(an.monthlyGoalConstraint)}/mo reserved from spending, Inflation ${an.annualInflationPct}%/yr):")
        if (snap.goals.isEmpty()) {
            sb.appendLine("  * None set yet")
        } else {
            snap.goals.forEach {
                sb.appendLine("  * ${it.name}: saved $${it.savedAmount.toInt()} / nominal $${it.targetAmount.toInt()} (inflation-adjusted $${it.inflationAdjustedTarget.toInt()}) by ${it.targetDate} -> requires $${it.monthlyRequired.toInt()}/mo")
            }
        }
        sb.appendLine("Spending & Inflation-Adjusted Regression (${an.annualInflationPct}%/yr CPI): Today $${"%.2f".format(an.todaySpend)} | MTD $${"%.2f".format(an.mtdTotalSpend)} | Goal-Constrained Daily Safe-to-Spend $${"%.2f".format(an.dailySafeToSpend)}/day | Projected EOM $${"%.0f".format(an.projectedEomTotal)} vs Budget $${"%.0f".format(an.totalMonthlyBudget)} | 12-Mo Nominal $${"%.0f".format(an.projected12MoNominal)} vs Real $${"%.0f".format(an.projected12MoReal)} (Inflation drag +$${"%.0f".format(an.annualInflationDrag)}/yr)")
        sb.appendLine("Regression (R^2=${an.rSquared}): ${an.equation}")
        an.behavioralInsights.forEach { sb.appendLine("  * Insight: $it") }
        an.recommendations.take(4).forEach {
            sb.appendLine("  * Cut ${it.category} by $${it.suggestedMonthlyCut.toInt()}/mo -> ${it.debtMonthsSaved} mos faster, saves $${it.debtInterestSaved.toInt()} interest")
        }
        return sb.toString()
    }

    fun fetchLiveModels(apiKey: String): Result<List<Pair<String, String>>> {
        val key = apiKey.trim()
        if (key.isBlank()) return Result.failure(IllegalArgumentException("Enter your Gemini API key first."))
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models?key=$key&pageSize=100")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 12_000
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = BufferedReader(InputStreamReader(stream)).use { it.readText() }
            conn.disconnect()
            if (code !in 200..299) return Result.failure(RuntimeException("HTTP $code: $body"))

            val arr = JSONObject(body).optJSONArray("models") ?: JSONArray()
            val out = mutableListOf<Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val methods = obj.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                if ("generateContent" !in methods) continue
                val id = obj.optString("name", "").removePrefix("models/")
                if (!id.startsWith("gemini-4")) continue
                if (listOf("embedding", "imagen", "veo", "tts").any { it in id }) continue
                val disp = obj.optString("displayName", id)
                out += id to "$id ($disp)"
            }
            out.sortByDescending { it.first }
            Result.success(out)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun callGenerateContent(
        apiKey: String,
        model: String,
        thinkingLevel: String,
        systemInstruction: String,
        contents: JSONArray,
        temperature: Double = 0.45,
    ): Pair<String?, String> {
        val cleanModel = model.trim().ifBlank { "gemini-4-hydrogen" }
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=${apiKey.trim()}")
            val validForModel = thinkingLevelsForModel(cleanModel).map { it.first }.toSet()
            val genCfg = JSONObject().apply {
                put("temperature", temperature)
                put("maxOutputTokens", 1200)
                val lvl = thinkingLevel.trim().uppercase()
                if (lvl != "AUTO" && lvl in validForModel) {
                    put("thinkingConfig", JSONObject().put("thinkingLevel", lvl))
                }
            }
            val payload = JSONObject().apply {
                put(
                    "system_instruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))),
                )
                put("contents", contents)
                put("generationConfig", genCfg)
            }

            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20_000
                readTimeout = 35_000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respText = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            conn.disconnect()

            if (code !in 200..299) {
                val errMsg = try {
                    JSONObject(respText).optJSONObject("error")?.optString("message") ?: "HTTP $code"
                } catch (_: Exception) {
                    "HTTP $code"
                }
                return null to "Gemini API error: $errMsg"
            }

            val candidates = JSONObject(respText).optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) return null to "Gemini returned no candidates."
            val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (!p.optBoolean("thought", false)) {
                    sb.append(p.optString("text", ""))
                }
            }
            val finalText = sb.toString().trim()
            if (finalText.isBlank()) null to "Gemini returned an empty response." else finalText to ""
        } catch (e: Exception) {
            null to "Network error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun localFallbackChat(userMessage: String, snap: DashboardSnapshot, reason: String = ""): String {
        val lower = userMessage.lowercase()
        val pc = snap.paycheck
        val r = snap.rent
        val dc = snap.debtComparison
        val an = snap.analytics
        val suffix = if (reason.isNotBlank()) "\n\n($reason)" else ""

        // Direct on-device action parsing when user asks to modify settings/goals
        val numMatch = Regex("""\$?\s*([0-9]+(?:\.[0-9]+)?)""").find(userMessage)
        val numVal = numMatch?.groupValues?.get(1)?.toDoubleOrNull()

        if ("set rent" in lower && numVal != null) {
            return "Updated your target rent to $${numVal.toInt()}/mo.<APP_ACTION>{\"action\":\"set_candidate_rent\",\"rent\":$numVal}</APP_ACTION>"
        }
        if ("inflation" in lower && ("set" in lower || "change" in lower) && numVal != null) {
            return "Updated inflation rate to $numVal%/yr across all models.<APP_ACTION>{\"action\":\"set_inflation_rate\",\"annual_pct\":$numVal}</APP_ACTION>"
        }
        if ("extra debt" in lower && numVal != null) {
            return "Updated extra monthly debt payment to $${numVal.toInt()}/mo.<APP_ACTION>{\"action\":\"set_extra_debt_payment\",\"amount\":$numVal}</APP_ACTION>"
        }
        if (("add goal" in lower || "save " in lower) && numVal != null && numVal >= 100.0) {
            return "Created your $${numVal.toInt()} savings goal and updated your daily spending limit.<APP_ACTION>{\"action\":\"add_goal\",\"name\":\"Savings Goal\",\"target_amount\":$numVal,\"target_date\":\"${java.time.LocalDate.now().plusMonths(12)}\"}</APP_ACTION>"
        }

        return when {
            listOf("rent", "apartment", "housing", "lease").any { it in lower } ->
                "Here are your goal- & debt-adjusted rent tiers.$suffix" +
                    "<UI_WIDGET>{\"type\":\"metric_grid\",\"title\":\"Rent Tiers\",\"items\":[" +
                    "{\"label\":\"Optimal\",\"value\":\"$${r.debtCrusherRent.toInt()}/mo\",\"sub\":\"Fastest payoff\"}," +
                    "{\"label\":\"Balanced\",\"value\":\"$${r.balancedRent.toInt()}/mo\",\"sub\":\"Safe target\"}," +
                    "{\"label\":\"Max\",\"value\":\"$${r.hardCeilingRent.toInt()}/mo\",\"sub\":\"Hard limit\"}" +
                    "]}</UI_WIDGET>"

            listOf("inflation", "real", "cpi", "purchasing").any { it in lower } ->
                "At ${an.annualInflationPct}%/yr inflation, your real weighted debt APR is ${dc.realWeightedAprPct}% and annual inflation adds ~$${an.annualInflationDrag.toInt()}/yr to living costs.$suffix" +
                    "<UI_WIDGET>{\"type\":\"bar_chart\",\"title\":\"12-Month Cost (Real vs Nominal)\",\"bars\":[" +
                    "{\"label\":\"Real (Today's $)\",\"value\":${an.projected12MoReal.toInt()},\"max\":${kotlin.math.max(1.0, an.projected12MoNominal).toInt()},\"highlight\":false}," +
                    "{\"label\":\"Nominal (+${an.annualInflationPct}% CPI)\",\"value\":${an.projected12MoNominal.toInt()},\"max\":${kotlin.math.max(1.0, an.projected12MoNominal).toInt()},\"highlight\":true}" +
                    "]}</UI_WIDGET>"

            listOf("goal", "save", "saving", "target").any { it in lower } -> {
                val firstGoal = snap.goals.firstOrNull()
                if (firstGoal != null) {
                    "Your goals reserve $${an.monthlyGoalConstraint.toInt()}/mo from spending, keeping your daily limit at $${an.dailySafeToSpend.toInt()}/day.$suffix" +
                        "<UI_WIDGET>{\"type\":\"goal_progress\",\"title\":\"${firstGoal.name.replace("\"", "")}\",\"saved\":${firstGoal.savedAmount},\"target\":${firstGoal.inflationAdjustedTarget},\"monthly_required\":${firstGoal.monthlyRequired},\"target_date\":\"${firstGoal.targetDate}\"}</UI_WIDGET>"
                } else {
                    "You haven't set a financial goal yet. Tell me something like \"Save \$10000 for emergency fund\" and I'll add it and tighten your spending automatically.$suffix"
                }
            }

            listOf("debt", "avalanche", "snowball", "payoff", "apr").any { it in lower } ->
                "Total debt: $${"%.0f".format(dc.totalDebt)} (${dc.weightedAprPct}% nominal / ${dc.realWeightedAprPct}% real APR). Avalanche finishes ${dc.avalanche.payoffDate}.$suffix" +
                    "<UI_WIDGET>{\"type\":\"metric_grid\",\"title\":\"Debt Payoff\",\"items\":[" +
                    "{\"label\":\"Avalanche\",\"value\":\"${dc.avalanche.payoffDate}\",\"sub\":\"${dc.avalanche.months} mos\"}," +
                    "{\"label\":\"Interest Saved\",\"value\":\"$${dc.interestSavedVsMinimums.toInt()}\",\"sub\":\"vs minimums\"}," +
                    "{\"label\":\"Real APR\",\"value\":\"${dc.realWeightedAprPct}%\",\"sub\":\"${an.annualInflationPct}% CPI\"}" +
                    "]}</UI_WIDGET>"

            else -> {
                val topRec = an.recommendations.firstOrNull()
                val widget = if (topRec != null) {
                    "<UI_WIDGET>{\"type\":\"action_card\",\"title\":\"Trim ${topRec.category}\",\"subtitle\":\"Cut $${topRec.suggestedMonthlyCut.toInt()}/mo → ${topRec.debtMonthsSaved} mos sooner\",\"button_label\":\"Set cap to $${kotlin.math.max(0.0, topRec.currentProjected - topRec.suggestedMonthlyCut).toInt()}/mo\",\"action\":{\"action\":\"set_budget_cap\",\"category\":\"${topRec.category}\",\"monthly_limit\":${kotlin.math.max(0.0, topRec.currentProjected - topRec.suggestedMonthlyCut).toInt()}}}</UI_WIDGET>"
                } else ""
                "Safe today: $${"%.0f".format(an.dailySafeToSpend)}/day (goals reserve $${an.monthlyGoalConstraint.toInt()}/mo).$suffix$widget"
            }
        }
    }

    fun chat(
        userMessage: String,
        history: List<ChatMessage>,
        snap: DashboardSnapshot,
        settings: AppSettings,
    ): Pair<String, String> {
        if (settings.geminiApiKey.isBlank()) {
            return localFallbackChat(userMessage, snap) to "On-device"
        }
        val sysPrompt =
            "You are Daikoku, a concise agentic personal finance coach. Answer in 1–3 crisp sentences using ONLY the live numbers below.\n" +
                "CAPABILITIES:\n" +
                "1) To modify the app when the user asks (set budget cap, add financial goal, change rent target, change extra debt payment, change inflation rate, log purchase, add debt), include an <APP_ACTION>JSON</APP_ACTION> tag. Supported schemas:\n" +
                "   - {\"action\":\"set_budget_cap\",\"category\":\"Dining Out\",\"monthly_limit\":150}\n" +
                "   - {\"action\":\"add_goal\",\"name\":\"Emergency Fund\",\"target_amount\":10000,\"saved_amount\":0,\"target_date\":\"2027-12-01\"}\n" +
                "   - {\"action\":\"set_candidate_rent\",\"rent\":1700}\n" +
                "   - {\"action\":\"set_extra_debt_payment\",\"amount\":2000}\n" +
                "   - {\"action\":\"set_inflation_rate\",\"annual_pct\":3.5}\n" +
                "   - {\"action\":\"log_purchase\",\"merchant\":\"Starbucks\",\"amount\":7.50,\"category\":\"Auto\"}\n" +
                "   - {\"action\":\"add_debt\",\"name\":\"Chase 4242\",\"balance\":8500,\"apr\":24.99,\"min_payment\":220}\n" +
                "2) When a visual card or 1-tap action makes the answer clearer, include ONE <UI_WIDGET>JSON</UI_WIDGET> tag using one of these schemas:\n" +
                "   - {\"type\":\"metric_grid\",\"title\":\"...\",\"items\":[{\"label\":\"...\",\"value\":\"...\",\"sub\":\"...\"}]}\n" +
                "   - {\"type\":\"bar_chart\",\"title\":\"...\",\"bars\":[{\"label\":\"...\",\"value\":500,\"max\":1000,\"highlight\":true}]}\n" +
                "   - {\"type\":\"goal_progress\",\"title\":\"...\",\"saved\":1000,\"target\":10000,\"monthly_required\":450,\"target_date\":\"2027-12-01\"}\n" +
                "   - {\"type\":\"action_card\",\"title\":\"...\",\"subtitle\":\"...\",\"button_label\":\"Apply\",\"action\":{...same as APP_ACTION...}}\n\n" +
                buildContextSnapshot(snap)

        val contents = JSONArray()
        history.takeLast(10).forEach { m ->
            val role = if (m.role == "user") "user" else "model"
            contents.put(JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", m.content))))
        }
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userMessage))))

        val (reply, err) = callGenerateContent(
            apiKey = settings.geminiApiKey,
            model = settings.geminiModel,
            thinkingLevel = settings.geminiThinkingLevel,
            systemInstruction = sysPrompt,
            contents = contents,
            temperature = 0.45,
        )
        return if (reply != null) reply to "${settings.geminiModel} (${settings.geminiThinkingLevel})"
        else localFallbackChat(userMessage, snap, err) to "local-fallback"
    }

    fun generateDailySummary(snap: DashboardSnapshot, settings: AppSettings): Pair<String, String> {
        val an = snap.analytics
        val dc = snap.debtComparison
        if (settings.geminiApiKey.isNotBlank()) {
            val sysPrompt =
                "Write a super crisp 3-bullet Daily Briefing (max 55 words total, 1 short sentence per bullet, no markdown headers):\n" +
                    "• Today: spent vs safe-to-spend\n" +
                    "• Watch: #1 spending category to trim\n" +
                    "• Goal: debt-free date & one simple target for tomorrow."
            val contents = JSONArray().put(
                JSONObject().put("role", "user").put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", "Briefing from live data:\n" + buildContextSnapshot(snap))),
                ),
            )
            val (reply, _) = callGenerateContent(
                apiKey = settings.geminiApiKey,
                model = settings.geminiModel,
                thinkingLevel = settings.geminiThinkingLevel,
                systemInstruction = sysPrompt,
                contents = contents,
                temperature = 0.35,
            )
            if (reply != null) return reply to settings.geminiModel
        }

        val topRec = an.recommendations.firstOrNull()
        val watchLine = if (topRec != null) {
            "Cut ${topRec.category} by $${topRec.suggestedMonthlyCut.toInt()}/mo to finish ${topRec.debtMonthsSaved} months sooner."
        } else {
            "All tracked categories are on pace."
        }
        val summary =
            "• Today: Spent $${"%.0f".format(an.todaySpend)} — $${"%.0f".format(an.dailySafeToSpend)}/day safe to spend.\n\n" +
                "• Watch: $watchLine\n\n" +
                "• Goal: Debt-free by ${dc.avalanche.payoffDate} ($${"%.0f".format(dc.totalDebt)} left)."
        return summary to "On-device"
    }
}
