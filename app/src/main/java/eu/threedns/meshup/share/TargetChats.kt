package eu.threedns.meshup.share

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Chats zu den gewählten Zielen: an [conversations] wird gesendet, für [failed] kam kein Chat zustande. */
data class ResolvedTargets(val conversations: List<String>, val failed: List<Failure> = emptyList()) {
    /** Ziel ohne Chat: [title] wie in der Auswahl, [reason] laut Bridge („Diese Nummer ist nicht im Netz“ …). */
    data class Failure(val title: String, val reason: String)
}

/**
 * Aus gewählten Zielen werden Chats – für „Senden an …“ und „Weiterleiten“ (auch am Computer). Rein bis auf die
 * übergebenen Schritte, damit es prüfbar bleibt: Bestehende Chats bleiben ([existing]); ein Kontakt im Netz ohne Chat
 * ([ChatTarget.start]) bekommt seinen Einzelchat über die Bridge ([startNet], create_dm), ein MeshUp-Kontakt ohne Chat
 * seinen hier ([startMesh]). Scheitert ein Ziel, gehen die übrigen trotzdem; die Reihenfolge der Auswahl bleibt.
 *
 * Die Einzelchats im Netz werden gleichzeitig angelegt: Antwortet die Bridge nicht, wartet die Auswahl so nur einmal das
 * Zeitlimit von create_dm ab (eu.threedns.meshup.networks.Networks.PICKER_START_TIMEOUT_MS) – nicht einmal je Kontakt.
 */
object TargetChats {
    suspend fun resolve(
        ids: List<String>,
        targets: Map<String, ChatTarget>,
        existing: suspend (String) -> String?,
        startNet: suspend (NetPerson) -> Result<String>,
        startMesh: suspend (String) -> String,
    ): ResolvedTargets = coroutineScope {
        val steps: List<Deferred<Outcome>> = ids.distinct().map { id ->
            val t = targets[id]
            val title = t?.title ?: id
            val person = t?.start
            val chat = try {
                existing(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@map CompletableDeferred(failure(title, e))
            }
            when {
                chat != null -> CompletableDeferred(Outcome.Chat(chat))
                person != null -> async { attempt(title) { startNet(person).getOrThrow() } }
                else -> CompletableDeferred(attempt(title) { startMesh(id) })
            }
        }
        val chats = ArrayList<String>()
        val failed = ArrayList<ResolvedTargets.Failure>()
        for (outcome in steps.awaitAll()) {
            when (outcome) {
                is Outcome.Chat -> if (outcome.id !in chats) chats += outcome.id
                is Outcome.Failed -> failed += outcome.failure
            }
        }
        ResolvedTargets(chats, failed)
    }

    private sealed interface Outcome {
        data class Chat(val id: String) : Outcome
        data class Failed(val failure: ResolvedTargets.Failure) : Outcome
    }

    private suspend fun attempt(title: String, block: suspend () -> String): Outcome = try {
        Outcome.Chat(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failure(title, e)
    }

    private fun failure(title: String, e: Exception) = Outcome.Failed(ResolvedTargets.Failure(title, e.message.orEmpty()))
}
