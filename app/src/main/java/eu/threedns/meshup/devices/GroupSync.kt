package eu.threedns.meshup.devices

import eu.threedns.meshup.mesh.protocol.OwnClockInfo

/**
 * Zustand als Einträge (Name → Wert, null = fehlt) mit logischer Uhr je Eintrag – zusammengeführt wird Eintrag für Eintrag:
 * Die neuere Uhr gewinnt, bei gleicher Uhr der Stand mit der höheren Version (ohne Version der bisherige). Gleiche Werte
 * sind kein Widerspruch; sie behalten die neuere Uhr. Grundlage für Gruppen ([GroupSync]) und Broadcast-Listen
 * ([BroadcastSync]) – ohne Android.
 */
object ItemMerge {
    /**
     * Ergebnis: [values] und [clocks] des zusammengeführten Stands; [fromRemote] = Einträge, die sich hier dadurch ändern;
     * [keptLocal] = Einträge, in denen dieser Stand dem anderen etwas voraushat.
     */
    data class Result(
        val values: Map<String, String>,
        val clocks: Map<String, Long>,
        val fromRemote: Set<String>,
        val keptLocal: Set<String>,
    )

    fun merge(
        local: Map<String, String>,
        localClocks: Map<String, Long>,
        localVersion: Long,
        remote: Map<String, String>,
        remoteClocks: Map<String, Long>,
        remoteVersion: Long,
    ): Result {
        val values = LinkedHashMap<String, String>()
        val clocks = LinkedHashMap<String, Long>()
        val fromRemote = LinkedHashSet<String>()
        val keptLocal = LinkedHashSet<String>()
        val items = LinkedHashSet<String>().apply {
            addAll(local.keys)
            addAll(remote.keys)
            addAll(localClocks.keys)
            addAll(remoteClocks.keys)
        }
        for (item in items) {
            val l = local[item]
            val r = remote[item]
            val cl = localClocks[item] ?: 0
            val cr = remoteClocks[item] ?: 0
            val remoteWins = when {
                l == r -> false
                cr != cl -> cr > cl
                else -> remoteVersion > localVersion
            }
            val value = if (remoteWins) r else l
            if (value != null) values[item] = value
            val clock = when {
                l == r -> maxOf(cl, cr)
                remoteWins -> cr
                else -> cl
            }
            if (clock > 0) clocks[item] = clock
            if (remoteWins) fromRemote += item else if (l != r) keptLocal += item
        }
        return Result(values, clocks, fromRemote, keptLocal)
    }

    fun clocksOf(list: List<OwnClockInfo>, valid: (String) -> Boolean, max: Int): Map<String, Long> =
        list.asSequence().filter { it.at > 0 && valid(it.item) }.take(max).associate { it.item to it.at }

    fun clockList(clocks: Map<String, Long>): List<OwnClockInfo> = clocks.map { (item, at) -> OwnClockInfo(item, at) }
}

/**
 * Mehrgeräte Phase 7: Gruppen-Admin von jedem eigenen Gerät (Design „Gruppen und Pseudonyme“, Risiko R3) – ohne Android.
 *
 * Mitglieder und Admins bleiben Kontoschlüssel, das Gruppenformat (Payload.GroupUpdate: vollständiger Stand mit Version)
 * ändert sich nicht. Gegenüber den Mitgliedern gilt wie bisher der Stand mit der höchsten Version. Zwischen den eigenen
 * Geräten trägt der Abgleich (Payload.OwnGroup) zusätzlich eine logische Uhr je Eintrag; so führen sie gleichzeitige
 * Admin-Aktionen zusammen – A nimmt Dave auf, B zugleich Carl: Beide bleiben drin, statt dass der höhere Stand den anderen
 * verdrängt. Fehlt dem Stand, der bei den Mitgliedern gilt, danach etwas, schickt genau ein Gerät – das Hauptgerät – den
 * zusammengeführten Stand mit neuer Version ([needsRebroadcast]); alles ist idempotent.
 *
 * Beitrittsanfragen kommen auf allen Geräten des Admins an (mit seiner Geräteliste direkt, sonst über die Brücke des
 * Hauptgeräts) und werden genau einmal entschieden ([joinAction], [alreadyDecided]); die Entscheidung gleicht sich ab.
 */
object GroupSync {
    const val NAME = "g.name"
    const val AVATAR = "g.avatar"
    const val BANNER = "g.banner"
    const val PIN = "g.pin"
    const val INVITE = "g.invite"

    /** Format 2 (MeshUp-Communitys): Beschreibung, „nur Admins senden“, Community der Gruppe. */
    const val DESCRIPTION = "g.desc"
    const val ANNOUNCE = "g.announce"
    const val COMMUNITY = "g.community"

    /** Format 3: Gruppenanrufe erlaubt („1“) bzw. aus („0“). */
    const val CALLS = "g.calls"
    private const val MEMBER = "g.m."
    private const val BAN = "g.b."

    fun member(key: String) = MEMBER + key
    fun ban(key: String) = BAN + key

