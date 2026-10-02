package eu.threedns.meshup.contact

import android.app.Activity
import android.content.ComponentName
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.cardemulation.CardEmulation
import android.nfc.tech.IsoDep
import android.nfc.tech.Ndef
import android.util.Log

enum class NfcStatus { UNSUPPORTED, DISABLED, READY }

/** Hilfen für NFC: Reader-Modus zum Lesen fremder Karten, bevorzugter HCE-Dienst zum Teilen. */
object NfcContact {
    private const val TAG = "NfcContact"

    fun status(activity: Activity): NfcStatus {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return NfcStatus.UNSUPPORTED
        return if (adapter.isEnabled) NfcStatus.READY else NfcStatus.DISABLED
    }

    /** Liest Kontaktkarten von anderen Handys (oder echten NFC-Tags) und meldet sie über [onCard]. */
    fun startReading(activity: Activity, onCard: (ContactCard) -> Unit) {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B
        runCatching {
            adapter.enableReaderMode(activity, { tag -> read(tag)?.let(onCard) }, flags, null)
        }.onFailure { Log.w(TAG, "Reader-Modus", it) }
    }

    fun stopReading(activity: Activity) {
        runCatching { NfcAdapter.getDefaultAdapter(activity)?.disableReaderMode(activity) }
    }

    /** Solange „Mein Code" offen ist, soll unser Dienst die NDEF-AID bedienen. */
    fun preferSharing(activity: Activity, prefer: Boolean) {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return
        val emulation = runCatching { CardEmulation.getInstance(adapter) }.getOrNull() ?: return
        val component = ComponentName(activity, ContactCardApduService::class.java)
        runCatching {
            if (prefer) emulation.setPreferredService(activity, component) else emulation.unsetPreferredService(activity)
        }.onFailure { Log.d(TAG, "Bevorzugter Dienst: ${it.message}") }
    }

    private fun read(tag: Tag): ContactCard? {
        val message: NdefMessage? = runCatching {
            Ndef.get(tag)?.use { ndef ->
                ndef.connect()
                ndef.ndefMessage ?: ndef.cachedNdefMessage
            }
        }.getOrNull() ?: runCatching {
            // Manche Lesegeräte erkennen den emulierten Tag nicht als NDEF: selbst lesen.
            IsoDep.get(tag)?.use { iso ->
                iso.connect()
                iso.timeout = 3000
                NdefTag.readVia { iso.transceive(it) }?.let { NdefMessage(it) }
            }
        }.getOrNull()
        val uris = message?.records?.mapNotNull { runCatching { it.toUri()?.toString() }.getOrNull() }.orEmpty()
        return uris.firstNotNullOfOrNull { ContactCard.parse(it) }
    }
}
