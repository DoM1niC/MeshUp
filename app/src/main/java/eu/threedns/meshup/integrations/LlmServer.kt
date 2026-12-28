package eu.threedns.meshup.integrations

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Eine Nachricht an das Sprachmodell; [role] wie bei OpenAI: system, user, assistant. [images]: Bilder dazu als `data:`-Adressen. */
data class LlmMessage(val role: String, val text: String, val images: List<String> = emptyList())

/** Anfragen und Antworten der OpenAI-kompatiblen Schnittstelle – rein, für Tests. */
object LlmJson {
    /**
     * [web]: öffentliche Werkzeuge des 3DNS-LLM-Servers (`werkzeuge`) – nur dann im Text, fremde Server kennen das Feld nicht.
     * [effort]: wie gründlich das Modell nachdenkt (`reasoning_effort`); null = der Server entscheidet, das Feld fehlt.
     */
    fun request(model: String, messages: List<LlmMessage>, web: Boolean, effort: String? = null): String = buildJsonObject {
        put("model", model)
        putJsonArray("messages") {
            messages.forEach { m ->
                addJsonObject {
                    put("role", m.role)
                    if (m.images.isEmpty()) put("content", m.text) else putJsonArray("content") {
                        addJsonObject {
                            put("type", "text")
                            put("text", m.text)
                        }
                        m.images.forEach { url ->
                            addJsonObject {
                                put("type", "image_url")
                                putJsonObject("image_url") { put("url", url) }
                            }
                        }
                    }
                }
            }
        }
        put("stream", false)
        if (effort != null) put("reasoning_effort", effort)
        if (web) put("werkzeuge", true)
    }.toString()