    /** Höchstens so viele Uhren je Gruppe im Abgleich (Mitglieder und Sperren). */
    const val MAX_CLOCKS = 2048

    private val KEY = Regex("^[0-9a-f]{64}$")

    /** Ein bekannter Eintragsname? */
    fun validItem(item: String): Boolean = when {
        item == NAME || item == AVATAR || item == BANNER || item == PIN || item == INVITE -> true
        item == DESCRIPTION || item == ANNOUNCE || item == COMMUNITY || item == CALLS -> true
        item.startsWith(MEMBER) -> KEY.matches(item.removePrefix(MEMBER))
        item.startsWith(BAN) -> KEY.matches(item.removePrefix(BAN))
        else -> false
    }

    /** Mitglied im Abgleich; [moderator] = Moderator (Format 4) – Eintrag „o“, ältere Versionen lesen ihn als „m“. */
    data class Member(val name: String, val admin: Boolean, val anonymous: Boolean, val moderator: Boolean = false)

    /** Gruppenstand ohne Version und ohne Bild-Bytes. Schlüssel als Hex. */
    data class State(
        val name: String,
        val avatarHash: String? = null,
        val bannerHash: String? = null,
        val pinAdminsOnly: Boolean? = null,
        val invite: String? = null,
        val members: Map<String, Member> = emptyMap(),
        val bans: Map<String, String> = emptyMap(),
        /** Format 2; null = nicht gesetzt (bzw. von einer älteren Version). */
        val description: String? = null,
        val announce: Boolean? = null,
        val communityId: String? = null,
        /** Format 3: Gruppenanrufe erlaubt; null = nicht gesetzt (bzw. von einer älteren Version). */
        val calls: Boolean? = null,
    ) {
        /**
         * Die Einträge mit ihrem Wert. Namen von Mitgliedern und Sperren zählen nicht als Widerspruch (sie kommen vom
         * Profil bzw. der Anfrage) – sie gehen beim Zusammenführen mit.
         */
        fun items(): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            map[NAME] = name
            avatarHash?.let { map[AVATAR] = it }
            bannerHash?.let { map[BANNER] = it }
            pinAdminsOnly?.let { map[PIN] = if (it) "1" else "0" }
            invite?.let { map[INVITE] = it }
            description?.let { map[DESCRIPTION] = it }
            announce?.let { map[ANNOUNCE] = if (it) "1" else "0" }
            communityId?.let { map[COMMUNITY] = it }
            calls?.let { map[CALLS] = if (it) "1" else "0" }
            members.forEach { (key, m) -> map[member(key)] = (if (m.admin) "a" else if (m.moderator) "o" else "m") + (if (m.anonymous) "x" else "") }
            bans.keys.forEach { map[ban(it)] = "1" }
            return map
        }

