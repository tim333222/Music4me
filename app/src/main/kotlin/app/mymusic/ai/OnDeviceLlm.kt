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

    override fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft {
        // The model on the phone has a limited window (~4000 tokens): a compact request with a fixed budget, and if it's
        // still too long, a second, minimal try instead of giving up.
        val text = try {
            ask(compactMessage(envelope, MAX_CHARS))
        } catch (e: Exception) {
            if (e.message?.contains("too long", ignoreCase = true) == true || e.message?.contains("INVALID_ARGUMENT") == true)
                ask(compactMessage(envelope.copy(artistHints = emptyList()), MAX_CHARS / 3))
            else throw e
        }
        return LlmProvider.parseDraft(text)
    }

    /** Request text within [maxChars]: artists that match the wish first, then the most present ones. */
    private fun compactMessage(e: AiRequestEnvelope, maxChars: Int): String {
        val wishKeys = e.requestText.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
            .map { app.mymusic.core.text.TextNormalizer.matchKey(it) }
        val (matching, others) = e.artistHints.partition { h -> val k = app.mymusic.core.text.TextNormalizer.matchKey(h); wishKeys.any { k.contains(it) } }
        val head = buildString {
            appendLine("Heute: ${e.today}")
            appendLine("Bibliothek: ${e.librarySummary.take(maxChars / 4)}")
            e.currentTrack?.let { appendLine("Gerade läuft: $it") }
            if (e.mentionedArtists.isNotEmpty()) appendLine("Genannte Künstler: ${e.mentionedArtists.joinToString()}")
            if (e.learned.isNotEmpty()) appendLine("Gelernt aus Bewertungen (beachten!): ${e.learned.joinToString("; ").take(maxChars / 6)}")
        }
        val tail = "\nWunsch: ${e.requestText}\nAntworte nur mit dem JSON-Objekt. /no_think"
        val budget = maxChars - SYSTEM_LOCAL.length - head.length - tail.length
        val artists = StringBuilder()
        for (h in matching + others) {
            if (artists.length + h.length + 2 > budget) break
            if (artists.isNotEmpty()) artists.append("; ")
            artists.append(h)
        }
        return head + (if (artists.isNotEmpty()) "Künstler (Genre, Sprache, Jahre): $artists" else "") + tail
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
            systemInstruction = Contents.of(SYSTEM_LOCAL),
            maxOutputToken = 320,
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
        /** ~3 characters per token: stays well inside the model's window together with the answer. */
        private const val MAX_CHARS = 4800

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
