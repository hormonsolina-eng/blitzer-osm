package pl.kamil.blitzer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.widget.EditText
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

    // Kolory
    private val BG = Color.parseColor("#101214")
    private val CARD = Color.parseColor("#1C1F23")
    private val CARD2 = Color.parseColor("#262A30")
    private val TEXT = Color.parseColor("#ECEFF1")
    private val MUTED = Color.parseColor("#90A4AE")
    private val RED = Color.parseColor("#E53935")
    private val GREEN = Color.parseColor("#43A047")
    private val AMBER = Color.parseColor("#FFB300")
    private val BLUE = Color.parseColor("#1E88E5")

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var speedTv: TextView
    private lateinit var unitTv: TextView
    private lateinit var signTv: TextView
    private lateinit var limitInfoTv: TextView
    private lateinit var rowGps: TextView
    private lateinit var rowRoad: TextView
    private lateinit var rowCam: TextView
    private lateinit var rowVoice: TextView
    private lateinit var rowMsg: TextView
    private lateinit var dbTv: TextView
    private lateinit var dbStatusTv: TextView
    private lateinit var reportsBox: LinearLayout
    private lateinit var reportsHeader: TextView
    private lateinit var startBtn: Button
    private lateinit var osmStatusTv: TextView
    private lateinit var osmLoginBtn: Button
    private val countryBoxes = LinkedHashMap<String, CheckBox>()
    @Volatile private var downloading = false
    @Volatile private var downloadStatus = ""
    private var reportsSignature = ""

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    // ---------- Pomocnicze elementy wyglądu ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun rounded(color: Int, radiusDp: Int = 14, strokeColor: Int? = null, strokeDp: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != null) d.setStroke(dp(strokeDp), strokeColor)
        return d
    }

    private fun lp(topDp: Int = 0, w: Int = LinearLayout.LayoutParams.MATCH_PARENT): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT)
        p.topMargin = dp(topDp)
        return p
    }

    private fun card(parent: LinearLayout, title: String? = null): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = rounded(CARD, 18)
        c.setPadding(dp(16), dp(14), dp(16), dp(14))
        c.layoutParams = lp(12)
        if (title != null) {
            val t = text(title, 13f, MUTED, bold = true)
            t.letterSpacing = 0.08f
            t.text = title.uppercase()
            c.addView(t)
        }
        parent.addView(c)
        return c
    }

    private fun text(s: String, size: Float, color: Int = TEXT, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        return t
    }

    private fun infoRow(parent: LinearLayout, icon: String): TextView {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(7), 0, dp(7))
        val ic = text(icon, 18f)
        ic.layoutParams = LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT)
        val v = text("", 15.5f)
        v.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(ic)
        row.addView(v)
        parent.addView(row)
        return v
    }

    private fun bigButton(label: String, color: Int, heightDp: Int = 64, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.textSize = 19f
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        b.setTextColor(Color.WHITE)
        b.background = rounded(color, 16)
        b.stateListAnimator = null
        b.minHeight = dp(heightDp)
        b.setOnClickListener { onClick() }
        b.layoutParams = lp(10)
        return b
    }

    private fun flatButton(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.textSize = 15.5f
        b.setTextColor(TEXT)
        b.background = rounded(CARD2, 12)
        b.stateListAnimator = null
        b.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        b.setPadding(dp(16), 0, dp(16), 0)
        b.minHeight = dp(52)
        b.setOnClickListener { onClick() }
        b.layoutParams = lp(8)
        return b
    }

    private fun smallButton(label: String, color: Int, onClick: () -> Unit): TextView {
        val b = text(label, 15f, Color.WHITE, bold = true)
        b.gravity = Gravity.CENTER
        b.background = rounded(color, 10)
        val p = LinearLayout.LayoutParams(dp(46), dp(40))
        p.leftMargin = dp(8)
        b.layoutParams = p
        b.setOnClickListener { onClick() }
        return b
    }

    // ---------- Budowa ekranu ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        actionBar?.hide()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(14), dp(10), dp(14), dp(40))
        root.setBackgroundColor(BG)

        // Nagłówek
        val title = text("Blitzer OSM", 22f, TEXT, bold = true)
        title.setPadding(dp(4), dp(6), 0, 0)
        root.addView(title)

        // Prędkość + znak ograniczenia + START/STOP
        val top = card(root)
        val speedRow = LinearLayout(this)
        speedRow.orientation = LinearLayout.HORIZONTAL
        speedRow.gravity = Gravity.CENTER_VERTICAL
        val speedCol = LinearLayout(this)
        speedCol.orientation = LinearLayout.VERTICAL
        speedCol.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        speedTv = text("—", 34f, TEXT, bold = true)
        unitTv = text("km/h", 13f, MUTED)
        speedCol.addView(speedTv)
        speedCol.addView(unitTv)
        signTv = text("?", 20f, Color.BLACK, bold = true)
        signTv.gravity = Gravity.CENTER
        val sign = GradientDrawable()
        sign.shape = GradientDrawable.OVAL
        sign.setColor(Color.WHITE)
        sign.setStroke(dp(6), RED)
        signTv.background = sign
        signTv.layoutParams = LinearLayout.LayoutParams(dp(62), dp(62))
        startBtn = bigButton("▶  START", GREEN, 58) { toggleService() }
        startBtn.textSize = 17f
        val slp = LinearLayout.LayoutParams(dp(128), dp(58))
        slp.leftMargin = dp(14)
        startBtn.layoutParams = slp
        speedRow.addView(speedCol)
        speedRow.addView(signTv)
        speedRow.addView(startBtn)
        top.addView(speedRow)
        limitInfoTv = text("", 13f, MUTED)
        limitInfoTv.layoutParams = lp(4)
        top.addView(limitInfoTv)

        // Na drodze
        val info = card(root, "Na drodze")
        rowGps = infoRow(info, "🛰")
        rowRoad = infoRow(info, "🛣")
        rowCam = infoRow(info, "📷")
        rowVoice = infoRow(info, "🎤")
        rowMsg = infoRow(info, "💬")

        // Baza
        val db = card(root, "Baza fotoradarów")
        dbTv = text("", 17f, TEXT, bold = true)
        dbTv.layoutParams = lp(6)
        db.addView(dbTv)
        dbStatusTv = text("", 14.5f, TEXT)
        dbStatusTv.layoutParams = lp(4)
        db.addView(dbStatusTv)
        val dbNote = text("Nowa baza przychodzi sama 1. dnia miesiąca razem z nową wersją aplikacji.", 12.5f, MUTED)
        dbNote.layoutParams = lp(6)
        db.addView(dbNote)

        // Dodane fotoradary
        val mine = card(root, "Dodane fotoradary")
        mine.addView(bigButton("＋  DODAJ FOTORADAR TUTAJ", RED, 96) { addHere() }.also { it.textSize = 21f })
        val panicRow = LinearLayout(this)
        panicRow.orientation = LinearLayout.HORIZONTAL
        panicRow.layoutParams = lp(10)
        val closeBtn = bigButton("⏻  ZAMKNIJ", Color.parseColor("#37474F"), 60) { panic(false) }
        val cl = LinearLayout.LayoutParams(0, dp(60), 1f)
        cl.rightMargin = dp(5)
        closeBtn.layoutParams = cl
        val delBtn = bigButton("🗑  ODINSTALUJ", Color.parseColor("#4E342E"), 60) { panic(true) }
        val dl = LinearLayout.LayoutParams(0, dp(60), 1f)
        dl.leftMargin = dp(5)
        delBtn.layoutParams = dl
        closeBtn.textSize = 16f
        delBtn.textSize = 16f
        panicRow.addView(closeBtn)
        panicRow.addView(delBtn)
        mine.addView(panicRow)
        reportsHeader = text("", 13.5f, MUTED)
        reportsHeader.layoutParams = lp(8)
        mine.addView(reportsHeader)
        reportsBox = LinearLayout(this)
        reportsBox.orientation = LinearLayout.VERTICAL
        mine.addView(reportsBox)
        mine.addView(flatButton("🌍   Sprawdź na mapie i wyślij do OSM") {
            startActivity(Intent(this, ReviewActivity::class.java))
        })
        mine.addView(flatButton("💾   Eksportuj do pliku (GPX + OSM)") { exportReports() })

        // Ustawienia
        val set = card(root, "Ustawienia")
        val sw = Switch(this)
        sw.text = "Komendy głosowe\n„dodaj fotoradar 60”, „anuluj”"
        sw.textSize = 15.5f
        sw.setTextColor(TEXT)
        sw.isChecked = Prefs.voice(this)
        sw.setPadding(0, dp(8), 0, dp(4))
        sw.setOnCheckedChangeListener { _, checked ->
            Prefs.setVoice(this, checked)
            if (checked) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            if (LiveState.running) Toast.makeText(this, "Zatrzymaj i uruchom ponownie, żeby zmienić", Toast.LENGTH_LONG).show()
        }
        set.addView(sw)
        val osw = Switch(this)
        osw.text = "Pływający prostokąt nad nawigacją\n(miga przy fotoradarze, stuknij = dodaj fotoradar)"
        osw.textSize = 15.5f
        osw.setTextColor(TEXT)
        osw.isChecked = Prefs.overlay(this)
        osw.setPadding(0, dp(10), 0, dp(4))
        osw.setOnCheckedChangeListener { _, checked ->
            Prefs.setOverlay(this, checked)
            if (checked) askOverlayPermission()
        }
        set.addView(osw)
        // Konto OSM
        val osmTitle = text("Konto OpenStreetMap", 15.5f, TEXT, bold = true)
        osmTitle.layoutParams = lp(12)
        set.addView(osmTitle)
        osmStatusTv = text("", 13.5f, MUTED)
        set.addView(osmStatusTv)
        val cid = EditText(this)
        cid.hint = "Client ID (wklej z openstreetmap.org)"
        cid.setText(OsmApi.clientId(this))
        cid.setTextColor(TEXT)
        cid.setHintTextColor(MUTED)
        cid.textSize = 14f
        cid.isSingleLine = true
        cid.layoutParams = lp(6)
        set.addView(cid)
        set.addView(flatButton("💾   Zapisz Client ID") {
            OsmApi.setClientId(this, cid.text.toString())
            Toast.makeText(this, "Zapisano", Toast.LENGTH_SHORT).show()
            refreshOsm()
        })
        osmLoginBtn = flatButton("🔑   Zaloguj do OSM") {
            if (OsmApi.loggedIn(this)) { OsmApi.logout(this); refreshOsm() }
            else {
                OsmApi.setClientId(this, cid.text.toString())
                OsmApi.startLogin(this)
            }
        }
        set.addView(osmLoginBtn)
        refreshOsm()

        set.addView(flatButton("🔊   Test dźwięku") { testSound() })
        set.addView(flatButton("🔋   Wyłącz oszczędzanie baterii") { askBattery() })
        val note = text(
            "Ostrzeżenia: 500 m przed fotoradarem – długi sygnał i komunikat (odległość i ograniczenie), 150 m przed – dwa sygnały. " +
                    "Prędkość (tylko autostrada): 86–90 km/h dzwoneczek, od 91 km/h sygnał jak w karetce i komunikat. " +
                    "Limit na ekranie: ciężarówka pow. 7,5 t (DE 60/80, PL 70/80, CZ 80, AT 70/80) " +
                    "lub niższy znak z OSM. Dane mogą być niepełne – decyduje znak na drodze.", 12f, MUTED
        )
        note.layoutParams = lp(10)
        set.addView(note)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(BG)
        scroll.addView(root)
        setContentView(scroll)

        Thread { CameraDb.ensureLoaded(this) }.start()
        askBasicPermissions()
    }

    override fun onResume() {
        super.onResume()
        if (::osmStatusTv.isInitialized) refreshOsm()
        reportsSignature = ""
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    // ---------- Odświeżanie ----------

    private fun refresh() {
        val running = LiveState.running
        startBtn.text = if (running) "■  STOP" else "▶  START"
        startBtn.background = rounded(if (running) Color.parseColor("#455A64") else GREEN, 16)

        if (running) {
            val speed = LiveState.speedKmh.roundToInt()
            val lim = LiveState.limit
            val over = LiveState.over
            speedTv.text = "$speed"
            speedTv.setTextColor(if (over) RED else TEXT)
            signTv.text = lim?.toString() ?: "?"
            signTv.alpha = if (lim == null) 0.45f else 1f
            limitInfoTv.text = if (lim == null) "limit nieznany" else LiveState.limitInfo

            rowGps.text = "GPS: ${LiveState.gps}"
            val err = LiveState.roadError
            rowRoad.text = if (LiveState.road != "—" || err == null)
                "${LiveState.country}  ·  ${LiveState.road}"
            else "${LiveState.country}  ·  brak danych o drodze (serwer map nie odpowiada, ponowię)"
            rowRoad.setTextColor(if (LiveState.road == "—" && err != null) AMBER else TEXT)
            rowCam.text = "Najbliższy przed Tobą: ${LiveState.nearest}"
            rowVoice.text = voiceText()
            rowMsg.text = if (LiveState.message.isBlank()) "—" else LiveState.message
        } else {
            speedTv.text = "—"
            speedTv.setTextColor(MUTED)
            signTv.text = "?"
            signTv.alpha = 0.45f
            limitInfoTv.text = "zatrzymane"
            rowGps.text = "Naciśnij START – działa w tle obok nawigacji"
            rowRoad.text = "—"
            rowRoad.setTextColor(TEXT)
            rowCam.text = "—"
            rowVoice.text = if (Prefs.voice(this)) "Głos: włączony po starcie" else "Głos: wyłączony"
            rowMsg.text = "—"
        }

        dbTv.text = if (CameraDb.loaded) "📷  ${CameraDb.osmCount} fotoradarów" else "Wczytywanie…"
        val date = Regex("(\\d{4})-(\\d{2})-(\\d{2})").find(CameraDb.info)?.destructured
            ?.let { (y, m, d) -> "$d.$m.$y" } ?: "—"
        dbStatusTv.text = "🌍  Kraje: ${CameraDb.countries.ifBlank { "—" }}\n" +
                "🕓  Ostatnia aktualizacja: $date" +
                (if (CameraDb.myCount > 0) "\n➕  Twoich: ${CameraDb.myCount}" else "") +
                (if (downloadStatus.isNotBlank()) "\n$downloadStatus" else "")

        refreshReports()
    }

    private fun refreshReports() {
        val mine = Reports.all(this).sortedByDescending { it.time }
        val sig = mine.joinToString(",") { "${it.id}:${it.maxspeed}:${it.status}:${it.lat}" }
        if (sig == reportsSignature) return
        reportsSignature = sig

        reportsHeader.text = if (mine.isEmpty())
            "Brak. Powiedz „dodaj fotoradar 60” albo naciśnij czerwony przycisk."
        else "Razem: ${mine.size}"
        reportsBox.removeAllViews()
        val fmt = SimpleDateFormat("dd.MM  HH:mm", Locale.getDefault())
        for (r in mine.take(30)) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = rounded(CARD2, 12)
            row.setPadding(dp(10), dp(8), dp(8), dp(8))
            row.layoutParams = lp(8)

            // mały znak z limitem
            val badge = text(r.maxspeed?.toString() ?: "?", 15f, Color.BLACK, bold = true)
            badge.gravity = Gravity.CENTER
            val bd = GradientDrawable()
            bd.shape = GradientDrawable.OVAL
            bd.setColor(Color.WHITE)
            bd.setStroke(dp(4), RED)
            badge.background = bd
            badge.layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            row.addView(badge)

            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            val clp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            clp.leftMargin = dp(12)
            col.layoutParams = clp
            val st = when (r.status) { "ok" -> "   ✓ do wysłania"; "sent" -> "   ☁ w OSM"; else -> "" }
            col.addView(text(fmt.format(Date(r.time)) + "   " + (if (r.source == "głos") "🎤" else "👆") + st, 15f, TEXT, bold = true))
            col.addView(text(String.format(Locale.US, "%.5f, %.5f", r.lat, r.lon), 12.5f, MUTED))
            row.addView(col)

            row.addView(smallButton("✎", BLUE) { editSpeed(r) })
            row.addView(smallButton("✕", RED) { confirmDelete(r) })
            row.setOnClickListener { openMap(r) }
            reportsBox.addView(row)
        }
        if (mine.size > 30) {
            val more = text("… i ${mine.size - 30} starszych (są w eksporcie)", 13f, MUTED)
            more.layoutParams = lp(6)
            reportsBox.addView(more)
        }
    }

    private fun refreshOsm() {
        val user = OsmApi.userName(this)
        osmStatusTv.text = when {
            OsmApi.loggedIn(this) -> "✓ Zalogowano" + (if (user.isNotBlank()) " jako $user" else "")
            OsmApi.clientId(this).isBlank() -> "Brak Client ID – zarejestruj aplikację na openstreetmap.org " +
                    "(adres przekierowania: ${OsmApi.REDIRECT})"
            else -> "Nie zalogowano"
        }
        osmLoginBtn.text = if (OsmApi.loggedIn(this)) "🚪   Wyloguj z OSM" else "🔑   Zaloguj do OSM"
    }

    private fun voiceText(): String {
        val v = LiveState.voice
        if (!v.startsWith("słucham")) return "Głos: $v"
        val db = LiveState.micDb
        val bars = (((db + 60) / 50) * 10).toInt().coerceIn(0, 10)
        val meter = "▮".repeat(bars) + "▯".repeat(10 - bars)
        val heard = if (LiveState.heard.isNotBlank() && System.currentTimeMillis() - LiveState.heardAt < 20_000)
            "\nSłyszę: „${LiveState.heard}”" else ""
        val silent = if (LiveState.micSilent) "\n⚠ Mikrofon nic nie odbiera – telefon go blokuje" else ""
        return "Głos: $v\nMikrofon: $meter$heard$silent"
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
            Toast.makeText(this, "Baza fotoradarów jest pusta – pobierz ją.", Toast.LENGTH_LONG).show()
        }
        if (Prefs.overlay(this) && !Settings.canDrawOverlays(this)) askOverlayPermission()
        startForegroundService(Intent(this, MonitorService::class.java))
    }

    // ---------- Dodawanie / edycja / usuwanie ----------

    private fun addHere() {
        val svc = MonitorService.instance
        if (svc != null) {
            val r = svc.addCamera("przycisk", null, null)
            if (r != null) editSpeed(r)
            return
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            askBasicPermissions(); return
        }
        val lm = getSystemService(LocationManager::class.java)
        val loc = try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: SecurityException) { null }
        if (loc == null) {
            Toast.makeText(this, "Brak pozycji GPS – naciśnij START", Toast.LENGTH_LONG).show()
            return
        }
        val r = Report(System.currentTimeMillis(), loc.latitude, loc.longitude,
            if (loc.hasBearing()) loc.bearing.toDouble() else 0.0, null, System.currentTimeMillis(), "przycisk")
        Reports.add(this, r)
        editSpeed(r)
    }

    private fun editSpeed(r: Report) {
        val opts = arrayOf("nie wiem", "30", "40", "50", "60", "70", "80", "90", "100", "120")
        AlertDialog.Builder(this)
            .setTitle("Ograniczenie przy fotoradarze")
            .setItems(opts) { _, which ->
                val v = opts[which].toIntOrNull()
                Reports.update(this, r.copy(maxspeed = v))
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun confirmDelete(r: Report) {
        AlertDialog.Builder(this)
            .setMessage("Usunąć fotoradar z ${SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(r.time))}?")
            .setPositiveButton("Usuń") { _, _ -> Reports.remove(this, r.id) }
            .setNegativeButton("Nie", null)
            .show()
    }

    private fun openMap(r: Report) {
        val uri = Uri.parse(String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f(Fotoradar)", r.lat, r.lon, r.lat, r.lon))
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            Toast.makeText(this, "Brak aplikacji z mapą", Toast.LENGTH_SHORT).show()
        }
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
            // zachowaj inne kraje i punkty z MapAtlas (id >= 9e12)
            val all = ArrayList(CameraDb.allDownloaded().filter { it.country !in list || it.id >= 9_000_000_000_000L })
            val errors = ArrayList<String>()
            for (c in list) {
                downloadStatus = "Pobieram $c… (może potrwać 1–2 min)"
                var ok = false
                for (attempt in 1..2) {
                    try {
                        val cams = Overpass.downloadCameras(c)
                        all.addAll(cams)
                        ok = true
                        break
                    } catch (e: Exception) {
                        if (attempt == 2) errors.add("$c – ${e.message}")
                        else {
                            downloadStatus = "$c: serwer nie odpowiada, próbuję jeszcze raz…"
                            Thread.sleep(5000)
                        }
                    }
                }
                if (!ok) {
                    // zachowaj stare dane OSM dla tego kraju
                    all.addAll(oldFor(c).filter { it.id < 9_000_000_000_000L })
                }
            }
            if (all.isNotEmpty()) CameraDb.saveDownloaded(this, all)
            downloadStatus = if (errors.isEmpty()) "✓ Pobrano ${all.size} fotoradarów." else
                "Nie udało się: ${errors.joinToString("; ")}. Spróbuj później."
            downloading = false
        }.start()
    }

    private fun oldFor(country: String): List<Camera> = CameraDb.downloadedFor(country)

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

    private fun askOverlayPermission() {
        if (Settings.canDrawOverlays(this)) return
        Toast.makeText(this, "Zezwól na „Wyświetlanie nad innymi aplikacjami”", Toast.LENGTH_LONG).show()
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
        }
    }

    // ---------- Panic ----------

    /** Natychmiast zatrzymuje ostrzeganie, zamyka aplikację i (opcjonalnie) otwiera odinstalowanie. */
    private fun panic(uninstall: Boolean) {
        try {
            stopService(Intent(this, MonitorService::class.java))
        } catch (_: Exception) {
        }
        LiveState.running = false
        if (uninstall) {
            try {
                startActivity(
                    Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
        }
        finishAndRemoveTask()
    }

    // ---------- Inne ----------

    private fun testSound() {
        val svc = MonitorService.instance
        if (svc == null) {
            Toast.makeText(this, "Najpierw START", Toast.LENGTH_SHORT).show(); return
        }
        // kolejno: 500 m, 150 m, dzwoneczek (86–90), karetka (91+)
        svc.beep(1, 2600.0, 650)
        handler.postDelayed({ svc.speak("Fotoradar za 500 metrów. Ograniczenie 60 kilometrów na godzinę.") }, 900)
        handler.postDelayed({ svc.beep(2) }, 6500)
        handler.postDelayed({ svc.chime() }, 8500)
        handler.postDelayed({ svc.siren(1.0) }, 10500)
        handler.postDelayed({ svc.speak("Zwolnij. 92 kilometrów na godzinę.") }, 11700)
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
