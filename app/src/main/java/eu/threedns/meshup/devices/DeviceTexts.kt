package eu.threedns.meshup.devices

import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.mesh.protocol.DeviceKind

/** Texte zu Gerätelisten. */
object DeviceTexts {
    /**
     * „1 Handy“, „2 Handys, 1 Computer“ … – Handys, Tablets, Computer in dieser Reihenfolge, nur was es gibt.
     * Unbekannte Arten (spätere Versionen) zählen wie Handys. Leer bei einer leeren Liste.
     */
    fun summary(devices: List<ListedDevice>, texts: TextSource = AppTexts): String {
        val tablets = devices.count { it.kind == DeviceKind.TABLET }
        val computers = devices.count { it.kind == DeviceKind.DESKTOP }
        val phones = devices.size - tablets - computers
        return listOfNotNull(
            phones.takeIf { it > 0 }?.let { texts.plural(R.plurals.devices_phones, it, it) },
            tablets.takeIf { it > 0 }?.let { texts.plural(R.plurals.devices_tablets, it, it) },
            computers.takeIf { it > 0 }?.let { texts.plural(R.plurals.devices_computers, it, it) },
        ).joinToString(", ")
    }
}
