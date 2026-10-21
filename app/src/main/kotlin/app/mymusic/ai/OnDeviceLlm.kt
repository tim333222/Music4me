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
    private fun dropEngine() { runCatching { engine?.close() }; engine = null }

    /** Frees the ~1–2 GB of memory after a few quiet minutes. */
    private fun releaseLater() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(3 * 60_000L)
            dropEngine()
        }
    }

    override fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft {
        val text = ask(LlmProvider.userMessage(envelope) + "\n\nAntworte nur mit dem JSON-Objekt. /no_think")
        return LlmProvider.parseDraft(text)
    }

    /** One question, one answer — a fresh conversation each time, so requests never influence each other. */
    fun ask(user: String): String = try {
        askOnce(user)
    } catch (e: Exception) {
        // Some GPUs only fail when the model actually runs ("can not find OpenCL library"): switch to the CPU and retry.
        if (backendName == "GPU") { gpuBroken = true; dropEngine(); askOnce(user) } else throw e
    }

    private fun askOnce(user: String): String {
        idleJob?.cancel()
        val conversation = engine().createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(LlmProvider.SYSTEM),
                maxOutputToken = 600,
                thinkingConfig = ThinkingConfig(false),
            )
        )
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
}
