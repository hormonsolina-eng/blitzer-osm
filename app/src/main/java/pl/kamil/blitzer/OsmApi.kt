package pl.kamil.blitzer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.widget.Toast
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import kotlin.math.roundToInt

/** Logowanie do OpenStreetMap (OAuth 2.0 + PKCE) i wysyłanie fotoradarów. */
object OsmApi {
    const val REDIRECT = "blitzerosm://oauth"
    private const val AUTH = "https://www.openstreetmap.org/oauth2/authorize"
    private const val TOKEN = "https://www.openstreetmap.org/oauth2/token"
    private const val API = "https://api.openstreetmap.org/api/0.6"
    private const val UA = "BlitzerOSM/1.0 (Android)"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("blitzer", Context.MODE_PRIVATE)

    fun clientId(ctx: Context): String = sp(ctx).getString("osmClientId", "")!!.trim()
    fun setClientId(ctx: Context, v: String) = sp(ctx).edit().putString("osmClientId", v.trim()).apply()
    fun token(ctx: Context): String = sp(ctx).getString("osmToken", "")!!
    fun userName(ctx: Context): String = sp(ctx).getString("osmUser", "")!!
    fun loggedIn(ctx: Context) = token(ctx).isNotBlank()
    fun logout(ctx: Context) = sp(ctx).edit().remove("osmToken").remove("osmUser").apply()

    private fun b64url(b: ByteArray) =
        Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    /** Otwiera stronę logowania OSM w przeglądarce. */
    fun startLogin(act: Activity) {
        val cid = clientId(act)
        if (cid.isBlank()) {
            Toast.makeText(act, "Najpierw wklej Client ID w Ustawieniach (Konto OSM)", Toast.LENGTH_LONG).show()
            return
        }
        val rnd = ByteArray(48)
        SecureRandom().nextBytes(rnd)
        val verifier = b64url(rnd)
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        sp(act).edit().putString("osmVerifier", verifier).apply()
        val url = AUTH + "?response_type=code" +
                "&client_id=" + URLEncoder.encode(cid, "UTF-8") +
                "&redirect_uri=" + URLEncoder.encode(REDIRECT, "UTF-8") +
                "&scope=" + URLEncoder.encode("read_prefs write_api", "UTF-8") +
                "&code_challenge=" + challenge +
                "&code_challenge_method=S256"
        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    /** Zamienia kod z przeglądarki na token. Wywoływać poza wątkiem głównym. */
    fun finishLogin(ctx: Context, code: String) {
        val body = "grant_type=authorization_code" +
                "&code=" + URLEncoder.encode(code, "UTF-8") +
                "&redirect_uri=" + URLEncoder.encode(REDIRECT, "UTF-8") +
                "&client_id=" + URLEncoder.encode(clientId(ctx), "UTF-8") +
                "&code_verifier=" + URLEncoder.encode(sp(ctx).getString("osmVerifier", "") ?: "", "UTF-8")
        val resp = http("POST", TOKEN, body, "application/x-www-form-urlencoded", null)
        val token = JSONObject(resp).getString("access_token")
        sp(ctx).edit().putString("osmToken", token).apply()
        try {
            val me = http("GET", "$API/user/details.json", null, null, token)
            val name = JSONObject(me).getJSONObject("user").optString("display_name")
            sp(ctx).edit().putString("osmUser", name).apply()
        } catch (_: Exception) {
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")

    /** Wysyła zatwierdzone fotoradary jako jeden zestaw zmian. Zwraca numer zestawu zmian. */
    fun upload(ctx: Context, reports: List<Report>): Long {
        val token = token(ctx)
        if (token.isBlank()) throw IOException("nie zalogowano")
        val comment = "Fotoradary (highway=speed_camera) zauważone w trasie, " +
                "położenie sprawdzone na zdjęciach lotniczych"
        val cs = "<osm><changeset>" +
                "<tag k=\"created_by\" v=\"BlitzerOSM 1.0\"/>" +
                "<tag k=\"comment\" v=\"${esc(comment)}\"/>" +
                "<tag k=\"source\" v=\"survey;Esri World Imagery\"/>" +
                "</changeset></osm>"
        val id = http("PUT", "$API/changeset/create", cs, "text/xml", token).trim().toLong()
        try {
            val sb = StringBuilder()
            sb.append("<osmChange version=\"0.6\" generator=\"BlitzerOSM\"><create>")
            var nid = -1
            for (r in reports) {
                sb.append(String.format(Locale.US,
                    "<node id=\"%d\" changeset=\"%d\" lat=\"%.7f\" lon=\"%.7f\">", nid--, id, r.lat, r.lon))
                sb.append("<tag k=\"highway\" v=\"speed_camera\"/>")
                r.maxspeed?.let { sb.append("<tag k=\"maxspeed\" v=\"$it\"/>") }
                sb.append("<tag k=\"direction\" v=\"${r.bearing.roundToInt() % 360}\"/>")
                sb.append("</node>")
            }
            sb.append("</create></osmChange>")
            http("POST", "$API/changeset/$id/upload", sb.toString(), "text/xml", token)
        } finally {
            try { http("PUT", "$API/changeset/$id/close", "", "text/xml", token) } catch (_: Exception) {}
        }
        return id
    }

    private fun http(method: String, url: String, body: String?, type: String?, token: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.setRequestProperty("User-Agent", UA)
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.doOutput = true
            if (type != null) c.setRequestProperty("Content-Type", "$type; charset=utf-8")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        if (code !in 200..299) throw IOException("OSM HTTP $code: ${text.take(150)}")
        return text
    }
}

/** Odbiera powrót z przeglądarki po zalogowaniu (blitzerosm://oauth?code=...). */
class OsmAuthActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        val code = uri?.getQueryParameter("code")
        val err = uri?.getQueryParameter("error")
        if (code == null) {
            Toast.makeText(this, "Logowanie przerwane" + (err?.let { ": $it" } ?: ""), Toast.LENGTH_LONG).show()
            backToReview()
            return
        }
        Toast.makeText(this, "Logowanie do OSM…", Toast.LENGTH_SHORT).show()
        Thread {
            val msg = try {
                OsmApi.finishLogin(this, code)
                "Zalogowano do OSM" + OsmApi.userName(this).let { if (it.isNotBlank()) " jako $it" else "" }
            } catch (e: Exception) {
                "Błąd logowania: ${e.message}"
            }
            runOnUiThread {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                backToReview()
            }
        }.start()
    }

    private fun backToReview() {
        startActivity(
            Intent(this, ReviewActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }

    @Suppress("unused")
    private fun dialog(msg: String) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show()
    }
}
