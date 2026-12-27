package eu.threedns.meshup.data

import eu.threedns.meshup.devices.ChatFilterOrder
import eu.threedns.meshup.mesh.protocol.OwnSettingInfo

/**
 * Mehrgeräte Phase 4: welche Einstellungen sich zwischen den eigenen Geräten abgleichen und wie sie als Text gehen
 * (Payload.OwnSettings). Genau die Konto-Einstellungen, die auch beim Koppeln mitkommen ([AccountSettings]): Lesebestätigungen,
 * „tippt …“, Sichtbarkeiten von Profilbild, Info, „zuletzt online“ und „online“, wer in Gruppen aufnehmen darf, Unbekannte
 * stummschalten, Standard-Nachrichtendauer, Link- und Kartenvorschauen, Abwesenheit, wer den Status sieht, ob andere ihn speichern dürfen
 * und welche Status stummgeschaltet sind (je Kontakt ein Eintrag, damit gleichzeitige Änderungen an verschiedenen Kontakten beide gelten).
 * Dazu die Filter-Chips über der Chatliste (devices.ChatFilterOrder): Reihenfolge und „ausgeblendet“ je eingebautem Filter
 * und je Netz-Chip (`chatFilterPos:@unread`, `chatFilterHidden:@groups`, `chatFilterPos:@net:whatsapp` …) – je Chip ein
 * Eintrag, so gelten gleichzeitige Änderungen an verschiedenen Chips beide; die Reihenfolge der eigenen Listen gleicht
 * data.ChatLists ab. Ein Netz ohne gespeicherte Zahl schickt keine (es steht überall hinten).
 *
 * Je Gerät bleiben bewusst: Transporte und Weiterleiten, Hintergrundbetrieb und Push, Benachrichtigungen und ihr Ton,
 * Design und Hintergrund, Medienqualität, App-Sperre, Backup-Ordner, verknüpfte Computer, Entwürfe, Funkgerät und Notruf –
 * sie haben hier keinen Namen, und unbekannte Namen überliest der Empfänger.
 */
object AccountSync {
    const val READ_RECEIPTS = "readReceipts"
    const val TYPING = "typingIndicators"
    const val PHOTO_VISIBILITY = "profilePhotoVisibility"
    const val ABOUT_VISIBILITY = "aboutVisibility"
    const val LAST_SEEN_VISIBILITY = "lastSeenVisibility"
    const val ONLINE_VISIBILITY = "onlineVisibility"
    const val GROUPS_ADD = "groupsAddPolicy"
    const val SILENCE_UNKNOWN = "silenceUnknownCallers"
    const val DEFAULT_TIMER = "defaultDisappearingMs"
    const val LINK_PREVIEWS = "linkPreviews"
    const val MAP_PREVIEWS = "mapPreviews"
    const val STORY_PRIVACY = "storyPrivacy"
    const val STORY_EXCEPT = "storyExcept"
    const val STORY_ONLY = "storyOnly"
    const val STORY_ALLOW_SAVE = "storyAllowSave"

    /** Eigene Abwesenheit (data.OwnAway) – ein Eintrag für Zeitraum und Text, damit nie die Hälfte gilt. */
    const val AWAY = "away"

    /** Status eines Kontakts stummgeschaltet: „storyMuted:<Schlüssel>“ = "1" bzw. "0". */
    const val STORY_MUTED_PREFIX = "storyMuted:"

    /** Reihenfolge eines eingebauten bzw. Netz-Chips: „chatFilterPos:@unread“, „chatFilterPos:@net:signal“ = Zahl (devices.ChatFilterOrder). */
    const val FILTER_POS_PREFIX = "chatFilterPos:"

    /** Eingebauter bzw. Netz-Chip ausgeblendet: „chatFilterHidden:@unread“, „chatFilterHidden:@net:signal“ = "1" bzw. "0". */
    const val FILTER_HIDDEN_PREFIX = "chatFilterHidden:"

    fun filterPosKey(filter: String) = FILTER_POS_PREFIX + filter

    fun filterHiddenKey(filter: String) = FILTER_HIDDEN_PREFIX + filter

    /** Die festen Namen der Filter-Chips (je eingebautem Filter Reihenfolge und „ausgeblendet“; die der Netze kommen je Netz dazu). */
    val FILTER_KEYS: List<String> = ChatFilterOrder.BUILTIN.flatMap { listOf(filterPosKey(it), filterHiddenKey(it)) }

    /** Eingebauter Filter bzw. Netz-Chip hinter [prefix] in [key] – oder null. */
    private fun filterOf(key: String, prefix: String): String? =
        key.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf { ChatFilterOrder.isFixed(it) }

