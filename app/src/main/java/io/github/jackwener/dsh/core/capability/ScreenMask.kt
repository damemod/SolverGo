package io.github.jackwener.dsh.core.capability

/**
 * Built-in, checksum-validated screen privacy mask (pure, JVM-testable).
 *
 * Runs *in addition to* the user's regex rules on every model-facing screen text, so a PRC ID or
 * payment card number is never echoed even when the user has not configured a regex. Checksums and
 * a narrow context exclusion keep order/tracking numbers and timestamps unmasked.
 */
object ScreenMask {
    private val CANDIDATE = Regex("(?<![0-9A-Za-z])[0-9][0-9 \\-]{13,23}[0-9Xx](?![0-9A-Za-z])")
    private val ID18 = Regex("(?<![0-9A-Za-z])[1-9][0-9]{5}(?:19|20)[0-9]{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12][0-9]|3[01])[0-9]{3}[0-9Xx](?![0-9A-Za-z])")
    private val CONTEXT = Regex("订单|单号|物流|快递|运单|流水|发票|编号|订单号|序列号|跟踪|order|tracking|invoice|serial|ticket", RegexOption.IGNORE_CASE)
    private val ID_WEIGHTS = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    private const val ID_CHECK = "10X98765432"

    /** Masks validated IDs and cards, replacing each with a type-coded tail marker. */
    fun mask(text: String): String {
        if (text.length < 15 || !text.any { it.isDigit() }) return text
        val spans = mutableListOf<Pair<IntRange, String>>()
        for (m in ID18.findAll(text)) {
            if (validId(m.value)) spans += m.range to "«身份证 ****${m.value.takeLast(4)}»"
        }
        for (m in CANDIDATE.findAll(text)) {
            val raw = m.value
            val digits = raw.filter { it.isDigit() }
            if (digits.length !in 15..19) continue
            if (spans.any { it.first.first < m.range.last && m.range.first < it.first.last }) continue
            val from = (m.range.first - 12).coerceAtLeast(0)
            val to = (m.range.last + 13).coerceAtMost(text.length)
            if (CONTEXT.containsMatchIn(text.substring(from, to))) continue
            if (!luhn(digits)) continue
            spans += m.range to "«银行卡 ****${digits.takeLast(4)}»"
        }
        if (spans.isEmpty()) return text
        return spans.sortedByDescending { it.first.first }.fold(text) { acc, (range, label) ->
            acc.replaceRange(range, label)
        }
    }

    /** GB 11643-1999 check digit for an 18-digit PRC resident identity number. */
    fun validId(value: String): Boolean {
        if (value.length != 18 || !value.take(17).all { it.isDigit() }) return false
        val sum = ID_WEIGHTS.indices.sumOf { (value[it] - '0') * ID_WEIGHTS[it] }
        return ID_CHECK[sum % 11].equals(value[17], ignoreCase = true)
    }

    /** Luhn check for 15–19 digit payment card numbers. */
    fun luhn(digits: String): Boolean {
        if (digits.length !in 15..19 || !digits.all { it.isDigit() }) return false
        var sum = 0
        var double = false
        for (i in digits.length - 1 downTo 0) {
            var d = digits[i] - '0'
            if (double) { d *= 2; if (d > 9) d -= 9 }
            sum += d
            double = !double
        }
        return sum % 10 == 0
    }
}
