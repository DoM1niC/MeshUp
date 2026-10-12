package eu.threedns.meshup.devices

/**
 * „Mit anderem Konto verknüpfen“ (Einstellungen → Konto): Ein Handy, auf dem MeshUp schon mit einem eigenen Konto läuft,
 * soll weiteres Gerät eines anderen Kontos werden. Dafür muss das bisherige Konto von diesem Handy weg – so gründlich wie
 * bei einer Neuinstallation ([AccountReset]); nach dem Neustart zeigt die App gleich den QR-Code für das Hauptgerät des
 * anderen Kontos. Ob und wie das geht, entscheidet [decide] – reine Logik ohne Android.
 */
object Relink {
    enum class Kind {
        /** Hauptgerät ohne weitere Handys (Computer höchstens): Das Konto verschwindet von hier – ohne Backup ganz. */
        ALONE,

        /** Zweitgerät: erst beim Hauptgerät abmelden (wie „Abmelden“ unter Verknüpfte Geräte), dann löschen. */
        SECONDARY,

        /** Ersetztes Hauptgerät (ein anderes hat übernommen): Das Konto läuft dort weiter, hier wird nur gelöscht. */
        REPLACED,

        /**
         * Hauptgerät mit weiteren Handys oder Tablets: gesperrt. Ohne Hauptgerät könnten sie keine Geräte mehr hinzufügen
         * oder entfernen – erst eines davon zum Hauptgerät machen („Hauptgerät übertragen“) oder sie entfernen.
         */
        HAS_DEVICES,

        /** Kopplung oder Übertragung des Hauptgeräts läuft bzw. ist offen: erst abschließen. */
        BUSY,

        /** Ein Backup läuft gerade (etwa das eben empfohlene): erst fertig werden lassen, Zurücksetzen bräche es ab. */
        BACKUP_RUNNING,
    }

    /** [phones] = weitere Handys/Tablets des Kontos, [desktops] = verknüpfte Computer (verlieren die Verbindung). */
    data class Decision(val kind: Kind, val phones: Int = 0, val desktops: Int = 0) {
        /** Darf dieses Handy (nach Rückfrage) sein Konto löschen? */
        val allowed: Boolean get() = kind == Kind.ALONE || kind == Kind.SECONDARY || kind == Kind.REPLACED

        /** Erst beim Hauptgerät abmelden (PairingManager.leave), dann löschen. */
        val leaveFirst: Boolean get() = kind == Kind.SECONDARY

        /** Das Konto ist danach nirgends mehr – außer in einem Backup. */
        val lastDevice: Boolean get() = kind == Kind.ALONE
    }

    /**
     * [primary] = dieses Gerät hält den Kontoschlüssel, [self] = eigener Geräteschlüssel, [devices] = eigene Geräteliste (leer
     * bei einem Konto, das nie ein weiteres Gerät hatte), [replaced] = ein anderes Gerät ist inzwischen Hauptgerät,
     * [busy] = eine Kopplung oder Übertragung des Hauptgeräts läuft oder wartet noch auf das andere Gerät (Funktion busy),
     * [backupRunning] = ein Backup wird gerade geschrieben. Das grundsätzliche Hindernis kommt vor dem vorübergehenden.
     */
    fun decide(
        primary: Boolean,
        self: String,
        devices: List<ListedDevice>,
        replaced: Boolean,
        busy: Boolean,
        backupRunning: Boolean = false,
    ): Decision {
        // Ersetzt: Das Konto lebt auf dem neuen Hauptgerät – wie „Daten löschen“ im Hinweis dazu, nichts zu klären.
        if (replaced) return Decision(if (backupRunning) Kind.BACKUP_RUNNING else Kind.REPLACED)
        if (busy) return Decision(Kind.BUSY)
        val others = devices.filter { it.key != self }
        val phones = others.count { !it.desktop }
        val desktops = others.count { it.desktop }
        return when {
            primary && phones > 0 -> Decision(Kind.HAS_DEVICES, phones, desktops)
            backupRunning -> Decision(Kind.BACKUP_RUNNING)
            !primary -> Decision(Kind.SECONDARY)
            else -> Decision(Kind.ALONE, desktops = desktops)
        }
    }

    /**
     * Läuft gerade etwas, das ein Zurücksetzen mittendrin abbräche? Übertragung des Hauptgeräts (laufend, angeboten oder noch
     * unbestätigt), ein Rollenwechsel vor dem Neustart oder eine Kopplung (Gerät hinzufügen bzw. dieses verknüpfen).
     */
    fun busy(
        transfer: Boolean,
        offer: Boolean,
        pendingOutgoing: Boolean,
        pendingIncoming: Boolean,
        restartPending: Boolean,
        adding: Boolean,
        linking: Boolean,
    ): Boolean = transfer || offer || pendingOutgoing || pendingIncoming || restartPending || adding || linking
}
