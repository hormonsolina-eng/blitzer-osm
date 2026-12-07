package pl.kamil.blitzer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var speedTv: TextView
    private lateinit var limitTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var dbTv: TextView
    private lateinit var reportsTv: TextView
    private lateinit var startBtn: Button
    private val countryBoxes = LinkedHashMap<String, CheckBox>()
    @Volatile private var downloading = false
    @Volatile private var downloadStatus = ""

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun button(text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.isAllCaps = false
        b.textSize = 17f
        b.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(6)
        b.layoutParams = lp
        return b
    }

    private fun label(text: String, size: Float = 15f, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = size
        if (bold) t.setTypeface(t.typeface, Typeface.BOLD)
        t.setPadding(0, dp(6), 0, dp(2))
        return t
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(16), dp(16), dp(32))

        speedTv = label("— km/h", 44f, true).also { it.gravity = Gravity.CENTER }
        limitTv = label("limit: —", 26f, true).also { it.gravity = Gravity.CENTER }
        statusTv = label("", 15f)
        root.addView(speedTv)
        root.addView(limitTv)
        root.addView(statusTv)

        startBtn = button("▶ START") { toggleService() }
        startBtn.textSize = 22f
        root.addView(startBtn)

        val addBtn = button("➕ DODAJ FOTORADAR TUTAJ") { addHere() }
        addBtn.textSize = 22f
        addBtn.minHeight = dp(90)
        addBtn.setBackgroundColor(Color.parseColor("#C62828"))
        addBtn.setTextColor(Color.WHITE)
        root.addView(addBtn)

        // Głos
        val sw = Switch(this)
        sw.text = "Komendy głosowe („fotoradar 60”, „anuluj”)"
        sw.textSize = 16f
        sw.isChecked = Prefs.voice(this)
        sw.setPadding(0, dp(12), 0, dp(6))
        sw.setOnCheckedChangeListener { _, checked ->
            Prefs.setVoice(this, checked)
            if (checked) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            if (LiveState.running) Toast.makeText(this, "Zatrzymaj i uruchom ponownie, żeby zmienić", Toast.LENGTH_LONG).show()
        }
        root.addView(sw)

        // Baza
        root.addView(label("Baza fotoradarów (OpenStreetMap)", 18f, true))
        dbTv = label("", 15f)
        root.addView(dbTv)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val selected = Prefs.countries(this)
        for (c in listOf("DE", "PL", "CZ", "AT", "NL", "FR")) {
            val cb = CheckBox(this)
            cb.text = c
            cb.isChecked = c in selected
            cb.setOnCheckedChangeListener { _, _ ->
                Prefs.setCountries(this, countryBoxes.filter { it.value.isChecked }.keys)
            }
            countryBoxes[c] = cb
            row.addView(cb)
        }
        root.addView(row)
        root.addView(button("⬇ Pobierz / zaktualizuj bazę") { downloadDb() })

        // Moje
        root.addView(label("Moje zgłoszone fotoradary", 18f, true))
        reportsTv = label("", 14f)
        root.addView(reportsTv)
        root.addView(button("💾 Eksportuj do pliku (GPX + OSM)") { exportReports() })
        root.addView(button("↩ Usuń ostatnio dodany") { removeLast() })

        // Inne
        root.addView(label("Ustawienia", 18f, true))
        root.addView(button("🔊 Test dźwięku") { testSound() })
        root.addView(button("🔋 Wyłącz oszczędzanie baterii dla aplikacji") { askBattery() })
        root.addView(label(
            "Limity dla ciężarówki pow. 7,5 t: DE 60 poza miastem, 80 autostrada i Kraftfahrstraße; " +
                    "PL 70/80; CZ 80; AT 70/80. Zawsze bierze niższą wartość ze znaku w OSM. " +
                    "Dane mogą być niepełne – decyduje znak na drodze.", 12f
        ))

        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        Thread { CameraDb.ensureLoaded(this) }.start()
        askBasicPermissions()
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    private fun refresh() {
        val running = LiveState.running
        startBtn.text = if (running) "■ STOP" else "▶ START"
        if (running) {
            speedTv.text = "${LiveState.speedKmh.roundToInt()} km/h"
            val lim = LiveState.limit
            limitTv.text = "limit: ${lim ?: "?"}  (${LiveState.limitInfo})"
            val over = lim != null && LiveState.speedKmh > lim + Prefs.tolerance(this)
            limitTv.setTextColor(if (over) Color.RED else speedTv.currentTextColor)
            statusTv.text = "GPS: ${LiveState.gps}\n" +
                    "Kraj: ${LiveState.country}   Droga: ${LiveState.road}\n" +
                    "Najbliższy fotoradar przed Tobą: ${LiveState.nearest}\n" +
                    "Głos: ${LiveState.voice}\n" +
                    (if (LiveState.message.isNotBlank()) "Ostatni komunikat: ${LiveState.message}" else "")
        } else {
            speedTv.text = "— km/h"
            limitTv.text = "zatrzymane"
            statusTv.text = "Naciśnij START. Aplikacja działa w tle, możesz przełączyć się na nawigację."
        }
        dbTv.text = (if (CameraDb.loaded) "W bazie: ${CameraDb.osmCount} z OSM (${CameraDb.countries.ifBlank { "brak – pobierz" }}), " +
                "${CameraDb.myCount} Twoich" else "Wczytywanie…") +
                (if (downloadStatus.isNotBlank()) "\n$downloadStatus" else "")
        val mine = Reports.all(this)
        val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
        reportsTv.text = if (mine.isEmpty()) "Brak. Powiedz „fotoradar 60” albo naciśnij czerwony przycisk." else
            mine.takeLast(15).reversed().joinToString("\n") {
                "${fmt.format(Date(it.time))}  ${it.maxspeed ?: "?"} km/h  " +
                        String.format(Locale.US, "%.5f, %.5f", it.lat, it.lon) + "  (${it.source})"
            } + if (mine.size > 15) "\n… razem ${mine.size}" else ""
    }

    // ---------- Uprawnienia i start ----------

    private fun askBasicPermissions() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Prefs.voice(this) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.RECORD_AUDIO)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    private fun toggleService() {
        if (LiveState.running) {
            startService(Intent(this, MonitorService::class.java).setAction(MonitorService.ACTION_STOP))
            return
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            askBasicPermissions()
            Toast.makeText(this, "Potrzebna zgoda na lokalizację", Toast.LENGTH_LONG).show()
            return
        }
        if (CameraDb.loaded && CameraDb.osmCount == 0) {
            Toast.makeText(this, "Baza fotoradarów jest pusta – pobierz ją (na dole).", Toast.LENGTH_LONG).show()
        }
        startForegroundService(Intent(this, MonitorService::class.java))
    }

    // ---------- Dodawanie ----------

    private fun addHere() {
        val svc = MonitorService.instance
        if (svc != null) {
            val r = svc.addCamera("przycisk", null, null)
            if (r != null) askSpeedFor(r)
            return
        }
        // Usługa nie działa – użyj ostatniej znanej pozycji
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            askBasicPermissions(); return
        }
        val lm = getSystemService(LocationManager::class.java)
        val loc = try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: SecurityException) { null }
        if (loc == null) {
            Toast.makeText(this, "Brak pozycji GPS – uruchom START", Toast.LENGTH_LONG).show()
            return
        }
        val r = Report(System.currentTimeMillis(), loc.latitude, loc.longitude,
            if (loc.hasBearing()) loc.bearing.toDouble() else 0.0, null, System.currentTimeMillis(), "przycisk")
        Reports.add(this, r)
        askSpeedFor(r)
    }

    /** Po dodaniu przyciskiem – szybki wybór ograniczenia (można pominąć). */
    private fun askSpeedFor(r: Report) {
        val opts = arrayOf("nie wiem", "30", "40", "50", "60", "70", "80", "90", "100", "120")
        AlertDialog.Builder(this)
            .setTitle("Ograniczenie przy fotoradarze?")
            .setItems(opts) { _, which ->
                val v = opts[which].toIntOrNull()
                if (v != null) {
                    Reports.remove(this, r.id)
                    Reports.add(this, r.copy(maxspeed = v))
                }
            }
            .show()
        Toast.makeText(this, "Dodano fotoradar", Toast.LENGTH_SHORT).show()
    }

    private fun removeLast() {
        val last = Reports.all(this).maxByOrNull { it.time } ?: return
        AlertDialog.Builder(this)
            .setMessage("Usunąć ostatni fotoradar (${last.maxspeed ?: "?"} km/h)?")
            .setPositiveButton("Usuń") { _, _ -> Reports.remove(this, last.id) }
            .setNegativeButton("Nie", null)
            .show()
    }

    // ---------- Baza ----------

    private fun downloadDb() {
        if (downloading) return
        val list = countryBoxes.filter { it.value.isChecked }.keys.toList()
        if (list.isEmpty()) {
            Toast.makeText(this, "Zaznacz przynajmniej jeden kraj", Toast.LENGTH_SHORT).show(); return
        }
        downloading = true
        Thread {
            val all = ArrayList<Camera>()
            val errors = ArrayList<String>()
            for (c in list) {
                downloadStatus = "Pobieram $c… (może potrwać 1–2 min)"
                try {
                    val cams = Overpass.downloadCameras(c)
                    all.addAll(cams)
                    downloadStatus = "$c: ${cams.size}"
                } catch (e: Exception) {
                    errors.add("$c: ${e.message}")
                }
            }
            if (all.isNotEmpty()) CameraDb.saveDownloaded(this, all)
            downloadStatus = if (errors.isEmpty()) "Pobrano ${all.size} fotoradarów." else
                "Pobrano ${all.size}. Błędy: ${errors.joinToString("; ")}"
            downloading = false
        }.start()
    }

    // ---------- Eksport ----------

    private fun exportReports() {
        val mine = Reports.all(this)
        if (mine.isEmpty()) {
            Toast.makeText(this, "Brak zgłoszeń", Toast.LENGTH_SHORT).show(); return
        }
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }

        val gpx = StringBuilder()
        gpx.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        gpx.append("<gpx version=\"1.1\" creator=\"BlitzerOSM\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        for (r in mine) {
            gpx.append(String.format(Locale.US, "  <wpt lat=\"%.7f\" lon=\"%.7f\">", r.lat, r.lon))
            gpx.append("<time>${iso.format(Date(r.time))}</time>")
            gpx.append("<name>Fotoradar ${r.maxspeed ?: ""}</name>")
            gpx.append("<desc>kierunek ${r.bearing.roundToInt()}°, ${r.source}</desc></wpt>\n")
        }
        gpx.append("</gpx>\n")

        // Plik .osm do otwarcia w JOSM i wysłania do OpenStreetMap po sprawdzeniu
        val osm = StringBuilder()
        osm.append("<?xml version='1.0' encoding='UTF-8'?>\n<osm version='0.6' generator='BlitzerOSM' upload='true'>\n")
        var nid = -1
        for (r in mine) {
            osm.append(String.format(Locale.US, "  <node id='%d' action='modify' visible='true' lat='%.7f' lon='%.7f'>\n", nid--, r.lat, r.lon))
            osm.append("    <tag k='highway' v='speed_camera'/>\n")
            r.maxspeed?.let { osm.append("    <tag k='maxspeed' v='$it'/>\n") }
            osm.append("    <tag k='direction' v='${r.bearing.roundToInt()}'/>\n")
            osm.append("  </node>\n")
        }
        osm.append("</osm>\n")

        try {
            saveToDownloads("fotoradary_$stamp.gpx", "application/gpx+xml", gpx.toString())
            saveToDownloads("fotoradary_$stamp.osm", "application/xml", osm.toString())
            AlertDialog.Builder(this)
                .setMessage("Zapisano w Pobrane/BlitzerOSM:\nfotoradary_$stamp.gpx\nfotoradary_$stamp.osm\n\n" +
                        "Plik .osm otwórz w JOSM na komputerze, sprawdź punkty na zdjęciach lotniczych i wyślij do OSM.")
                .setPositiveButton("OK", null)
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, "Błąd zapisu: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun saveToDownloads(name: String, mime: String, content: String) {
        val values = ContentValues()
        values.put(MediaStore.Downloads.DISPLAY_NAME, name)
        values.put(MediaStore.Downloads.MIME_TYPE, mime)
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/BlitzerOSM")
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("nie można utworzyć pliku")
        contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
    }

    // ---------- Inne ----------

    private fun testSound() {
        val svc = MonitorService.instance
        if (svc == null) {
            Toast.makeText(this, "Najpierw START", Toast.LENGTH_SHORT).show(); return
        }
        svc.beep(2)
        handler.postDelayed({ svc.speak("Fotoradar za 500 metrów. Limit 60.") }, 800)
    }

    private fun askBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Już wyłączone – OK", Toast.LENGTH_SHORT).show(); return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    @Suppress("unused")
    private fun hide(v: View) { v.visibility = View.GONE }
}
