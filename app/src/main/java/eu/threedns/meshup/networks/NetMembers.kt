package eu.threedns.meshup.networks

import androidx.annotation.StringRes
import eu.threedns.meshup.R
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Mitglieder einer Netz-Gruppe verwalten (Bridge-Link 1.14, Feature member.v1) wie bei WhatsApp in der Gruppeninfo:
 * entfernen, bannen und entbannen (nur wo das Netz Banne kennt, etwa Matrix), hinzufügen bzw. einladen. Ohne Android,
 * damit es sich testen lässt.
 *
 * Befehl `net.cmd member` mit `args {chatId, member, action, reason?}` – member = Ghost-ID aus NetChat.members, action
 * eine von [KICK], [BAN], [UNBAN], [INVITE]. Die Antwort ist `{chatId}`, der neue Stand kommt als NetChat (Gebannte mit
 * membership „ban“). Angeboten wird nur, was die Bridge kann ([FEATURE]), was das Netz im Chat erlaubt
 * ([NetCaps.memberActions]) und – soweit bekannt – meine Rolle zulässt ([Role]): Ist sie unbekannt, bietet die App es
 * trotzdem an; die Bridge lehnt dann mit not_allowed ab, und die App zeigt ihre Meldung ([errorText]).
 */
object NetMembers {
    const val FEATURE = "member.v1"
    const val CMD = "member"
    const val KICK = "kick"
    const val BAN = "ban"
    const val UNBAN = "unban"
    const val INVITE = "invite"

    /** In member_actions: Einladungen zurückziehen – geht als [KICK] an das eingeladene Mitglied. */
    const val REVOKE_INVITE = "revoke_invite"

    /** Längster Grund (Zeichen), den die App mitschickt. */
    const val MAX_REASON = 300

    /** Mitgliedschaft „gebannt“ in NetChat.members (wie Matrix). */
    const val MEMBERSHIP_BAN = "ban"

    /** Mitgliedschaft „eingeladen“ (Matrix: noch nicht beigetreten) – zählt nicht als Mitglied. */
    const val MEMBERSHIP_INVITE = "invite"

    private val ACTIONS = setOf(KICK, BAN, UNBAN, INVITE)

    fun isAction(action: String?): Boolean = action in ACTIONS

    /** Meine Rolle in der Gruppe – darf ich andere verwalten? */
    enum class Role { ADMIN, MEMBER, UNKNOWN }

    /** Rollen, mit denen man im Netz andere verwalten darf (die Bridge nennt „admin“ ab Matrix-Powerlevel 50). */
    private val ADMIN_ROLES = setOf("admin", "owner", "creator", "superadmin", "super_admin", "moderator")
    private val MEMBER_ROLES = setOf("member", "user", "default")

    /** NetMember.role → [Role]; leer, fehlend oder unbekannt = [Role.UNKNOWN]. */
    fun roleOf(role: String?): Role = when (role?.trim()?.lowercase()) {
        null, "" -> Role.UNKNOWN
        in ADMIN_ROLES -> Role.ADMIN
        in MEMBER_ROLES -> Role.MEMBER
        else -> Role.UNKNOWN
    }

    /** Ein Mitglied mit dieser Rolle ist Admin (Kennzeichen „Admin“ in der Gruppeninfo). */
    fun isAdmin(role: String?): Boolean = roleOf(role) == Role.ADMIN

    /**
     * Meine Rolle: [reported] = was die Bridge im letzten NetChat seit dem Start für mich nannte ("" = nichts, null = noch
     * kein NetChat); sonst aus der gespeicherten Mitgliederliste ([storedAdmin] = mein Eintrag dort, null = ich stehe nicht
     * darin).
     */
    fun ownRole(reported: String?, storedAdmin: Boolean?): Role = when {
        reported != null -> roleOf(reported)
        storedAdmin == true -> Role.ADMIN
        storedAdmin == false -> Role.MEMBER
        else -> Role.UNKNOWN
    }

    /** Ist der Chat eine Gruppe, deren Mitglieder sich verwalten lassen (kein Einzelchat, Status, Kanal oder Bereich)? */
    fun isGroup(netKind: String?, peerKey: String?): Boolean = peerKey == null && (netKind == KIND_GROUP || netKind == null)

    private const val KIND_GROUP = "group"

    /**
     * Was ich in einer Netz-Gruppe an Mitgliederverwaltung anbieten kann; [revoke] = Einladungen zurückziehen (als [KICK] an
     * das eingeladene Mitglied).
     */
    data class Options(val kick: Boolean, val ban: Boolean, val unban: Boolean, val invite: Boolean, val revoke: Boolean = false) {
        val any: Boolean get() = kick || ban || unban || invite || revoke

        /** Ein Grund lässt sich nur in Netzen mit Bann mitgeben (Matrix) – WhatsApp kennt keinen. */
        val reason: Boolean get() = ban

