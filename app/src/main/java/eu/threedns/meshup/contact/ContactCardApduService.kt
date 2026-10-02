package eu.threedns.meshup.contact

import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.util.Log

/**
 * Gibt die eigene Kontaktkarte per NFC heraus: das Handy verhält sich wie ein
 * NFC-Tag mit einem `meshup://add?...`-Link. Ein anderes Handy liest ihn im
 * Scan-Bildschirm — oder einfach auf dem Startbildschirm, dann öffnet Android
 * MeshUp direkt über den Link.
 *
 * Aktiv nur, solange der Bildschirm „Mein Code" offen ist ([ContactShare.card]).
 */
class ContactCardApduService : HostApduService() {
    private var tag: NdefTag? = null

    override fun processCommandApdu(commandApdu: ByteArray, extras: Bundle?): ByteArray {
        val isSelectAid = commandApdu.size > 4 && commandApdu[1] == 0xA4.toByte() && commandApdu[2] == 0x04.toByte()
        if (isSelectAid) {
            val card = ContactShare.card ?: return NdefTag.SW_NOT_FOUND
            val message = NdefMessage(NdefRecord.createUri(card.toUri()))
            tag = NdefTag(message.toByteArray())
            Log.d(TAG, "Kontaktkarte wird per NFC gelesen")
        }
        return tag?.process(commandApdu) ?: NdefTag.SW_NOT_FOUND
    }

    override fun onDeactivated(reason: Int) {
        tag = null
    }

    companion object {
        private const val TAG = "NfcCard"
    }
}

/** Gemeinsamer Zustand zwischen dem „Mein Code"-Bildschirm und dem HCE-Dienst. */
object ContactShare {
    @Volatile
    var card: ContactCard? = null
}
