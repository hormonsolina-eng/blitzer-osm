package pl.kamil.blitzer

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Przegląd Twoich fotoradarów na zdjęciu satelitarnym przed wysłaniem do OSM.
 * Przesuń pinezkę na słup fotoradaru, zatwierdź, a na końcu wyślij wszystkie zatwierdzone.
 */
class ReviewActivity : Activity() {

    private val BG = Color.parseColor("#101214")
    private val TEXT = Color.parseColor("#ECEFF1")
    private val MUTED = Color.parseColor("#90A4AE")
    private val GREEN = Color.parseColor("#43A047")
    private val RED = Color.parseColor("#E53935")
    private val GRAY = Color.parseColor("#455A64")
    private val BLUE = Color.parseColor("#1E88E5")

    private lateinit var web: WebView
    private lateinit var header: TextView
    private lateinit var sendBtn: Button
    private var queue: List<Report> = emptyList()
    private var index = 0
    @Volatile private var movedLat = Double.NaN
    @Volatile private var movedLon = Double.NaN
    @Volatile private var uploading = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun btn(label: String, color: Int, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.textSize = 16f
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        b.setTextColor(Color.WHITE)
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(12).toFloat()
        b.background = d
        b.stateListAnimator = null
        b.setOnClickListener { onClick() }
        return b
    }

    inner class Bridge {
        @JavascriptInterface
        fun moved(lat: Double, lon: Double) {
            movedLat = lat
            movedLon = lon
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        window.statusBarColor = BG
        window.navigationBarColor = BG

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(BG)
        root.setPadding(dp(10), dp(8), dp(10), dp(10))

        header = TextView(this)
        header.setTextColor(TEXT)
        header.textSize = 15f
        header.setPadding(dp(4), dp(4), dp(4), dp(8))
        root.addView(header)

        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Android")
        web.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        root.addView(web)

        val hint = TextView(this)
        hint.text = "Przesuń czerwoną pinezkę na słup fotoradaru (albo stuknij w mapę). " +
                "Niebieskie kółka = fotoradary, które już są w bazie."
        hint.setTextColor(MUTED)
        hint.textSize = 12.5f
        hint.setPadding(dp(4), dp(6), dp(4), dp(6))
        root.addView(hint)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        fun add(b: Button, w: Float) {
            val lp = LinearLayout.LayoutParams(0, dp(58), w)
            lp.setMargins(dp(3), 0, dp(3), 0)
            b.layoutParams = lp
            row.addView(b)
        }
        add(btn("✓ Zatwierdź", GREEN) { approve() }, 1.3f)
        add(btn("Pomiń", GRAY) { next() }, 1f)
        add(btn("✕ Usuń", RED) { delete() }, 1f)
        root.addView(row)

        sendBtn = btn("☁  Wyślij zatwierdzone do OSM", BLUE) { send() }
        val slp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(58))
        slp.topMargin = dp(8)
        sendBtn.layoutParams = slp
        root.addView(sendBtn)

        setContentView(root)
        reload()
    }

    override fun onResume() {
        super.onResume()
        updateSendButton()
    }

    private fun reload() {
        queue = Reports.all(this).filter { it.status != "sent" }.sortedBy { it.time }
        index = 0
        show()
    }

    private fun approvedCount() = Reports.all(this).count { it.status == "ok" }

    private fun updateSendButton() {
        val n = approvedCount()
        sendBtn.text = if (OsmApi.loggedIn(this)) "☁  Wyślij zatwierdzone do OSM ($n)"
        else "🔑  Zaloguj do OSM, potem wyślij ($n)"
        sendBtn.alpha = if (n > 0) 1f else 0.5f
    }

