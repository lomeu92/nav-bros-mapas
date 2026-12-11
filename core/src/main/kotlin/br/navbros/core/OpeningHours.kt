package br.navbros.core

/**
 * Horário de funcionamento no formato do OpenStreetMap (opening_hours), na
 * parte que aparece de verdade nos postos, farmácias e lojas:
 * "24/7", "Mo-Fr 08:00-18:00; Sa 08:00-12:00", "Mo-Su 06:00-22:00",
 * "Mo,We 08:00-12:00,14:00-18:00", "Su off", "Fr-Sa 18:00-02:00".
 * O que não entende vira "não sei" (null), nunca um palpite.
 */
object OpeningHours {
    private val DAYS = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")

    /** Aberto agora? [day] 0 = segunda … 6 = domingo; [minute] desde a meia-noite. */
    fun isOpen(text: String?, day: Int, minute: Int): Boolean? {
        val rules = parse(text) ?: return null
        // Hoje, mais o que sobrou da madrugada de ontem (horário que vira a noite).
        val yesterday = (day + 6) % 7
        var open = false
        for (r in effective(rules, day)) for ((a, b) in r.ranges) if (minute >= a && minute < minOf(b, 24 * 60)) open = true
        for (r in effective(rules, yesterday)) for ((_, b) in r.ranges) if (b > 24 * 60 && minute < b - 24 * 60) open = true
        // Dia que não aparece no horário: fechado (é assim no OSM).
        return open
    }

    /** Hora em que fecha hoje (ex.: "18:00"), se estiver aberto. */
    fun closesAt(text: String?, day: Int, minute: Int): String? {
        val rules = parse(text) ?: return null
        if (rules.size == 1 && rules[0].ranges == listOf(0 to 24 * 60) && rules[0].days.size == 7) return null
        for (r in effective(rules, day)) for ((a, b) in r.ranges) {
            if (minute >= a && minute < b) {
                val end = b % (24 * 60)
                return "%02d:%02d".format(end / 60, end % 60)
            }
        }
        return null
    }

    /** "Aberto 24 horas", "Aberto agora · fecha às 18:00", "Fechado agora" ou null. */
    fun status(text: String?, day: Int, minute: Int): String? {
        val open = isOpen(text, day, minute) ?: return null
        if (!open) return "Fechado agora"
        if (text?.trim() == "24/7") return "Aberto 24 horas"
        return closesAt(text, day, minute)?.let { "Aberto agora · fecha às $it" } ?: "Aberto agora"
    }

    private class Rule(val days: Set<Int>, val ranges: List<Pair<Int, Int>>)

    /** As regras de [day]: a última que fala do dia vale (como no OSM). */
    private fun effective(rules: List<Rule>, day: Int): List<Rule> {
        val last = rules.lastOrNull { day in it.days } ?: return emptyList()
        return listOf(last)
    }

    private fun parse(text: String?): List<Rule>? {
        val t = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (t == "24/7") return listOf(Rule((0..6).toSet(), listOf(0 to 24 * 60)))
        val out = ArrayList<Rule>()
        for (part in t.split(';')) {
            val p = part.trim()
            if (p.isEmpty()) continue
            // Feriados ("PH off") ficam de fora: não dá para saber se hoje é feriado.
            if (p.startsWith("PH") || p.startsWith("SH")) continue
            val m = Regex("^((?:(?:Mo|Tu|We|Th|Fr|Sa|Su)(?:-(?:Mo|Tu|We|Th|Fr|Sa|Su))?,?\\s*)+)?\\s*(.*)$").find(p) ?: return null
            val daysText = m.groupValues[1].trim().trimEnd(',')
            val rest = m.groupValues[2].trim().removePrefix(",").trim()
            val days = if (daysText.isEmpty()) (0..6).toSet() else parseDays(daysText) ?: return null
            val ranges = when {
                rest == "off" || rest == "closed" -> emptyList()
                rest == "24/7" || rest == "00:00-24:00" -> listOf(0 to 24 * 60)
                rest.isEmpty() -> return null
                else -> parseRanges(rest) ?: return null
            }
            out += Rule(days, ranges)
        }
        return out.ifEmpty { null }
    }

    private fun parseDays(s: String): Set<Int>? {
        val out = HashSet<Int>()
        for (piece in s.split(',')) {
            val d = piece.trim()
            if (d.isEmpty()) continue
            val ab = d.split('-')
            val a = DAYS.indexOf(ab[0].trim()); if (a < 0) return null
            if (ab.size == 1) { out += a; continue }
            val b = DAYS.indexOf(ab[1].trim()); if (b < 0) return null
            var i = a
            while (true) { out += i; if (i == b) break; i = (i + 1) % 7 }
        }
        return out
    }

    private fun parseRanges(s: String): List<Pair<Int, Int>>? {
        val out = ArrayList<Pair<Int, Int>>()
        for (piece in s.split(',')) {
            val m = Regex("^(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2}):(\\d{2})\\+?$").find(piece.trim()) ?: return null
            val a = m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
            var b = m.groupValues[3].toInt() * 60 + m.groupValues[4].toInt()
            if (a > 24 * 60 || b > 24 * 60) return null
            if (b <= a) b += 24 * 60 // vira a noite
            out += a to b
        }
        return out
    }
}
