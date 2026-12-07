package pl.kamil.blitzer

import java.util.Calendar

/**
 * Ograniczenia prędkości dla ciężarówki powyżej 7,5 t.
 *
 * DE (StVO §3, §18): teren zabudowany 50, autostrada 80,
 *     Kraftfahrstraße z rozdzielonymi jezdniami 80, pozostałe poza miastem 60.
 * PL (PoRD art. 20, pow. 3,5 t): zabudowany 50, autostrada/ekspresowa 80,
 *     dwujezdniowa z min. 2 pasami w każdą stronę 80, pozostałe 70.
 * AT (pow. 3,5 t): miasto 50, poza miastem 70, autostrada/droga ekspresowa 80
 *     (ciężarówki pow. 7,5 t w nocy 22-5 na autostradzie zwykle 60).
 * CZ (pow. 3,5 t): obec 50, poza obcem 80, autostrada 80.
 *
 * Zawsze bierzemy NIŻSZĄ wartość z: reguły kraju, znaku (maxspeed), znaku dla
 * ciężarówek (maxspeed:hgv).
 */
object SpeedRules {

    data class Result(val limit: Int?, val info: String)

    private val urbanHighways = setOf("residential", "living_street")

    fun parseNumber(v: String?): Int? {
        if (v == null) return null
        val t = v.trim()
        val num = Regex("^(\\d+)").find(t)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return if (t.contains("mph")) (num * 1.609).toInt() else num
    }

    private fun zone(tags: Map<String, String>): String? {
        val candidates = listOfNotNull(
            tags["maxspeed"], tags["maxspeed:type"], tags["zone:maxspeed"], tags["source:maxspeed"]
        )
        for (c in candidates) {
            val l = c.lowercase()
            if (l.contains("urban") && !l.contains("rural")) return "urban"
            if (l.contains("rural")) return "rural"
            if (l.contains("motorway")) return "motorway"
        }
        return null
    }

    fun forTruck(country: String?, way: Way?): Result {
        if (way == null) return Result(null, "brak drogi")
        val tags = way.tags
        val hw = way.highway
        val c = (country ?: "").uppercase()

        val zone = zone(tags)
        val urban = zone == "urban" || (zone == null && hw in urbanHighways)
        val motorway = hw == "motorway" || hw == "motorway_link"
        val motorroad = tags["motorroad"] == "yes"
        val lanes = tags["lanes"]?.toIntOrNull() ?: 0

        val rule: Int?
        val why: String
        when (c) {
            "DE" -> when {
                urban -> { rule = 50; why = "teren zabudowany" }
                motorway -> { rule = 80; why = "autostrada" }
                motorroad && way.oneway -> { rule = 80; why = "Kraftfahrstraße" }
                else -> { rule = 60; why = "poza miastem (pow. 7,5 t)" }
            }
            "PL" -> when {
                urban -> { rule = 50; why = "teren zabudowany" }
                motorway -> { rule = 80; why = "autostrada" }
                motorroad -> { rule = 80; why = "ekspresowa" }
                way.oneway && lanes >= 2 && hw.startsWith("trunk") || way.oneway && lanes >= 2 && hw.startsWith("primary") ->
                    { rule = 80; why = "dwujezdniowa" }
                else -> { rule = 70; why = "poza terenem zabudowanym" }
            }
            "AT" -> when {
                urban -> { rule = 50; why = "Ortsgebiet" }
                motorway || motorroad -> {
                    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                    if (h >= 22 || h < 5) { rule = 60; why = "autostrada noc" }
                    else { rule = 80; why = "autostrada" }
                }
                else -> { rule = 70; why = "Freiland" }
            }
            "CZ" -> when {
                urban -> { rule = 50; why = "obec" }
                else -> { rule = 80; why = "mimo obec" }
            }
            else -> when {
                urban -> { rule = 50; why = "zabudowany ($c?)" }
                motorway || motorroad -> { rule = 80; why = "autostrada ($c?)" }
                else -> { rule = 70; why = "poza miastem ($c?)" }
            }
        }

        val posted = parseNumber(tags["maxspeed"])
        val postedHgv = parseNumber(tags["maxspeed:hgv"])
        var limit = rule
        var info = why
        if (posted != null && (limit == null || posted < limit)) {
            limit = posted; info = "znak"
        }
        if (postedHgv != null && (limit == null || postedHgv < limit)) {
            limit = postedHgv; info = "znak dla ciężarówek"
        }
        return Result(limit, info)
    }
}
