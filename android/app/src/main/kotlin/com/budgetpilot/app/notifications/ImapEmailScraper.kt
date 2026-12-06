package com.budgetpilot.app.notifications

import android.content.Context
import com.budgetpilot.app.data.BudgetPilotDbHelper
import com.budgetpilot.app.data.TransactionItem
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class ImapSyncResult(
    val ok: Boolean,
    val checked: Int,
    val newPurchases: Int,
    val balanceUpdates: Int,
    val message: String,
)

object ImapEmailScraper {

    private val imapDateFmt = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US)

    private fun quote(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun sendCmd(
        tag: String,
        cmd: String,
        writer: BufferedWriter,
        reader: BufferedReader,
    ): Pair<Boolean, List<String>> {
        writer.write("$tag $cmd\r\n")
        writer.flush()
        val lines = mutableListOf<String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.startsWith("$tag ")) {
                val ok = line.startsWith("$tag OK")
                lines += line
                return ok to lines
            }
            lines += line
        }
        return false to lines
    }

    private fun stripHtml(raw: String): String {
        return raw
            .replace(Regex("(?is)<(script|style).*?>.*?</\\1>"), " ")
            .replace(Regex("(?s)<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("=20", " ")
            .replace("=\r\n", "")
            .replace("=\n", "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun syncNow(context: Context, db: BudgetPilotDbHelper): ImapSyncResult {
        val s = db.getSettings()
        if (s.emailUsername.isBlank() || s.emailPassword.isBlank()) {
            return ImapSyncResult(false, 0, 0, 0, "Enter your email address and App Password first.")
        }

        val host = s.emailImapHost.ifBlank { "imap.gmail.com" }
        val filters = s.emailSenderFilter.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
        val sinceStr = LocalDate.now().minusDays(s.emailLookbackDays.coerceIn(1, 30).toLong()).format(imapDateFmt)

        var sock: SSLSocket? = null
        var checked = 0
        var newPurchases = 0
        var balanceUpdates = 0

        return try {
            sock = SSLSocketFactory.getDefault().createSocket(host, 993) as SSLSocket
            sock.soTimeout = 15_000
            val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(sock.outputStream, Charsets.UTF_8))

            // Read greeting
            reader.readLine()

            var tagNum = 1
            fun nextTag() = "A%03d".format(tagNum++)

            val (loginOk, loginResp) = sendCmd(nextTag(), "LOGIN ${quote(s.emailUsername)} ${quote(s.emailPassword)}", writer, reader)
            if (!loginOk) {
                return ImapSyncResult(false, 0, 0, 0, "IMAP login failed (use a Gmail App Password). ${loginResp.lastOrNull().orEmpty()}")
            }

            val (selOk, _) = sendCmd(nextTag(), "EXAMINE INBOX", writer, reader)
            if (!selOk) return ImapSyncResult(false, 0, 0, 0, "Could not open INBOX.")

            val (searchOk, searchLines) = sendCmd(nextTag(), "SEARCH SINCE $sinceStr", writer, reader)
            if (!searchOk) return ImapSyncResult(false, 0, 0, 0, "IMAP SEARCH failed.")

            val ids = searchLines
                .firstOrNull { it.startsWith("* SEARCH") }
                ?.removePrefix("* SEARCH")
                ?.trim()
                ?.split(Regex("\\s+"))
                ?.filter { it.isNotBlank() }
                ?.takeLast(60)
                ?: emptyList()

            for (id in ids) {
                checked++
                val (hdrOk, hdrLines) = sendCmd(
                    nextTag(),
                    "FETCH $id (BODY.PEEK[HEADER.FIELDS (FROM SUBJECT MESSAGE-ID DATE)])",
                    writer,
                    reader,
                )
                if (!hdrOk) continue
                val hdrBlob = hdrLines.joinToString("\n")
                val from = Regex("(?im)^From:\\s*(.+)$").find(hdrBlob)?.groupValues?.get(1)?.trim().orEmpty()
                val subject = Regex("(?im)^Subject:\\s*(.+)$").find(hdrBlob)?.groupValues?.get(1)?.trim().orEmpty()
                val msgId = Regex("(?im)^Message-ID:\\s*(.+)$").find(hdrBlob)?.groupValues?.get(1)?.trim()
                    ?: "imap:$host:$id"

                val hay = "$from $subject".lowercase()
                if (filters.isNotEmpty() && filters.none { it in hay }) continue

                val dedupKey = "email:$msgId"
                if (db.isAlertProcessed(dedupKey)) continue

                val (bodyOk, bodyLines) = sendCmd(nextTag(), "FETCH $id (BODY.PEEK[TEXT])", writer, reader)
                val bodyClean = if (bodyOk) stripHtml(bodyLines.drop(1).dropLast(1).joinToString(" ")).take(6000) else ""

                val parsed = CardAlertParser.parse(subject, bodyClean, sourceLabel = "email_alert") ?: continue
                when (parsed) {
                    is ParsedCardAlert.Purchase -> {
                        val tx = db.addTransaction(
                            TransactionItem(
                                date = parsed.date,
                                merchant = parsed.merchant,
                                category = parsed.category,
                                amount = parsed.amount,
                                txType = "expense",
                                source = "email_alert",
                                notes = parsed.notes,
                            )
                        )
                        db.markAlertProcessed(dedupKey, "purchase", "$${tx.amount} at ${tx.merchant}")
                        newPurchases++
                        val snap = db.buildSnapshot()
                        LocalAlertNotifier.notifyForPurchase(context, db, tx, snap.analytics)
                    }
                    is ParsedCardAlert.BalanceUpdate -> {
                        if (parsed.cardLast4.isNotBlank()) {
                            db.listDebts().firstOrNull { parsed.cardLast4 in it.name }?.let { match ->
                                db.updateDebtBalance(match.id, parsed.balance)
                            }
                        }
                        db.markAlertProcessed(dedupKey, "balance", "Balance $${parsed.balance}")
                        balanceUpdates++
                    }
                }
            }

            sendCmd(nextTag(), "LOGOUT", writer, reader)
            ImapSyncResult(
                ok = true,
                checked = checked,
                newPurchases = newPurchases,
                balanceUpdates = balanceUpdates,
                message = "Checked $checked inbox emails -> $newPurchases purchases, $balanceUpdates balance updates.",
            )
        } catch (e: Exception) {
            ImapSyncResult(false, checked, newPurchases, balanceUpdates, "IMAP error: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
    }
}
