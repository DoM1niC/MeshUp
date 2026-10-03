package eu.threedns.meshup.discovery

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.util.Locale

/** SIM-Karte und eigene Nummer – nur gelesen, wenn der Nutzer die Nummer verknüpfen will. */
object PhoneInfo {
    /** Ist eine SIM-Karte eingelegt und bereit? Braucht keine Berechtigung. */
    fun simReady(context: Context): Boolean = runCatching {
        context.getSystemService(TelephonyManager::class.java)?.simState == TelephonyManager.SIM_STATE_READY
    }.getOrDefault(false)

    /** Land für Nummern ohne Vorwahl: SIM, sonst Mobilfunknetz, sonst Spracheinstellung („de“). */
    fun countryIso(context: Context): String? {
        val tm = context.getSystemService(TelephonyManager::class.java)
        return listOf(
            runCatching { tm?.simCountryIso }.getOrNull(),
            runCatching { tm?.networkCountryIso }.getOrNull(),
            Locale.getDefault().country,
        ).firstNotNullOfOrNull { it?.trim()?.lowercase(Locale.ROOT)?.takeIf { iso -> iso.length == 2 } }
    }

    /** Androids Formatierer (libphonenumber im System): E.164 oder null, wenn die Nummer nicht gültig ist. */
    fun e164(number: String, countryIso: String): String? = PhoneNumberUtils.formatNumberToE164(number, countryIso)

    /** Eingegebene oder gelesene Nummer → E.164, oder null. */
    fun normalize(context: Context, raw: String): String? = DiscoveryIds.normalizePhone(raw, countryIso(context), ::e164)

    fun canReadNumber(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_NUMBERS) == PackageManager.PERMISSION_GRANTED

    fun canReadContacts(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /**
     * Nummer der SIM-Karte in E.164 – null ohne Berechtigung oder wenn der Anbieter sie nicht auf der
     * Karte hinterlegt hat (häufig). Ab Android 13 über SubscriptionManager, davor getLine1Number.
     */
    @SuppressLint("MissingPermission")
    fun simNumber(context: Context): String? {
        if (!canReadNumber(context)) return null
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return null
        val raw = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val sm = context.getSystemService(SubscriptionManager::class.java)
                listOf(
                    SubscriptionManager.getDefaultSubscriptionId(),
                    SubscriptionManager.getDefaultVoiceSubscriptionId(),
                    SubscriptionManager.getDefaultDataSubscriptionId(),
                ).filter { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }.distinct()
                    .firstNotNullOfOrNull { id -> runCatching { sm?.getPhoneNumber(id) }.getOrNull()?.takeIf { it.isNotBlank() } }
                    ?: line1(tm)
            } else {
                line1(tm)
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return normalize(context, raw)
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission", "HardwareIds")
    private fun line1(tm: TelephonyManager): String? = tm.line1Number
}

/** Liest das Adressbuch (Name, Telefonnummern, E-Mail-Adressen) – nur mit READ_CONTACTS und auf Wunsch. */
object AddressBook {
    fun read(context: Context): List<AddressEntry> {
        if (!PhoneInfo.canReadContacts(context)) return emptyList()
        val phoneType = ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
        val emailType = ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE
        val names = LinkedHashMap<Long, String>()
        val phones = HashMap<Long, MutableList<String>>()
        val emails = HashMap<Long, MutableList<String>>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Data.DISPLAY_NAME_PRIMARY,
                ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1,
            ),
            "${ContactsContract.Data.MIMETYPE} IN (?, ?)",
            arrayOf(phoneType, emailType),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val value = c.getString(3)?.trim().orEmpty()
                if (value.isEmpty()) continue
                names.getOrPut(id) { c.getString(1)?.trim().orEmpty() }
                when (c.getString(2)) {
                    phoneType -> phones.getOrPut(id) { mutableListOf() } += value
                    emailType -> emails.getOrPut(id) { mutableListOf() } += value
                }
            }
        }
        return names.map { (id, name) -> AddressEntry(name, phones[id].orEmpty(), emails[id].orEmpty()) }
    }
}
