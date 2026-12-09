import MeshUpCore
import SwiftUI

/// Anruf- und Funk-Knöpfe oben im Chat (ChatScreen.kt, actions): Einzelchat Video, Sprache und Funk; Gruppe „Gruppenanruf“
/// (wenn ich Mitglied bin, Anrufe erlaubt sind und jemand anrufbar ist) und Funk; Netz-Chat „Über WhatsApp anrufen“ bzw.
/// „Videoanruf über WhatsApp“, wo die eigene Bridge und der Chat es können. Einzel- und Netzanrufe fragen vorher
/// „Anna anrufen?“ – ein versehentliches Antippen klingelt so nicht gleich beim Gegenüber. [menu] (⋮ des Chats) steht immer
/// dahinter und trägt Rückfrage, Blatt und Abfrage – die Knöpfe davor gibt es nicht in jedem Chat.
struct CallToolbarButtons<Menu: View>: View {
    let chat: String
    let title: String
    @ViewBuilder let menu: Menu

    @State private var calls = CallController.shared
    @State private var radio = RadioController.shared
    @State private var available = Availability()
    @State private var confirmVideo: Bool?
    @State private var startingGroup = false

    private struct Availability: Equatable {
        var direct = false
        var group = false
        var radio = false
        var net = false
        var netVideo = false
        var netLabel = ""
    }

    var body: some View {
        if available.radio { RadioToolbarButton(chat: chat) }
        if chat.isNetChat {
            if available.netVideo {
                Button { confirmVideo = true } label: { Image(systemName: "video") }
                    .accessibilityLabel("Videoanruf über \(available.netLabel)")
            }
            if available.net {
                Button { confirmVideo = false } label: { Image(systemName: "phone") }
                    .accessibilityLabel("Über \(available.netLabel) anrufen")
            }
        } else if !chat.isMeshKey {
            // Gruppe (ID ist eine UUID).
            if available.group {
                Button { startingGroup = true } label: { Image(systemName: "phone.badge.plus") }
                    .accessibilityLabel("Gruppenanruf")
                    .accessibilityIdentifier("chat.groupCall")
            }
        } else if available.direct {
            Button { confirmVideo = true } label: { Image(systemName: "video") }
                .accessibilityLabel("Videoanruf")
            Button { confirmVideo = false } label: { Image(systemName: "phone") }
                .accessibilityLabel("Sprachanruf")
        }
        menu
            .confirmationDialog("\(title) anrufen?", isPresented: confirming, titleVisibility: .visible, presenting: confirmVideo) { video in
                Button("Anrufen") {
                    confirmVideo = nil
                    Task { await calls.start(chat, video: video) }
                }
                Button("Abbrechen", role: .cancel) { confirmVideo = nil }
            } message: { video in
                Text(video ? "Videoanruf starten." : "Sprachanruf starten.")
            }
            .sheet(isPresented: $startingGroup) { GroupCallStartSheet(groupId: chat) }
            .task(id: "\(chat)|\(radio.enabled)") { await refresh() }
    }

    private var confirming: Binding<Bool> {
        Binding(get: { confirmVideo != nil }, set: { if !$0 { confirmVideo = nil } })
    }

    /// Was in diesem Chat geht – beim Öffnen und wenn das Funkgerät ein- oder ausgeschaltet wird.
    private func refresh() async {
        guard let m = AppModel.shared.messenger else { return }
        var a = Availability()
        a.radio = await m.radioAvailableIn(chat)
        if chat.isNetChat {
            a.net = await m.netCallable(chat)
            a.netVideo = await m.netVideoCallable(chat)
            a.netLabel = await m.netCallLabel(chat)
        } else if chat.isMeshKey {
            // Die eigene Bridge selbst ist kein Gesprächspartner (CallStartError.bridgeContact).
            a.direct = chat != m.myKey && m.store.netBridge(chat)?.paired != true
        } else {
            a.group = await m.groupCallsAvailable(chat)
        }
        available = a
    }
}
