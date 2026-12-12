package pl.kamil.blitzer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class MonitorService : Service(), LocationListener, TextToSpeech.OnInitListener, VoiceCommands.Listener {

    companion object {
        @Volatile var instance: MonitorService? = null
        const val CHANNEL = "blitzer"
        const val NOTIF_ID = 1
        const val ACTION_STOP = "pl.kamil.blitzer.STOP"
        const val ACTION_ADD = "pl.kamil.blitzer.ADD"
        const val WARN_DIST = 500.0
        const val NEAR_DIST = 150.0
        const val MOTORWAY_MAX = 85.0
    }

    private val handler = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var matcher: RoadMatcher
    private lateinit var lm: LocationManager
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var voice: VoiceCommands? = null
    private var overlay: Overlay? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var lastLoc: Location? = null
    private var lastHeading: Double? = null
    private val warned = HashMap<Long, Long>()
    private val warnedNear = HashMap<Long, Long>()
    private var overCount = 0
    private var lastOverAlert = 0L
    private var lastChime = 0L
    private var overLevelPrev = 0
    private var lastNotif = 0L
    private var utter = 0

    private var pendingLoc: Location? = null
    private var pendingAt = 0L
    private var lastAddedId: Long? = null
    private var lastAddedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    private fun voiceAllowed(): Boolean =
        Prefs.voice(this) &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onCreate() {
        super.onCreate()
        instance = this
        matcher = RoadMatcher(this, exec)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Blitzer OSM", NotificationManager.IMPORTANCE_LOW)
        )
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (voiceAllowed()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        startForeground(NOTIF_ID, buildNotification("Uruchamianie…"), type)

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BlitzerOSM:monitor").also {
            it.setReferenceCounted(false)
            it.acquire(14 * 60 * 60 * 1000L)
        }

        tts = TextToSpeech(this, this)

        exec.execute { CameraDb.ensureLoaded(this) }

        lm = getSystemService(LocationManager::class.java)
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            LiveState.gps = "szukam sygnału…"
        } catch (e: SecurityException) {
            LiveState.gps = "brak uprawnień do lokalizacji"
        }

        if (voiceAllowed()) {
            voice = VoiceCommands(this, this).also { it.start() }
        } else {
            LiveState.voice = "wyłączone"
        }
        overlay = Overlay(this) { addCamera("dymek", null, null) }
        if (Prefs.overlay(this)) overlay?.show()
        LiveState.running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ADD -> addCamera("przycisk", null, null)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        LiveState.running = false
        LiveState.roadError = null
        LiveState.over = false
        LiveState.voice = "wyłączone"
        try { lm.removeUpdates(this) } catch (_: Exception) {}
        voice?.stop()
        voice = null
        overlay?.hide()
        overlay = null
        tts?.shutdown()
        exec.shutdownNow()
        wakeLock?.let { if (it.isHeld) it.release() }
        instance = null
        super.onDestroy()
    }

    // ---------- TTS i dźwięk ----------

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status == TextToSpeech.SUCCESS) {
            t.language = Locale("pl", "PL")
            t.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    handler.post { muteMic(15_000) }
                }

                override fun onDone(utteranceId: String?) {
                    handler.post { muteMic(500, replace = true) }
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    handler.post { muteMic(500, replace = true) }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    handler.post { muteMic(500, replace = true) }
                }
            })
            ttsReady = true
        }
    }

    // Mikrofon wyciszony na czas własnych komunikatów, żeby aplikacja nie słyszała sama siebie.
    // Zawsze z limitem czasu – mikrofon nigdy nie zostaje wyłączony na stałe.
    private var micMutedUntil = 0L
    private val unmute = Runnable {
        if (System.currentTimeMillis() >= micMutedUntil - 30) voice?.pause(false)
    }

    private fun muteMic(ms: Long, replace: Boolean = false) {
        val until = System.currentTimeMillis() + ms
        if (replace || until > micMutedUntil) micMutedUntil = until
        voice?.pause(true)
        handler.removeCallbacks(unmute)
        handler.postDelayed(unmute, micMutedUntil - System.currentTimeMillis() + 20)
    }

    fun speak(text: String) {
        LiveState.message = text
        if (!ttsReady) return
        muteMic(15_000)
        utter++
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u$utter")
    }

    private val SR = 44100

    /** Odtwarza wygenerowany dźwięk na głośności alarmu (słychać nawet na ściszonym telefonie). */
    private fun playPcm(build: () -> ShortArray) {
        Thread {
            try {
                val buf = build()
                val total = buf.size
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SR)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(total * 2)
                    .build()
                track.write(buf, 0, total)
                track.play()
                Thread.sleep(total * 1000L / SR + 150)
                track.stop()
                track.release()
            } catch (_: Exception) {
            }
        }.start()
    }

    /** Wyraźne, wysokie piknięcia. */
    fun beep(times: Int = 1, freq: Double = 3000.0, toneMs: Int = 130) {
        val gapMs = 90
        muteMic((times * (toneMs + gapMs) + 400).toLong())
        playPcm {
            val n = SR * toneMs / 1000
            val gap = SR * gapMs / 1000
            val total = times * n + (times - 1) * gap
            val buf = ShortArray(total)
            val fade = (SR * 0.006).toInt()
            for (k in 0 until times) {
                val off = k * (n + gap)
                for (i in 0 until n) {
                    val env = minOf(1.0, minOf(i, n - 1 - i).toDouble() / fade)
                    val v = sin(2.0 * PI * freq * i / SR) * env * 0.95
                    buf[off + i] = (v * Short.MAX_VALUE).toInt().toShort()
                }
            }
            buf
        }
    }

    /** Delikatny dzwoneczek (dwa wygasające dźwięki). */
    fun chime() {
        muteMic(1500)
        playPcm {
            val noteLen = (SR * 0.55).toInt()
            val offset2 = (SR * 0.18).toInt()
            val total = offset2 + noteLen
            val out = DoubleArray(total)
            for ((start, f) in listOf(0 to 1760.0, offset2 to 2349.0)) {
                for (i in 0 until noteLen) {
                    val t = i.toDouble() / SR
                    val env = kotlin.math.exp(-t * 7.0) * minOf(1.0, i / (SR * 0.003))
                    val v = sin(2 * PI * f * t) + 0.35 * sin(2 * PI * f * 2.76 * t) * kotlin.math.exp(-t * 12.0)
                    out[start + i] += v * env * 0.45
                }
            }
            ShortArray(total) { (out[it].coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort() }
        }
    }

    /** Sygnał jak w karetce (wycie modulowane), ok. 1 sekundy. */
    fun siren(seconds: Double = 1.0) {
        muteMic((seconds * 1000).toLong() + 400)
        playPcm {
            val total = (SR * seconds).toInt()
            val buf = ShortArray(total)
            var phase = 0.0
            val fade = (SR * 0.01).toInt()
            for (i in 0 until total) {
                val t = i.toDouble() / SR
                // szybkie "yelp": częstotliwość 900–1700 Hz, 4 razy na sekundę
                val f = 1300.0 + 400.0 * sin(2 * PI * 4.0 * t)
                phase += 2 * PI * f / SR
                val env = minOf(1.0, minOf(i, total - 1 - i).toDouble() / fade)
                // lekko "kwadratowy" ton – bardziej przenikliwy
                val v = (sin(phase) + 0.3 * sin(3 * phase)) / 1.3
                buf[i] = (v * env * 0.95 * Short.MAX_VALUE).toInt().toShort()
            }
            buf
        }
    }

    // ---------- Lokalizacja ----------

    override fun onLocationChanged(loc: Location) {
        lastLoc = loc
        val now = System.currentTimeMillis()
        val lat = loc.latitude
        val lon = loc.longitude
        val speedKmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
        if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 2.5f) lastHeading = loc.bearing.toDouble()
        val heading = lastHeading

        LiveState.gps = "OK (±${loc.accuracy.roundToInt()} m)"
        LiveState.speedKmh = speedKmh
        LiveState.lastLat = lat
        LiveState.lastLon = lon
        LiveState.lastBearing = heading ?: Double.NaN

        // Droga i limit
        val way = matcher.update(lat, lon, heading)
        val country = matcher.country
        val res = SpeedRules.forTruck(country, way)
        val limit = res.limit
        LiveState.limit = limit
        LiveState.limitInfo = res.info
        LiveState.road = way?.label() ?: "—"
        LiveState.roadError = matcher.lastError
        LiveState.country = country ?: "?"

        // Przekroczenie prędkości – tylko na autostradzie:
        // 86–90 km/h – dzwoneczek, od 91 km/h – sygnał jak w karetce + komunikat
        val onMotorway = way?.highway == "motorway"
        val kmh = speedKmh.roundToInt()
        val level = when {
            !onMotorway -> 0
            kmh >= 91 -> 2
            kmh >= 86 -> 1
            else -> 0
        }
        LiveState.over = level > 0
        if (level == overLevelPrev && level > 0) overCount++ else overCount = if (level > 0) 1 else 0
        overLevelPrev = level
        if (level == 2 && overCount >= 2 && now - lastOverAlert > 15_000) {
            lastOverAlert = now
            siren(1.0)
            handler.postDelayed({ speak("Zwolnij. $kmh kilometrów na godzinę.") }, 1100)
        } else if (level == 1 && overCount >= 2 && now - lastChime > 30_000) {
            lastChime = now
            chime()
        }

        // Fotoradary przed Tobą: 500 m – dźwięk + komunikat, 100 m – sam dźwięk
        var nearestD = Double.MAX_VALUE
        var nearestTxt = "—"
        var nearestLim: Int? = null
        for (c in CameraDb.nearby(lat, lon)) {
            val d = Geo.dist(lat, lon, c.lat, c.lon)
            if (d > 1000) continue
            val ahead = heading == null || d < 60 ||
                    Geo.angleDiff(Geo.bearing(lat, lon, c.lat, c.lon), heading) < 35
            if (!ahead) continue
            if (d < nearestD) {
                nearestD = d
                nearestLim = listOfNotNull(c.maxspeed, limit).minOrNull()
                nearestTxt = "${d.roundToInt()} m" + (c.maxspeed?.let { ", znak $it" } ?: "") +
                        if (c.id < 0) " (Twój)" else ""
            }
            val w500 = warned[c.id]
            if (d <= WARN_DIST && d > NEAR_DIST && (w500 == null || now - w500 > 10 * 60_000)) {
                warned[c.id] = now
                val lim = listOfNotNull(c.maxspeed, limit).minOrNull()
                val meters = ((d / 50).roundToInt() * 50).coerceAtLeast(200)
                val text = "Fotoradar za $meters metrów." + (lim?.let { " Ograniczenie $it kilometrów na godzinę." } ?: "")
                beep(1, 2600.0, 650)
                handler.postDelayed({ speak(text) }, 900)
            }
            val wNear = warnedNear[c.id]
            if (d <= NEAR_DIST && (wNear == null || now - wNear > 10 * 60_000)) {
                warnedNear[c.id] = now
                warned[c.id] = now
                beep(2)
            }
        }
        LiveState.nearest = nearestTxt
        overlay?.let { ov ->
            val want = Prefs.overlay(this)
            if (want && !ov.isShown) ov.show()
            if (!want && ov.isShown) ov.hide()
            ov.update(speedKmh.roundToInt(), nearestD <= WARN_DIST, nearestLim)
        }
        if (warned.size > 200) warned.entries.removeAll { now - it.value > 15 * 60_000 }
        if (warnedNear.size > 200) warnedNear.entries.removeAll { now - it.value > 15 * 60_000 }

        if (now - lastNotif > 5000) {
            lastNotif = now
            val text = "${speedKmh.roundToInt()} km/h · limit ${limit ?: "?"} · fotoradar: $nearestTxt"
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
        }
    }

    override fun onProviderEnabled(provider: String) {
        LiveState.gps = "włączony"
    }

    override fun onProviderDisabled(provider: String) {
        LiveState.gps = "GPS wyłączony!"
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
    }

    // ---------- Dodawanie fotoradarów ----------

    /** Dodaje fotoradar w podanym miejscu (lub w bieżącej pozycji). Zwraca zgłoszenie albo null. */
    fun addCamera(source: String, maxspeed: Int?, at: Location?): Report? {
        val l = at ?: lastLoc
        if (l == null) {
            speak("Brak sygnału GPS. Nie dodano.")
            return null
        }
        val r = Report(
            id = System.currentTimeMillis(),
            lat = l.latitude,
            lon = l.longitude,
            bearing = lastHeading ?: (if (l.hasBearing()) l.bearing.toDouble() else 0.0),
            maxspeed = maxspeed,
            time = System.currentTimeMillis(),
            source = source
        )
        Reports.add(this, r)
        warned[-r.id] = System.currentTimeMillis() // nie ostrzegaj o właśnie dodanym
        warnedNear[-r.id] = System.currentTimeMillis()
        lastAddedId = r.id
        lastAddedAt = System.currentTimeMillis()
        speak("Dodano fotoradar" + (maxspeed?.let { " $it" } ?: "") + ".")
        return r
    }

    override fun onFotoradarHeard() {
        val now = System.currentTimeMillis()
        if (pendingLoc == null || now - pendingAt > 8000) {
            pendingLoc = lastLoc?.let { Location(it) }
            pendingAt = now
        }
    }

    override fun onAddCamera(maxspeed: Int?) {
        val now = System.currentTimeMillis()
        val at = if (pendingLoc != null && now - pendingAt < 10_000) pendingLoc else null
        pendingLoc = null
        addCamera("głos", maxspeed, at)
    }

    override fun onCancel() {
        val id = lastAddedId
        if (id != null && System.currentTimeMillis() - lastAddedAt < 20_000) {
            Reports.remove(this, id)
            lastAddedId = null
            speak("Anulowano.")
        }
    }

    override fun onVoiceStatus(status: String) {
        LiveState.voice = status
    }

    // ---------- Powiadomienie ----------

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val add = PendingIntent.getService(
            this, 1, Intent(this, MonitorService::class.java).setAction(ACTION_ADD),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, MonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Blitzer OSM")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_input_add), "Dodaj fotoradar", add
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop", stop
                ).build()
            )
            .build()
    }
}

object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("blitzer", Context.MODE_PRIVATE)
    fun voice(ctx: Context) = sp(ctx).getBoolean("voice", true)
    fun setVoice(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("voice", v).apply()
    fun countries(ctx: Context): Set<String> =
        (sp(ctx).getString("countries", "DE") ?: "DE").split(",").filter { it.isNotBlank() }.toSet()
    fun setCountries(ctx: Context, s: Set<String>) =
        sp(ctx).edit().putString("countries", s.joinToString(",")).apply()
    fun tolerance(ctx: Context) = sp(ctx).getInt("tol", 3)
    fun overlay(ctx: Context) = sp(ctx).getBoolean("overlay", true)
    fun setOverlay(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("overlay", v).apply()

}
