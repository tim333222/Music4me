package app.mymusic.ai

import app.mymusic.core.recommend.AiProvider
import app.mymusic.core.recommend.AiRequestEnvelope
import app.mymusic.core.recommend.AiSpecDraft
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * The DJ's language model running entirely on the phone (LiteRT-LM). The engine is started on first use
 * (GPU if possible, otherwise CPU), kept warm for a few minutes and then released to free memory.
 * It only proposes criteria — the app checks every one of them against your library.
 */
class OnDeviceLlm(private val model: File, private val scope: CoroutineScope, private val prefs: android.content.SharedPreferences) : AiProvider {
    override val displayName = "KI auf dem Handy (Qwen3)"
    override val isLocal = true

    private var engine: Engine? = null
    private var backendName = ""
    private var idleJob: Job? = null

    /** Once the GPU failed on this phone, stay on the CPU (remembered across restarts). */
    private var gpuBroken: Boolean
        get() = prefs.getBoolean("gpu_broken", false)
        set(v) { prefs.edit().putBoolean("gpu_broken", v).apply() }

    @Synchronized
    private fun engine(): Engine {
        engine?.let { return it }
        // GPU is several times faster; not every phone supports it (e.g. no OpenCL), then the CPU takes over.
        val e = if (!gpuBroken) runCatching { Engine(EngineConfig(model.absolutePath, Backend.GPU())).also { it.initialize(); backendName = "GPU" } }
            .getOrElse { gpuBroken = true; cpuEngine() } else cpuEngine()
        engine = e
        return e
    }

    private fun cpuEngine() = Engine(EngineConfig(model.absolutePath, Backend.CPU())).also { it.initialize(); backendName = "CPU" }

    @Synchronized
    private fun dropEngine() { runCatching { prepared?.close() }; prepared = null; runCatching { engine?.close() }; engine = null }

