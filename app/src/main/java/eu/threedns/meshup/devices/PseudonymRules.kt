package eu.threedns.meshup.devices

import eu.threedns.meshup.mesh.protocol.Payload
import kotlin.random.Random

/**
 * Mehrgeräte Phase 7: anonyme Gruppen (Pseudonyme) auf allen eigenen Geräten – Regeln ohne Android (Design „Gruppen und
 * Pseudonyme“, Entscheidung 3: erst auf einem Gerät, jetzt auf allen).
 *
 * **Ein Pseudonym = ein Schlüssel P auf allen Geräten.** Nach außen bleibt P ein einziger Empfänger: Mitglieder schicken wie
 * bisher genau einen Umschlag an P, es gibt keine Pseudonym-Geräteliste. Eine solche Liste würde die Zahl der Geräte von P
 * zeigen – zusammen mit der (an Kontakte verteilten) Geräteliste des Kontos ein Fingerabdruck, der P und Konto verknüpfen
 * könnte. Ältere Mitglieder merken ohnehin nichts.
 *
 * **Fan-out über das Pseudonym selbst.** Das Gerät, das einen Umschlag an P öffnet, reicht den Inhalt an die anderen
 * Geräte mit P weiter (Payload.PseudonymSync), ebenso, was es selbst als P schickt. Absender ist P, Empfänger ein
 * Zustellschlüssel Q je Gerät und Pseudonym: frisch erzeugt, nie veröffentlicht, nur den eigenen Geräten bekannt – kein
 * Konto-, kein Geräteschlüssel. Für Weiterleiter und Mesh-Node ist das ein Umschlag an einen unbekannten Empfänger. Ein
 * gemeinsamer Schlüssel für alle reichte nicht: Wer einen Umschlag zuerst öffnet, lässt ihn überall löschen (Quittung).
 *
 * **Den Schlüssel P bekommt ein Gerät nur über eine direkte Verbindung in der Nähe** (WLAN, Bluetooth: Noise_XX mit den
 * Geräteschlüsseln) – nie in Umschlägen und nie über einen Mesh-Node, dessen Betreiber sonst sähe, dass genau nach dem
 * Beitritt etwas zwischen zwei Geräten desselben Kontos lief. **Zeitlich entkoppelt:** frühestens [MIN_AGE_MS] nach dem
 * Beitritt und nach einer zufälligen Wartezeit ab dem Verbindungsaufbau ([offerDelay]) – nicht im selben Moment wie
 * Beitritt, Kopplung oder andere Kontoaktivität. Auch das Weiterreichen sammelt und wartet zufällig ([fanoutDelay]), damit
 * auf einen Umschlag an P nicht sofort ein neuer Umschlag desselben Geräts folgt.
 */
object PseudonymRules {
    /** Frühestens so lange nach dem Beitritt geht ein Pseudonym an ein anderes eigenes Gerät. */
    const val MIN_AGE_MS = 10 * 60_000L

    /** Zufällige Wartezeit nach dem Verbindungsaufbau, bevor ein Pseudonym übergeben wird. */
    const val OFFER_DELAY_MIN_MS = 30_000L
    const val OFFER_DELAY_MAX_MS = 180_000L

    /** Kommt in dieser Zeit keine Bestätigung, gilt die Übergabe als gescheitert (neuer Versuch bei der nächsten Verbindung). */
    const val ACCEPT_TIMEOUT_MS = 120_000L

    /** Weiterreichen an die anderen Geräte mit P: so lange sammeln (zufällig). */
    const val FANOUT_DELAY_MIN_MS = 5_000L
    const val FANOUT_DELAY_MAX_MS = 45_000L

    /** Höchstens so viele Geräte je Pseudonym (wie Handys je Konto, Entscheidung 9). */
    const val MAX_DEVICES = 4

    /** Zufällige Wartezeit nach dem Verbindungsaufbau. */
    fun offerDelay(random: Random = Random.Default): Long = random.nextLong(OFFER_DELAY_MIN_MS, OFFER_DELAY_MAX_MS + 1)

    /** Zufällige Sammelzeit vor dem Weiterreichen. */
    fun fanoutDelay(random: Random = Random.Default): Long = random.nextLong(FANOUT_DELAY_MIN_MS, FANOUT_DELAY_MAX_MS + 1)

