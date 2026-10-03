package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex

/**
 * Konto und Gerät (Mehrgeräte). Bis hierher war beides derselbe X25519-Schlüssel; jetzt hat jede Rolle
 * ihren eigenen Namen, damit Zweitgeräte (Phase 2) einen eigenen Geräteschlüssel bekommen können, ohne
 * dass sich die übrige App ändert.
 *
 * **Konto A** – die Identität nach außen: Kontakt-ID, Chat-ID, Gruppenmitglied und -admin, Sicherheits-
 * nummer, Kontaktkarte, Verzeichnis, Signatur der Geräteliste. Der private Schlüssel liegt nur auf dem
 * Hauptgerät (und im verschlüsselten Backup).
 *
 * **Gerät D** – alles, was an diesem Handy hängt: Noise-Verbindungen, Umschläge (Absender-Schlüssel,
 * Empfänger-Tag), Kurz-ID in Bluetooth und WLAN, Anmeldung am Mesh-Node, Push. Der Geräteschlüssel
 * verlässt das Gerät nie.
 *
 * Auf dem einzigen bzw. ersten Gerät gilt **D0 = A**: dasselbe Schlüsselpaar-Objekt in beiden Rollen –
 * Verbindungen, Umschläge, Kurz-ID, Mesh-Node und Push laufen Byte für Byte wie vor den Mehrgeräten,
 * auch gegenüber älteren App-Versionen.
 *
 * Ein **Zweitgerät** (gekoppelt, Phase 2) hat einen eigenen Geräteschlüssel D (device.bin, siehe [IdentityStore]) und
 * kennt A nur öffentlich: Es kann keine Geräteliste signieren, steht aber in der Liste des Kontos – samt eigener
 * Zustimmung (proof) – und nennt A im Hello, damit Gegenüber die Liste anfragen und das Gerät zuordnen.
 */
class LocalIdentity private constructor(
    /** Öffentlicher Kontoschlüssel A (32 Byte). */
    val accountKey: ByteArray,
    /** Kontoschlüssel samt privatem Teil – nur auf dem Hauptgerät, sonst null. */
    val account: KeyPair?,
    /** Schlüssel dieses Geräts. */
    val device: KeyPair,
) {
    /** Konto als Hex – so steht es in Kontakten, Chats und Gruppen. */
    val accountId: String = accountKey.toHex()

    /** Gerät als Hex – so sehen es Verbindungen und Umschläge. */
    val deviceId: String = device.publicKey.toHex()

    /** Hauptgerät: hält den Kontoschlüssel und signiert die Geräteliste. */
    val isPrimary: Boolean get() = account != null

    /** Kurz-ID des Kontos – für Anzeige und Kontaktkarte. */
    val accountShortId: String get() = shortIdOf(accountKey)

    /** Kurz-ID des Geräts – für die Werbung in Bluetooth und WLAN. */
    val deviceShortId: String get() = shortIdOf(device.publicKey)

    /** Eigener Schlüssel – als Konto oder als dieses Gerät? (Pseudonyme verwaltet [Identities].) */
    fun isOwnKey(key: String?): Boolean = key != null && (key == accountId || key == deviceId)

    /** Gegenseite hat dieses Gerät angeschrieben: das Konto meinen, so wie Kontakte und Gruppen es kennen. */
    fun accountFor(deviceOrAccount: String): String = if (deviceOrAccount == deviceId) accountId else deviceOrAccount

    companion object {
        /** Einziges bzw. erstes Gerät eines Kontos: D0 = A (aus identity.bin, siehe [IdentityStore]). */
        fun primary(keys: KeyPair): LocalIdentity = LocalIdentity(keys.publicKey, keys, keys)

        /**
         * Zweitgerät: Konto A nur öffentlich, eigener Geräteschlüssel (aus device.bin). Ohne privaten Kontoschlüssel –
         * Listen signiert allein das Hauptgerät.
         */
        fun secondary(accountKey: ByteArray, device: KeyPair): LocalIdentity {
            require(accountKey.size == 32) { "Kontoschlüssel muss 32 Byte lang sein" }
            require(!accountKey.contentEquals(device.publicKey)) { "Zweitgerät mit dem Kontoschlüssel" }
            return LocalIdentity(accountKey.copyOf(), null, device)
        }
    }
}
