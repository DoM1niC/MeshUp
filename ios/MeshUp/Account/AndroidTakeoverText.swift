import Foundation

/// Was von der Android-App mitkommt und was nicht – derselbe Weg im Kern (AndroidMoveImport), darum an einer Stelle: für das Backup
/// (BackupViews) und den direkten Umzug (MoveInView).
enum AndroidTakeoverText {
    static var backup: String {
        String(localized: "Aus dem Android-Backup kommen Kontakte, Chats, Gruppen, Broadcast-Listen, Anrufliste, Sticker, Chatlisten und Feed mit – Status, anonyme Gruppen und Netz-Chats nicht.")
    }

    static var move: String {
        String(localized: "Vom Android-Handy kommen Kontakte, Chats, Gruppen, Broadcast-Listen, Anrufliste, Sticker, Chatlisten und Feed mit – Status, anonyme Gruppen und Netz-Chats nicht.")
    }
}