    /**
     * Wann ein Pseudonym (beigetreten bzw. hier angekommen um [createdAt]) über eine seit [linkUpAt] bestehende Verbindung
     * frühestens übergeben wird: nicht vor [MIN_AGE_MS] nach dem Beitritt und nicht vor der zufälligen Wartezeit [delay]
     * nach dem Verbindungsaufbau.
     */
    fun offerAt(createdAt: Long, linkUpAt: Long, delay: Long): Long = maxOf(createdAt + MIN_AGE_MS, linkUpAt + delay)

    /**
     * Bekommt das eigene Gerät [peer] das Pseudonym? Nur über eine Verbindung in der Nähe ([nearby]: WLAN, Bluetooth – nicht
     * über einen Mesh-Node), nur ein anderes Gerät der eigenen aktuellen Liste ([ownDevice]), das es versteht ([supports],
     * Hello.FEATURE_DEVICE_GROUPS), das P noch nicht hat ([haveDevices] = Geräte mit Zustellschlüssel für P), solange die
     * Gruppe aktiv ist ([groupActive]) und noch Platz ist ([MAX_DEVICES]).
     */
    fun mayOffer(
        peer: String,
        thisDevice: String,
        nearby: Boolean,
        ownDevice: Boolean,
        supports: Boolean,
        haveDevices: Collection<String>,
        groupActive: Boolean,
    ): Boolean = nearby && ownDevice && supports && groupActive && peer != thisDevice && peer !in haveDevices &&
        (haveDevices + thisDevice).toSet().size < MAX_DEVICES

    /**
     * Nimmt dieses Gerät ein angebotenes Pseudonym an? Nur über eine Verbindung in der Nähe von einem Gerät der eigenen
     * aktuellen Liste – und nur, wenn die Gruppe hier nicht schon unter einer anderen eigenen Identität besteht.
     */
    fun mayAccept(nearby: Boolean, ownDevice: Boolean, conflictingGroup: Boolean): Boolean = nearby && ownDevice && !conflictingGroup

    /**
     * Zustellschlüssel, an die dieses Gerät ([thisDevice]) weiterreicht: die der anderen eigenen Geräte mit P ([rows]:
     * Zustellschlüssel → Gerät), ohne widerrufene ([current] = Geräte der eigenen aktuellen Liste).
     */
    fun fanoutTargets(rows: Map<String, String>, thisDevice: String, current: Collection<String>): List<String> =
        rows.filter { (_, device) -> device != thisDevice && device in current }.keys.sorted()

    /**
     * Reicht dieses Gerät einen Inhalt weiter, den es als P von einem Mitglied bekommen hat? Was die Gruppe betrifft – nicht
     * Beitrittsanfragen (die entscheidet das Gerät, das sie geöffnet hat; das Ergebnis geht als eigener Gruppenstand weiter)
     * und nichts, was Pseudonyme ohnehin nicht annehmen (Profil, Status, Notruf, Geräteliste …).
     */
    fun forwardable(content: Payload): Boolean = when (content) {
        is Payload.Message -> content.groupId != null
        is Payload.ReadReceipt, is Payload.GroupUpdate, is Payload.GroupLeave, is Payload.Delete, is Payload.Edit,
        is Payload.AddLinkPreview, is Payload.LocationUpdate, is Payload.ChatTimer, is Payload.Reaction, is Payload.Vote,
        is Payload.PollClose, is Payload.Pin, is Payload.Opened -> true
        else -> false
    }

    /** Was dieses Gerät als P geschickt hat und die anderen Geräte mit P übernehmen (wie der Abgleich in OwnSync). */
    fun mirrorable(content: Payload): Boolean = when (content) {
        is Payload.Message -> content.groupId != null
        is Payload.Edit, is Payload.Delete, is Payload.Reaction, is Payload.Vote, is Payload.PollClose, is Payload.AddLinkPreview,
        is Payload.Pin, is Payload.ChatTimer, is Payload.GroupUpdate, is Payload.GroupLeave, is Payload.ReadReceipt,
        is Payload.LocationUpdate -> true
        else -> false
    }

    /**
     * Gesammelte Einträge in Umschläge teilen: der Reihe nach, so viele je Umschlag, wie [fits] erlaubt ([sizes] = kodierte
     * Größe je Eintrag). Ein Eintrag, der allein nicht passt, geht allein (das Versiegeln lehnt ihn dann ab).
     */
    fun batches(sizes: List<Int>, fits: (Int) -> Boolean): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var start = 0
        var total = 0
        for (i in sizes.indices) {
            if (i > start && !fits(total + sizes[i])) {
                out += start until i
                start = i
                total = 0
            }
            total += sizes[i]
        }
        if (start < sizes.size) out += start until sizes.size
        return out
    }
}
