package pl.kamil.blitzer

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Ciągłe nasłuchiwanie offline (Vosk, model polski) z własną pętlą mikrofonu,
 * żeby było widać poziom dźwięku i co aplikacja słyszy.
 * Komendy: "dodaj fotoradar", "dodaj fotoradar sześćdziesiąt", "anuluj".
 */
class VoiceCommands(private val ctx: Context, private val listener: Listener) {

    interface Listener {
        fun onFotoradarHeard()
        fun onAddCamera(maxspeed: Int?)
        fun onCancel()
        fun onVoiceStatus(status: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private var model: Model? = null
    @Volatile private var stopped = false
    @Volatile private var paused = false
    private var thread: Thread? = null

    companion object {
        val NUMBERS: List<String> = listOf(
            "trzydzieści", "czterdzieści", "pięćdziesiąt", "sześćdziesiąt", "siedemdziesiąt",
            "osiemdziesiąt", "dziewięćdziesiąt", "sto", "sto dziesięć", "sto dwadzieścia", "sto trzydzieści"
        )
        private val WORD_VALUES = mapOf(
            "dziesięć" to 10, "dwadzieścia" to 20, "trzydzieści" to 30, "czterdzieści" to 40,
            "pięćdziesiąt" to 50, "sześćdziesiąt" to 60, "siedemdziesiąt" to 70,
            "osiemdziesiąt" to 80, "dziewięćdziesiąt" to 90, "sto" to 100
        )

        fun parseNumber(words: List<String>): Int? {
            var sum = 0
            for (w in words) sum += WORD_VALUES[w] ?: 0
            return if (sum in 10..200) sum else null
        }
    }

    private fun grammar(): String {
        val arr = JSONArray()
        arr.put("dodaj fotoradar")
        arr.put("anuluj")
        for (w in NUMBERS) arr.put("dodaj fotoradar $w")
        arr.put("[unk]")
        return arr.toString()
    }

    fun start() {
        stopped = false
        listener.onVoiceStatus("ładowanie modelu…")
        StorageService.unpack(ctx, "model-pl", "model",
            { m: Model ->
                if (stopped) {
                    m.close()
                } else {
                    model = m
                    begin(m)
                }
            },
            { e: java.io.IOException ->
                listener.onVoiceStatus("błąd modelu: ${e.message}")
            })
    }

    @SuppressLint("MissingPermission")
    private fun begin(m: Model) {
        val t = Thread {
            var rec: AudioRecord? = null
            var recognizer: Recognizer? = null
            try {
                val sr = 16000
                recognizer = Recognizer(m, sr.toFloat(), grammar())
                val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                rec = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, sr)
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    post { listener.onVoiceStatus("mikrofon niedostępny") }
                    return@Thread
                }
                rec.startRecording()
                post { listener.onVoiceStatus("słucham („dodaj fotoradar 60”)") }
                val buf = ShortArray(sr / 10) // 100 ms
                var wasPaused = false
                var lastLevelPost = 0L
                var silentSince = System.currentTimeMillis()
                while (!stopped) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
                    val rms = sqrt(sum / n)
                    val db = if (rms < 1) -90.0 else 20 * log10(rms / 32768.0)
                    val now = System.currentTimeMillis()
                    if (rms > 3) silentSince = now
                    if (now - lastLevelPost > 300) {
                        lastLevelPost = now
                        LiveState.micDb = db
                        LiveState.micSilent = now - silentSince > 5000
                    }
                    if (paused) {
                        wasPaused = true
                        continue
                    }
                    if (wasPaused) {
                        recognizer.reset()
                        wasPaused = false
                    }
                    if (recognizer.acceptWaveForm(buf, n)) {
                        val text = JSONObject(recognizer.result).optString("text")
                        if (text.isNotBlank() && text != "[unk]") {
                            LiveState.heard = text
                            LiveState.heardAt = now
                        }
                        post { handle(text) }
                    } else {
                        val p = JSONObject(recognizer.partialResult).optString("partial")
                        if (p.isNotBlank() && p != "[unk]") {
                            LiveState.heard = "$p…"
                            LiveState.heardAt = now
                        }
                        if (p.contains("dodaj")) post { listener.onFotoradarHeard() }
                    }
                }
            } catch (e: Exception) {
                post { listener.onVoiceStatus("błąd mikrofonu: ${e.message}") }
            } finally {
                try { rec?.stop() } catch (_: Exception) {}
                try { rec?.release() } catch (_: Exception) {}
                try { recognizer?.close() } catch (_: Exception) {}
            }
        }
        t.name = "voice"
        t.start()
        thread = t
    }

    private fun post(r: () -> Unit) {
        main.post { if (!stopped) r() }
    }

    fun pause(p: Boolean) {
        paused = p
    }

    fun stop() {
        stopped = true
        try { thread?.join(500) } catch (_: Exception) {}
        thread = null
        try { model?.close() } catch (_: Exception) {}
        model = null
    }

    private fun handle(text: String) {
        val words = text.trim().split(" ").filter { it.isNotBlank() && it != "[unk]" }
        if (words.isEmpty()) return
        val i = words.indexOf("dodaj")
        if (i >= 0 && words.drop(i + 1).contains("fotoradar")) {
            val f = words.indexOf("fotoradar")
            listener.onAddCamera(parseNumber(words.drop(f + 1)))
        } else if (words.contains("anuluj")) {
            listener.onCancel()
        }
    }
}
