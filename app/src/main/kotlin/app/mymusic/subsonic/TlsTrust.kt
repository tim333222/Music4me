package app.mymusic.subsonic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Trust-on-first-use for self-signed server certificates. Instead of switching validation off, the
 * user approves ONE certificate by its SHA-256 fingerprint. Normal validation stays active for
 * everything else, and a different certificate later (e.g. an attacker's) is still rejected.
 */
object TlsTrust {
    data class CertInfo(
        val fingerprint: String,
        val subject: String,
        val issuer: String,
        val validUntil: String,
        val selfSigned: Boolean,
    )

    fun sha256(der: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(der).joinToString(":") { "%02X".format(it) }

    /**
     * Reads the server's certificate so it can be SHOWN to the user. The capturing trust manager below
     * accepts anything, so this connection is closed right after the handshake and never carries data.
     */
    @android.annotation.SuppressLint("TrustAllX509TrustManager", "CustomX509TrustManager") // reads the certificate only; connection closed after the handshake
    suspend fun fetchCertificate(host: String, port: Int): CertInfo = withContext(Dispatchers.IO) {
        val capture = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(capture), SecureRandom())
        val plain = Socket()
        plain.connect(InetSocketAddress(host, port), 10_000)
        plain.soTimeout = 10_000
        (ctx.socketFactory.createSocket(plain, host, port, true) as SSLSocket).use { socket ->
            socket.startHandshake()
            val leaf = socket.session.peerCertificates.first() as X509Certificate
            CertInfo(
                fingerprint = sha256(leaf.encoded),
                subject = leaf.subjectX500Principal.name,
                issuer = leaf.issuerX500Principal.name,
                validUntil = SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(leaf.notAfter),
                selfSigned = leaf.subjectX500Principal == leaf.issuerX500Principal,
            )
        }
    }

    private fun systemTrustManager(): X509TrustManager {
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        f.init(null as KeyStore?)
        return f.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    /** Normal validation, plus exactly the one certificate the user approved (also when its name doesn't match). */
    @android.annotation.SuppressLint("CustomX509TrustManager") // system validation first, plus only the one approved certificate
    fun clientTrusting(approvedFingerprint: String, base: OkHttpClient): OkHttpClient {
        val system = systemTrustManager()
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isNotEmpty() && sha256(chain[0].encoded) == approvedFingerprint) return
                system.checkServerTrusted(chain, authType)
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(tm), SecureRandom())
        val defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        return base.newBuilder()
            .sslSocketFactory(ctx.socketFactory, tm)
            .hostnameVerifier { hostname, session ->
                val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
                (leaf != null && sha256(leaf.encoded) == approvedFingerprint) || defaultVerifier.verify(hostname, session)
            }
            .build()
    }
}