    private fun isFilter(key: String): Boolean = filterOf(key, FILTER_POS_PREFIX) != null || filterOf(key, FILTER_HIDDEN_PREFIX) != null

    /** Alle festen Namen (ohne die je Kontakt). */
    val KEYS: List<String> = listOf(
        READ_RECEIPTS, TYPING, PHOTO_VISIBILITY, ABOUT_VISIBILITY, LAST_SEEN_VISIBILITY, ONLINE_VISIBILITY, GROUPS_ADD,
        SILENCE_UNKNOWN, DEFAULT_TIMER, LINK_PREVIEWS, MAP_PREVIEWS, STORY_PRIVACY, STORY_EXCEPT, STORY_ONLY, STORY_ALLOW_SAVE,
        AWAY,
    )

    /** Höchstens so viele Einträge je Abgleich bzw. Schlüssel in einer Auswahl. */
    const val MAX_ENTRIES = 512

    private val KEY = Regex("^[0-9a-f]{64}$")

    /** Kontakt in einem Netz über eine Bridge (`x:<b8>:<netz>:<id>`, NetIds.ghost) – auch seine Status lassen sich stummschalten. */
    private val NET_CONTACT = Regex("^x:[0-9a-f]{8}:[a-z0-9]{1,32}:[A-Za-z0-9._=\\-]{1,96}$")

    fun storyMutedKey(contact: String) = STORY_MUTED_PREFIX + contact

    /** Gehört [key] zu den abgeglichenen Einstellungen? */
    fun isSynced(key: String): Boolean = key in KEYS || isFilter(key) || isStoryMuted(key)

    private fun isStoryMuted(key: String): Boolean =
        key.startsWith(STORY_MUTED_PREFIX) && key.removePrefix(STORY_MUTED_PREFIX).let { KEY.matches(it) || NET_CONTACT.matches(it) }

    /** Wert von [key] in [s] als Text; null = kein abgeglichener Name. */
    fun encode(s: AppSettings, key: String): String? = when (key) {
        READ_RECEIPTS -> bool(s.readReceipts)
        TYPING -> bool(s.typingIndicators)
        PHOTO_VISIBILITY -> s.profilePhotoVisibility.toString()
        ABOUT_VISIBILITY -> s.aboutVisibility.toString()
        LAST_SEEN_VISIBILITY -> s.lastSeenVisibility.toString()
        ONLINE_VISIBILITY -> s.onlineVisibility.toString()
        GROUPS_ADD -> s.groupsAddPolicy.toString()
        SILENCE_UNKNOWN -> bool(s.silenceUnknownCallers)
        DEFAULT_TIMER -> s.defaultDisappearingMs.toString()
        LINK_PREVIEWS -> bool(s.linkPreviews)
        MAP_PREVIEWS -> bool(s.mapPreviews)
        STORY_PRIVACY -> s.storyPrivacy.toString()
        STORY_EXCEPT -> keys(s.storyExcept)
        STORY_ONLY -> keys(s.storyOnly)
        STORY_ALLOW_SAVE -> bool(s.storyAllowSave)
        AWAY -> s.away.encode()
        else -> {
            val pos = filterOf(key, FILTER_POS_PREFIX)
            val hidden = filterOf(key, FILTER_HIDDEN_PREFIX)
            when {
                // Eingebauter nie verschoben: die Standardzahl – so steht auf jedem Gerät dasselbe. Ein Netz ohne Zahl: nichts
                // (es steht überall hinten).
                pos != null && ChatFilterOrder.isBuiltin(pos) -> ChatFilterOrder.positions(s.chatFilterPositions).getValue(pos).toString()
                pos != null -> s.chatFilterPositions[pos]?.toString()
                hidden != null -> bool(hidden in s.chatFiltersHidden)
                isStoryMuted(key) -> bool(key.removePrefix(STORY_MUTED_PREFIX) in s.storyMuted)
                else -> null
            }
        }
    }

