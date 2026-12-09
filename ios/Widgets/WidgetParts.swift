import MeshUpCore
import SwiftUI
import UIKit
import WidgetKit

/// Rundes Profilbild aus dem Schnappschuss – ohne Bild die Initialen in der Farbe des Schlüssels (wie Avatar in der App), Gruppen
/// ohne Bild mit Gruppensymbol. [ring]: neuer Status farbig, angesehener grau.
struct WidgetAvatar: View {
    let chat: WidgetSnapshot.Chat
    var size: CGFloat
    var ring = true

    var body: some View {
        content
            .frame(width: size, height: size)
            .clipShape(Circle())
            .padding(ring && chat.ring != 0 ? max(2, size * 0.07) : 0)
            .overlay {
                if ring && chat.ring != 0 {
                    Circle().strokeBorder(chat.ring == 1 ? AnyShapeStyle(Color.accentColor) : AnyShapeStyle(Color(.systemGray3)), lineWidth: max(2, size * 0.055))
                }
            }
            .accessibilityHidden(true)
    }

    @ViewBuilder
    private var content: some View {
        if let name = chat.avatar, let url = WidgetSnapshot.avatarURL(name), let image = UIImage(contentsOfFile: url.path) {
            Image(uiImage: image).resizable().scaledToFill()
        } else {
            let hue = Double(chat.id.utf8.reduce(0) { ($0 &* 31 &+ Int($1)) & 0xffff } % 360) / 360
            Circle()
                .fill(Color(hue: hue, saturation: 0.45, brightness: 0.8))
                .overlay {
                    if chat.group {
                        Image(systemName: "person.3.fill").font(.system(size: size * 0.32)).foregroundStyle(.white)
                    } else {
                        Text(WidgetText.initials(chat.title)).font(.system(size: size * 0.38, weight: .semibold)).foregroundStyle(.white)
                    }
                }
        }
    }
}

/// Zähler wie in der App: rund bei einer Ziffer, sonst eine Pille; über 99 „99+“.
struct UnreadBadge: View {
    let count: Int
    var font: Font = .caption2.bold()

    var body: some View {
        Text(count > 99 ? "99+" : "\(count)")
            .font(font)
            .monospacedDigit()
            .foregroundStyle(.white)
            .padding(.horizontal, count > 9 ? 6 : 0)
            .frame(minWidth: 20, minHeight: 20)
            .background(Capsule().fill(Color.accentColor))
            .accessibilityLabel(WidgetText.unreadLabel(count))
    }
}

/// Das App-Symbol (Chat-Widget ohne Chat, Kopf der Chat-Karte).
struct AppSymbol: View {
    var size: CGFloat

    var body: some View {
        Image("AppSymbol")
            .resizable()
            .scaledToFit()
            .frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: size * 0.22, style: .continuous))
            .accessibilityHidden(true)
    }
}

enum WidgetText {
    static func initials(_ name: String) -> String {
        let letters = name.split(separator: " ").prefix(2).compactMap(\.first).map { String($0) }.joined()
        return letters.isEmpty ? "?" : letters.uppercased()
    }

    /// Zeit wie in der Chatliste: heute die Uhrzeit, „Gestern“, in der letzten Woche der Wochentag, sonst das Datum.
    static func time(_ ms: Int64, now: Date = Date()) -> String {
        guard ms > 0 else { return "" }
        let date = Date(timeIntervalSince1970: Double(ms) / 1000)
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return date.formatted(date: .omitted, time: .shortened) }
        if calendar.isDateInYesterday(date) { return String(localized: "Gestern") }
        if let days = calendar.dateComponents([.day], from: date, to: now).day, days < 7 {
            return date.formatted(.dateTime.weekday(.wide))
        }
        return date.formatted(date: .numeric, time: .omitted)
    }

    /// Zweite Zeile eines Chats: die Vorschau der App bzw. – ohne Vorschauen – „N neue Nachrichten“ (WidgetTexts.preview).
    static func preview(_ chat: WidgetSnapshot.Chat, showPreviews: Bool) -> String {
        if showPreviews { return chat.preview }
        guard chat.unread > 0 else { return "" }
        return chat.unread == 1 ? String(localized: "1 neue Nachricht") : String(localized: "\(chat.unread) neue Nachrichten")
    }

    static func unreadLabel(_ count: Int) -> String {
        count == 1 ? String(localized: "1 ungelesen") : String(localized: "\(count) ungelesen")
    }
}

extension View {
    /// Hintergrund der Widgets (iOS 17: containerBackground ist Pflicht).
    func widgetBackground() -> some View {
        containerBackground(for: .widget) { Color("WidgetBackground") }
    }
}
