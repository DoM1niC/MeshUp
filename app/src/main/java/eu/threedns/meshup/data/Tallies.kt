package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.TallyCount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Reaktionen und Stimmen in Ankündigungsgruppen (docs/plan-sender-keys.md Etappe 2) – Regeln ohne Android, getestet.
 *
 * Bisher schickte jedes Mitglied seine Reaktion bzw. Stimme an **alle** Mitglieder (bei 255: 306 Umschläge je Herz), und
 * Offline-Mitglieder bekamen sie kaum (Mitglieder haben einander keine Postfach-Hinweise). Jetzt gilt in Gruppen mit „nur Admins
 * senden“, wenn der Verfasser der Nachricht es kann ([routeToAdmins]): Mitglieder schicken nur an die Admins; der Verfasser
 * (sein Hauptgerät) sammelt und verteilt entprellt ([Debounce]) einen kleinen Stand an alle – Zähler je Emoji bzw. Antwort
 * ([Payload.Tally]), ohne Namen, per Sammel-Ablage. Wer ihn bekommt (Mitglied, kein Admin), ersetzt damit die Reaktionen bzw.
 * Stimmen der anderen durch Platzhalter-Zeilen ([reactionRows], [voteRows], Schlüssel mit [PREFIX]) – die Oberfläche zählt wie
 * bisher Zeilen, Namen zeigt sie für Platzhalter nicht. Die eigene Reaktion bleibt eine echte Zeile und sofort sichtbar; ist sie
 * im Stand schon mitgezählt (älter als der Stand), wird sie dort abgezogen.
 *
 * Rückwärtsverträglich: Ältere Apps schicken weiter an alle (neuere nehmen beides an – ein späterer Stand zählt sie mit) und
 * verwerfen den Stand still; ältere Verfasser markieren ihre Nachrichten nicht ([Payload.Message.tally]) – dann schicken auch
 * neuere Mitglieder an alle wie bisher.
 */
object Tallies {
    /** Schlüssel der Platzhalter-Zeilen: „#t:“ + laufende Nummer – nie ein echter Schlüssel (die sind Hex). */
    const val PREFIX = "#t:"

    /** So viele Platzhalter je Nachricht höchstens (eine Gruppe hat höchstens so viele Mitglieder, Communitys 256). */
    const val MAX_ROWS = 4096

    fun isSynthetic(key: String): Boolean = key.startsWith(PREFIX)

    /**
     * Reaktion bzw. Stimme in [conv] auf eine Nachricht von [author] nur an die Admins? In Gruppen mit „nur Admins senden“, wenn
     * man selbst kein Admin ist, nicht unter Pseudonym, die Nachricht nicht die eigene und ihr Verfasser verteilt den Stand
     * ([authorFeatures] nennt [Hello.FEATURE_ANNOUNCE_TALLY] – gelernt aus seinen markierten Nachrichten).
     */
    fun routeToAdmins(announce: Boolean, iAmAdmin: Boolean, anonymous: Boolean, outgoing: Boolean, authorFeatures: Int): Boolean =
        announce && !iAmAdmin && !anonymous && !outgoing && authorFeatures and Hello.FEATURE_ANNOUNCE_TALLY != 0

    /**
     * An wen eine Reaktion bzw. Stimme dann geht ([routeToAdmins]): die Admins ([admins]) – und der Verfasser [author], wenn er
     * Moderator ist ([moderators]; Moderatoren schreiben auch in solchen Gruppen, docs/gruppen-moderatoren.md). Der Verfasser
     * sammelt und verteilt den Stand; ohne ihn bekäme sein Beitrag nie Zähler. Leer = niemand (dann wie bisher an alle).
     */
    fun recipients(admins: List<String>, moderators: Set<String>, author: String): List<String> =
        (admins + listOfNotNull(author.takeIf { it in moderators && it !in admins })).distinct()

    /** Verteilt dieses Gerät den Stand zu einer eigenen Nachricht? Nur das Hauptgerät des Verfassers, in solchen Gruppen. */
    fun distributes(announce: Boolean, outgoing: Boolean, primary: Boolean, anonymous: Boolean): Boolean =
        announce && outgoing && primary && !anonymous

    /** Zähler je Emoji aus den echten Reaktionen (Platzhalter zählen nicht – der Verfasser hat keine), meiste zuerst. */
    fun reactionCounts(rows: List<ReactionEntity>): List<TallyCount> =
        rows.filter { !isSynthetic(it.reactorKey) && it.emoji.isNotEmpty() }
            .groupingBy { it.emoji }.eachCount()
            .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { TallyCount(it.key, it.value) }

    /** Stimmen je Antwort und Zahl der Abstimmenden (zurückgezogene zählen nicht). */
    fun voteCounts(votes: List<PollVoteEntity>, optionCount: Int): Pair<List<Int>, Int> {
        val active = votes.filter { !isSynthetic(it.voterKey) }.map { Polls.decodeChoices(it.choices) }.filter { it.isNotEmpty() }
        return List(optionCount) { i -> active.count { i in it } } to active.size
    }

