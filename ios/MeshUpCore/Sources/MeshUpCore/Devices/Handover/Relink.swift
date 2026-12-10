import Foundation

/// „Mit anderem Konto verknüpfen“ (Einstellungen → Konto, devices/Relink.kt der App): Ein Gerät, auf dem MeshUp schon mit einem
/// eigenen Konto läuft, soll weiteres Gerät eines anderen Kontos werden. Dafür muss das bisherige Konto von hier weg – so
/// gründlich wie bei einer Neuinstallation (AccountReset); danach zeigt die App gleich den QR-Code für das Hauptgerät des
/// anderen Kontos. Ob und wie das geht, entscheidet [decide].
public enum Relink {
    public enum Kind: Sendable, Equatable {
        /// Hauptgerät ohne weitere Handys (Computer höchstens): Das Konto verschwindet von hier – ohne Backup ganz.
        case alone
        /// Zweitgerät: erst beim Hauptgerät abmelden (wie „Abmelden“ unter Verknüpfte Geräte), dann löschen.
        case secondary
        /// Ersetztes Hauptgerät (ein anderes hat übernommen): Das Konto läuft dort weiter, hier wird nur gelöscht.
        case replaced
        /// Hauptgerät mit weiteren Handys oder Tablets: gesperrt – erst eines davon zum Hauptgerät machen oder sie entfernen.
        case hasDevices
        /// Kopplung oder Übertragung des Hauptgeräts läuft bzw. ist offen: erst abschließen.
        case busy
        /// Ein Backup läuft gerade: erst fertig werden lassen, Zurücksetzen bräche es ab.
        case backupRunning
    }

    /// [phones] = weitere Handys/Tablets des Kontos, [desktops] = verknüpfte Computer (verlieren die Verbindung).
    public struct Decision: Sendable, Equatable {
        public var kind: Kind
        public var phones = 0
        public var desktops = 0

        public init(_ kind: Kind, phones: Int = 0, desktops: Int = 0) {
            self.kind = kind
            self.phones = phones
            self.desktops = desktops
        }

        /// Darf dieses Gerät (nach Rückfrage) sein Konto löschen?
        public var allowed: Bool { kind == .alone || kind == .secondary || kind == .replaced }
        /// Erst beim Hauptgerät abmelden, dann löschen.
        public var leaveFirst: Bool { kind == .secondary }
        /// Das Konto ist danach nirgends mehr – außer in einem Backup.
        public var lastDevice: Bool { kind == .alone }
    }

    /// [primary] = dieses Gerät hält den Kontoschlüssel, [this] = eigener Geräteschlüssel, [devices] = eigene Geräteliste (leer
    /// bei einem Konto, das nie ein weiteres Gerät hatte), [replaced] = ein anderes Gerät ist inzwischen Hauptgerät, [busy] =
    /// Kopplung oder Übertragung läuft bzw. ist offen, [backupRunning] = ein Backup wird gerade geschrieben. Das grundsätzliche
    /// Hindernis kommt vor dem vorübergehenden.
    public static func decide(primary: Bool, this: String, devices: [ListedDevice], replaced: Bool, busy: Bool,
                              backupRunning: Bool = false) -> Decision {
        // Ersetzt: Das Konto lebt auf dem neuen Hauptgerät – wie „Daten löschen“ im Hinweis dazu, nichts zu klären.
        if replaced { return Decision(backupRunning ? .backupRunning : .replaced) }
        if busy { return Decision(.busy) }
        let others = devices.filter { $0.key != this }
        let phones = others.filter { !$0.desktop }.count
        let desktops = others.filter(\.desktop).count
        if primary && phones > 0 { return Decision(.hasDevices, phones: phones, desktops: desktops) }
        if backupRunning { return Decision(.backupRunning) }
        if !primary { return Decision(.secondary) }
        return Decision(.alone, desktops: desktops)
    }

    /// Läuft gerade etwas, das ein Zurücksetzen mittendrin abbräche? Übertragung (laufend, angeboten oder unbestätigt), ein
    /// Rollenwechsel vor dem Neustart oder eine Kopplung (Gerät hinzufügen bzw. dieses verknüpfen).
    public static func busy(transfer: Bool, offer: Bool, pendingOutgoing: Bool, pendingIncoming: Bool, restartPending: Bool,
                            adding: Bool, linking: Bool) -> Bool {
        transfer || offer || pendingOutgoing || pendingIncoming || restartPending || adding || linking
    }
}
