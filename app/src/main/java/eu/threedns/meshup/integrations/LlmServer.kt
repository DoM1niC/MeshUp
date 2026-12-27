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

/** Eine Nachricht an das Sprachmodell; [role] wie bei OpenAI: system, user, assistant. */
data class LlmMessage(val role: String, val text: String)

/** Anfragen und Antworten der OpenAI-kompatiblen Schnittstelle – rein, für Tests. */
object LlmJson {
    /** [web]: öffentliche Werkzeuge des 3DNS-LLM-Servers (`werkzeuge`) – nur dann im Text, fremde Server kennen das Feld nicht. */
    fun request(model: String, messages: List<LlmMessage>, web: Boolean): String = buildJsonObject {
        put("model", model)
        putJsonArray("messages") {
            messages.forEach { m ->
                addJsonObject {
                    put("role", m.role)
                    put("content", m.text)
                }
            }
        }
        put("stream", false)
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

    private fun root(json: String): JsonObject = try {
        Json.parseToJsonElement(json) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: throw ServerException(ServerFailure.UNEXPECTED, "kein JSON")
}

/** Sprachmodell auf einem Server mit OpenAI-kompatibler Schnittstelle (3DNS LLM, llama.cpp, vLLM, Ollama …). */
class LlmServer(base: String, token: String) {
    // Eine Antwort mit Nachdenken und Websuche braucht auf eigener Hardware leicht eine Minute.
    private val api = ServerApi(base, token, readTimeoutMs = 150_000)

    suspend fun models(): List<String> = LlmJson.models(api.get("/v1/models").text)

    suspend fun answer(model: String, messages: List<LlmMessage>, web: Boolean): String =
        LlmJson.answer(api.postJson("/v1/chat/completions", LlmJson.request(model, messages, web)).text)
}
