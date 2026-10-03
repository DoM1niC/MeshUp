package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.mesh.protocol.PollInfo
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Umfragen wie bei WhatsApp: Frage (Nachrichtentext), 2–12 Antworten, eine oder mehrere wählbar.
 * Jede Stimme ist die vollständige Auswahl eines Teilnehmers; eine neuere ersetzt die ältere,
 * eine leere zieht die Stimme zurück. Alle im Chat sehen, wer was gewählt hat.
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
}

fun PollEntity.optionList(): List<String> = Polls.decodeOptions(options)

fun PollEntity.toInfo(): PollInfo = PollInfo(optionList(), multiple)

fun PollVoteEntity.choiceSet(): Set<Int> = Polls.decodeChoices(choices)
