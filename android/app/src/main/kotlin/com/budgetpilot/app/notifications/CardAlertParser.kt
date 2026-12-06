package com.budgetpilot.app.notifications

import java.time.LocalDate
import kotlin.math.round

sealed class ParsedCardAlert {
    data class Purchase(
        val amount: Double,
        val merchant: String,
        val category: String,
        val cardLast4: String,
        val date: String,
        val notes: String,
    ) : ParsedCardAlert()

    data class BalanceUpdate(
        val balance: Double,
        val cardLast4: String,
        val date: String,
        val summary: String,
    ) : ParsedCardAlert()
}

object CardAlertParser {

    private val amountRegex = Regex("""\$\s*([0-9]{1,3}(?:,[0-9]{3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)""")
    private val last4Regex = Regex(
        """(?:ending\s+in|ending|acct\s*#?|account\s+ending\s+in|card\s+ending\s+in|\.\.\.|x{2,4})\s*(\d{4})\b""",
        RegexOption.IGNORE_CASE,
    )

    private val purchasePatterns = listOf(
        Regex("""\byou\s+made\s+a\s+\$""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:purchase|charge|transaction|debit)\s+(?:of|for)\s+\$""", RegexOption.IGNORE_CASE),
        Regex("""\b\$\s*[0-9,.]+\s+(?:transaction|purchase|charge|debit)\s+(?:with|at)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:spent|charged|paid)\s+\$""", RegexOption.IGNORE_CASE),
        Regex("""\bwas\s+authorized\b""", RegexOption.IGNORE_CASE),
    )

    private val balanceKeywords = listOf(
        "daily balance",
        "current balance",
        "account balance",
        "statement balance",
        "statement is ready",
        "statement ready",
        "balance is $",
        "balance is ",
        "your balance",
        "balance as of",
        "credit card balance",
        "payment due",
        "minimum payment",
        "available credit",
        "credit limit",
        "account summary",
    )

    private val nonPurchaseKeywords = listOf(
        "payment received",
        "payment posted",
        "thank you for your payment",
        "autopay",
        "direct deposit",
        "refund",
        "credit of $",
        "transfer",
        "wire ",
        "withdrawal",
    )

    private val merchantPatterns = listOf(
        Regex("""\b(?:with|at)\s+([A-Z0-9][A-Za-z0-9&'.,#* / -]{1,48}?)(?:\s+(?:on|for|using|with|ending|has|was|is|in)\b|[.\n\r]|$)""", RegexOption.IGNORE_CASE),
        Regex("""\bto\s+([A-Z0-9][A-Za-z0-9&'.,#* / -]{1,48}?)(?:\s+(?:on|for|using|with|ending|was)\b|[.\n\r]|$)""", RegexOption.IGNORE_CASE),
        Regex("""\bMerchant\s*:\s*([A-Za-z0-9&'.,#* / -]{2,48}?)(?:[\n\r|]|$)""", RegexOption.IGNORE_CASE),
    )

    private val categoryKeywords = linkedMapOf(
        "Groceries" to listOf("trader joe", "whole foods", "kroger", "safeway", "ralphs", "aldi", "costco", "walmart", "sprouts", "publix", "wegmans", "grocery", "market"),
        "Delivery & Coffee" to listOf("doordash", "uber eats", "ubereats", "grubhub", "postmates", "instacart", "starbucks", "dunkin", "peet", "philz", "blue bottle", "coffee", "cafe", "boba"),
        "Dining Out" to listOf("chipotle", "mcdonald", "chick-fil-a", "taco bell", "sweetgreen", "panera", "cava", "shake shack", "in-n-out", "panda express", "pizza", "sushi", "ramen", "grill", "bistro", "restaurant", "burger", "tacos"),
        "Travel & Rideshare" to listOf("uber", "lyft", "lime", "airbnb", "delta", "united", "southwest", "hotel"),
        "Transportation" to listOf("shell", "chevron", "exxon", "mobil", "arco", "gas", "fuel", "metro", "bart", "transit", "parking", "fastrak"),
        "Subscriptions" to listOf("netflix", "spotify", "hulu", "disney+", "apple.com/bill", "icloud", "youtube", "chatgpt", "openai", "claude", "amazon prime", "gym", "planet fitness"),
        "Shopping" to listOf("amazon", "target", "best buy", "apple store", "nike", "zara", "uniqlo", "nordstrom", "sephora", "ikea", "home depot", "etsy", "ebay"),
        "Utilities" to listOf("pg&e", "pge", "edison", "comcast", "xfinity", "verizon", "at&t", "t-mobile", "spectrum", "electric", "internet"),
        "Healthcare" to listOf("cvs", "walgreens", "pharmacy", "dental", "doctor", "clinic", "hospital"),
        "Entertainment" to listOf("amc", "regal", "cinema", "movie", "ticketmaster", "steam", "playstation", "xbox", "concert"),
        "Housing & Rent" to listOf("rent", "apartments", "lease", "landlord"),
        "Insurance" to listOf("geico", "progressive", "state farm", "allstate", "lemonade", "insurance"),
        "Personal Care" to listOf("barber", "salon", "haircut", "spa", "ulta", "laundry"),
    )

    fun inferCategory(text: String): String {
        val lower = text.lowercase()
        for ((cat, kws) in categoryKeywords) {
            if (kws.any { it in lower }) return cat
        }
        return "Other"
    }

    fun parse(
        titleOrSubject: String,
        body: String,
        sourceLabel: String = "notification",
        txDate: String = LocalDate.now().toString(),
    ): ParsedCardAlert? {
        val subj = titleOrSubject.trim()
        val txt = body.trim()
        val combined = "$subj\n$txt"
        val lower = combined.lowercase()
        val subjLower = subj.lowercase()

        val amtMatch = amountRegex.find(combined) ?: return null
        val amount = round(amtMatch.groupValues[1].replace(",", "").toDouble() * 100.0) / 100.0
        if (amount <= 0.0) return null

        val last4 = last4Regex.find(combined)?.groupValues?.get(1) ?: ""

        val isBalanceSubject = balanceKeywords.any { it in subjLower } || "balance" in subjLower
        val isBalanceBody = balanceKeywords.any { it in lower }
        val isNonPurchase = nonPurchaseKeywords.any { it in lower }
        val isExplicitPurchase = purchasePatterns.any { it.containsMatchIn(combined) }

        // Balance/statement alerts NEVER count as spending!
        if (isBalanceSubject || isBalanceBody) {
            return ParsedCardAlert.BalanceUpdate(
                balance = amount,
                cardLast4 = last4,
                date = txDate.take(10),
                summary = subj.ifBlank { txt.take(100) },
            )
        }
        if (isNonPurchase) return null

        if (isExplicitPurchase) {
            var merchant = "Card Purchase"
            for (pat in merchantPatterns) {
                val m = pat.find(combined)
                if (m != null) {
                    val cand = m.groupValues[1].trim(' ', '-', ':', ',', '.', '#', '*')
                    if (cand.length >= 2 && !cand.lowercase().startsWith("your ") && !cand.lowercase().startsWith("account")) {
                        merchant = cand.take(56)
                        break
                    }
                }
            }
            val category = inferCategory("$merchant $subj")
            return ParsedCardAlert.Purchase(
                amount = amount,
                merchant = merchant,
                category = category,
                cardLast4 = last4,
                date = txDate.take(10),
                notes = "Captured via $sourceLabel: ${combined.replace("\n", " ").take(140)}",
            )
        }

        return null
    }
}
