import Foundation

/// Was von der Android-App mitkommt und was nicht – ein Weg im Kern (AndroidMoveImport),
/// darum an einer Stelle: für das Backup (BackupViews) und den direkten Umzug (MoveInView). Ändert sich dort etwas
/// (RoomCoverage), gehört es auch hierher.
enum AndroidTakeoverText {
    /// Backup der Android-App.
    static var backup: String {
        String(localized: "Aus dem Android-Backup kommt dein ganzes Konto: Kontakte, Chats und Gruppen – auch anonyme –, Communitys, verbundene Netze, Status, Feed, Geplantes, Anrufe, Sticker, Chatlisten, Hintergründe und Notfallkontakte.")
            + "\n\n" + settings
    }

    /// Nach einem Backup kann das alte Handy noch laufen (nach einem Umzug nicht).
    static var oldPhone: String {
        String(localized: "Verwende das Konto danach nur noch hier, nicht mehr auf dem alten Handy. Geplantes, das seit dem Backup fällig war, sendet MeshUp nicht von selbst.")
    }

    /// Umzug vom Android-Handy hierher.
    static var move: String {
        String(localized: "Vom Android-Handy kommt dein ganzes Konto: Kontakte, Chats und Gruppen – auch anonyme –, Communitys, verbundene Netze, Status, Feed, Geplantes, Anrufe, Sticker, Chatlisten, Hintergründe und Notfallkontakte.")
            + "\n\n" + settings
    }

    private static var settings: String {
        String(localized: "Neu einrichten musst du Benachrichtigungen, Design, eigene Nodes, App-Sperre, den Geheimcode für gesperrte Chats und „Kontakte finden“. Ein laufender Live-Standort oder Notruf endet.")
    }
}
