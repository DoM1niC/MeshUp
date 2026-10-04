package eu.threedns.meshup.share

import kotlinx.coroutines.CancellationException

/** Chats zu den gewählten Zielen: an [conversations] wird gesendet, für [failed] kam kein Chat zustande. */
data class ResolvedTargets(val conversations: List<String>, val failed: List<Failure> = emptyList()) {
    /** Ziel ohne Chat: [title] wie in der Auswahl, [reason] laut Bridge („Diese Nummer ist nicht im Netz“ …). */
    data class Failure(val title: String, val reason: String)
}

/**
 * Aus gewählten Zielen werden Chats – für „Senden an …“ und „Weiterleiten“. Rein bis auf die übergebenen Schritte, damit
 * es prüfbar bleibt: Bestehende Chats bleiben ([existing]); ein Kontakt im Netz ohne Chat ([ChatTarget.start]) bekommt
 * seinen Einzelchat über die Bridge ([startNet], create_dm), ein MeshUp-Kontakt ohne Chat seinen hier ([startMesh]).
 * Scheitert ein Ziel, gehen die übrigen trotzdem; die Reihenfolge der Auswahl bleibt.
 */
object TargetChats {
    suspend fun resolve(
        ids: List<String>,
        targets: Map<String, ChatTarget>,
        existing: suspend (String) -> String?,
        startNet: suspend (NetPerson) -> Result<String>,
        startMesh: suspend (String) -> String,
    ): ResolvedTargets {
        val chats = ArrayList<String>()
        val failed = ArrayList<ResolvedTargets.Failure>()
        for (id in ids.distinct()) {
            val t = targets[id]
            val person = t?.start
            try {
                val chat = existing(id) ?: if (person != null) startNet(person).getOrThrow() else startMesh(id)
                if (chat !in chats) chats += chat
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += ResolvedTargets.Failure(t?.title ?: id, e.message.orEmpty())
            }
        }
        return ResolvedTargets(chats, failed)
    }
}
