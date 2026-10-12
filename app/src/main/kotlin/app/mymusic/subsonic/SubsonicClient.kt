package app.mymusic.subsonic

import app.mymusic.core.subsonic.Redactor
import app.mymusic.core.subsonic.ServerCapabilities
import app.mymusic.core.subsonic.SubsonicErrors
import app.mymusic.core.subsonic.SubsonicRequestBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

class SubsonicException(val code: Int?, message: String, val kind: Kind = Kind.OTHER) : Exception(message) {
    enum class Kind { OTHER, PLAINTEXT_SERVER, UNTRUSTED_CERTIFICATE }
}

/** Thin HTTP layer. Every URL comes from [SubsonicRequestBuilder]; every error text goes through [Redactor]. */
class SubsonicClient(private val requests: SubsonicRequestBuilder, private val http: OkHttpClient = defaultHttp) {

    suspend fun call(method: String, params: List<Pair<String, String>> = emptyList()): JSONObject = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(requests.url(method, params)).header("Accept", "application/json").build()
        try {
            http.newCall(request).execute().use { response ->
                if (response.code == 401 || response.code == 403) throw SubsonicException(40, "Der Server hat die Anmeldung abgelehnt (HTTP ${response.code}).")
                if (!response.isSuccessful) throw SubsonicException(null, "Der Server antwortet mit HTTP ${response.code}. Stimmt die Adresse?")
                val body = response.body.string()
                val root = try {
                    JSONObject(body).getJSONObject("subsonic-response")
                } catch (e: JSONException) {
                    throw SubsonicException(null, "Unter dieser Adresse antwortet kein Subsonic-kompatibler Server.")
                }
                if (root.optString("status") != "ok") {
                    val err = root.optJSONObject("error")
                    val code = err?.optInt("code", 0) ?: 0
                    throw SubsonicException(code, SubsonicErrors.message(code, err?.optString("message")))
                }
                root
            }
        } catch (e: SubsonicException) {
            throw e
        } catch (e: UnknownHostException) {
            throw SubsonicException(null, "Server nicht gefunden. Prüfe die Adresse und ob du im richtigen Netz bist.")
        } catch (e: SSLException) {
            throw classifyTls(e)
        } catch (e: IOException) {
            throw SubsonicException(null, "Server nicht erreichbar: " + Redactor.redact(e.message ?: e.javaClass.simpleName))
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

    /** Tells apart "server only speaks HTTP", "certificate not trusted" and other TLS failures. */
    private fun classifyTls(e: SSLException): SubsonicException {
        val chain = generateSequence<Throwable>(e) { it.cause }.toList()
        val detail = chain.mapNotNull { it.message }.joinToString(" | ")
        return when {
            PLAINTEXT_MARKERS.any { detail.contains(it, ignoreCase = true) } -> SubsonicException(null,
                "Dein Server antwortet unverschlüsselt (HTTP), nicht per HTTPS.", SubsonicException.Kind.PLAINTEXT_SERVER)
            e is SSLPeerUnverifiedException || chain.any { it is CertificateException || it is CertPathValidatorException } -> SubsonicException(null,
                "Android kennt das Zertifikat dieses Servers nicht (zum Beispiel weil es selbstsigniert ist).", SubsonicException.Kind.UNTRUSTED_CERTIFICATE)
            else -> SubsonicException(null, "Sichere Verbindung fehlgeschlagen: " + Redactor.redact(detail.ifEmpty { e.javaClass.simpleName }))
        }
    }

    companion object {
        private val PLAINTEXT_MARKERS = listOf("WRONG_VERSION_NUMBER", "NOT_AN_SSL_RECORD", "HTTP_REQUEST", "Unrecognized SSL message", "plaintext", "RECORD_TOO_LARGE")

        val defaultHttp: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}