    /**
     * Platzhalter-Reaktionen zum Stand [t] für Nachricht [messageId]: je Emoji so viele Zeilen wie gezählt – ohne die eigene,
     * wenn sie schon dabei ist ([mine] älter als der Stand, gleiches Emoji). Höchstens [limit] Zeilen.
     */
    fun reactionRows(messageId: String, t: Payload.Tally, mine: ReactionEntity?, limit: Int = MAX_ROWS): List<ReactionEntity> {
        val out = ArrayList<ReactionEntity>()
        for (c in t.reactions) {
            if (c.emoji.isEmpty() || c.emoji.length > MAX_EMOJI || c.emoji.any { it.isLetter() }) continue
            val counted = mine != null && mine.emoji == c.emoji && mine.at <= t.at
            repeat((c.n - if (counted) 1 else 0).coerceAtLeast(0)) {
                if (out.size >= limit) return out
                out += ReactionEntity(messageId, PREFIX + out.size, c.emoji, t.at)
            }
        }
        return out
    }

    /**
     * Platzhalter-Stimmen zum Stand [t]: [Payload.Tally.voters] Abstimmende, auf die die Zähler je Antwort reihum verteilt werden –
     * so stimmen beide (Stimmen je Antwort und Zahl der Abstimmenden), auch bei Mehrfachauswahl. Die eigene Stimme (älter als der
     * Stand) zieht vorher ab. Leer, wenn der Stand nicht zur Umfrage passt.
     */
    fun voteRows(messageId: String, t: Payload.Tally, mine: PollVoteEntity?, optionCount: Int, multiple: Boolean, limit: Int = MAX_ROWS): List<PollVoteEntity> {
        if (t.votes.size != optionCount || t.votes.any { it < 0 }) return emptyList()
        val counts = t.votes.toMutableList()
        var voters = t.voters
        val own = mine?.takeIf { it.at <= t.at }?.let { Polls.decodeChoices(it.choices) }.orEmpty()
        if (own.isNotEmpty()) {
            own.forEach { if (it in counts.indices) counts[it] = (counts[it] - 1).coerceAtLeast(0) }
            voters -= 1
        }
        voters = voters.coerceIn(0, limit)
        if (voters == 0) return emptyList()
        if (!multiple) voters = minOf(voters, counts.sum()).coerceAtLeast(0)
        val choices = List(voters) { LinkedHashSet<Int>() }
        var next = 0
        for ((option, n) in counts.withIndex()) {
            repeat(minOf(n, voters)) {
                // Reihum, ohne dieselbe Antwort zweimal beim selben Platzhalter; bei Einfachauswahl je Platzhalter eine.
                var tries = 0
                while ((option in choices[next] || (!multiple && choices[next].isNotEmpty())) && tries < voters) {
                    next = (next + 1) % voters
                    tries += 1
                }
                if (tries < voters) choices[next] += option
                next = (next + 1) % voters
            }
        }
        return choices.filter { it.isNotEmpty() }.mapIndexed { i, set -> PollVoteEntity(messageId, PREFIX + i, Polls.encodeChoices(set), t.at) }
    }

    /** Einen empfangenen Stand annehmen? Nur neuere als der zuletzt angenommene ([lastAt], 0 = keiner) und nicht aus der Zukunft. */
    fun newer(t: Payload.Tally, lastAt: Long, now: Long): Boolean = t.at > lastAt && t.at <= now + MAX_SKEW_MS

    private const val MAX_EMOJI = 32
    private const val MAX_SKEW_MS = 24 * 3600_000L

    /**
     * Entprellen beim Verfasser: Nach der ersten Änderung zu einer Nachricht wartet er [delayMs] (weitere kommen mit), danach
     * frühestens [gapMs] nach dem letzten Stand – dann [send]. Nur im Speicher: Ging ein Stand verloren (Neustart), bringt ihn die
     * nächste Reaktion; er ist ja immer vollständig.
     */
    class Debounce(
        private val scope: CoroutineScope,
        private val delayMs: Long = DELAY_MS,
        private val gapMs: Long = GAP_MS,
        private val clock: () -> Long = System::currentTimeMillis,
        private val send: suspend (String) -> Unit,
    ) {
        private val pending = ConcurrentHashMap<String, Job>()
        private val lastSent = ConcurrentHashMap<String, Long>()

        fun changed(messageId: String) {
            if (pending.containsKey(messageId)) return
            val wait = maxOf(delayMs, (lastSent[messageId] ?: Long.MIN_VALUE / 2) + gapMs - clock())
            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                delay(wait)
                pending.remove(messageId)
                lastSent[messageId] = clock()
                runCatching { send(messageId) }
            }
            if (pending.putIfAbsent(messageId, job) == null) job.start() else job.cancel()
            if (lastSent.size > MAX_TRACKED) lastSent.entries.removeIf { clock() - it.value > gapMs }
        }

        companion object {
            const val DELAY_MS = 20_000L
            const val GAP_MS = 60_000L
            private const val MAX_TRACKED = 2_000
        }
    }
}
