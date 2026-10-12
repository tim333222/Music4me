package app.mymusic.subsonic

import app.mymusic.core.subsonic.Redactor
import app.mymusic.core.subsonic.ServerCapabilities
import app.mymusic.core.subsonic.SubsonicErrors
import app.mymusic.core.subsonic.SubsonicRequestBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

class SubsonicException(
    val code: Int?,
    message: String,
    val kind: Kind = Kind.OTHER,
    /** Technical details for the user/support, with all secrets removed. */
    val details: String? = null,
    /** For [Kind.REDIRECT]: the server's real base address (without /rest/...). */
    val redirectBase: String? = null,
) : Exception(message) {
    enum class Kind { OTHER, PLAINTEXT_SERVER, UNTRUSTED_CERTIFICATE, REDIRECT, TOKEN_AUTH_UNSUPPORTED }
}

/** Thin HTTP layer. Every URL comes from [SubsonicRequestBuilder]; every text shown goes through [Redactor]. */
class SubsonicClient(private val requests: SubsonicRequestBuilder, http: OkHttpClient = defaultHttp) {
    // Redirects are reported instead of followed: a silent http→https hop hides the real problem.
    private val http: OkHttpClient = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    suspend fun call(method: String, params: List<Pair<String, String>> = emptyList()): JSONObject = withContext(Dispatchers.IO) {
        val url = requests.url(method, params)
        val shownUrl = Redactor.redact(url)
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        try {
            http.newCall(request).execute().use { response ->
                if (response.code in 300..399) {
                    val target = response.header("Location")?.let { loc -> response.request.url.resolve(loc)?.toString() }
                    val base = target?.substringBefore("/rest/")?.trimEnd('/')
                    throw SubsonicException(null, "Der Server leitet auf eine andere Adresse um${base?.let { ": $it" } ?: "."}",
                        SubsonicException.Kind.REDIRECT, "HTTP ${response.code} von $shownUrl", base)
                }
                if (response.code == 401 || response.code == 403) {
                    throw SubsonicException(40, "Der Server hat die Anmeldung abgelehnt (HTTP ${response.code}).", details = shownUrl)
                }
                if (response.code == 404) {
                    throw SubsonicException(null, "Unter dieser Adresse gibt es keine Subsonic-Schnittstelle (HTTP 404). Läuft der Server in einem Unterordner, z. B. http://host:4533/navidrome?",
                        details = shownUrl)
                }
                if (!response.isSuccessful) throw SubsonicException(null, "Der Server antwortet mit HTTP ${response.code}.", details = shownUrl)
                val body = response.body.string()
                val root = try {
                    JSONObject(body).getJSONObject("subsonic-response")
                } catch (e: JSONException) {
                    val start = body.trimStart().take(80).replace(Regex("\\s+"), " ")
                    throw SubsonicException(null, "Unter dieser Adresse antwortet kein Subsonic-kompatibler Server.",
                        details = "Antwort beginnt mit: \"${Redactor.redact(start)}\" ($shownUrl)")
                }
                if (root.optString("status") != "ok") {
                    val err = root.optJSONObject("error")
                    val code = err?.optInt("code", 0) ?: 0
                    val kind = if (code == 41) SubsonicException.Kind.TOKEN_AUTH_UNSUPPORTED else SubsonicException.Kind.OTHER
                    throw SubsonicException(code, SubsonicErrors.message(code, err?.optString("message")), kind,
                        "Subsonic-Fehler $code: ${Redactor.redact(err?.optString("message").orEmpty())}")
                }
                root
            }
        } catch (e: SubsonicException) {
            throw e
        } catch (e: UnknownHostException) {
            throw SubsonicException(null, "Server nicht gefunden. Prüfe die Adresse und ob dein Handy im selben Netz ist (WLAN statt Mobilfunk).", details = detail(e, shownUrl))
        } catch (e: ConnectException) {
            throw SubsonicException(null, "Verbindung abgelehnt. Meist stimmt der Port nicht (Navidrome: 4533) oder der Server läuft nicht.", details = detail(e, shownUrl))
        } catch (e: NoRouteToHostException) {
            throw SubsonicException(null, "Keine Route zum Server. Ist dein Handy im selben Netz wie der Server?", details = detail(e, shownUrl))
        } catch (e: SocketTimeoutException) {
            throw SubsonicException(null, "Zeitüberschreitung. Der Server antwortet nicht – Netz, Firewall oder VPN prüfen.", details = detail(e, shownUrl))
        } catch (e: SSLException) {
            throw classifyTls(e, shownUrl)
        } catch (e: IOException) {
            throw SubsonicException(null, "Server nicht erreichbar.", details = detail(e, shownUrl))
        }
    }

    private fun detail(e: Throwable, shownUrl: String): String {
        val chain = generateSequence(e) { it.cause }.joinToString(" ← ") { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
        return Redactor.redact("$chain ($shownUrl)")
    }

    /** Tells apart "server only speaks HTTP", "certificate not trusted" and other TLS failures. */
    private fun classifyTls(e: SSLException, shownUrl: String): SubsonicException {
        val chain = generateSequence<Throwable>(e) { it.cause }.toList()
        val text = chain.mapNotNull { it.message }.joinToString(" | ")
        return when {
            PLAINTEXT_MARKERS.any { text.contains(it, ignoreCase = true) } -> SubsonicException(null,
                "Dein Server antwortet unverschlüsselt (HTTP), nicht per HTTPS.", SubsonicException.Kind.PLAINTEXT_SERVER, detail(e, shownUrl))
            e is SSLPeerUnverifiedException || chain.any { it is CertificateException || it is CertPathValidatorException } -> SubsonicException(null,
                "Android kennt das Zertifikat dieses Servers nicht (zum Beispiel weil es selbstsigniert ist).", SubsonicException.Kind.UNTRUSTED_CERTIFICATE, detail(e, shownUrl))
            else -> SubsonicException(null, "Sichere Verbindung fehlgeschlagen.", details = detail(e, shownUrl))
        }
    }

    /** ping + getOpenSubsonicExtensions → what this server can do. Nothing is assumed. */
    suspend fun probe(): ServerCapabilities {
        val ping = call("ping")
        val openSubsonic = ping.optBoolean("openSubsonic", false)
        val extensions = HashMap<String, List<Int>>()
        if (openSubsonic) {
            runCatching {
                val arr = call("getOpenSubsonicExtensions").optJSONArray("openSubsonicExtensions")
                if (arr != null) for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val versions = o.optJSONArray("versions")
                    extensions[o.getString("name")] = if (versions == null) emptyList() else List(versions.length()) { versions.getInt(it) }
                }
            }
        }
        val type = ping.optString("type", "").ifEmpty { null }?.let { t ->
            ping.optString("serverVersion", "").let { v -> if (v.isEmpty()) t else "$t $v" }
        }
        return ServerCapabilities(ping.optString("version", "0"), type, openSubsonic, extensions)
    }

    companion object {
        private val PLAINTEXT_MARKERS = listOf("WRONG_VERSION_NUMBER", "NOT_AN_SSL_RECORD", "HTTP_REQUEST", "Unrecognized SSL message", "plaintext", "RECORD_TOO_LARGE")

        val defaultHttp: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        /** Normalizes a redirect target to something the address field accepts. */
        fun isUsableBase(s: String?): Boolean = s != null && s.toHttpUrlOrNull() != null
    }
}
