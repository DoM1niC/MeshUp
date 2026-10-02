@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor

/** Inhalt eines Umschlags — nur für den Empfänger lesbar. */
@Serializable
sealed class Payload {

    @Serializable
    @SerialName("msg")
    data class Message(
        val id: String,
        val sentAt: Long,
        val groupId: String? = null,
        val text: String? = null,
        val image: ByteArray? = null,
        val imageWidth: Int = 0,
        val imageHeight: Int = 0,
        val replyTo: String? = null,
        /** Sprachnachricht (Opus in Ogg). */
        val audio: ByteArray? = null,
        val audioDurationMs: Int = 0,
        val waveform: ByteArray? = null,
        /** Große Datei: nur das Manifest, die Blöcke kommen P2P. */
        val file: FileOffer? = null,
    ) : Payload()

    /** Lesebestätigung. Zustellbestätigungen laufen über die Umschlag-Quittung (DONE). */
    @Serializable
    @SerialName("read")
    data class ReadReceipt(val ids: List<String>, val at: Long) : Payload()

    @Serializable
    @SerialName("profile")
    data class Profile(
        val name: String,
        val about: String = "",
        val avatar: ByteArray? = null,
        val banner: ByteArray? = null,
        val version: Long,
        /** Absender hat uns gerade als Kontakt hinzugefügt (QR, NFC, Einladung). */
        val intro: Boolean = false,
    ) : Payload()

    /** Vollständiger Gruppenstand; nur Admins dürfen ihn ändern. */
    @Serializable
    @SerialName("group")
    data class GroupUpdate(
        val groupId: String,
        val name: String,
        val members: List<GroupMember>,
        val admins: List<ByteArray>,
        val version: Long,
        /** Schlüssel der anonymen (pseudonymen) Mitglieder. */
        val anonymous: List<ByteArray> = emptyList(),
        /** Gesperrte Schlüssel — gilt für alle Admins. */
        val banned: List<GroupMember> = emptyList(),
        /** Einladungsgeheimnis; geht nur an Admins. */
        val invite: ByteArray? = null,
    ) : Payload()

    /** Bitte um Aufnahme über einen Einladungslink — geht an einen Admin. */
    @Serializable
    @SerialName("join")
    data class JoinRequest(
        val groupId: String,
        val secret: ByteArray,
        val name: String,
        val anonymous: Boolean,
    ) : Payload()

    /** Antwort des Admins auf eine abgelehnte Beitrittsanfrage. */
    @Serializable
    @SerialName("join-rejected")
    data class JoinRejected(val groupId: String, val reason: Int) : Payload() {
        companion object {
            const val INVALID_LINK = 1
            const val BANNED = 2
        }
    }

    @Serializable
    @SerialName("leave")
    data class GroupLeave(val groupId: String, val at: Long) : Payload()

    /** „Für alle löschen" — gilt nur für Nachrichten desselben Absenders. */
    @Serializable
    @SerialName("delete")
    data class Delete(val ids: List<String>) : Payload()
}

@Serializable
data class GroupMember(val key: ByteArray, val name: String)

/** Manifest einer großen Datei: wer es hat, kann die Blöcke anfordern und entschlüsseln. */
@Serializable
data class FileOffer(
    val fileId: ByteArray,
    val name: String,
    val mime: String,
    val size: Long,
    val chunkSize: Int,
    val key: ByteArray,
    val hashes: ByteArray,
    val thumbnail: ByteArray? = null,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Int = 0,
)

/** Wird im Noise-Handshake einer Verbindung ausgetauscht (verschlüsselt). */
@Serializable
data class Hello(
    val name: String,
    val about: String = "",
    val avatarHash: ByteArray? = null,
    val bannerHash: ByteArray? = null,
    /** Ob dieses Gerät Umschläge für andere zwischenspeichert. */
    val relay: Boolean = true,
    val protocol: Int = PROTOCOL_VERSION,
) {
    companion object {
        const val PROTOCOL_VERSION = 1
    }
}

@Serializable
data class LinkProfile(
    val name: String,
    val about: String = "",
    val avatar: ByteArray? = null,
    val banner: ByteArray? = null,
)

@Serializable
data class TypingSignal(val groupId: String? = null, val typing: Boolean)

object Codec {
    val cbor = Cbor { ignoreUnknownKeys = true }

    fun encodePayload(payload: Payload): ByteArray = cbor.encodeToByteArray(Payload.serializer(), payload)
    fun decodePayload(bytes: ByteArray): Payload = cbor.decodeFromByteArray(Payload.serializer(), bytes)
}

/** Anruf-Signalisierung, nur über direkte Verbindungen. */
@Serializable
data class CallSignal(
    val callId: String,
    val type: Int,
    val reason: Int = 0,
) {
    companion object {
        const val OFFER = 1
        const val RINGING = 2
        const val ACCEPT = 3
        const val REJECT = 4
        const val END = 5

        const val REASON_DECLINED = 0
        const val REASON_BUSY = 1
    }
}
