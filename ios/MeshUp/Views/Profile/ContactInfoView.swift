import MeshUpCore
import SwiftUI

/// Kontaktinfo (aus dem Chatkopf): Banner, großes Profilbild, Name, Info, laufende Status, Schlüssel und Sicherheitsnummer.
/// Bild und Info zeigt nur, was der Kontakt für uns freigegeben hat.
struct ContactInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let key: String
    let name: String
    let verified: Bool
    @State private var banner: UIImage?
    @State private var showSafety = false

    private var about: String { ProfileModel.shared.about(of: key) }
    private var stories: [Story] { StatusModel.shared.stories(of: key) }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    header
                    VStack(spacing: 4) {
                        Text(name).font(.title2.bold())
                        if model.isOnline(key) {
                            Text("verbunden").font(.subheadline).foregroundStyle(.secondary)
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .listRowSeparator(.hidden)
                }
                if !about.isEmpty {
                    Section("Info") {
                        Text(about).textSelection(.enabled)
                    }
                }
                if !stories.isEmpty {
                    Section {
                        Button {
                            dismiss()
                            // Der Betrachter liegt über allem (RootView) – erst öffnen, wenn dieses Blatt weg ist.
                            Task {
                                try? await Task.sleep(for: .milliseconds(450))
                                StatusModel.shared.open(author: key)
                            }
                        } label: {
                            Label("Status ansehen", systemImage: "circle.dashed")
                        }
                    }
                }
                // Feed des Kontakts (FeedProfileSection der App): Folgen, Antippen öffnet seine Beiträge.
                if FeedRules.validKey(key) && key != model.myKey {
                    Section { FeedContactRow(key: key) }
                }
                Section {
                    Button { showSafety = true } label: {
                        Label(verified ? "Sicherheitsnummer (bestätigt)" : "Sicherheitsnummer", systemImage: verified ? "checkmark.seal.fill" : "lock.shield")
                    }
                } footer: {
                    Text(key)
                        .font(.system(.caption2, design: .monospaced))
                        .textSelection(.enabled)
                }
            }
            .navigationTitle("Kontaktinfo")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } }
            }
            .sheet(isPresented: $showSafety) { SafetyNumberView(key: key, name: name) }
            .task(id: ProfileModel.shared.profiles[key]?.bannerHash) { banner = await ProfileModel.shared.banner(of: key) }
        }
    }

    private var header: some View {
        VStack(spacing: 0) {
            Group {
                if let banner {
                    Image(uiImage: banner).resizable().scaledToFill()
                } else {
                    Rectangle().fill(Color(.tertiarySystemFill))
                }
            }
            .frame(height: 120)
            .frame(maxWidth: .infinity)
            .clipped()
            AvatarView(key: key, name: name, size: 104, ring: StatusModel.shared.ring(for: key))
                .background(Circle().fill(Color(.systemBackground)).padding(-4))
                .offset(y: -52)
                .padding(.bottom, -52)
        }
        .listRowInsets(EdgeInsets())
        .accessibilityHidden(true)
    }
}