        /** Gleicher Inhalt (ohne Namen der Mitglieder)? */
        fun sameAs(other: State): Boolean = items() == other.items()
    }

    /** Stand aus Einträgen [values]; [nameOf] = Name eines Mitglieds bzw. einer Sperre (Schlüssel als Hex). */
    fun stateOf(values: Map<String, String>, nameOf: (String) -> String): State {
        val members = LinkedHashMap<String, Member>()
        val bans = LinkedHashMap<String, String>()
        for ((item, value) in values) {
            when {
                item.startsWith(MEMBER) -> {
                    val key = item.removePrefix(MEMBER)
                    members[key] = Member(nameOf(key), admin = value.startsWith("a"), anonymous = value.endsWith("x"), moderator = value.startsWith("o"))
                }
                item.startsWith(BAN) -> item.removePrefix(BAN).let { bans[it] = nameOf(it) }
            }
        }
        return State(
            name = values[NAME] ?: "",
            avatarHash = values[AVATAR],
            bannerHash = values[BANNER],
            pinAdminsOnly = values[PIN]?.let { it == "1" },
            invite = values[INVITE],
            members = members,
            bans = bans,
            description = values[DESCRIPTION],
            announce = values[ANNOUNCE]?.let { it == "1" },
            communityId = values[COMMUNITY],
            calls = values[CALLS]?.let { it == "1" },
        )
    }

    /** Ergebnis von [merge]: neuer Stand, seine Uhren und was sich hier ändert ([changed]). */
    data class Merge(val state: State, val clocks: Map<String, Long>, val changed: Set<String>, val keptLocal: Set<String>)

    /**
     * Abgleich [remote] (Version [remoteVersion], Uhren [remoteClocks]) eines anderen eigenen Geräts auf den Stand hier
     * ([local], null = Gruppe hier noch unbekannt bzw. nur Platzhalter einer Beitrittsanfrage).
     */
    fun merge(
        local: State?,
        localClocks: Map<String, Long>,
        localVersion: Long,
        remote: State,
        remoteClocks: Map<String, Long>,
        remoteVersion: Long,
    ): Merge {
        if (local == null) return Merge(remote, remoteClocks.filterKeys { validItem(it) }, remote.items().keys, emptySet())
        val r = ItemMerge.merge(local.items(), localClocks, localVersion, remote.items(), remoteClocks, remoteVersion)
        // Namen: Was der andere Stand gewinnt, bringt seinen Namen mit; sonst bleibt der hiesige (fehlt er, der andere).
        val localNames = local.members.mapValues { it.value.name } + local.bans
        val remoteNames = remote.members.mapValues { it.value.name } + remote.bans
        val preferRemote = r.fromRemote.mapTo(HashSet()) { it.substringAfterLast('.') }
        val state = stateOf(r.values) { key ->
            val (first, second) = if (key in preferRemote) remoteNames to localNames else localNames to remoteNames
            first[key]?.takeIf { it.isNotBlank() } ?: second[key].orEmpty()
        }
        return Merge(state, r.clocks, r.fromRemote, r.keptLocal)
    }

    /**
     * Muss dieses Gerät nach dem Zusammenführen den Stand neu an die Mitglieder schicken? Bei ihnen gilt der Stand mit der
     * höheren Version – der hiesige ([local], [localVersion]) oder der des anderen Geräts ([remote], [remoteVersion]). Fehlt
     * ihm etwas, das im zusammengeführten Stand ([merged]) steht, schickt genau ein Gerät neu: das Hauptgerät ([primary]).
     * So entsteht keine Ping-Pong-Folge, und ein Zweitgerät ohne Hauptgerät in Reichweite bleibt still, bis es wieder da
     * ist (die Mitglieder haben bis dahin einen gültigen Stand, nur ohne die zweite der gleichzeitigen Änderungen).
     */
    fun needsRebroadcast(primary: Boolean, merged: State, local: State?, localVersion: Long, remote: State, remoteVersion: Long): Boolean {
        if (!primary) return false
        val top = if (local == null || remoteVersion > localVersion) remote else local
        return !merged.sameAs(top)
    }

    /**
     * Einträge, die sich von [old] zu [new] geändert haben – für die Uhren, wenn ein Gruppenstand eines anderen Admins (oder
     * eine eigene Admin-Aktion) gilt: Eine ältere eigene Änderung, die noch unterwegs ist, überholt ihn dann nicht.
     */
    fun changedItems(old: State?, new: State): Set<String> {
        val before = old?.items().orEmpty()
        val after = new.items()
        return (before.keys + after.keys).filterTo(LinkedHashSet()) { before[it] != after[it] }
    }

    /** Was mit einer Beitrittsanfrage an das Konto (nicht an ein Pseudonym) geschieht. */
    enum class JoinAction {
        /** Gleich entscheiden – auf dem Hauptgerät. */
        NOW,

        /**
         * Hauptgerät, aber die Anfrage ist älter als die Wartezeit eines Zweitgeräts (das Hauptgerät war aus): Ein Zweitgerät
         * hat womöglich schon entschieden, sein Abgleich ist gleich da – kurz warten ([PRIMARY_LATE_DELAY_MS]), dann selbst.
         */
        LATE,

        /**
         * Zweitgerät, direkt angekommen (der Anfragende kennt die Geräteliste): kurz warten, ob das Hauptgerät schon
         * entschieden hat (sein Abgleich ist dann da), sonst selbst entscheiden – etwa wenn das Hauptgerät aus ist.
         */
        AFTER_DELAY,

        /** Über die Brücke des Hauptgeräts angekommen: Das Hauptgerät hat die Anfrage selbst und entscheidet. */
        PRIMARY_DECIDES,
    }

    /**
     * [ageMs] = wie alt die Anfrage ist (aus dem Umschlag, 0 = unbekannt), [otherDevices] = es gibt weitere eigene Geräte, die
     * sie ebenfalls bekommen haben können.
     */
    fun joinAction(primary: Boolean, bridged: Boolean, ageMs: Long = 0, otherDevices: Boolean = false): JoinAction = when {
        primary && otherDevices && ageMs > SECONDARY_JOIN_DELAY_MS -> JoinAction.LATE
        primary -> JoinAction.NOW
        bridged -> JoinAction.PRIMARY_DECIDES
        else -> JoinAction.AFTER_DELAY
    }

    /** So lange wartet ein Zweitgerät auf die Entscheidung des Hauptgeräts. */
    const val SECONDARY_JOIN_DELAY_MS = 20_000L

    /** So lange wartet das Hauptgerät bei einer verspätet angekommenen Anfrage auf den Abgleich der anderen Geräte. */
    const val PRIMARY_LATE_DELAY_MS = 15_000L

    /** Abgelehnt gilt so lange als entschieden (dann darf eine neue Anfrage wieder eine Absage bekommen). */
    const val REJECTION_WINDOW_MS = 3600_000L

    /**
     * Ist eine Anfrage von [requester] schon entschieden? Ja, wenn er schon Mitglied ist (aufgenommen – ein erneutes
     * Aufnehmen ändert nichts) oder ein eigenes Gerät ihn eben ([rejectedAt] im Fenster) abgelehnt hat.
     */
    fun alreadyDecided(isMember: Boolean, rejectedAt: Long?, now: Long): Boolean =
        isMember || (rejectedAt != null && now - rejectedAt in 0 until REJECTION_WINDOW_MS)
}
