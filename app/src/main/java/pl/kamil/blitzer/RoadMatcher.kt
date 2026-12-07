package pl.kamil.blitzer

import java.util.concurrent.ExecutorService

/** Dopasowuje Twoją pozycję do drogi z OSM (dane pobierane z Overpass, z pamięcią podręczną). */
class RoadMatcher(private val exec: ExecutorService) {

    @Volatile private var ways: List<Way> = emptyList()
    @Volatile var country: String? = null
        private set
    @Volatile private var centerLat = Double.NaN
    @Volatile private var centerLon = Double.NaN
    @Volatile private var lastFetch = 0L
    @Volatile private var fetching = false
    @Volatile var lastError: String? = null
        private set
    @Volatile private var failures = 0

    fun update(lat: Double, lon: Double, heading: Double?): Way? {
        val best = match(lat, lon, heading)
        val farFromCenter = centerLat.isNaN() || Geo.dist(lat, lon, centerLat, centerLon) > 600
        val now = System.currentTimeMillis()
        // Przy błędach czekamy coraz dłużej: 20 s, 40 s, 80 s … maks. 2 min
        val wait = minOf(120_000L, 20_000L shl minOf(failures, 3))
        if ((farFromCenter || best == null) && !fetching && now - lastFetch > wait) {
            fetching = true
            lastFetch = now
            exec.execute {
                try {
                    val (w, c) = Overpass.roads(lat, lon, 1000)
                    ways = w
                    if (c != null) country = c
                    centerLat = lat
                    centerLon = lon
                    lastError = null
                    failures = 0
                } catch (e: Exception) {
                    lastError = e.message
                    failures++
                } finally {
                    fetching = false
                }
            }
        }
        return best
    }

    private fun match(lat: Double, lon: Double, heading: Double?): Way? {
        var best: Way? = null
        var bestScore = Double.MAX_VALUE
        for (w in ways) {
            for (i in 0 until w.lat.size - 1) {
                val d = Geo.distToSegment(lat, lon, w.lat[i], w.lon[i], w.lat[i + 1], w.lon[i + 1])
                if (d > 35) continue
                var penalty = 0.0
                if (heading != null) {
                    val segB = Geo.bearing(w.lat[i], w.lon[i], w.lat[i + 1], w.lon[i + 1])
                    var diff = Geo.angleDiff(segB, heading)
                    if (!w.oneway || w.tags["oneway"] == "-1") diff = minOf(diff, 180 - diff)
                    if (diff > 45) continue
                    penalty = diff * 0.4
                }
                val score = d + penalty
                if (score < bestScore) {
                    bestScore = score
                    best = w
                }
            }
        }
        return best
    }
}