    private fun show() {
        updateSendButton()
        if (index >= queue.size) {
            header.text = "Wszystkie przejrzane. Zatwierdzonych: ${approvedCount()}."
            web.loadDataWithBaseURL("https://blitzer.local/",
                "<html><body style='background:#101214;color:#ECEFF1;font-family:sans-serif;padding:20px'>" +
                        "<h3>Gotowe</h3><p>Naciśnij niebieski przycisk, żeby wysłać zatwierdzone fotoradary.</p></body></html>",
                "text/html", "UTF-8", null)
            return
        }
        val r = queue[index]
        movedLat = r.lat
        movedLon = r.lon
        val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
        val near = CameraDb.nearby(r.lat, r.lon).filter { it.id != -r.id }
            .map { it to Geo.dist(r.lat, r.lon, it.lat, it.lon) }
            .filter { it.second < 300 }
        val closest = near.minByOrNull { it.second }
        val dup = if (closest != null && closest.second < 40)
            "\n⚠ W bazie jest już fotoradar ${closest.second.roundToInt()} m stąd – może to ten sam?" else ""
        header.text = "Fotoradar ${index + 1} z ${queue.size}  ·  ${fmt.format(Date(r.time))}  ·  " +
                "limit ${r.maxspeed ?: "?"}" + (if (r.status == "ok") "  ·  ✓ zatwierdzony" else "") + dup

        val others = JSONArray()
        for ((c, _) in near) {
            val a = JSONArray()
            a.put(c.lat); a.put(c.lon); a.put(if (c.id < 0) "Twój" else "w bazie" + (c.maxspeed?.let { " ($it)" } ?: ""))
            others.put(a)
        }
        val html = """
<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="stylesheet" href="https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.css">
<script src="https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.js"></script>
<style>html,body,#m{margin:0;height:100%;background:#222}</style></head><body><div id="m"></div><script>
var lat=${r.lat}, lon=${r.lon}, brg=${r.bearing};
var map=L.map('m').setView([lat,lon],19);
L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}',
  {maxZoom:21,maxNativeZoom:19,attribution:'Esri World Imagery'}).addTo(map);
var others=$others;
others.forEach(function(o){L.circleMarker([o[0],o[1]],{radius:9,color:'#fff',weight:2,fillColor:'#1E88E5',fillOpacity:.8}).addTo(map).bindTooltip(o[2]);});
var red=L.divIcon({className:'',html:'<div style="width:22px;height:22px;border-radius:50%;background:#E53935;border:3px solid #fff;box-shadow:0 0 4px #000"></div>',iconSize:[28,28],iconAnchor:[14,14]});
var mk=L.marker([lat,lon],{draggable:true,icon:red}).addTo(map);
var rad=brg*Math.PI/180, d=0.00025;
L.polyline([[lat,lon],[lat+d*Math.cos(rad),lon+d*Math.sin(rad)/Math.cos(lat*Math.PI/180)]],{color:'#FFB300',weight:4}).addTo(map).bindTooltip('kierunek jazdy');
function upd(p){Android.moved(p.lat,p.lng);}
mk.on('dragend',function(){upd(mk.getLatLng());});
map.on('click',function(e){mk.setLatLng(e.latlng);upd(e.latlng);});
</script></body></html>"""
        web.loadDataWithBaseURL("https://blitzer.local/", html, "text/html", "UTF-8", null)
    }

    private fun current(): Report? = queue.getOrNull(index)

    private fun approve() {
        val r = current() ?: return
        val lat = if (movedLat.isNaN()) r.lat else movedLat
        val lon = if (movedLon.isNaN()) r.lon else movedLon
        Reports.update(this, r.copy(lat = lat, lon = lon, status = "ok"))
        next()
    }

    private fun next() {
        if (current() == null) return
        index++
        show()
    }

    private fun delete() {
        val r = current() ?: return
        AlertDialog.Builder(this)
            .setMessage("Usunąć ten fotoradar z Twojej listy?")
            .setPositiveButton("Usuń") { _, _ ->
                Reports.remove(this, r.id)
                queue = queue.filter { it.id != r.id }
                show()
            }
            .setNegativeButton("Nie", null)
            .show()
    }

    private fun send() {
        if (uploading) return
        if (!OsmApi.loggedIn(this)) {
            OsmApi.startLogin(this)
            return
        }
        val list = Reports.all(this).filter { it.status == "ok" }
        if (list.isEmpty()) {
            Toast.makeText(this, "Najpierw zatwierdź przynajmniej jeden fotoradar", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Wysłać do OpenStreetMap?")
            .setMessage("${list.size} fotoradar(y) zostaną dodane do mapy z Twojego konta" +
                    OsmApi.userName(this).let { if (it.isNotBlank()) " ($it)" else "" } + ".")
            .setPositiveButton("Wyślij") { _, _ -> doUpload(list) }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun doUpload(list: List<Report>) {
        uploading = true
        sendBtn.text = "Wysyłanie…"
        Thread {
            val msg = try {
                val cs = OsmApi.upload(this, list)
                for (r in list) Reports.update(this, r.copy(status = "sent"))
                "✓ Wysłano ${list.size}. Zestaw zmian nr $cs."
            } catch (e: Exception) {
                if ((e.message ?: "").contains("401")) OsmApi.logout(this)
                "Błąd wysyłania: ${e.message}"
            }
            runOnUiThread {
                uploading = false
                AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show()
                reload()
            }
        }.start()
    }
}