    /** Frees the ~1–2 GB of memory after a few quiet minutes. */
    private fun releaseLater() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(3 * 60_000L)
            dropEngine()
        }
    }

    /**
     * The model only translates your wish into a few keywords (mood, style, years …) — your library is already known
     * to the DJ, which picks the songs instantly. A tiny request and a short answer keep this fast on a phone CPU;
     * a wish understood once is answered from memory.
     */
    override fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft {
        val key = app.mymusic.core.text.TextNormalizer.matchKey(envelope.requestText)
        cached(key)?.let { return LlmProvider.parseDraft(it) }
        val text = ask(tinyMessage(envelope))
        remember(key, text)
        return LlmProvider.parseDraft(text)
    }

    private fun tinyMessage(e: AiRequestEnvelope): String = buildString {
        e.librarySummary.lines().firstOrNull { it.contains("Genre", ignoreCase = true) }?.let { appendLine(it.take(280)) }
        if (e.mentionedArtists.isNotEmpty()) appendLine("Genannte Künstler: ${e.mentionedArtists.joinToString().take(160)}")
        if (e.learned.isNotEmpty()) appendLine("Gelernt: ${e.learned.take(3).joinToString("; ").take(200)}")
        append("Wunsch: ${e.requestText.take(200)}\nNur das JSON. /no_think")
    }

    // ---- memory of understood wishes (survives restarts, newest 150)
    private fun cached(key: String): String? = runCatching { org.json.JSONObject(prefs.getString("answers", "{}")!!).optString(key).ifEmpty { null } }.getOrNull()
    private fun remember(key: String, text: String) {
        if (key.isEmpty() || !text.contains('{')) return
        val o = runCatching { org.json.JSONObject(prefs.getString("answers", "{}")!!) }.getOrDefault(org.json.JSONObject())
        o.put(key, text)
        while (o.length() > 150) o.remove(o.keys().next())
        prefs.edit().putString("answers", o.toString()).apply()
    }


    /** One question, one answer — a fresh conversation each time, so requests never influence each other. */
    fun ask(user: String): String = try {
        askOnce(user)
    } catch (e: Exception) {
        // Some GPUs only fail when the model actually runs ("can not find OpenCL library"): switch to the CPU and retry.
        if (backendName == "GPU") { gpuBroken = true; dropEngine(); askOnce(user) } else throw e
    }

    /** A conversation whose instructions are already read in ("prefilled") — prepared while you type. */
    private var prepared: com.google.ai.edge.litertlm.Conversation? = null

    private fun newConversation() = engine().createConversation(
        ConversationConfig(
            systemInstruction = Contents.of(SYSTEM_TINY),
            maxOutputToken = 160,
            thinkingConfig = ThinkingConfig(false),
            prefillPrefaceOnInit = true,
        )
    )

    /** Called when you tap into the DJ field: start the model and read the instructions before you've finished typing. */
    @Synchronized
    fun prewarm() {
        idleJob?.cancel()
        if (prepared == null) prepared = runCatching { newConversation() }.getOrNull()
        releaseLater()
    }

    @Synchronized
    private fun takeConversation() = prepared?.also { prepared = null } ?: newConversation()

    private fun askOnce(user: String): String {
        idleJob?.cancel()
        val conversation = takeConversation()
        try {
            val reply = conversation.sendMessage(user)
            return reply.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                .replace(Regex("(?s)<think>.*?</think>"), "").trim()
        } finally {
            runCatching { conversation.close() }
            releaseLater()
        }
    }

    val backend: String get() = backendName

    companion object {

        /** Very short instructions: the model only translates the wish (the DJ knows your library). */
        val SYSTEM_TINY = """
            Du übersetzt Musikwünsche in ein JSON-Objekt für einen DJ. Antworte nur mit JSON.
            Felder (nur die nötigen): title, energy (HIGH|LOW), curve (ASCENDING|DESCENDING|STEADY), yearFrom, yearTo,
            durationMinutes, familiarity (0..1), variety (0..1), genres {"genre":1.0} nur bei ausdrücklich genanntem Stil,
            preferGenres [] für Stimmungen, keywords [], explanation (ein kurzer deutscher Satz).
            Beispiel – Wunsch "Fokus beim Lernen": {"title":"Fokus","energy":"LOW","curve":"STEADY","preferGenres":["lofi","ambient"],"explanation":"Ruhig und gleichmäßig zum Konzentrieren."}
        """.trimIndent()

        /** Short instructions with one example — small models follow these much more reliably. */
        val SYSTEM_LOCAL = """
            Du bist der DJ einer Musik-App und planst Playlists aus der Bibliothek des Nutzers.
            Antworte NUR mit einem JSON-Objekt. Felder (alle optional):
            title, mode (GENERAL|REDISCOVER|FORGOTTEN_GEMS|DEEP_CUTS|SURPRISE|FLOW), yearFrom, yearTo, durationMinutes,
            energy (HIGH|LOW|NONE), curve (ASCENDING|DESCENDING|STEADY|NONE), familiarity (0..1), variety (0..1),
            genres {"genre":1.0} nur wenn ein Genre ausdrücklich verlangt ist, preferGenres [] für Stimmungen,
            suggestedArtists [] nur aus der Künstlerliste, keywords [], preferPopular (true/false),
            explanation (ein kurzer deutscher Satz).
            Regeln: Stimmungen und Tätigkeiten über energy, curve und preferGenres ausdrücken, nicht über harte genres.
            Fokus/Lernen: energy LOW, curve STEADY, variety 0.6, preferGenres lofi, ambient, instrumental, downtempo.
            Eltern: Musik ihrer Jugend (etwa 1965–1995), bekannt. Sprache und Genre der Künstler stehen in Klammern.
            Beispiel – Wunsch: "Oldies mit Papa im Auto" →
            {"title":"Mit Papa unterwegs","yearFrom":1965,"yearTo":1995,"familiarity":0.8,"curve":"STEADY","preferPopular":true,"explanation":"Bekannte Hits aus Papas Jugend für die Fahrt."}
        """.trimIndent()
    }
}