        /** Aktionen in der Reihenfolge der Menüs (für den Computer; [REVOKE] = Einladung zurückziehen). */
        fun list(): List<String> =
            listOfNotNull(KICK.takeIf { kick }, BAN.takeIf { ban }, UNBAN.takeIf { unban }, INVITE.takeIf { invite }, REVOKE.takeIf { revoke })

        companion object {
            val NONE = Options(kick = false, ban = false, unban = false, invite = false)
        }
    }

    /** Für den Computer (Options.list): Einladung zurückziehen. */
    const val REVOKE = "revoke"

    /**
     * [supported] = die Bridge nennt [FEATURE], [group] = [isGroup], [active] = man ist noch drin. Hinzufügen bzw. Einladen
     * immer, wenn das Netz es erlaubt (bei Matrix dürfen das oft alle); entfernen, bannen, entbannen und Einladungen
     * zurückziehen nicht mit [Role.MEMBER] (ich darf es sicher nicht), mit [Role.UNKNOWN] schon (die Bridge sagt sonst
     * not_allowed).
     */
    fun options(supported: Boolean, group: Boolean, active: Boolean, caps: NetCaps, role: Role): Options {
        if (!supported || !group || !active) return Options.NONE
        val a = caps.memberActions
        val manage = role != Role.MEMBER
        return Options(
            kick = manage && KICK in a,
            ban = manage && BAN in a,
            unban = manage && UNBAN in a,
            invite = INVITE in a,
            revoke = manage && (REVOKE_INVITE in a || KICK in a),
        )
    }

    /**
     * Aktionen am Mitglied: nie bei mir selbst, bei Gebannten nur Entbannen, bei Eingeladenen nur Zurückziehen ([KICK]), sonst
     * Entfernen und Bannen.
     */
    fun actionsFor(o: Options, mine: Boolean, banned: Boolean, invited: Boolean = false): List<String> = when {
        mine -> emptyList()
        banned -> listOfNotNull(UNBAN.takeIf { o.unban })
        invited -> listOfNotNull(KICK.takeIf { o.revoke })
        else -> listOfNotNull(KICK.takeIf { o.kick }, BAN.takeIf { o.ban })
    }

    /** Grund: ohne Leerraum außen, höchstens [MAX_REASON] Zeichen, leer = keiner. */
    fun cleanReason(text: String?): String? = text?.trim()?.take(MAX_REASON)?.takeIf { it.isNotEmpty() }

    /** args des Befehls (ohne Grund, wenn keiner da ist). */
    fun args(chatId: String, member: String, action: String, reason: String? = null): JsonObject = buildJsonObject {
        put("chatId", chatId)
        put("member", member)
        put("action", action)
        cleanReason(reason)?.let { put("reason", it) }
    }

    /**
     * Ist die Aktion im Stand des Chats angekommen? [joined] = Mitglieder (x:-IDs), [banned] = Gebannte, [invited] =
     * Eingeladene. Entfernen (auch eine Einladung zurückziehen) und Bannen: weder Mitglied noch eingeladen; Entbannen: nicht
     * mehr gebannt; Einladen: Mitglied bzw. eingeladen (Matrix).
     */
    fun settled(action: String, member: String, joined: Set<String>, banned: Set<String>, invited: Set<String> = emptySet()): Boolean = when (action) {
        KICK, BAN -> member !in joined && member !in invited
        UNBAN -> member !in banned
        INVITE -> member in joined || member in invited
        else -> true
    }

    /**
     * Wie ein Fehler der Bridge erklärt wird: [res] = eigener Text (%1$s = Name des Netzes), [bridgeMessage] = stattdessen
     * die Meldung der Bridge wörtlich („Nur Admins dürfen in dieser Gruppe Mitglieder entfernen.“, „WhatsApp kann in diesem
     * Chat keine Mitglieder bannen.“) – außer der des Gateways für eine Bridge ohne [FEATURE] („… nicht (member.v1)“). null
     * = der allgemeine Text (Networks.errorText).
     */
    data class ErrorText(@StringRes val res: Int, val bridgeMessage: String? = null)

    fun errorText(action: String, code: String?, message: String?): ErrorText? {
        val said = message?.trim()?.takeIf { it.isNotEmpty() && !it.contains("($FEATURE)") }
        return when (code) {
            "not_allowed" -> ErrorText(R.string.net_member_error_not_allowed, said)
            "unsupported" -> ErrorText(R.string.net_member_error_unsupported, said)
            "not_found" -> ErrorText(if (action == INVITE) R.string.net_member_error_unknown_person else R.string.net_member_error_not_found, said)
            "bad_request" -> ErrorText(R.string.net_member_error_failed, said)
            else -> null
        }
    }

    /** Überschrift der Snackbar zu einem Fehler (%1$s = Name, %2$s = Grund). */
    @StringRes
    fun failedRes(action: String): Int = when (action) {
        BAN -> R.string.net_member_ban_failed
        UNBAN -> R.string.net_member_unban_failed
        INVITE -> R.string.net_member_invite_failed
        REVOKE -> R.string.net_member_revoke_failed
        else -> R.string.net_member_kick_failed
    }
}
