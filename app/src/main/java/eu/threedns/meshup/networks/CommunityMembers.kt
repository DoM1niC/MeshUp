package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.GroupMemberEntity
import java.text.Normalizer

/**
 * Mitglieder einer Community für ihre Seite (App: ui.communities, Computer: desktop.DesktopCommunities) – ohne Android, damit es
 * sich testen lässt. Vertrag: docs/communities.md „Mitglieder sehen und einladen“ (Netz, Bridge-Link 1.26) bzw.
 * docs/communities-meshup.md „Mitglieder“ (MeshUp: die Mitglieder der Ankündigungsgruppe).
 *
 * Rollen wie bei WhatsApp bzw. Element: Admin (WhatsApp-Admin bzw. Ersteller, Matrix ab Stufe 100, MeshUp-Admin), Moderator (nur
 * Matrix, Stufe 50 bis unter 100 – GroupMemberEntity.moderator), sonst Mitglied. Reihenfolge: ich, Admins, Moderatoren, dann nach
 * Namen; Eingeladene (Matrix, noch nicht beigetreten) zuletzt.
 */
object CommunityMembers {
    /** So viele Mitglieder zeigt die Community-Seite selbst, der Rest steht unter „Alle ansehen“. */
    const val PREVIEW = 5

    enum class Role { ADMIN, MODERATOR, MEMBER }

    /**
     * Ein Mitglied: [key] = MeshUp-Schlüssel bzw. x:-ID, [invited] = eingeladen, noch nicht beigetreten (Matrix; MeshUp: offene
     * Einladung, data.CommunityInvites), [declined] = hat die Einladung abgelehnt (nur MeshUp, mit [invited]).
     */
    data class Member(
        val key: String,
        val name: String,
        val role: Role,
        val mine: Boolean,
        val invited: Boolean = false,
        val anonymous: Boolean = false,
        val declined: Boolean = false,
    )

    fun roleOf(m: GroupMemberEntity): Role = when {
        m.moderator -> Role.MODERATOR
        m.admin -> Role.ADMIN
        else -> Role.MEMBER
    }

    /**
     * Die Liste der Seite: [members] (gespeicherte Mitglieder des space bzw. der Ankündigungsgruppe), [invited] (Eingeladene, x:-ID
     * und Name), [myKey] = eigener Schlüssel, [nameOf] = angezeigter Name. Ohne doppelte Einträge.
     */
    fun list(
        members: List<GroupMemberEntity>,
        invited: List<Pair<String, String>>,
        myKey: String,
        declined: Set<String> = emptySet(),
        nameOf: (GroupMemberEntity) -> String,
    ): List<Member> {
        val joined = members.distinctBy { it.memberKey }.map { m ->
            Member(m.memberKey, nameOf(m), roleOf(m), mine = m.memberKey == myKey, anonymous = m.anonymous)
        }
        val known = joined.mapTo(HashSet()) { it.key }
        val pending = invited.filter { (key, _) -> key !in known && key != myKey }.distinctBy { it.first }
            .map { (key, name) -> Member(key, name, Role.MEMBER, mine = false, invited = true, declined = key in declined) }
        return sorted(joined + pending)
    }

    /** Ich, Admins, Moderatoren, Mitglieder (je nach Namen), Eingeladene zuletzt. */
    fun sorted(list: List<Member>): List<Member> = list.sortedWith(
        compareBy<Member> { rank(it) }.thenBy { fold(it.name) }.thenBy { it.key },
    )

    private fun rank(m: Member): Int = when {
        m.mine -> 0
        m.invited -> 4
        m.role == Role.ADMIN -> 1
        m.role == Role.MODERATOR -> 2
        else -> 3
    }

    /**
     * Zahl in der Überschrift: [reported] = memberCount laut Bridge (0 = unbekannt) bzw. bei MeshUp 0, [listed] = Länge der Liste
     * (ohne Eingeladene) – die größere (die Bridge schickt höchstens 1000).
     */
    fun count(reported: Int, listed: Int): Int = maxOf(reported, listed)

    /**
     * Rollen ändern, die ein Admin der Community ([admin]) am Mitglied [m] anbieten kann: [NetMembers.PROMOTE] („Zum Admin
     * machen“) bzw. [NetMembers.DEMOTE] („Als Admin entfernen“). Nie an mir selbst, an Eingeladenen und anonymen Mitgliedern.
     * MeshUp ([native]): Admins der Community = Admins der Ankündigungsgruppe (data.MeshCommunities.syncAdmins), also über sie.
     * Netze nur, wenn die Bridge es dort kann ([netCan] – community.v1, „promote“ in caps.communityCmds); ein Matrix-Moderator
     * kann zum Admin werden oder seine Rolle verlieren. [netModerators] = das Netz kann Moderatoren ernennen (Bridge-Link 1.30,
     * „moderator“ in caps.communityCmds – Matrix): dann bekommt ein Mitglied ohne Rolle dazu [NetMembers.SET_MODERATOR], ein
     * Moderator [NetMembers.UNSET_MODERATOR] statt [NetMembers.DEMOTE].
     */
    fun roleActions(m: Member, admin: Boolean, native: Boolean, netCan: Boolean, netModerators: Boolean = false): List<String> {
        if (!admin || m.mine || m.invited || m.anonymous) return emptyList()
        val mods = !native && netModerators
        if (!native && !netCan && !mods) return emptyList()
        val promote = NetMembers.PROMOTE.takeIf { native || netCan }
        return when (m.role) {
            Role.ADMIN -> listOfNotNull(NetMembers.DEMOTE.takeIf { native || netCan })
            Role.MODERATOR -> when {
                native -> listOf(NetMembers.PROMOTE)
                mods -> listOfNotNull(promote, NetMembers.UNSET_MODERATOR)
                else -> listOf(NetMembers.PROMOTE, NetMembers.DEMOTE)
            }
            Role.MEMBER -> listOfNotNull(promote, NetMembers.SET_MODERATOR.takeIf { mods })
        }
    }

    /** Ab wie vielen Mitgliedern „Alle ansehen“ erscheint. */
    fun hasMore(list: List<Member>, count: Int): Boolean = list.size > PREVIEW || count > list.size

    /** Suche: Teile des Namens, ohne Groß-/Kleinschreibung und Akzente („Jose“ findet „José“); leer = alle. */
    fun search(list: List<Member>, query: String): List<Member> {
        val words = fold(query).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return list
        return list.filter { m -> fold(m.name).let { name -> words.all { name.contains(it) } } }
    }

    /** Kleinbuchstaben ohne diakritische Zeichen (ß bleibt), für Suche und Sortierung. */
    private fun fold(s: String): String =
        Normalizer.normalize(s.trim().lowercase(), Normalizer.Form.NFD).replace(DIACRITICS, "")

    private val DIACRITICS = Regex("\\p{Mn}+")
}
