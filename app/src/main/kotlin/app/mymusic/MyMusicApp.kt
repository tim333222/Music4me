package app.mymusic

import android.app.Application
import android.content.Context
import app.mymusic.core.subsonic.Credentials
import app.mymusic.core.subsonic.ServerEndpoint
import app.mymusic.core.subsonic.SubsonicRequestBuilder
import app.mymusic.data.db.MusicDatabase
import app.mymusic.data.settings.ServerConfig
import app.mymusic.data.settings.ServerSettings
import app.mymusic.subsonic.SubsonicClient
import app.mymusic.subsonic.TlsTrust

class MyMusicApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}

/** Simple manual dependency container: one database, one settings store, clients built from settings. */
class AppContainer(context: Context) {
    val db: MusicDatabase = MusicDatabase.create(context)
    val settings = ServerSettings(context)

    fun client(c: ServerConfig): SubsonicClient {
        val http = c.trustedFingerprint?.let { TlsTrust.clientTrusting(it, SubsonicClient.defaultHttp) } ?: SubsonicClient.defaultHttp
        val requests = SubsonicRequestBuilder(ServerEndpoint(c.baseUrl, c.insecureHttp), Credentials.Password(c.username, c.password), legacyPasswordAuth = c.legacyPasswordAuth)
        return SubsonicClient(requests, http)
    }
}
