import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Konto und Daten: mehrere Geräte, Backup, Kontakte finden, Datenschutz: benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let deviceMigrations: [(name: String, statements: [String])] = [
        ("account-privacy-1", [
            // Gesperrte Chats (Privacy/ChatLock.swift) – auf diesem Gerät; Code und „ausblenden“ stehen in settings.
            "CREATE TABLE IF NOT EXISTS chat_locks(chat TEXT PRIMARY KEY, at INTEGER NOT NULL)",
        ]),
        ("account-devices-1", [
            // Geprüfte Gerätelisten von Kontakten (Devices/DeviceList.swift): Liste unverändert, wie empfangen.
            "CREATE TABLE IF NOT EXISTS device_lists(account TEXT PRIMARY KEY, version INTEGER NOT NULL, body BLOB NOT NULL, sig BLOB NOT NULL, at INTEGER NOT NULL)",
            // Wirksame Geräte je Konto – ein Schlüssel gehört höchstens zu einem Konto.
            "CREATE TABLE IF NOT EXISTS listed_devices(key TEXT PRIMARY KEY, account TEXT NOT NULL, kind INTEGER NOT NULL, flags INTEGER NOT NULL, added_at INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS listed_devices_account ON listed_devices(account)",
            // Dauerhaft gesperrte Geräteschlüssel (auch wenn sie aus den letzten 32 Widerrufen fallen).
            "CREATE TABLE IF NOT EXISTS revoked_devices(key TEXT PRIMARY KEY, account TEXT NOT NULL, at INTEGER NOT NULL)",
        ]),
        ("account-devices-2", [
            // Widerrufe je Konto und Schlüssel wie revoked_devices der App; was_device = war ein Gerät dieses Kontos (nur dann
            // gehört der Schlüssel ihm – ein bloß genannter Widerruf macht ihn nicht zum Gerät des Kontos).
            "CREATE TABLE IF NOT EXISTS device_revocations(account TEXT NOT NULL, key TEXT NOT NULL, at INTEGER NOT NULL, was_device INTEGER NOT NULL, PRIMARY KEY(account, key))",
            "INSERT OR IGNORE INTO device_revocations(account, key, at, was_device) SELECT account, key, at, 1 FROM revoked_devices",
            // Welche Version der eigenen Liste ein Kontakt hat (device_list_shares): verschickt mit Umschlag, bestätigt.
            "CREATE TABLE IF NOT EXISTS device_list_shares(account TEXT PRIMARY KEY, sent_version INTEGER NOT NULL, envelope_id TEXT, acked_version INTEGER NOT NULL)",
            // Je Gerät eines Kontakts (bzw. eigenes Gerät): Nodes, Postfächer, Push-Adresse und Fähigkeiten aus seiner Hülle.
            "CREATE TABLE IF NOT EXISTS device_hints(key TEXT PRIMARY KEY, account TEXT NOT NULL, nodes TEXT NOT NULL DEFAULT '', mailboxes BLOB, push TEXT, features INTEGER NOT NULL DEFAULT 0, at INTEGER NOT NULL)",
        ]),
        ("account-devices-3", [
            // Abgleich eigener Geräte (Devices/Store+OwnSync.swift): logische Uhr je abgeglichenem Wert (own_clocks der App).
            "CREATE TABLE IF NOT EXISTS own_clocks(item TEXT PRIMARY KEY, at INTEGER NOT NULL)",
            // Zustand einer Nachricht, die hier noch fehlt (gelesen, geöffnet, für mich gelöscht, Häkchen je Empfänger).
            "CREATE TABLE IF NOT EXISTS own_pending(message_id TEXT NOT NULL, kind INTEGER NOT NULL, recipient TEXT NOT NULL DEFAULT '', at INTEGER NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY(message_id, kind, recipient))",
            // Weitergaben des Hauptgeräts an ältere Gegenüber im Namen eines Zweitgeräts (Häkchen zurück ans Zweitgerät).
            "CREATE TABLE IF NOT EXISTS own_relays(envelope_id TEXT PRIMARY KEY, recipient TEXT NOT NULL, message_id TEXT, origin TEXT NOT NULL, created_at INTEGER NOT NULL)",
            // Zeit der letzten Bearbeitung je Nachricht (Zustand im Lückenfüller wie MessageEntity.editedAt der App).
            "CREATE TABLE IF NOT EXISTS own_edits(message_id TEXT PRIMARY KEY, at INTEGER NOT NULL)",
        ]),
        ("account-devices-pair-1", [
            // Zweitgerät (Devices/Pairing/Store+PairMissing.swift): Fotos nur als Vorschau bzw. Sprachnachrichten ohne Ton aus der
            // Kopplungsdatei – „Fotos in voller Größe laden“ holt sie vom Hauptgerät (MediaFetch der App). unavailable_* = das
            // gefragte Gerät hatte sie nicht (UnavailableMedia der App).
            "CREATE TABLE IF NOT EXISTS pair_missing(chat TEXT NOT NULL, id TEXT NOT NULL, kind INTEGER NOT NULL, at INTEGER NOT NULL, unavailable_device TEXT, unavailable_since INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(chat, id))",
            "CREATE INDEX IF NOT EXISTS pair_missing_id ON pair_missing(id)",
        ]),
        ("account-devices-pair-2", [
            // Zweitgerät (Devices/Pairing/Messenger+RelayWait.swift): Umschlag [envelope_id] ans Hauptgerät soll [recipient] (ältere
            // Version) erreichen – bis das Hauptgerät ihn abgeholt hat, „wartet auf dein Hauptgerät“ (own_relays mit origin = null
            // in der App). [chat]/[message_id] = die Nachricht dazu.
            "CREATE TABLE IF NOT EXISTS own_relay_waits(envelope_id TEXT NOT NULL, recipient TEXT NOT NULL, chat TEXT NOT NULL, message_id TEXT NOT NULL, expires_at INTEGER NOT NULL, PRIMARY KEY(envelope_id, recipient))",
            "CREATE INDEX IF NOT EXISTS own_relay_waits_message ON own_relay_waits(chat, message_id)",
        ]),
    ]
}
