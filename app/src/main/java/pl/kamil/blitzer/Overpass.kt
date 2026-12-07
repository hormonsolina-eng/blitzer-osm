package pl.kamil.blitzer

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

object Overpass {

    private val servers = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter"
    )

    /** Serwer, który ostatnio zadziałał – próbujemy go jako pierwszy. */
    @Volatile private var preferred = 0

    private fun post(server: String, query: String, timeoutMs: Int): String {
        val conn = URL(server).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 10000
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("User-Agent", "BlitzerOSM/1.0 (personal Android app)")
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        conn.setRequestProperty("Accept", "application/json, */*")
        val body = "data=" + URLEncoder.encode(query, "UTF-8")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code != 200) {
            conn.disconnect()
            throw IOException(
                when (code) {
                    429 -> "serwer zajęty (za dużo zapytań)"
                    504 -> "serwer przeciążony"
                    else -> "HTTP $code"
                }
            )
        }
        val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        conn.disconnect()
        if (!text.trimStart().startsWith("{")) {
            // Overpass zwraca błędy jako HTML/XML
            val err = Regex("Error</strong>:\\s*([^<]{0,80})").find(text)?.groupValues?.get(1)
            throw IOException("błąd serwera" + (err?.let { ": " + it.trim() } ?: ""))
        }
        return text
    }

    fun query(query: String, timeoutMs: Int): JSONObject {
        val errors = ArrayList<String>()
        val start = preferred
        for (k in servers.indices) {
            val idx = (start + k) % servers.size
            val s = servers[idx]
            try {
                val json = JSONObject(post(s, query, timeoutMs))
                preferred = idx
                return json
            } catch (e: Exception) {
                val host = URL(s).host.removePrefix("overpass.").removePrefix("overpass-")
                errors.add("$host: ${shortError(e)}")
            }
        }
        throw IOException(errors.joinToString("; "))
    }

    private fun shortError(e: Exception): String {
        val m = e.message ?: e.javaClass.simpleName
        return when {
            e is java.net.SocketTimeoutException || m.contains("timeout", true) -> "brak odpowiedzi"
            e is java.net.UnknownHostException -> "brak internetu"
            m.contains("failed to connect", true) -> "nie można połączyć"
            m.length > 60 -> m.take(60) + "…"
            else -> m
        }
    }

    /** Pobiera wszystkie stałe fotoradary (highway=speed_camera) dla kraju, np. "DE". */
    fun downloadCameras(country: String): List<Camera> {
        val q = """
            [out:json][timeout:300];
            area["ISO3166-1"="$country"][admin_level=2]->.a;
            node["highway"="speed_camera"](area.a);
            out body;
        """.trimIndent()
        val json = query(q, 330_000)
        val arr = json.getJSONArray("elements")
        val out = ArrayList<Camera>(arr.length())
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            if (e.optString("type") != "node") continue
            val tags = e.optJSONObject("tags")
            val max = SpeedRules.parseNumber(tags?.optString("maxspeed", null as String?))
            out.add(Camera(e.getLong("id"), e.getDouble("lat"), e.getDouble("lon"), max, country))
        }
        return out
    }

    /** Drogi w promieniu radius metrów + kod kraju. */
    fun roads(lat: Double, lon: Double, radius: Int): Pair<List<Way>, String?> {
        val la = String.format(Locale.US, "%.6f", lat)
        val lo = String.format(Locale.US, "%.6f", lon)
        val q = """
            [out:json][timeout:25];
            way(around:$radius,$la,$lo)["highway"~"^(motorway|motorway_link|trunk|trunk_link|primary|primary_link|secondary|secondary_link|tertiary|tertiary_link|unclassified|residential|living_street|road)$"];
            out tags geom;
            is_in($la,$lo)->.c;
            area.c[admin_level=2]["ISO3166-1"];
            out tags;
        """.trimIndent()
        val json = query(q, 30_000)
        val arr = json.getJSONArray("elements")
        val ways = ArrayList<Way>()
        var country: String? = null
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val tagsObj = e.optJSONObject("tags")
            val tags = HashMap<String, String>()
            if (tagsObj != null) {
                val it = tagsObj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    tags[k] = tagsObj.optString(k)
                }
            }
            when (e.optString("type")) {
                "area" -> tags["ISO3166-1"]?.let { country = it.uppercase() }
                "way" -> {
                    val g = e.optJSONArray("geometry") ?: continue
                    val n = g.length()
                    if (n < 2) continue
                    val las = DoubleArray(n)
                    val los = DoubleArray(n)
                    for (j in 0 until n) {
                        val p = g.getJSONObject(j)
                        las[j] = p.getDouble("lat")
                        los[j] = p.getDouble("lon")
                    }
                    ways.add(Way(e.getLong("id"), tags, las, los))
                }
            }
        }
        return Pair(ways, country)
    }
}
