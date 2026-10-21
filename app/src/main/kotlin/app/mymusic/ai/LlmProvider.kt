package app.mymusic.ai

import app.mymusic.core.recommend.AiProvider
import app.mymusic.core.recommend.AiRequestEnvelope
import app.mymusic.core.recommend.AiSpecDraft
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Optional language model for the DJ: Claude (Anthropic API) or any OpenAI-compatible endpoint
 * (OpenAI, OpenRouter, LM Studio, or Ollama running on your own NAS). The model only proposes playlist
 * *criteria*; the app checks them against your library, so it can never invent songs.
 */
class LlmProvider(
    private val kind: String,          // "anthropic" | "openai"
    private val baseUrl: String,
    private val model: String,
    private val apiKey: String?,
    base: OkHttpClient,
) : AiProvider {
    private val http = base.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).build()
    override val displayName: String = if (kind == "anthropic") "Claude ($model)" else model

    override fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft {
        val user = userMessage(envelope)
        val text = if (kind == "anthropic") anthropic(user) else openAi(user)
        return parseDraft(text)
    }

    private fun anthropic(user: String): String {
        val body = JSONObject()
            .put("model", model).put("max_tokens", 800).put("system", SYSTEM)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
        val req = Request.Builder().url(baseUrl.trimEnd('/') + "/v1/messages")
            .header("x-api-key", apiKey.orEmpty())
            .header("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody(JSON))
            .build()
        return send(req) { o ->
            val content = o.getJSONArray("content")
            (0 until content.length()).map { content.getJSONObject(it) }.filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") }
        }
    }

    private fun openAi(user: String): String {
        val root = baseUrl.trimEnd('/')
        val url = (if (root.endsWith("/v1")) root else "$root/v1") + "/chat/completions"
        val body = JSONObject().put("model", model).put("temperature", 0.3)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", SYSTEM))
                .put(JSONObject().put("role", "user").put("content", user)))
        val req = Request.Builder().url(url)
            .apply { if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer $apiKey") }
            .post(body.toString().toRequestBody(JSON))
            .build()
        return send(req) { o -> o.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content") }
    }

    private fun send(req: Request, extract: (JSONObject) -> String): String {
        http.newCall(req).execute().use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull()
                throw IOException(when (r.code) {
                    401, 403 -> "API-Schlüssel ungültig oder ohne Berechtigung"
                    404 -> "Modell oder Adresse nicht gefunden"
                    429 -> "Kontingent oder Anfragelimit erreicht"
                    else -> "HTTP ${r.code}"
                } + (msg?.takeIf { it.isNotBlank() }?.let { ": ${it.take(120)}" } ?: ""))
            }
            return extract(JSONObject(text))
        }
    }

    companion object Prompt {
    /** The request for the model: date, library summary, vocabulary, (on the phone) your artists, and the wish. */
    fun userMessage(envelope: AiRequestEnvelope): String = buildString {
        appendLine("Heute: ${envelope.today}")
        appendLine("Bibliothek: ${envelope.librarySummary}")
        appendLine("Genre-Bezeichnungen in der Bibliothek: ${envelope.genreVocabulary.joinToString()}")
        if (envelope.artistHints.isNotEmpty()) appendLine("Künstler in der Bibliothek (Genre, Sprache): ${envelope.artistHints.joinToString("; ")}")
        if (envelope.mentionedArtists.isNotEmpty()) appendLine("Vom Nutzer genannte Künstler: ${envelope.mentionedArtists.joinToString()}")
        envelope.currentTrack?.let { appendLine("Gerade läuft: $it") }
        append("Wunsch des Nutzers: ${envelope.requestText}")
    }

    fun parseDraft(text: String): AiSpecDraft {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw IOException("Antwort des Modells war kein JSON")
        val o = JSONObject(text.substring(start, end + 1))
        fun strings(name: String) = o.optJSONArray(name)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } } } ?: emptyList()
        fun int(name: String) = if (o.has(name) && !o.isNull(name)) o.optInt(name, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE } else null
        fun dbl(name: String) = if (o.has(name) && !o.isNull(name)) o.optDouble(name).takeIf { !it.isNaN() } else null
        fun str(name: String) = if (o.has(name) && !o.isNull(name)) o.optString(name).takeIf { it.isNotBlank() } else null
        val genres = o.optJSONObject("genres")?.let { g -> g.keys().asSequence().associateWith { k -> g.optDouble(k, 1.0) } }
            ?: o.optJSONArray("genres")?.let { a -> (0 until a.length()).associate { a.optString(it) to 1.0 } } ?: emptyMap()
        return AiSpecDraft(
            title = str("title"),
            artists = strings("artists"),
            excludeArtists = strings("excludeArtists"),
            genres = genres.filterKeys { it.isNotBlank() },
            genreQuotas = o.optBoolean("genreQuotas", false),
            yearFrom = int("yearFrom"), yearTo = int("yearTo"),
            durationMinutes = int("durationMinutes"),
            familiarity = dbl("familiarity"), variety = dbl("variety"),
            energy = str("energy"), curve = str("curve"), mode = str("mode"),
            suggestedArtists = strings("suggestedArtists").take(25),
            keywords = strings("keywords").take(15),
            preferGenres = strings("preferGenres").take(10),
            preferPopular = if (o.has("preferPopular")) o.optBoolean("preferPopular") else null,
            explanation = str("explanation"),
        )
    }

        private val JSON = "application/json".toMediaType()

        val SYSTEM = """
            Du bist der DJ einer privaten Musik-App. Du planst eine Playlist ausschließlich aus der Bibliothek des Nutzers.
            Du wählst keine Titel aus, sondern beschreibst KRITERIEN; die App sucht dann passende Titel in der Bibliothek.
            Antworte NUR mit einem JSON-Objekt (kein Text davor oder danach). Alle Felder sind optional:
            {
              "title": "kurzer deutscher Playlist-Titel",
              "mode": "GENERAL | ARTIST_RADIO | TRACK_RADIO | REDISCOVER | FORGOTTEN_GEMS | DEEP_CUTS | SURPRISE | FLOW",
              "artists": ["nur Künstler, die der Nutzer ausdrücklich genannt hat"],
              "excludeArtists": ["Künstler, die der Nutzer ausschließen will"],
              "suggestedArtists": ["bis zu 15 bekannte Künstler, die zur Anfrage passen würden"],
              "genres": {"genre-bezeichnung aus der Liste": 1.0},
              "genreQuotas": false,
              "yearFrom": 1970, "yearTo": 1989,
              "durationMinutes": 60,
              "familiarity": 0.0 bis 1.0 (0 = Neues entdecken, 1 = Bekanntes),
              "variety": 0.0 bis 1.0,
              "energy": "HIGH | LOW | NONE",
              "curve": "ASCENDING | DESCENDING | STEADY | NONE",
              "keywords": ["Wörter, die in Titel/Album vorkommen sollen, z. B. für Weihnachten"],
              "preferGenres": ["Genres, die bevorzugt werden sollen, ohne andere auszuschließen – ideal für Stimmungen"],
              "preferPopular": true,
              "explanation": "ein kurzer deutscher Satz, wie du die Anfrage verstanden hast"
            }
            Denke wie ein guter menschlicher DJ und deute Absichten:
            - "mit Papa/Mama im Auto" = Musik aus der Jugend der Eltern (etwa 1965–1995), bekannt, entspannte Übergänge.
            - "Oldies" = etwa 1950–1989, bekannte Titel. "mit Oma/Opa" = eher 1950–1979.
            - Anlässe (Party, Grillen, Lernen, Einschlafen, Weihnachten, Date …) bestimmen Energie, Vertrautheit und Stichworte.
            Setze nur Felder, die du aus der Anfrage ableiten kannst. Genres nur aus der gegebenen Liste.
            Wähle Jahre und Genres so, dass es dafür in der Bibliothek auch Titel gibt (siehe Zusammenfassung);
            wenn die Bibliothek für die Anfrage zu wenig hat, nimm das Ähnlichste, was vorhanden ist, und sag es in "explanation".
        """.trimIndent()
    }
}
