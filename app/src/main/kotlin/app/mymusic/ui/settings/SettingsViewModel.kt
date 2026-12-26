package app.mymusic.ui.settings

import app.mymusic.util.safeFlow
import app.mymusic.data.settings.ServerSettings
import app.mymusic.sync.NetPolicy
import app.mymusic.sync.HubUploadWorker
import app.mymusic.playback.CoverPrefetchWorker
import app.mymusic.sync.HubSyncWorker
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mymusic.MyMusicApp
import app.mymusic.core.recommend.AiRequestEnvelope
import app.mymusic.backup.AutoBackupWorker
import app.mymusic.data.settings.AppPrefs
import app.mymusic.data.settings.ServerConfig
import app.mymusic.data.settings.SyncSummary
import app.mymusic.data.sync.LibrarySync
import app.mymusic.data.sync.SyncWorker
import app.mymusic.data.outbox.OutboxWorker
import app.mymusic.data.sync.WeeklyPlaylistsWorker
import app.mymusic.diagnostics.CrashReporter
import app.mymusic.subsonic.SubsonicException
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SettingsViewModel(private val app: Application) : AndroidViewModel(app) {
    private val container = (app as MyMusicApp).container
    private val settings = container.settings

    val prefs: StateFlow<AppPrefs> = settings.prefs.safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, AppPrefs())
    val config: StateFlow<ServerConfig?> = settings.config.safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val lastSync: StateFlow<SyncSummary?> = settings.lastSync.safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val wifiOnly: StateFlow<Boolean> = settings.wifiOnlyDownloads.safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val historyCount: StateFlow<Int> = container.db.user().listeningEventCount().safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val downloads = container.downloads.snapshot

    val busy = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val cacheBytes = MutableStateFlow(0L)
    val crashReport = MutableStateFlow(CrashReporter.read(app) ?: CrashReporter.readBackground(app)?.let { "Abgefangen (die App lief weiter):\n$it" })

    val version: String = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"

    init { refreshCacheSize() }

    fun update(change: (AppPrefs) -> AppPrefs) = viewModelScope.launch {
        val before = settings.currentPrefs()
        settings.updatePrefs(change)
        val after = settings.currentPrefs()
        if (after.autoSyncHours != before.autoSyncHours) SyncWorker.schedule(app, after.autoSyncHours)
        if (after.autoBackup != before.autoBackup) AutoBackupWorker.schedule(app, if (after.autoBackupFolder == null) "off" else after.autoBackup)
        if (after.useHistory != before.useHistory) container.brain.tasteChanged()
        if (after.weeklyPlaylists != before.weeklyPlaylists) {
            WeeklyPlaylistsWorker.schedule(app, after.weeklyPlaylists)
            if (after.weeklyPlaylists) WeeklyPlaylistsWorker.runNow(app)
        }
    }

    fun setWifiOnly(v: Boolean) = viewModelScope.launch {
        settings.setWifiOnlyDownloads(v)
        container.downloads.setWifiOnly(v)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { NetPolicy.apply(app, !v) }
        SyncWorker.schedule(app, settings.currentPrefs().autoSyncHours)
    }

    fun testConnection() = work("Verbindung wird getestet …") {
        val c = settings.current() ?: return@work "Kein Server eingerichtet"
        try {
            val caps = container.client(c).probe()
            "Verbunden ✓ ${caps.serverType ?: "Server"} · API ${caps.apiVersion}"
        } catch (e: SubsonicException) { "Keine Verbindung: ${e.message}" }
    }

    fun testLyricsServer() = work("Songtext-Server wird geprüft …") { container.lyrics.ping() }

    fun setLyricsServer(url: String) = viewModelScope.launch {
        val clean = url.trim().trimEnd('/').let { if (it.isNotEmpty() && !it.contains("://")) "https://$it" else it }.ifEmpty { "https://lrclib.net" }
        settings.updatePrefs { it.copy(lyricsServer = clean) }
        testLyricsServer()
    }

    val aiKeySet: StateFlow<Boolean> = settings.aiKey.map { !it.isNullOrBlank() }.safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setAiKey(key: String) = viewModelScope.launch { settings.saveAiKey(key); message.value = if (key.isBlank()) "API-Schlüssel entfernt" else "API-Schlüssel gespeichert (verschlüsselt)" }

    fun setAiKind(kind: String) = update {
        if (kind == it.aiKind) it
        else if (kind == "anthropic") it.copy(aiKind = kind, aiBaseUrl = "https://api.anthropic.com", aiModel = "claude-haiku-5-5")
        else it.copy(aiKind = kind, aiBaseUrl = "http://nas.local:11434", aiModel = "llama3.1")
    }

    /** Sends one sample request ("Oldies") to check address, key and model. */
    fun testAi() = work("KI-DJ wird getestet …") {
        kotlinx.coroutines.delay(300) // let a just-saved key reach the container
        val provider = container.aiProvider() ?: return@work "KI-DJ ist aus oder unvollständig eingerichtet (Schlüssel/Modell fehlt)."
        try {
            val draft = withContext(Dispatchers.IO) {
                provider.draftSpec(AiRequestEnvelope("Oldies für eine Autofahrt", listOf("pop", "rock"), emptyList(),
                    "Titel gesamt: 100. Jahrzehnte (Titel): 1970er: 30, 1980er: 40, 2010er: 30.", java.time.LocalDate.now().toString()))
            }
            "Funktioniert ✓ ${provider.displayName}: „${draft.title ?: "Mix"}“" + (draft.explanation?.let { " – $it" } ?: "")
        } catch (e: Exception) { "KI-DJ-Test fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}" }
    }

    fun refreshWeeklyNow() { WeeklyPlaylistsWorker.runNow(app); message.value = "Wochen-Playlists werden aktualisiert … (erscheinen nach dem nächsten Abgleich unter Playlists)" }

    val pendingOps: StateFlow<Int> = container.db.outbox().count().safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    fun sendPendingNow() { OutboxWorker.kick(app); message.value = "Wird gesendet, sobald dein Server erreichbar ist …" }

    // ---- on-device model
    val modelState = container.localModel.state
    init { viewModelScope.launch { container.localModel.watch() } }

    fun downloadModel(mobile: Boolean) {
        container.localModel.download(mobile)
        viewModelScope.launch { container.localModel.watch() }
        message.value = "Download läuft im Hintergrund (" + (if (mobile) "auch über mobile Daten, nie im Roaming" else "nur im WLAN") + ") – du kannst die App normal weiter nutzen."
    }

    fun deleteModel() { container.localModel.delete(); message.value = "KI-Modell gelöscht (ca. 1 GB frei)" }

    /** Asks the on-device model one sample question and reports how long it took. */
    fun testLocalModel() = work("Die KI auf dem Handy denkt nach … (beim ersten Mal etwas länger)") {
        val llm = container.onDeviceLlm() ?: return@work "Das Modell ist noch nicht installiert."
        val started = System.currentTimeMillis()
        try {
            val draft = withContext(Dispatchers.Default) {
                llm.draftSpec(AiRequestEnvelope("Playlist für mit Papa im Auto", listOf("pop", "rock", "hiphop"), emptyList(),
                    "Titel gesamt: 1000. Jahrzehnte (Titel): 1970er: 150, 1980er: 300, 1990er: 250, 2010er: 300.", java.time.LocalDate.now().toString()))
            }
            val secs = (System.currentTimeMillis() - started) / 1000
            "Funktioniert ✓ (${llm.backend}, $secs s): „${draft.title ?: "Mix"}“" + (draft.explanation?.let { " – $it" } ?: "")
        } catch (e: Throwable) { "KI-Test fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}" }
    }

    val feedbackCount: StateFlow<Int> = container.db.feedback().count().safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    fun clearFeedback() = work("Bewertungen werden gelöscht …") { container.db.feedback().clear(); container.brain.tasteChanged(); "Bewertungen gelöscht – der DJ lernt neu" }

    // ---- home sync with the MyMusic Hub
    val hub = settings.hub.safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val hubStatus = container.hubSync.status
    val hubPending: StateFlow<Int> = container.hubSync.pending.safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val hubUpload: StateFlow<Pair<Int, Int>?> = androidx.work.WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(HubUploadWorker.NAME)
        .map { l -> l.firstOrNull { it.state == androidx.work.WorkInfo.State.RUNNING }?.let { it.progress.getInt("done", 0) to it.progress.getInt("total", 0) } }
        .safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun saveHub(url: String, key: String) = work("Hub wird geprüft …") {
        val clean = url.trim().trimEnd('/').let { if (it.contains("://")) it else "http://$it" }.let { if (Regex(":\\d+$").containsMatchIn(it)) it else "$it:8723" }
        val h = ServerSettings.Hub(clean, key.trim())
        settings.saveHub(h)
        HubSyncWorker.schedule(app)
        container.hubSync.test(h)
    }

    val trackCount: StateFlow<Int> = container.db.library().trackCount().safeFlow().stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    fun hubSyncNow() = work("Synchronisiere mit dem Hub …") {
        try { container.hubSync.syncNow() } catch (e: Exception) { "Sync fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}" }
    }

    fun importFiles(uris: List<android.net.Uri>) = work("Songs werden hinzugefügt …") { container.hubSync.importFiles(uris) }
    fun importFolder(tree: android.net.Uri) = work("Ordner wird durchsucht und auf dein NAS geladen …") {
        val files = withContext(Dispatchers.IO) { container.hubSync.audioIn(tree) }
        if (files.isEmpty()) "In diesem Ordner sind keine Musikdateien." else container.hubSync.importFiles(files)
    }

    /** Songs added on the go that still wait for the NAS. */
    val inboxPending: StateFlow<Int> = container.inbox.pending
    /** Covers stored on the phone: count and size. */
    val coverStats = kotlinx.coroutines.flow.MutableStateFlow(0 to 0L)
    fun refreshCoverStats() = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { coverStats.value = container.covers.count() to container.covers.sizeBytes() }
    fun prefetchCovers() {
        CoverPrefetchWorker.start(app)
        message.value = "Cover werden ${net()} aufs Handy geladen – läuft im Hintergrund weiter."
    }

    fun hubUploadMusic() { HubUploadWorker.start(app); message.value = "Musik wird ${net()} auf den Hub geladen – läuft im Hintergrund weiter …" }
    private fun net() = if (NetPolicy.mobileData) "auch über mobile Daten (nie im Roaming)" else "im WLAN"

    fun syncNow() { SyncWorker.start(app); message.value = "Bibliothek wird aktualisiert …" }

    fun rebuildArtists() = work("Künstler werden neu berechnet …") {
        LibrarySync(container.db, null).resolveArtists()
        settings.setDerivedVersion(LibrarySync.DERIVED_VERSION)
        container.brain.catalogChanged()
        "Künstler neu berechnet ✓"
    }

    fun clearHistory() = work("Hörverlauf wird gelöscht …") {
        container.db.user().deleteListeningEvents()
        container.brain.tasteChanged()
        "Hörverlauf gelöscht"
    }

    fun clearCaches() = work("Zwischenspeicher wird geleert …") {
        withContext(Dispatchers.IO) {
            File(app.filesDir, "lyrics").deleteRecursively()
            File(app.cacheDir, "covers").deleteRecursively()
            SingletonImageLoader.get(app).let { it.diskCache?.clear(); it.memoryCache?.clear() }
        }
        refreshCacheSize()
        "Zwischenspeicher geleert (Songtexte und Cover werden bei Bedarf neu geladen)"
    }

    fun refreshCacheSize() = viewModelScope.launch {
        cacheBytes.value = withContext(Dispatchers.IO) {
            listOf(File(app.filesDir, "lyrics"), File(app.cacheDir, "covers"), File(app.cacheDir, "image_cache"))
                .sumOf { d -> d.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        }
    }

    /** Removes the server, its credentials and every local copy of the library. */
    fun removeServerAndData() = work("Alle Daten werden gelöscht …") {
        runCatching { container.offline.removeAll() }
        withContext(Dispatchers.IO) {
            container.db.clearAllTables()
            File(app.filesDir, "lyrics").deleteRecursively()
            File(app.cacheDir, "covers").deleteRecursively()
        }
        SyncWorker.schedule(app, 0)
        AutoBackupWorker.schedule(app, "off")
        settings.clearSyncState()
        settings.forgetServer()
        settings.saveHub(null) // also forget the hub: a full reset starts at the hub setup again
        container.brain.catalogChanged()
        "Alle Daten auf diesem Gerät gelöscht – deine Musik und Daten auf dem NAS bleiben"
    }

    // ---------------------------------------------------------------- backup

    fun exportTo(uri: Uri) = work("Sicherung wird erstellt …") {
        val s = app.contentResolver.openOutputStream(uri)?.use { container.backup.export(it) } ?: return@work "Datei konnte nicht geschrieben werden"
        settings.updatePrefs { it.copy(lastBackupAtMs = System.currentTimeMillis(), lastBackupError = null) }
        "Gesichert ✓ ${s.events} Hörereignisse, ${s.overrides} Korrekturen, ${s.rules} Offline-Regeln"
    }

    fun restoreFrom(uri: Uri) = work("Sicherung wird eingespielt …") {
        try {
            val r = app.contentResolver.openInputStream(uri)?.use { container.backup.restore(it) } ?: return@work "Datei konnte nicht gelesen werden"
            "Wiederhergestellt ✓ ${r.addedEvents} neue Hörereignisse, ${r.addedOverrides} Korrekturen, ${r.rules} Offline-Regeln, ${r.podcasts} Podcasts" +
                if (r.serverPrefilled) " – Server-Adresse übernommen, bitte nur das Passwort eingeben." else ""
        } catch (e: Exception) {
            "Wiederherstellen fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun setAutoBackupFolder(uri: Uri) = viewModelScope.launch {
        runCatching {
            app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        settings.updatePrefs { it.copy(autoBackupFolder = uri.toString(), autoBackup = if (it.autoBackup == "off") "weekly" else it.autoBackup) }
        AutoBackupWorker.schedule(app, settings.currentPrefs().autoBackup)
        backupToFolderNow()
    }

    fun backupToFolderNow() = work("Sicherung wird in den Ordner geschrieben …") {
        val folder = settings.currentPrefs().autoBackupFolder ?: return@work "Kein Ordner gewählt"
        try {
            val s = container.backup.exportToFolder(Uri.parse(folder))
            settings.updatePrefs { it.copy(lastBackupAtMs = System.currentTimeMillis(), lastBackupError = null) }
            "Gesichert ✓ (${s.events} Hörereignisse) – die letzten 7 Sicherungen bleiben erhalten"
        } catch (e: Exception) {
            settings.updatePrefs { it.copy(lastBackupError = e.message) }
            "Sicherung fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun clearCrashReport() { CrashReporter.clear(app); crashReport.value = null }

    // ---- updates from GitHub
    val update = container.updater.available
    val installedVersion: String get() = container.updater.currentVersion

    fun checkUpdate() = work("Suche nach Updates …") {
        try { container.updater.check()?.let { "Neue Version 1.${it.build} verfügbar – „Update installieren“ tippen" } ?: "MyMusic ist aktuell (Version $installedVersion)" }
        catch (e: app.mymusic.update.Updater.NotPublic) { e.message ?: "" }
        catch (e: Exception) { "Update-Suche fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}" }
    }

    fun installUpdate() = work("Update wird geladen …") {
        try {
            val u = container.updater.available.value ?: container.updater.check() ?: return@work "MyMusic ist aktuell"
            val file = container.updater.download(u)
            if (container.updater.install(file)) "Installation gestartet – bestätige sie im Android-Dialog"
            else "Erlaube MyMusic einmal, Updates zu installieren, dann nochmals „Update installieren“ tippen"
        } catch (e: Exception) { "Update fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}" }
    }

    private fun work(progress: String, block: suspend () -> String) = viewModelScope.launch {
        busy.value = true
        message.value = progress
        message.value = try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            "Fehler: ${e.message ?: e.javaClass.simpleName}"
        } finally { busy.value = false }
    }
}
