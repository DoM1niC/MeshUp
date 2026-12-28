package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.mesh.protocol.PollInfo
import eu.threedns.meshup.mesh.protocol.PollVoteInfo
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Umfragen wie bei WhatsApp: Frage (Nachrichtentext), 2–12 Antworten, eine oder mehrere wählbar.
 * Jede Stimme ist die vollständige Auswahl eines Teilnehmers; eine neuere ersetzt die ältere,
 * eine leere zieht die Stimme zurück. Alle im Chat sehen, wer was gewählt hat.
 *
 * Ende: Der Ersteller kann eine Laufzeit setzen ([PollInfo.endsAt], in seiner Uhr) und jederzeit beenden. Ab dem Ende
 * stimmt kein Gerät mehr ab (jedes nach seiner Uhr), Stimmen, die danach ankommen, zählen nicht. Der Ersteller
 * schickt den Endstand ([eu.threedns.meshup.mesh.protocol.Payload.PollClose]) – von Hand oder zum Ende von selbst
 * ([PollEnds]); die anderen übernehmen ihn verbindlich und sehen bis dahin ihre eigene Auszählung als „Beendet“.
 */
object Polls {
    const val MIN_OPTIONS = 2
    const val MAX_OPTIONS = 12
    const val MAX_QUESTION = 255
    const val MAX_OPTION = 100

    private val list = ListSerializer(String.serializer())

    fun encodeOptions(options: List<String>): String = Json.encodeToString(list, options)

    fun decodeOptions(json: String): List<String> = runCatching { Json.decodeFromString(list, json) }.getOrDefault(emptyList())

    fun encodeChoices(choices: Collection<Int>): String = choices.distinct().sorted().joinToString(",")

    fun decodeChoices(text: String): Set<Int> = text.split(',').mapNotNullTo(LinkedHashSet()) { it.toIntOrNull() }

    /** Bereinigte Antworten (getrimmt, ohne leere und doppelte) oder null, wenn die Umfrage so nicht geht. */
    fun cleanOptions(options: List<String>): List<String>? {
        val clean = options.map { it.trim().take(MAX_OPTION) }.filter { it.isNotEmpty() }.distinct()
        return clean.takeIf { it.size in MIN_OPTIONS..MAX_OPTIONS }
    }

    /** Passt die Auswahl zur Umfrage? Bei nur einer erlaubten Antwort höchstens eine. */
    fun validChoices(choices: Collection<Int>, optionCount: Int, multiple: Boolean): Boolean =
        choices.all { it in 0 until optionCount } && (multiple || choices.size <= 1)

    /** Neue Auswahl nach Antippen einer Antwort: abwählen, dazunehmen (mehrere erlaubt) oder wechseln. */
    fun toggle(current: Set<Int>, index: Int, multiple: Boolean): Set<Int> = when {
        index in current -> current - index
        multiple -> current + index
        else -> setOf(index)
    }

    /** Je Antwort die Stimmen dafür, neueste zuerst; zurückgezogene (leere) Stimmen zählen nicht. */
    fun tally(optionCount: Int, votes: List<PollVoteEntity>): List<List<PollVoteEntity>> {
        val active = votes.map { it to it.choiceSet() }.filter { it.second.isNotEmpty() }.sortedByDescending { it.first.at }
        return List(optionCount) { index -> active.filter { index in it.second }.map { it.first } }
    }

    /** Antworten mit den meisten Stimmen (Stern in den Details) – keine, solange niemand abgestimmt hat. */
    fun leading(counts: List<Int>): Set<Int> {
        val max = counts.maxOrNull() ?: 0
        return if (max <= 0) emptySet() else counts.indices.filterTo(LinkedHashSet()) { counts[it] == max }
    }

    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 24 * HOUR_MS

    /** „Endet“ beim Erstellen: Laufzeiten zur Auswahl – dazu „Nie“ (Standard) und ein eigener Zeitpunkt. */
    val DURATIONS_MS = listOf(HOUR_MS, DAY_MS, 3 * DAY_MS, 7 * DAY_MS)

    /** Zu Ende – vom Ersteller beendet ([closedAt]) oder nach der Uhr dieses Geräts abgelaufen ([endsAt])? */
    fun isEnded(endsAt: Long, closedAt: Long, now: Long): Boolean = closedAt > 0 || endsAt in 1..now

    /** Gewähltes Ende beim Erstellen: in der Zukunft und höchstens ein Jahr hin (wie bei geplanten Nachrichten). */
    fun validEnd(endsAt: Long, now: Long): Boolean = Scheduling.isValid(endsAt, now)

    /** Darf man hier beenden? Nur eigene, nicht gelöschte und noch nicht beendete Umfragen – auch nach Ablauf. */
    fun canClose(outgoing: Boolean, deleted: Boolean, closedAt: Long): Boolean = outgoing && !deleted && closedAt == 0L

    /**
     * Einen empfangenen Endstand annehmen? Nur vom Ersteller [creator] (Konto, in anonymen Gruppen sein Pseudonym –
     * Umfrage und Endstand kommen von derselben Identität) und nie für eigene Umfragen.
     */
    fun acceptsClose(creator: String, outgoing: Boolean, sender: String): Boolean = !outgoing && creator == sender

    /** Endstand für [eu.threedns.meshup.mesh.protocol.Payload.PollClose] aus den Stimmen beim Ersteller; zurückgezogene fallen weg. */
    fun finalInfo(votes: List<PollVoteEntity>): List<PollVoteInfo> =
        // Platzhalter aus dem Stand einer Ankündigung (Tallies) haben keinen Schlüssel – sie gibt es beim Ersteller ohnehin nicht.
        votes.filter { !Tallies.isSynthetic(it.voterKey) }
            .mapNotNull { v -> v.choiceSet().takeIf { it.isNotEmpty() }?.let { PollVoteInfo(v.voterKey.hexToBytes(), it.sorted(), v.at) } }

    /**
     * Empfangenen Endstand prüfen: nur gültige Schlüssel und Auswahlen, je Wähler eine Stimme (die neueste),
     * zurückgezogene fallen weg, Zeitpunkte nicht nach [now] (fremde Uhren). Er ersetzt die eigene Auszählung.
     */
    fun finalVotes(messageId: String, votes: List<PollVoteInfo>, optionCount: Int, multiple: Boolean, now: Long): List<PollVoteEntity> =
        votes.asSequence()
            .filter { plausible(it) && validChoices(it.choices, optionCount, multiple) }
            .map { PollVoteEntity(messageId, it.voter.toHex(), encodeChoices(it.choices), it.at.coerceIn(0, now)) }
            .groupBy { it.voterKey }
            .map { (_, list) -> list.maxBy { it.at } }

    /** Könnte die Stimme gelten, ohne die Umfrage zu kennen? */
    fun plausible(vote: PollVoteInfo): Boolean = vote.voter.size == KEY_BYTES && vote.choices.size in 1..MAX_OPTIONS

    /** Öffentliche Schlüssel (Konto oder Pseudonym) sind 32 Bytes lang. */
    private const val KEY_BYTES = 32
}

fun PollEntity.optionList(): List<String> = Polls.decodeOptions(options)

fun PollEntity.toInfo(): PollInfo = PollInfo(optionList(), multiple, endsAt.takeIf { it > 0 })

/** Zu Ende (beendet oder nach der Uhr dieses Geräts abgelaufen)? */
fun PollEntity.isEnded(now: Long): Boolean = Polls.isEnded(endsAt, closedAt, now)

fun PollVoteEntity.choiceSet(): Set<Int> = Polls.decodeChoices(choices)
