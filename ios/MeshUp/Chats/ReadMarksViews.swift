import MeshUpCore
import Observation
import SwiftUI

/// Leser je Nachricht des offenen Chats (Matrix-Gruppen, MeshUpCore/Networks/NetReadFaces.swift) – lädt mit dem offenen Chat
/// neu (ChatsModel.loadOpen).
@MainActor
@Observable
final class NetReadMarksModel {
    static let shared = NetReadMarksModel()

    private(set) var chat: String?
    private(set) var faces = [String: [NetReadFace]]()
    @ObservationIgnored private var avatarsAsked = Set<String>()

    func load(_ chat: String, _ m: Messenger) async {
        let loaded = await m.netReadFaces(chat: chat)
        if self.chat != chat { self.chat = chat }
        if loaded != faces { faces = loaded }
        // Auch die Bilder der Leser (wie am Absender), je Leser einmal nachgefragt.
        for key in Set(loaded.values.flatMap { $0.map(\.key) }) where avatarsAsked.insert(key).inserted {
            await m.ensureNetAvatar(key)
        }
    }

    func faces(_ ids: [String], chat: String) -> [NetReadFace] {
        guard self.chat == chat else { return [] }
        return NetReadMarkRules.faces(ids, in: faces)
    }
}

/// Wie bei Element: unter der Nachricht, bis zu der jemand gelesen hat, rechts die kleinen Profilbilder – der zuletzt Lesende
/// rechts obenauf, ab vier dahinter „+N“. Antippen zeigt alle ([ReadMarksSheet]).
struct NetReadMarksRow: View {
    let chat: String
    /// Nachricht bzw. alle Teile eines Albums.
    let ids: [String]
    @State private var model = NetReadMarksModel.shared
    @State private var showing = false

    var body: some View {
        let faces = model.faces(ids, chat: chat)
        if !faces.isEmpty {
            let more = NetReadMarkRules.overflow(faces.count)
            HStack(spacing: -5) {
                Spacer(minLength: 0)
                // Rechts der Neueste: von hinten nach vorn, damit er obenauf liegt.
                ForEach(Array(faces.prefix(NetReadMarkRules.maxFaces).reversed())) { f in
                    AvatarView(key: f.key, name: f.name, size: 18)
                        .padding(1)
                        .background(Circle().fill(Color(.secondarySystemBackground)))
                }
                if more > 0 {
                    Text(verbatim: "+\(more)")
                        .font(.system(size: 11, weight: .medium))
                        .lineLimit(1)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 1)
                        .background(Capsule().fill(Color(.secondarySystemBackground)))
                        .padding(.leading, 8)
                }
            }
            .padding(.horizontal, 12)
            .contentShape(Rectangle())
            .onTapGesture { showing = true }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(ReadMarksSheet.title(faces.count))
            .accessibilityHint(Text("Leser anzeigen"))
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { showing = true }
            .accessibilityIdentifier("message.readMarks")
            .sheet(isPresented: $showing) {
                ReadMarksSheet(faces: faces)
                    .presentationDetents([.medium, .large])
            }
        }
    }
}

/// „Gelesen von N Personen“: alle Leser mit Bild und Zeitpunkt, zuletzt gelesen zuerst.
struct ReadMarksSheet: View {
    @Environment(\.dismiss) private var dismiss
    let faces: [NetReadFace]

    static func title(_ n: Int) -> String {
        n == 1 ? String(localized: "Gelesen von 1 Person") : String(localized: "Gelesen von \(n) Personen")
    }

    var body: some View {
        NavigationStack {
            List(faces) { f in
                HStack(spacing: 14) {
                    AvatarView(key: f.key, name: f.name, size: 42)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: f.name).fontWeight(.medium).lineLimit(1)
                        Text(InfoTime.text(f.readAt)).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .accessibilityElement(children: .combine)
            }
            .navigationTitle(Self.title(faces.count))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
    }
}
