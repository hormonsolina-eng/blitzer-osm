package pl.kamil.blitzer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.floor

/** Baza fotoradarów w pamięci z prostą siatką do szybkiego wyszukiwania. */
object CameraDb {
    private const val FILE = "cameras.json"
    private const val CELL = 50.0 // 1/50 stopnia ≈ 2,2 km

    private val lock = Any()
    private var downloaded: List<Camera> = emptyList()
    private var grid: HashMap<Long, MutableList<Camera>> = HashMap()
    @Volatile var loaded = false
    @Volatile var osmCount = 0
    @Volatile var myCount = 0
    @Volatile var countries = ""

    private fun key(i: Long, j: Long): Long = (i shl 32) xor (j and 0xffffffffL)

    fun ensureLoaded(ctx: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val f = File(ctx.filesDir, FILE)
            copyBundledIfNewer(ctx, f)
            downloaded = if (f.exists()) readFile(f) else emptyList()
            rebuild(ctx)
            loaded = true
        }
    }

    @Volatile var info = ""

    /** Baza wbudowana w APK (budowana co miesiąc na GitHubie) – kopiowana po każdej aktualizacji aplikacji. */
    private fun copyBundledIfNewer(ctx: Context, f: File) {
        try {
            val vc = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
            val sp = ctx.getSharedPreferences("blitzer", Context.MODE_PRIVATE)
            try {
                info = ctx.assets.open("cameras_info.txt").bufferedReader().use { it.readText() }.trim()
            } catch (_: Exception) {
            }
            if (!f.exists() || sp.getLong("bundled", -1L) != vc) {
                ctx.assets.open("cameras.json").use { inp -> f.outputStream().use { inp.copyTo(it) } }
                sp.edit().putLong("bundled", vc).apply()
            }
        } catch (_: Exception) {
        }
    }

    private fun readFile(f: File): List<Camera> {
        return try {
            val arr = JSONArray(f.readText())
            val out = ArrayList<Camera>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val m = o.optInt("m", 0)
                out.add(Camera(o.getLong("i"), o.getDouble("a"), o.getDouble("o"), if (m > 0) m else null, o.optString("c")))
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveDownloaded(ctx: Context, cams: List<Camera>) {
        val arr = JSONArray()
        for (c in cams) {
            val o = JSONObject()
            o.put("i", c.id); o.put("a", c.lat); o.put("o", c.lon)
            o.put("m", c.maxspeed ?: 0); o.put("c", c.country)
            arr.put(o)
        }
        File(ctx.filesDir, FILE).writeText(arr.toString())
        synchronized(lock) {
            downloaded = cams
            rebuild(ctx)
            loaded = true
        }
    }

    fun allDownloaded(): List<Camera> = synchronized(lock) { ArrayList(downloaded) }

    fun downloadedFor(country: String): List<Camera> =
        synchronized(lock) { downloaded.filter { it.country == country } }

    /** Wywołaj po zmianie listy Twoich zgłoszeń. */
    fun rebuild(ctx: Context) {
        synchronized(lock) {
            val mine = Reports.all(ctx).map { Camera(-it.id, it.lat, it.lon, it.maxspeed, "moje") }
            val g = HashMap<Long, MutableList<Camera>>()
            for (c in downloaded + mine) {
                val k = key(floor(c.lat * CELL).toLong(), floor(c.lon * CELL).toLong())
                g.getOrPut(k) { ArrayList() }.add(c)
            }
            grid = g
            osmCount = downloaded.size
            myCount = mine.size
            countries = downloaded.map { it.country }.distinct().sorted().joinToString(", ")
        }
    }

    /** Fotoradary w promieniu ok. radius metrów (maks. ~1 km). */
    fun nearby(lat: Double, lon: Double): List<Camera> {
        val g = grid
        val i0 = floor(lat * CELL).toLong()
        val j0 = floor(lon * CELL).toLong()
        val out = ArrayList<Camera>()
        for (di in -1L..1L) for (dj in -1L..1L) {
            g[key(i0 + di, j0 + dj)]?.let { out.addAll(it) }
        }
        return out
    }
}
