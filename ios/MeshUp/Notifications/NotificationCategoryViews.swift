import AudioToolbox
import MeshUpCore
import SwiftUI

/// Einstellungen → Benachrichtigungen → Einzelchats, Gruppenchats, Netze, Feed, Einladungen, Weitere Nachrichten, Anrufe
/// (NotificationsPage der App): an/aus und Ton je Art (mitgelieferte Töne, MeshUpCore NotificationTones) und „Benachrichtigungen bei Reaktionen“ je Art (nur auf diesem
/// Gerät; MeshUpCore ReactionNotifySettings).
struct NotificationCategorySections: View {
    @Environment(AppModel.self) private var model
    @State private var reactions = ReactionNotifySettings()

    var body: some View {
        Group {
            CategorySection(category: .direct, title: "Einzelchats") {
                reactionToggle(\.direct)
                    .accessibilityIdentifier("notifications.reactions.direct")
            }
            CategorySection(category: .groups, title: "Gruppenchats") {
                reactionToggle(\.groups)
                    .accessibilityIdentifier("notifications.reactions.groups")
            }
            if !NetworksModel.shared.bridges.isEmpty {
                CategorySection(category: .networks, title: "Netze (über Bridge)",
                                note: "Neue Nachrichten aus Netzen, die über deine Bridge verbunden sind") {}
            }
            CategorySection(category: .feed, title: "Feed", note: "Neue Follower, Kommentare und Reaktionen") {}
            CategorySection(category: .invites, title: "Einladungen", note: "Einladungen zu Communitys") {}
            Section("Weitere Nachrichten") {
                ToneRow(category: .reactions)
            }
            Section {
                ToneRow(category: .calls)
            } header: {
                Text("Anrufe")
            } footer: {
                Text("iOS spielt für Benachrichtigungen und Anrufe nur Töne, die MeshUp mitbringt.")
            }
        }
        .task { reactions = await model.messenger?.reactionNotifySettings ?? ReactionNotifySettings() }
    }

    private func reactionToggle(_ path: WritableKeyPath<ReactionNotifySettings, Bool>) -> some View {
        Toggle(isOn: Binding(get: { reactions[keyPath: path] }, set: { on in
            reactions[keyPath: path] = on
            let wanted = reactions
            Task { await model.messenger?.setReactionNotifySettings(wanted) }
        })) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Benachrichtigungen bei Reaktionen")
                Text("Benachrichtigungen bei Reaktionen auf von dir gesendete Nachrichten anzeigen")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }
}

/// Eine Art von Nachrichten: an/aus und ihr Ton (Benachrichtigungskanal der App), darunter Weiteres.
private struct CategorySection<More: View>: View {
    let category: ToneCategory
    let title: LocalizedStringKey
    var note: LocalizedStringKey?
    @ViewBuilder let more: More
    @State private var on = true

    var body: some View {
        Section {
            Toggle("Benachrichtigungen anzeigen", isOn: Binding(get: { on }, set: { value in
                on = value
                var tones = NotificationSounds.tones
                tones.setOn(category, value)
                tones.save(to: AppGroup.defaults)
            }))
            .accessibilityIdentifier("notifications.on.\(category.rawValue)")
            if on {
                ToneRow(category: category)
                more
            }
        } header: {
            Text(title)
        } footer: {
            if let note { Text(note) }
        }
        .onAppear { on = NotificationSounds.tones.isOn(category) }
    }
}

/// Zeile „Benachrichtigungston“ bzw. „Klingelton“ mit dem gewählten Ton; führt zur Auswahl.
private struct ToneRow: View {
    let category: ToneCategory
    @State private var tone = NotificationSounds.tones.tone(.direct)

    var body: some View {
        NavigationLink {
            TonePicker(category: category, tone: $tone)
        } label: {
            LabeledContent(title, value: ToneNames.summary(tone, category: category))
        }
        .accessibilityIdentifier("notifications.tone.\(category.rawValue)")
        .onAppear { tone = NotificationSounds.tones.tone(category) }
    }

    private var title: LocalizedStringKey {
        switch category {
        case .calls: return "Klingelton"
        case .reactions: return "Reaktionen"
        default: return "Benachrichtigungston"
        }
    }
}

private struct TonePicker: View {
    let category: ToneCategory
    @Binding var tone: String
    @State private var sound: SystemSoundID = 0

    var body: some View {
        List(NotificationTones.options(category), id: \.self) { option in
            Button {
                choose(option)
            } label: {
                HStack {
                    Text(ToneNames.name(option, category: category)).foregroundStyle(.primary)
                    Spacer()
                    if option == tone { Image(systemName: "checkmark").foregroundStyle(.tint) }
                }
            }
            .accessibilityAddTraits(option == tone ? .isSelected : [])
        }
        .navigationTitle(category == .calls ? "Klingelton" : "Benachrichtigungston")
        .navigationBarTitleDisplayMode(.inline)
        .onDisappear { stop() }
    }

    private func choose(_ option: String) {
        var tones = NotificationSounds.tones
        tones.set(category, option)
        tones.save(to: AppGroup.defaults)
        tone = tones.tone(category)
        if category == .calls { CallController.shared.ringtoneChanged() }
        play(tones.fileName(category))
    }

    /// Kurz anspielen (mit dem Stummschalter von iOS still).
    private func play(_ file: String?) {
        stop()
        guard let file, let url = Bundle.main.url(forResource: (file as NSString).deletingPathExtension, withExtension: NotificationTones.fileExtension) else { return }
        AudioServicesCreateSystemSoundID(url as CFURL, &sound)
        AudioServicesPlaySystemSound(sound)
    }

    private func stop() {
        if sound != 0 { AudioServicesDisposeSystemSoundID(sound) }
        sound = 0
    }
}

/// Namen der Töne.
enum ToneNames {
    static func name(_ tone: String, category: ToneCategory) -> String {
        switch tone {
        case NotificationTones.standard: return String(localized: "Standard (iOS)")
        case NotificationTones.silent: return String(localized: "Kein Ton")
        case "tone-glocke": return String(localized: "Glocke")
        case "tone-pling": return String(localized: "Pling")
        case "tone-tropfen": return String(localized: "Tropfen")
        case "tone-akkord": return String(localized: "Akkord")
        case "tone-zweiklang": return String(localized: "Zweiklang")
        case "ring-marimba": return String(localized: "Marimba")
        case "ring-klassisch": return String(localized: "Klassisch")
        case "ring-glocken": return String(localized: "Glocken")
        default: return tone
        }
    }

    /// „Ton: Glocke“, „Klingelton: Marimba“, „Kein Ton“ (notif_summary_tone, notif_summary_ringtone der App).
    static func summary(_ tone: String, category: ToneCategory) -> String {
        if tone == NotificationTones.silent { return name(tone, category: category) }
        let n = name(tone, category: category)
        return category == .calls ? String(localized: "Klingelton: \(n)") : String(localized: "Ton: \(n)")
    }
}