    /** Text der Antwort (`choices[0].message.content`, auch als Liste von Textteilen); Nachdenken steht getrennt und zählt nicht. */
    fun answer(json: String): String {
        val message = ((root(json)["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
            ?: throw ServerException(ServerFailure.UNEXPECTED, "keine Antwort des Modells")
        return when (val content = message["content"]) {
            is JsonPrimitive -> content.contentOrNull.orEmpty()
            is JsonArray -> content.mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull }.joinToString("")
            else -> ""
        }
    }

    /** Kennungen der Modelle (`/v1/models`), in der Reihenfolge des Servers. */
    fun models(json: String): List<String> {
        val data = root(json)["data"] as? JsonArray ?: throw ServerException(ServerFailure.UNEXPECTED, "keine Modellliste")
        return data.mapNotNull { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull?.takeIf { id -> id.isNotBlank() } }.distinct()
    }

    /** Erkannter Text einer Aufnahme (`/v1/audio/transcriptions`); leer = nichts verstanden. */
    fun transcript(json: String): String = ((root(json)["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw ServerException(ServerFailure.UNEXPECTED, "kein Text")).trim()

    /**
     * Stimmen der Sprachausgabe (`/v1/audio/voices`): als Liste von Namen (3DNS LLM, Kokoro) oder von Objekten mit `id` bzw. `name`.
     * Platzhalter wie „voice-clone“ (braucht eine Aufnahme) zählen nicht.
     */
    fun voices(json: String): LlmVoices {
        val root = root(json)
        val list = root["voices"] as? JsonArray ?: root["data"] as? JsonArray ?: JsonArray(emptyList())
        val names = list.mapNotNull { v ->
            ((v as? JsonPrimitive)?.contentOrNull ?: ((v as? JsonObject)?.let { it["id"] ?: it["name"] } as? JsonPrimitive)?.contentOrNull)
                ?.takeIf { it.isNotBlank() && it != "voice-clone" }
        }.distinct()
        return LlmVoices(names, prepares = (root["schema"] as? JsonPrimitive)?.contentOrNull?.startsWith("gufo.") == true)
    }

    /** [prepare]: Abkürzungen, Einheiten und Zahlen so umschreiben lassen, wie man sie spricht – nur 3DNS LLM kennt das Feld. */
    fun speech(text: String, voice: String, prepare: Boolean): String = buildJsonObject {
        put("model", LlmServer.SPEECH_MODEL)
        put("voice", voice)
        put("input", text)
        // OpenAI schickte sonst MP3, 3DNS LLM kann nur WAV.
        put("response_format", "wav")
        if (prepare) put("aufbereiten", true)
    }.toString()

    private fun root(json: String): JsonObject = try {
        Json.parseToJsonElement(json) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: throw ServerException(ServerFailure.UNEXPECTED, "kein JSON")
}

/** Stimmen eines Servers; [prepares]: Er schreibt Texte auf Wunsch zum Sprechen um (3DNS LLM). */
data class LlmVoices(val names: List<String>, val prepares: Boolean)

/**
 * Sprachmodell auf einem Server mit OpenAI-kompatibler Schnittstelle (3DNS LLM, llama.cpp, vLLM, Ollama …), samt Sprache zu Text und
 * Text zu Sprache, wo er das kann. [patienceMs]: so lange darf eine Antwort dauern – mit Nachdenken und Websuche auf eigener Hardware
 * leicht eine Minute.
 */
class LlmServer(base: String, token: String, patienceMs: Int = 150_000) {
    private val api = ServerApi(base, token, readTimeoutMs = patienceMs)

    suspend fun models(): List<String> = LlmJson.models(api.get("/v1/models").text)

    suspend fun answer(model: String, messages: List<LlmMessage>, web: Boolean, effort: String? = null): String =
        LlmJson.answer(api.postJson("/v1/chat/completions", LlmJson.request(model, messages, web, effort)).text)

    /** Aufnahme [bytes] in Text; Sprache erkennt der Server selbst. */
    suspend fun transcribe(bytes: ByteArray): String {
        val type = SoundType.of(bytes)
        val form = MultipartForm()
            .field("model", TRANSCRIBE_MODEL)
            .field("response_format", "json")
            // Ohne Namen der Datei: Der enthielte die Kennung der Nachricht.
            .file("file", "sprache.${type.extension}", type.mime, bytes)
        return LlmJson.transcript(api.postForm("/v1/audio/transcriptions", form).text)
    }

    /** Welche Stimmen der Server hat; ohne diese Abfrage (OpenAI selbst) die von OpenAI. */
    suspend fun voices(): LlmVoices = try {
        LlmJson.voices(api.get("/v1/audio/voices").text).let { if (it.names.isEmpty()) OPENAI_VOICES else it }
    } catch (e: ServerException) {
        if (e.failure != ServerFailure.UNEXPECTED) throw e
        OPENAI_VOICES
    }

    /** [text] gesprochen, als Tondatei. */
    suspend fun speak(text: String, voice: String, prepare: Boolean): ByteArray {
        val answer = api.postJson("/v1/audio/speech", LlmJson.speech(text, voice, prepare), accept = "audio/*", limit = MAX_SOUND)
        if (answer.bytes.isEmpty() || answer.contentType.startsWith("application/json") || answer.contentType.startsWith("text/")) {
            throw ServerException(ServerFailure.UNEXPECTED, "kein Ton")
        }
        return answer.bytes
    }

    companion object {
        /** Voreingetragene Adresse, wie sie die Doku von 3DNS LLM nennt. */
        const val DEFAULT_URL = "https://llm.3dns.eu/v1"

        /** Namen von OpenAI – 3DNS LLM und andere kennen sie als Zweitnamen ihrer eigenen Modelle. */
        const val TRANSCRIBE_MODEL = "whisper-1"
        const val SPEECH_MODEL = "tts-1"

        /** Größte Aufnahme zum Erkennen – so viel nimmt OpenAI. */
        const val MAX_RECORDING = 25L * 1024 * 1024
        private const val MAX_SOUND = 24 * 1024 * 1024
        private val OPENAI_VOICES = LlmVoices(listOf("alloy", "ash", "ballad", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer", "verse"), prepares = false)
    }
}

/** Art einer Tondatei am Inhalt erkannt: Sprachnachrichten heißen hier alle „.ogg“, aus anderen Netzen kommen auch M4A, AAC und MP3. */
enum class SoundType(val extension: String, val mime: String) {
    OGG("ogg", "audio/ogg"),
    M4A("m4a", "audio/mp4"),
    WAV("wav", "audio/wav"),
    MP3("mp3", "audio/mpeg"),
    AAC("aac", "audio/aac"),
    WEBM("webm", "audio/webm"),
    ;

    companion object {
        fun of(bytes: ByteArray): SoundType {
            fun at(offset: Int, text: String) = bytes.size >= offset + text.length && text.indices.all { bytes[offset + it] == text[it].code.toByte() }
            fun b(i: Int) = bytes.getOrElse(i) { 0 }.toInt() and 0xFF
            return when {
                at(0, "OggS") -> OGG
                at(4, "ftyp") -> M4A
                at(0, "RIFF") -> WAV
                at(0, "ID3") -> MP3
                b(0) == 0x1A && b(1) == 0x45 && b(2) == 0xDF && b(3) == 0xA3 -> WEBM
                // Beide beginnen mit elf gesetzten Bits; bei AAC (ADTS) sind danach die Bits für die Schicht null.
                b(0) == 0xFF && (b(1) and 0xF6) == 0xF0 -> AAC
                b(0) == 0xFF && (b(1) and 0xE0) == 0xE0 -> MP3
                else -> OGG
            }
        }
    }
}
