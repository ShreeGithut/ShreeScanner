package com.shree.scanner

import java.math.BigDecimal

/** Decodes GS1 Application Identifier strings, e.g. 0110078742223176 15 281114 10 SP2646731926 */
object Gs1 {
    private const val GS = '\u001D'

    private val FIXED = mapOf(
        "00" to 18, "01" to 14, "02" to 14, "11" to 6, "12" to 6, "13" to 6,
        "15" to 6, "16" to 6, "17" to 6, "20" to 2
    )
    private val VAR = mapOf(
        "10" to 20, "21" to 20, "22" to 20, "30" to 8, "37" to 8, "240" to 30, "241" to 30,
        "250" to 30, "400" to 30, "401" to 30, "420" to 20, "421" to 15,
        "91" to 90, "92" to 90, "93" to 90, "94" to 90, "95" to 90, "96" to 90, "97" to 90, "98" to 90, "99" to 90
    )
    private val NAMES = mapOf(
        "00" to "Serial Shipping Container Code (SSCC)",
        "01" to "Global Trade Item Number (GTIN)",
        "02" to "GTIN of contained items",
        "10" to "Batch or lot number",
        "11" to "Production date (YYMMDD)",
        "12" to "Due date (YYMMDD)",
        "13" to "Packaging date (YYMMDD)",
        "15" to "Best before date (YYMMDD)",
        "16" to "Sell by date (YYMMDD)",
        "17" to "Expiration date (YYMMDD)",
        "20" to "Product variant",
        "21" to "Serial number",
        "22" to "Consumer product variant",
        "30" to "Count of items",
        "37" to "Count of contained units",
        "240" to "Additional product ID",
        "241" to "Customer part number",
        "250" to "Secondary serial number",
        "400" to "Customer purchase order number",
        "401" to "Consignment number",
        "420" to "Ship-to postal code",
        "421" to "Ship-to postal code (with country)"
    )
    private val DATES = setOf("11", "12", "13", "15", "16", "17")

    private fun measure(c: String) =
        c.length == 4 && c[0] == '3' && c[1] in '1'..'6' && c[2].isDigit() && c[3].isDigit()

    private fun mod10(d: String): Boolean {
        if (d.length < 2 || !d.all { it.isDigit() }) return false
        var sum = 0
        for (k in 0 until d.length - 1) {
            val n = d[d.length - 2 - k] - '0'
            sum += if (k % 2 == 0) n * 3 else n
        }
        return (10 - sum % 10) % 10 == d.last() - '0'
    }

    private fun name(ai: String): String = NAMES[ai] ?: when {
        measure(ai) -> when (ai.take(3)) {
            "310" -> "Net weight (kg)"
            "320" -> "Net weight (lb)"
            "330" -> "Gross weight (kg)"
            else -> "Measurement"
        }
        ai.length == 2 && ai[0] == '9' -> "Company internal information"
        else -> "AI $ai"
    }

    private fun show(ai: String, v: String): String = when {
        ai in DATES -> {
            val day = v.substring(4)
            "20${v.substring(0, 2)}-${v.substring(2, 4)}" + if (day == "00") "" else "-$day"
        }
        measure(ai) -> BigDecimal(v).movePointLeft(ai[3] - '0').toPlainString()
        else -> v
    }

    /** Returns formatted (label, value) rows, or null when the text is not a valid GS1 string. */
    fun rows(raw: String): List<Pair<String, String>>? {
        val s = raw.trim()
        if (s.length < 4) return null
        val pairs = ArrayList<Pair<String, String>>()

        if (s.startsWith("(")) {
            val ms = Regex("\\((\\d{2,4})\\)([^(]+)").findAll(s).toList()
            if (ms.isEmpty() || ms.joinToString("") { it.value } != s) return null
            ms.forEach { pairs.add(it.groupValues[1] to it.groupValues[2]) }
        } else {
            var i = 0
            while (i < s.length) {
                if (s[i] == GS) { i++; continue }
                var ai = ""
                var fixed = 0
                var max = 0
                for (n in 2..4) {
                    if (i + n > s.length) break
                    val c = s.substring(i, i + n)
                    if (FIXED.containsKey(c)) { ai = c; fixed = FIXED.getValue(c); break }
                    if (measure(c)) { ai = c; fixed = 6; break }
                    if (VAR.containsKey(c)) { ai = c; max = VAR.getValue(c); break }
                }
                if (ai.isEmpty()) return null
                i += ai.length
                val v: String
                if (fixed > 0) {
                    if (i + fixed > s.length) return null
                    v = s.substring(i, i + fixed)
                    i += fixed
                } else {
                    var j = i
                    while (j < s.length && s[j] != GS && j - i < max) j++
                    v = s.substring(i, j)
                    i = j
                }
                if (v.isEmpty()) return null
                pairs.add(ai to v)
            }
        }
        if (pairs.isEmpty()) return null

        val out = ArrayList<Pair<String, String>>()
        for ((ai, v) in pairs) {
            if ((FIXED.containsKey(ai) || measure(ai)) && !v.all { it.isDigit() }) return null
            if ((ai == "00" || ai == "01" || ai == "02") && !mod10(v)) return null
            if (ai in DATES) {
                val mo = v.substring(2, 4).toInt()
                val d = v.substring(4).toInt()
                if (mo !in 1..12 || d > 31) return null
            }
            out.add("$ai. ${name(ai)}" to show(ai, v))
        }
        return out
    }
}
