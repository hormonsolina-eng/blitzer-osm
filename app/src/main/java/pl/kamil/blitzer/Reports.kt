package pl.kamil.blitzer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Twoje zgłoszone fotoradary, zapisane w telefonie. */
object Reports {
    private const val FILE = "reports.json"
    private val lock = Any()
    private var cache: MutableList<Report>? = null

    private fun load(ctx: Context): MutableList<Report> {
        cache?.let { return it }
        val f = File(ctx.filesDir, FILE)
        val list = ArrayList<Report>()
        if (f.exists()) {
            try {
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val m = o.optInt("m", 0)
                    list.add(
                        Report(
                            o.getLong("id"), o.getDouble("lat"), o.getDouble("lon"),
                            o.optDouble("b", 0.0), if (m > 0) m else null,
                            o.optLong("t"), o.optString("s"), o.optString("st", "new")
                        )
                    )
                }
            } catch (_: Exception) {
            }
        }
        cache = list
        return list
    }

    private fun save(ctx: Context, list: List<Report>) {
        val arr = JSONArray()
        for (r in list) {
            val o = JSONObject()
            o.put("id", r.id); o.put("lat", r.lat); o.put("lon", r.lon)
            o.put("b", r.bearing); o.put("m", r.maxspeed ?: 0)
            o.put("t", r.time); o.put("s", r.source); o.put("st", r.status)
            arr.put(o)
        }
        File(ctx.filesDir, FILE).writeText(arr.toString())
    }

    fun all(ctx: Context): List<Report> = synchronized(lock) { ArrayList(load(ctx)) }

    fun add(ctx: Context, r: Report) {
        synchronized(lock) {
            val l = load(ctx); l.add(r); save(ctx, l)
        }
        CameraDb.rebuild(ctx)
    }

    fun update(ctx: Context, r: Report) {
        synchronized(lock) {
            val l = load(ctx)
            val i = l.indexOfFirst { it.id == r.id }
            if (i >= 0) l[i] = r else l.add(r)
            save(ctx, l)
        }
        CameraDb.rebuild(ctx)
    }

    fun remove(ctx: Context, id: Long) {
        synchronized(lock) {
            val l = load(ctx); l.removeAll { it.id == id }; save(ctx, l)
        }
        CameraDb.rebuild(ctx)
    }

    fun clear(ctx: Context) {
        synchronized(lock) {
            val l = load(ctx); l.clear(); save(ctx, l)
        }
        CameraDb.rebuild(ctx)
    }
}
