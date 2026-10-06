package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.util.Mentions

/**
 * Ein Mitglied, das man erwähnen kann bzw. das in einer Blase erwähnt ist. [label] steht im Text („@Name“) – so heißt das
 * Mitglied in dieser Gruppe (bei Pseudonymen der Name in der Gruppe, nie etwas von der echten Identität); [known] = wie ich
 * die Person selbst kenne (eigener Kontaktname bzw. Name im Netz), null = nicht anders als [label]. [detail] = zweite Zeile
 * in den Vorschlägen (Nummer bzw. Kennung im Netz, sonst der Name in der Gruppe, wenn ich die Person anders nenne).
 */
data class MentionPerson(
    val id: String,
    val label: String,
    val known: String? = null,
    val avatar: String? = null,
    val detail: String? = null,
    val me: Boolean = false,
    /** Antippen öffnet die Kontakt-Info – nicht bei anonymen Mitgliedern und nicht bei mir. */
    val openable: Boolean = true,
) {
    /** So steht die Person in den Vorschlägen. */
    val shown: String get() = known ?: label
}

/** Wer sich in einer Gruppe erwähnen lässt – ohne Android, damit es sich testen lässt. */
object MentionPeople {
    /**
     * Mitglieder [members] einer Gruppe bzw. Netz-Gruppe mit ihren Kontakten [contacts] (MeshUp) und [ext] (im Netz);
     * [isMine] = eine eigene Identität (Konto bzw. Pseudonym). Anonyme Mitglieder bleiben beim Namen in der Gruppe, ohne Bild
     * und ohne Kontakt-Info; [identifiers] liefert die Kennungen eines Kontakts im Netz („tel:+49…“).
     */
    fun of(
        members: List<GroupMemberEntity>,
        contacts: Map<String, ContactEntity>,
        ext: Map<String, ExtContactEntity>,
        isMine: (String) -> Boolean,
        identifiers: (ExtContactEntity) -> List<String> = { emptyList() },
    ): Map<String, MentionPerson> = members.associate { mm ->
        val key = mm.memberKey
        val me = isMine(key)
        val person = if (NetIds.isExternal(key)) {
            val x = ext[key]
            val label = mm.name.ifBlank { x?.name.orEmpty() }.ifBlank { x?.remoteUserId?.let(::ghostLabel).orEmpty() }
            val number = x?.let(identifiers)?.firstOrNull()?.removePrefix("tel:")
            MentionPerson(key, Mentions.label(label), x?.name?.takeIf { it.isNotBlank() && it != label }, x?.avatarPath, number, me, openable = !me)
        } else {
            val c = contacts[key]?.takeIf { !mm.anonymous }
            val label = mm.name.ifBlank { c?.name.orEmpty() }.ifBlank { "~" + key.take(8) }
            val known = c?.displayName()?.takeIf { it.isNotBlank() && it != label }
            MentionPerson(key, Mentions.label(label), known, c?.avatarPath, if (known != null) label else null, me, openable = !me && !mm.anonymous)
        }
        key to person
    }

    /** Lesbarer Teil einer Ghost-ID („@whatsapp_4915…:bridge…“ → „4915…“), wenn sonst kein Name da ist. */
    private fun ghostLabel(ghostId: String): String =
        ghostId.removePrefix("@").substringBefore(':').substringAfter('_')

    /** Ein Eintrag der Vorschläge: [person] null = „alle“. */
    data class Suggestion(val person: MentionPerson?)

    /**
     * Vorschläge zur Suche [query] wie bei WhatsApp: zuerst „alle“ (passt die Suche zu [allLabel]), dann die Mitglieder ohne
     * mich – erst die, deren Name so beginnt, dann die mit einem Wort, das so beginnt, dann Treffer in der Nummer; je
     * alphabetisch. Leer = keine Liste.
     */
    fun suggestions(people: Collection<MentionPerson>, query: String, allLabel: String, all: Boolean = true): List<Suggestion> {
        val ranked = people.filter { !it.me }
            .mapNotNull { p ->
                val score = listOfNotNull(Mentions.match(p.shown, query, p.detail), Mentions.match(p.label, query)).minOrNull()
                score?.let { it to p }
            }
            .sortedWith(compareBy<Pair<Int, MentionPerson>> { it.first }.thenBy { Mentions.fold(it.second.shown) })
            .map { Suggestion(it.second) }
        val everyone = all && people.any { !it.me } && Mentions.match(allLabel, query) != null
        return if (everyone) listOf(Suggestion(null)) + ranked else ranked
    }
}
