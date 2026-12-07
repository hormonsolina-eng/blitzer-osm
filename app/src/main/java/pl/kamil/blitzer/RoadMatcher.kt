package pl.kamil.blitzer

import android.content.Context
import android.location.Geocoder
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ExecutorService

/**
 * Rozpoznaje drogę, po której jedziesz, przez serwer Valhalla (FOSSGIS, dane OSM)
 * i kraj przez Geocoder telefonu (zapasowo Nominatim).
 */
class RoadMatcher(private val ctx: Context, private val exec: ExecutorService) {

    @Volatile var current: Way? = null
        private set
    @Volatile var country: String? = null
        private set
    @Volatile var lastError: String? = null
        private set

    @Volatile private var fetching = false
    @Volatile private var lastFetch = 0L
    @Volatile private var lastLat = Double.NaN
    @Volatile private var lastLon = Double.NaN
    @Volatile private var failures = 0
    @Volatile private var lastOk = 0L

    @Volatile private var countryFetching = false
    @Volatile private var countryAt = 0L
    @Volatile private var countryLat = Double.NaN
    @Volatile private var countryLon = Double.NaN

    fun update(lat: Double, lon: Double, heading: Double?): Way? {
        val now = System.currentTimeMillis()
        val moved = lastLat.isNaN() || Geo.dist(lat, lon, lastLat, lastLon) > 60
        val wait = if (failures == 0) 4_000L else minOf(60_000L, 5_000L shl minOf(failures, 4))
        if (moved && !fetching && now - lastFetch > wait) {
            fetching = true
            lastFetch = now
            exec.execute {
                try {
                    current = locate(lat, lon, heading)
                    lastLat = lat
                    lastLon = lon
                    lastError = null
                    failures = 0
                    lastOk = System.currentTimeMillis()
                } catch (e: Exception) {
                    lastError = e.message ?: "błąd"
                    failures++
                } finally {
                    fetching = false
                }
            }
        }
        // kraj: co 3 minuty albo co 5 km
        val farForCountry = countryLat.isNaN() || Geo.dist(lat, lon, countryLat, countryLon) > 5000
        if (!countryFetching && (country == null || farForCountry || now - countryAt > 180_000) &&
            now - countryAt > 15_000
        ) {
            countryFetching = true
            countryAt = now
            exec.execute {
                try {
                    val c = detectCountry(lat, lon)
                    if (c != null) {
                        country = c
                        countryLat = lat
                        countryLon = lon
                    }
                } catch (_: Exception) {
                } finally {
                    countryFetching = false
                }
            }
        }
        // Dane starsze niż 60 s uznajemy za nieaktualne
        if (now - lastOk > 60_000) return null
        return current
    }

    private fun httpPost(url: String, body: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 8000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", "BlitzerOSM/1.0 (personal Android app)")
        conn.setRequestProperty("Content-Type", "application/json")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code != 200) {
            conn.disconnect()
            throw IOException(if (code == 429) "serwer zajęty" else "HTTP $code")
        }
        val t = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        return t
    }

    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", "BlitzerOSM/1.0 (personal Android app)")
        val t = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        return t
    }

    /** Pyta Valhallę o najbliższy odcinek drogi i zamienia go na znaczniki w stylu OSM. */
    private fun locate(lat: Double, lon: Double, heading: Double?): Way? {
        val loc = JSONObject()
        loc.put("lat", lat)
        loc.put("lon", lon)
        loc.put("radius", 25)
        val req = JSONObject()
        req.put("locations", JSONArray().put(loc))
        req.put("costing", "truck")
        req.put("verbose", true)
        val resp = JSONArray(httpPost("https://valhalla1.openstreetmap.de/locate", req.toString()))
        val edges = resp.getJSONObject(0).optJSONArray("edges") ?: return null
        if (edges.length() == 0) return null

        // wybierz odcinek zgodny z kierunkiem jazdy
        var best: JSONObject? = null
        var bestScore = 0.0
        val perWay = HashMap<Long, Int>()
        for (i in 0 until edges.length()) {
            val e = edges.getJSONObject(i)
            val wid = e.optJSONObject("edge_info")?.optLong("way_id") ?: 0L
            perWay[wid] = (perWay[wid] ?: 0) + 1
            val dist = e.optDouble("distance", 0.0)
            val h = e.optDouble("heading", Double.NaN)
            val diff = if (heading == null || h.isNaN()) 0.0 else Geo.angleDiff(h, heading)
            val score = diff + dist
            if (best == null || score < bestScore) {
                best = e
                bestScore = score
            }
        }
        val e = best ?: return null
        val info = e.optJSONObject("edge_info") ?: JSONObject()
        val edge = e.optJSONObject("edge") ?: JSONObject()
        val cls = edge.optJSONObject("classification") ?: JSONObject()
        val wayId = info.optLong("way_id")

        val tags = HashMap<String, String>()
        var hw = cls.optString("classification", "road")
        if (hw == "service_other") hw = "service"
        if (cls.optBoolean("link")) hw = "${hw}_link"
        tags["highway"] = hw
        val single = (perWay[wayId] ?: 1) == 1
        if (single) tags["oneway"] = "yes"
        val lanes = edge.optInt("lane_count", 0)
        if (lanes > 0) tags["lanes"] = lanes.toString()
        // trunk z rozdzieloną jezdnią to w praktyce droga ekspresowa / Kraftfahrstraße
        if (hw == "trunk" && single) tags["motorroad"] = "yes"
        val sl = info.opt("speed_limit")
        if (sl is Number) {
            val v = sl.toInt()
            if (v in 5..200) tags["maxspeed"] = v.toString()
        } else if (sl is String) {
            val v = sl.toIntOrNull()
            if (v != null && v in 5..200) tags["maxspeed"] = v.toString()
        }
        val names = info.optJSONArray("names")
        if (names != null && names.length() > 0) {
            val list = ArrayList<String>()
            for (i in 0 until minOf(2, names.length())) list.add(names.optString(i))
            tags["name"] = list.joinToString(" / ")
        }
        return Way(wayId, tags, DoubleArray(0), DoubleArray(0))
    }

    private fun detectCountry(lat: Double, lon: Double): String? {
        try {
            if (Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                val list = Geocoder(ctx, Locale.US).getFromLocation(lat, lon, 1)
                val cc = list?.firstOrNull()?.countryCode
                if (!cc.isNullOrBlank()) return cc.uppercase()
            }
        } catch (_: Exception) {
        }
        val url = String.format(
            Locale.US,
            "https://nominatim.openstreetmap.org/reverse?format=json&zoom=3&lat=%.5f&lon=%.5f", lat, lon
        )
        val j = JSONObject(httpGet(url))
        val cc = j.optJSONObject("address")?.optString("country_code") ?: return null
        return if (cc.isBlank()) null else cc.uppercase()
    }
}
