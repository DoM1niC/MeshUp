import MeshUpCore
import SwiftUI

/// Einmalige Frage oben in der Chatliste (DiscoveryCard der App): „Telefonnummer verknüpfen?“, solange weder Nummer noch E-Mail
/// eingetragen sind. Beide Knöpfe beantworten die Frage – danach erscheint die Karte nicht mehr („Kontakte finden“ in den
/// Einstellungen bleibt). iOS verrät keine SIM-Karte: Die Karte erscheint statt dessen nur auf dem iPhone.
struct DiscoveryPromptCard: View {
    @AppStorage("chatlist.discoveryAsked") private var asked = false
    @State private var chats = ChatsModel.shared
    @State private var linking = false

    var body: some View {
        Group {
            if !asked && chats.discoveryUnlinked && UIDevice.current.userInterfaceIdiom == .phone {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(alignment: .top, spacing: 14) {
                        Image(systemName: "iphone")
                            .font(.title3)
                            .foregroundStyle(Color.accentColor)
                            .frame(width: 40, height: 40)
                            .background(Circle().fill(Color.accentColor.opacity(0.15)))
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Telefonnummer verknüpfen?").font(.headline)
                            Text("Damit dich Freunde, die deine Nummer haben, schneller finden. Der Mesh-Node speichert nur Prüfsummen.")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                    }
                    HStack(spacing: 8) {
                        Spacer()
                        Button("Nicht jetzt") { withAnimation { asked = true } }
                            .buttonStyle(.borderless)
                            .accessibilityIdentifier("discovery.later")
                        Button("Verknüpfen") {
                            linking = true
                        }
                        .buttonStyle(.borderedProminent)
                        .accessibilityIdentifier("discovery.link")
                    }
                }
                .padding(16)
                .background(RoundedRectangle(cornerRadius: 24).fill(Color(.secondarySystemBackground)))
                .listRowSeparator(.hidden)
                .listRowInsets(EdgeInsets(top: 4, leading: 12, bottom: 8, trailing: 12))
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("chats.discovery")
            }
        }
        .sheet(isPresented: $linking, onDismiss: { withAnimation { asked = true } }) {
            NavigationStack {
                FindContactsView()
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) { Button("Fertig") { linking = false } }
                    }
            }
        }
    }
}