    /** [s] mit dem Wert [value] für [key]; null = unbekannter Name oder ungültiger Wert (dann bleibt alles, wie es ist). */
    fun decode(s: AppSettings, key: String, value: String): AppSettings? = when (key) {
        READ_RECEIPTS -> bool(value)?.let { s.copy(readReceipts = it) }
        TYPING -> bool(value)?.let { s.copy(typingIndicators = it) }
        PHOTO_VISIBILITY -> visibility(value)?.let { s.copy(profilePhotoVisibility = it) }
        ABOUT_VISIBILITY -> visibility(value)?.let { s.copy(aboutVisibility = it) }
        LAST_SEEN_VISIBILITY -> visibility(value)?.let { s.copy(lastSeenVisibility = it) }
        ONLINE_VISIBILITY -> int(value, OnlineVisibility.EVERYONE..OnlineVisibility.SAME_AS_LAST_SEEN)?.let { s.copy(onlineVisibility = it) }
        // Gruppen: nur „Alle“ oder „Meine Kontakte“.
        GROUPS_ADD -> int(value, Visibility.EVERYONE..Visibility.CONTACTS)?.let { s.copy(groupsAddPolicy = it) }
        SILENCE_UNKNOWN -> bool(value)?.let { s.copy(silenceUnknownCallers = it) }
        DEFAULT_TIMER -> value.toLongOrNull()?.takeIf { it in 0..IncomingHandler.MAX_TIMER_MS }?.let { s.copy(defaultDisappearingMs = it) }
        LINK_PREVIEWS -> bool(value)?.let { s.copy(linkPreviews = it) }
        MAP_PREVIEWS -> bool(value)?.let { s.copy(mapPreviews = it) }
        STORY_PRIVACY -> int(value, StoryPrivacy.CONTACTS..StoryPrivacy.ONLY)?.let { s.copy(storyPrivacy = it) }
        STORY_EXCEPT -> keys(value)?.let { s.copy(storyExcept = it) }
        STORY_ONLY -> keys(value)?.let { s.copy(storyOnly = it) }
        STORY_ALLOW_SAVE -> bool(value)?.let { s.copy(storyAllowSave = it) }
        AWAY -> OwnAway.decode(value)?.let { s.copy(away = it) }
        else -> {
            val pos = filterOf(key, FILTER_POS_PREFIX)
            val hidden = filterOf(key, FILTER_HIDDEN_PREFIX)
            when {
                pos != null -> value.toLongOrNull()?.let { s.copy(chatFilterPositions = s.chatFilterPositions + (pos to it)) }
                hidden != null -> bool(value)?.let { h -> s.copy(chatFiltersHidden = if (h) s.chatFiltersHidden + hidden else s.chatFiltersHidden - hidden) }
                isStoryMuted(key) -> {
                    val contact = key.removePrefix(STORY_MUTED_PREFIX)
                    bool(value)?.let { muted -> s.copy(storyMuted = if (muted) s.storyMuted + contact else s.storyMuted - contact) }
                }
                else -> null
            }
        }
    }

    /** Einträge für die geänderten Namen [keys] mit der Uhr [at] je Name (nur abgeglichene). */
    fun entries(s: AppSettings, keys: Collection<String>, at: (String) -> Long): List<OwnSettingInfo> =
        keys.distinct().take(MAX_ENTRIES).mapNotNull { key -> encode(s, key)?.let { OwnSettingInfo(key, it, at(key)) } }

    /** Ergebnis von [apply]: neue Einstellungen und die Namen, deren Änderung gilt (mit ihrer Uhr). */
    class Applied(val settings: AppSettings, val won: Map<String, Long>)

    /**
     * Einträge eines anderen eigenen Geräts auf [s] anwenden: je Name gilt nur die neuere Änderung nach der logischen Uhr
     * ([clock] = gespeicherte Uhr des Namens), unbekannte und ungültige überliest es. Doppelt Ankommendes ändert nichts.
     */
    fun apply(s: AppSettings, entries: List<OwnSettingInfo>, clock: (String) -> Long?): Applied {
        var current = s
        val won = LinkedHashMap<String, Long>()
        for (e in entries.take(MAX_ENTRIES)) {
            if (!isSynced(e.key)) continue
            val stored = won[e.key] ?: clock(e.key)
            if (!eu.threedns.meshup.devices.LogicalClock.wins(e.at, stored)) continue
            val next = decode(current, e.key, e.value) ?: continue
            current = next
            won[e.key] = e.at
        }
        return Applied(current, won)
    }

    private fun bool(v: Boolean) = if (v) "1" else "0"

    private fun bool(v: String): Boolean? = when (v) {
        "1" -> true
        "0" -> false
        else -> null
    }

    private fun int(v: String, range: IntRange): Int? = v.toIntOrNull()?.takeIf { it in range }

    private fun visibility(v: String): Int? = int(v, Visibility.EVERYONE..Visibility.NOBODY)

    private fun keys(set: Set<String>): String = set.sorted().joinToString(",")

    private fun keys(v: String): Set<String>? {
        if (v.isEmpty()) return emptySet()
        val list = v.split(',')
        if (list.size > MAX_ENTRIES || list.any { !KEY.matches(it) }) return null
        return list.toSet()
    }
}
