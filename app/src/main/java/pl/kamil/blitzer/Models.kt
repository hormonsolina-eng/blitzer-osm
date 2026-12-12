package pl.kamil.blitzer

/** Fotoradar. id > 0 = z OSM, id < 0 = dodany przez Ciebie. */
data class Camera(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val maxspeed: Int?,
    val country: String
)

/** Fotoradar zgłoszony przez Ciebie (głosem lub przyciskiem). */
data class Report(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val bearing: Double,
    val maxspeed: Int?,
    val time: Long,
    val source: String,
    /** new = do sprawdzenia, ok = zatwierdzony, sent = wysłany do OSM */
    val status: String = "new"
)

/** Odcinek drogi z OSM. */
class Way(
    val id: Long,
    val tags: Map<String, String>,
    val lat: DoubleArray,
    val lon: DoubleArray
) {
    val highway: String = tags["highway"] ?: ""
    val oneway: Boolean = tags["oneway"] in setOf("yes", "1", "true", "-1") ||
            highway == "motorway" || tags["junction"] == "roundabout"

    fun label(): String {
        val ref = tags["ref"]
        val name = tags["name"]
        return listOfNotNull(ref, name).joinToString(" ").ifBlank { highway }
    }
}

/** Wspólny stan pokazywany na ekranie. */
object LiveState {
    @Volatile var running = false
    @Volatile var gps = "brak"
    @Volatile var speedKmh = 0.0
    @Volatile var limit: Int? = null
    @Volatile var over = false
    @Volatile var limitInfo = ""
    @Volatile var road = ""
    @Volatile var roadError: String? = null
    @Volatile var country = ""
    @Volatile var nearest = "—"
    @Volatile var voice = "wyłączone"
    @Volatile var micDb = -90.0
    @Volatile var micSilent = false
    @Volatile var heard = ""
    @Volatile var heardAt = 0L
    @Volatile var lastLat = Double.NaN
    @Volatile var lastLon = Double.NaN
    @Volatile var lastBearing = Double.NaN
    @Volatile var message = ""
}
