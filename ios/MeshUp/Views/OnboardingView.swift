import SwiftUI

/// Erster Start: Profilname wählen – daraus entsteht die eigene Identität (X25519, im Schlüsselbund).
struct OnboardingView: View {
    @Environment(AppModel.self) private var model
    @State private var name = ""
    @State private var busy = false
    @State private var restoring = false
    @State private var moving = false
    @State private var linking = false

    var body: some View {
        // Ohne Fokus beim Öffnen (wie die App): Die Tastatur verdeckte sonst „Vom alten Handy übertragen“. Rollbar, damit mit
        // offener Tastatur auf kleinen Displays alles erreichbar bleibt.
        GeometryReader { geo in
            ScrollView {
                content
                    .padding(24)
                    .frame(maxWidth: .infinity, minHeight: geo.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
        }
        .sheet(isPresented: $restoring) { RestoreBackupView() }
        .sheet(isPresented: $moving) { MoveInView() }
        .sheet(isPresented: $linking) { LinkAccountView() }
        // Nach „Mit anderem Konto verknüpfen“ gleich den QR-Code (Account/RelinkView.swift).
        .task {
            guard HandoverModel.linkAfterReset else { return }
            HandoverModel.linkAfterReset = false
            // Erst wenn die Blätter des gelöschten Kontos verschwunden sind – sonst zeigt iOS das neue nicht.
            try? await Task.sleep(nanoseconds: 800_000_000)
            linking = true
        }
    }

    private var content: some View {
        VStack(spacing: 24) {
            Spacer()
            Image(systemName: "bubble.left.and.text.bubble.right.fill")
                .font(.system(size: 64))
                .foregroundStyle(.tint)
            VStack(spacing: 8) {
                Text("Willkommen bei MeshUp")
                    .font(.largeTitle.bold())
                    .multilineTextAlignment(.center)
                Text("Direkt von Gerät zu Gerät, Ende-zu-Ende-verschlüsselt, ganz ohne Server und ohne Telefonnummer.")
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            VStack(alignment: .leading, spacing: 8) {
                Text("Wie sollen dich deine Kontakte sehen?")
                    .font(.headline)
                TextField("Dein Name", text: $name)
                    .textContentType(.name)
                    .submitLabel(.done)
                    .accessibilityIdentifier("onboarding.name")
                    .padding(12)
                    .background(.quaternary, in: RoundedRectangle(cornerRadius: 12))
                    .onSubmit(start)
                Text("Der Name steht in deiner Kontaktkarte. Deine Identität ist ein Schlüssel, der nur auf diesem Gerät liegt.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            Spacer()
            Button(action: start) {
                Group {
                    if busy { ProgressView() } else { Text("Los geht's") }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 6)
            }
            .buttonStyle(.borderedProminent)
            .accessibilityIdentifier("onboarding.start")
            .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty || busy)
            // Konto und Daten: Backup von iPhone oder Android (Account/BackupViews.swift).
            Button("Backup wiederherstellen") { restoring = true }
                .accessibilityIdentifier("onboarding.restore")
                .disabled(busy)
            // Konto umziehen: direkt vom alten Handy (Account/MoveInView.swift).
            Button("Vom alten Handy übertragen") { moving = true }
                .accessibilityIdentifier("onboarding.move")
                .disabled(busy)
            // Weiteres Gerät eines Kontos (Zweitgerät): vom Hauptgerät koppeln (Account/LinkAccountView.swift).
            Button("Mit bestehendem Konto verknüpfen") { linking = true }
                .accessibilityIdentifier("onboarding.link")
                .disabled(busy)
        }
    }

    private func start() {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !busy else { return }
        busy = true
        Task { await model.createIdentity(name: trimmed) }
    }
}
