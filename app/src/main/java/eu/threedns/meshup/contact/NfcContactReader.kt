package eu.threedns.meshup.contact

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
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
    private const val PREFER_RETRY_MS = 600L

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

    /**
     * Solange „Mein Code" offen ist, soll unser Dienst die NDEF-AID bedienen. Sonst ist er ganz aus (Manifest:
     * enabled=false): Ein fremdes Lesegerät, das irgendein NDEF-Tag sucht, startete sonst jedes Mal die App – auch bei
     * gesperrtem Gerät. Eingeschaltet wird er nur hier, beim Verlassen wieder aus (und beim Start der App, falls der
     * Prozess dazwischen endete, siehe [disableSharing]).
     */
    fun preferSharing(activity: Activity, prefer: Boolean) {
        if (prefer) setServiceEnabled(activity, true)
        val adapter = NfcAdapter.getDefaultAdapter(activity)
        val emulation = adapter?.let { runCatching { CardEmulation.getInstance(it) }.getOrNull() }
        val component = ComponentName(activity, ContactCardApduService::class.java)
        if (emulation != null) {
            if (prefer) {
                // Frisch eingeschaltet kennt der NFC-Dienst ihn erst nach einem Moment: notfalls kurz danach noch einmal.
                if (!prefer(emulation, activity, component)) {
                    activity.window.decorView.postDelayed({ if (ContactShare.card != null) prefer(emulation, activity, component) }, PREFER_RETRY_MS)
                }
            } else {
                runCatching { emulation.unsetPreferredService(activity) }.onFailure { Log.d(TAG, "Bevorzugter Dienst: ${it.message}") }
            }
        }
        if (!prefer) setServiceEnabled(activity, false)
    }

    private fun prefer(emulation: CardEmulation, activity: Activity, component: ComponentName): Boolean =
        runCatching { emulation.setPreferredService(activity, component) }
            .onFailure { Log.d(TAG, "Bevorzugter Dienst: ${it.message}") }
            .getOrDefault(false)

    /** Beim Start der App: Kontaktkarten-Dienst aus, falls er nach einem Ende des Prozesses noch an ist. */
    fun disableSharing(context: Context) = setServiceEnabled(context, false)

    private fun setServiceEnabled(context: Context, enabled: Boolean) {
        val pm = context.packageManager
        val component = ComponentName(context, ContactCardApduService::class.java)
        val wanted = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        runCatching {
            // Nur bei einer Änderung: Jede löst eine Paket-Änderung im System aus.
            if (pm.getComponentEnabledSetting(component) != wanted) pm.setComponentEnabledSetting(component, wanted, PackageManager.DONT_KILL_APP)
        }.onFailure { Log.w(TAG, "NFC-Dienst ${if (enabled) "an" else "aus"}: ${it.message}") }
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
