package pl.kamil.blitzer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService

/**
 * Ciągłe nasłuchiwanie offline (Vosk, model polski).
 * Rozpoznaje tylko komendy: "dodaj fotoradar", "dodaj fotoradar sześćdziesiąt", "anuluj".
 */
class VoiceCommands(private val ctx: Context, private val listener: Listener) : RecognitionListener {

    interface Listener {
        fun onFotoradarHeard()
        fun onAddCamera(maxspeed: Int?)
        fun onCancel()
        fun onVoiceStatus(status: String)
    }

    private var model: Model? = null
    private var service: SpeechService? = null
    @Volatile private var stopped = false

    companion object {
        val NUMBERS: Map<Int, String> = linkedMapOf(
            30 to "trzydzieści",
            40 to "czterdzieści",
            50 to "pięćdziesiąt",
            60 to "sześćdziesiąt",
            70 to "siedemdziesiąt",
            80 to "osiemdziesiąt",
            90 to "dziewięćdziesiąt",
            100 to "sto",
            110 to "sto dziesięć",
            120 to "sto dwadzieścia",
            130 to "sto trzydzieści"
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
        for (w in NUMBERS.values) arr.put("dodaj fotoradar $w")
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

    private fun begin(m: Model) {
        try {
            val rec = Recognizer(m, 16000.0f, grammar())
            val s = SpeechService(rec, 16000.0f)
            service = s
            s.startListening(this)
            listener.onVoiceStatus("słucham („dodaj fotoradar 60”)")
        } catch (e: Exception) {
            listener.onVoiceStatus("błąd mikrofonu: ${e.message}")
        }
    }

    fun pause(p: Boolean) {
        try {
            service?.setPause(p)
        } catch (_: Exception) {
        }
    }

    fun stop() {
        stopped = true
        try {
            service?.stop()
            service?.shutdown()
        } catch (_: Exception) {
        }
        service = null
        try {
            model?.close()
        } catch (_: Exception) {
        }
        model = null
    }

    private fun handle(text: String) {
        val words = text.trim().split(" ").filter { it.isNotBlank() && it != "[unk]" }
        if (words.isEmpty()) return
        val i = words.indexOf("dodaj")
        if (i >= 0 && i + 1 < words.size && words[i + 1] == "fotoradar") {
            listener.onAddCamera(parseNumber(words.drop(i + 2)))
        } else if (words.contains("anuluj")) {
            listener.onCancel()
        }
    }

    override fun onPartialResult(hypothesis: String?) {
        if (hypothesis == null) return
        try {
            val t = JSONObject(hypothesis).optString("partial")
            if (t.contains("dodaj")) listener.onFotoradarHeard()
        } catch (_: Exception) {
        }
    }

    override fun onResult(hypothesis: String?) {
        if (hypothesis == null) return
        try {
            handle(JSONObject(hypothesis).optString("text"))
        } catch (_: Exception) {
        }
    }

    override fun onFinalResult(hypothesis: String?) {
        onResult(hypothesis)
    }

    override fun onError(exception: Exception?) {
        listener.onVoiceStatus("błąd: ${exception?.message}")
    }

    override fun onTimeout() {
        listener.onVoiceStatus("przerwa (timeout)")
    }
}
