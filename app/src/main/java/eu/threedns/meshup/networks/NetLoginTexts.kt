package eu.threedns.meshup.networks

import eu.threedns.meshup.R
import eu.threedns.meshup.mesh.protocol.NetLoginField

/**
 * Texte rund um den Login in einem Netz – für die App (ui.networks.NetLoginScreen) und den Computer (desktop.DesktopNetLogin)
 * gleich, ohne Compose: Name und Beschreibung der Login-Wege bekannter Netze in der App-Sprache, die Anleitung zum QR-Code
 * und der Zustand eines Logins. Unbekanntes bleibt, wie es die Bridge nennt.
 */
object NetLoginTexts {
    /** Art eines Login-Wegs bekannter Netze. */
    enum class FlowKind { CODE, QR, PHONE, WEB, PASSWORD }

    /** WhatsApp: Kopplungscode per Telefonnummer. */
    fun isCodeFlow(id: String) = id.contains("phone", ignoreCase = true) || id.contains("code", ignoreCase = true)

    private val QR_NETWORKS = setOf("whatsapp", "signal", "telegram", "discord", "steam")

    fun flowKind(network: String, id: String): FlowKind? = when {
        network == "whatsapp" && isCodeFlow(id) -> FlowKind.CODE
        id == "qr" && network in QR_NETWORKS -> FlowKind.QR
        network == "telegram" && id == "phone" -> FlowKind.PHONE
        (network == "linkedin" && id == "cookies") || (network == "discord" && id == "token") -> FlowKind.WEB
        (network == "linkedin" && id == "password") || (network == "discord" && id == "machine") ||
            (network == "steam" && id == "password") -> FlowKind.PASSWORD
        else -> null
    }

    /** Name eines Login-Wegs; null = der Name der Bridge. */
    fun labelRes(kind: FlowKind?): Int? = when (kind) {
        FlowKind.CODE -> R.string.net_login_flow_code
        FlowKind.QR -> R.string.net_login_flow_qr
        FlowKind.PHONE -> R.string.net_login_flow_phone
        FlowKind.WEB -> R.string.net_login_flow_web
        FlowKind.PASSWORD -> R.string.net_login_flow_password
        null -> null
    }

    /** Beschreibung eines Login-Wegs (WEB und PASSWORD mit dem Namen des Netzes als %1$s); null = die der Bridge. */
    fun textRes(kind: FlowKind?): Int? = when (kind) {
        FlowKind.CODE -> R.string.net_login_flow_code_text
        FlowKind.QR -> R.string.net_login_flow_qr_text
        FlowKind.PHONE -> R.string.net_login_flow_phone_text
        FlowKind.WEB -> R.string.net_login_flow_web_text
        FlowKind.PASSWORD -> R.string.net_login_flow_password_text
        null -> null
    }

    /** Anleitung über dem QR-Code (mit dem Namen des Netzes als %1$s bei unbekannten Netzen). */
    fun qrHowRes(network: String): Int = when (network) {
        "whatsapp" -> R.string.net_login_qr_wa
        "signal" -> R.string.net_login_qr_signal
        "telegram" -> R.string.net_login_qr_telegram
        "discord" -> R.string.net_login_qr_discord
        "steam" -> R.string.net_login_qr_steam
        else -> R.string.net_login_qr
    }

    /**
     * Geht dieser Login-Weg nur am Handy? Anmeldungen im Browser des Netzes (Cookies, SSO) brauchen die Web-Ansicht der App;
     * der Computer bietet sie nicht an. [kind] aus [flowKind]; unbekannte Wege nach ihrer ID.
     */
    fun phoneOnly(network: String, id: String): Boolean =
        flowKind(network, id) == FlowKind.WEB || id.contains("cookie", ignoreCase = true) || id.equals("sso", ignoreCase = true) ||
            network == "snapchat"

    /** Bezeichnung eines Eingabefelds: Telefonnummer in der App-Sprache, sonst wie von der Bridge; null = die der Bridge. */
    fun fieldRes(f: NetLoginField): Int? = if (f.type == "phone_number") R.string.net_login_field_phone else null

    /** Hinweis unter einem Eingabefeld (etwa Format der Telefonnummer); null = keiner bzw. der der Bridge. */
    fun fieldHintRes(f: NetLoginField): Int? = if (f.type == "phone_number") R.string.net_login_field_phone_hint else null

    /** Möglichkeit eines Auswahlfelds in der App-Sprache (Discord: Weg der Zwei-Faktor-Anmeldung); null = wie von der Bridge. */
    fun optionRes(option: String): Int? = when (option) {
        "Text me a code" -> R.string.net_login_option_sms
        "Use my authenticator app" -> R.string.net_login_option_authenticator
        "Enter a backup code" -> R.string.net_login_option_backup
        else -> null
    }

    /** Zustand eines Logins als Text (PHONE_OFFLINE mit Tagen, ERROR mit dem Text der Bridge als %1$s). */
    fun statusRes(kind: NetStatus.Kind): Int = when (kind) {
        NetStatus.Kind.CONNECTED -> R.string.net_state_connected
        NetStatus.Kind.CONNECTING -> R.string.net_state_connecting
        NetStatus.Kind.INTERRUPTED -> R.string.net_state_interrupted
        NetStatus.Kind.PHONE_OFFLINE -> R.string.net_state_phone_offline
        NetStatus.Kind.LOGGED_OUT -> R.string.net_state_logged_out
        NetStatus.Kind.BANNED -> R.string.net_state_banned
        NetStatus.Kind.OUTDATED -> R.string.net_state_outdated
        NetStatus.Kind.ERROR -> R.string.net_state_error
    }
}
