package com.pingpaisa.app.data

/**
 * Turns a bank debit SMS into a [Transaction]. Each bank words its SMS differently,
 * so there is one parser per bank format; [parse] tries them in turn.
 */
object SmsParser {

    fun parse(smsText: String): Transaction? =
        parseHdfc(smsText) ?: parseIcici(smsText)

    // ---------------- HDFC ----------------
    // Sent Rs.2.00
    // From HDFC Bank A/C *1234
    // To SANTOSH YADAV
    // On 17/09/26
    // Ref 626022634234

    // Matches: "Sent Rs.2.00"
    private val amountRegex = Regex("""Sent Rs\.?\s?([\d,]+\.?\d*)""")

    // Matches: "To SANTOSH YADAV" (stops at newline)
    private val toRegex = Regex("""To\s+([A-Za-z\s]+?)\n""")

    // Matches: "On 17/09/26"
    private val dateRegex = Regex("""On\s+(\d{2}/\d{2}/\d{2})""")

    // Matches: "Ref 626022634234"
    private val refRegex = Regex("""Ref\s+(\d+)""")

    private fun parseHdfc(smsText: String): Transaction? {
        val amountMatch = amountRegex.find(smsText) ?: return null
        val toMatch = toRegex.find(smsText) ?: return null
        val dateMatch = dateRegex.find(smsText) ?: return null
        val refMatch = refRegex.find(smsText) ?: return null

        val amount = amountMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val recipient = toMatch.groupValues[1].trim()
        val date = dateMatch.groupValues[1]
        val ref = refMatch.groupValues[1]

        return Transaction(
            amount = amount,
            recipient = recipient,
            date = date,
            refNumber = ref,
            rawText = smsText
        )
    }

    // ---------------- ICICI ----------------
    // ICICI Bank Acct XX984 debited for Rs 50.00 on 06-Dec-26; ARYA GOEL credited.
    // UPI:320786142514. Call 18002662 for dispute. SMS BLOCK 984 to 9215676766.

    private val iciciRegex = Regex(
        """debited for Rs\.?\s?([\d,]+\.?\d*)\s+on\s+(\d{1,2})-([A-Za-z]{3})-(\d{2});\s*(.+?)\s+credited\.?\s*UPI[:\s]*(\d+)""",
        RegexOption.IGNORE_CASE
    )

    private val months = listOf(
        "jan", "feb", "mar", "apr", "may", "jun",
        "jul", "aug", "sep", "oct", "nov", "dec"
    )

    private fun parseIcici(smsText: String): Transaction? {
        val match = iciciRegex.find(smsText) ?: return null
        val (amountText, day, monthName, year, name, ref) = match.destructured

        val amount = amountText.replace(",", "").toDoubleOrNull() ?: return null
        val month = months.indexOf(monthName.lowercase()) + 1
        if (month == 0) return null

        return Transaction(
            amount = amount,
            recipient = name.trim(),
            // Stored as "dd/MM/yy", the same format as HDFC, so the rest of the app reads it the same way.
            date = "%02d/%02d/%s".format(day.toInt(), month, year),
            refNumber = ref,
            rawText = smsText
        )
    }
}
