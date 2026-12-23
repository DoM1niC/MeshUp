import MeshUpCore
import SwiftUI

/// Erster Start: Profilbild und Name wählen – daraus entsteht die eigene Identität (X25519, im Schlüsselbund) –, danach auf dem
/// iPhone einmal die Frage, ob Nummer und E-Mail verknüpft werden sollen (OnboardingScreen der App).
struct OnboardingView: View {
    @Environment(AppModel.self) private var model
    @State private var name = ""
    @State private var photo: UIImage?
    @State private var asking = false
    @State private var busy = false
    @State private var restoring = false
    @State private var moving = false
    @State private var linking = false

    var body: some View {
        // Ohne Fokus beim Öffnen (wie die App): Die Tastatur verdeckte sonst „Vom alten Handy übertragen“. Rollbar, damit mit
        // offener Tastatur auf kleinen Displays alles erreichbar bleibt.
        GeometryReader { geo in
            ScrollView {
                Group {
                    if asking {
                        DiscoveryStep(busy: busy) { create(link: $0) }
                            .transition(.move(edge: .trailing).combined(with: .opacity))
                    } else {
                        content
                    }
                }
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
            CroppedPhotoPicker(aspect: 1, title: String(localized: "Profilbild zuschneiden"), picked: { photo = $0 }) {
                Group {
                    if let photo {
                        Image(uiImage: photo).resizable().scaledToFill()
                    } else {
                        Image(systemName: "camera.fill").font(.system(size: 38)).foregroundStyle(MeshTheme.accent)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .background(MeshTheme.accent.opacity(0.15))
                    }
                }
                .frame(width: 112, height: 112)
                .clipShape(Circle())
                .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Profilbild wählen")
            .accessibilityIdentifier("onboarding.photo")
            .disabled(busy)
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
                    .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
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
            .prominentButton()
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
        guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !busy else { return }
        // Auf dem iPhone einmal fragen, ob die Nummer verknüpft werden soll (die App tut es mit SIM-Karte). UI-Tests prüfen stattdessen
        // die Karte in der Chatliste (Chats/DiscoveryPromptCard.swift).
        if UIDevice.current.userInterfaceIdiom == .phone, !UserDefaults.standard.bool(forKey: "MeshUpResetForTesting") {
            withAnimation { asking = true }
        } else {
            create(link: nil)
        }
    }

    private func create(link: (phone: String?, email: String?)?) {
        guard !busy else { return }
        busy = true
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        Task {
            var data: Data?
            if let photo { data = await Task.detached { ProfileImages.avatarJPEG(photo) }.value }
            await model.createIdentity(name: trimmed, photo: data, link: link)
        }
    }
}

/// „Telefonnummer verknüpfen?“ (LinkForm der App): Nummer und E-Mail, freiwillig – oder überspringen.
private struct DiscoveryStep: View {
    let busy: Bool
    let done: ((phone: String?, email: String?)) -> Void
    @State private var phone = ""
    @State private var email = ""

    private var normalizedPhone: String? { DiscoveryIds.normalizePhone(phone, countryIso: Locale.current.region?.identifier.lowercased()) }
    private var normalizedEmail: String? { DiscoveryIds.normalizeEmail(email) }
    private var phoneError: Bool { !phone.trimmingCharacters(in: .whitespaces).isEmpty && normalizedPhone == nil }
    private var emailError: Bool { !email.trimmingCharacters(in: .whitespaces).isEmpty && normalizedEmail == nil }

    var body: some View {
        VStack(spacing: 20) {
            Spacer()
            Image(systemName: "iphone.gen3.radiowaves.left.and.right").font(.system(size: 54)).foregroundStyle(MeshTheme.accent)
            VStack(spacing: 8) {
                Text("Telefonnummer verknüpfen?").font(.title.bold()).multilineTextAlignment(.center)
                Text("Wer deine Nummer oder E-Mail-Adresse im Adressbuch hat, findet dich so in MeshUp und kann dir eine Anfrage schicken. Nur zum Finden von Kontakten – der Mesh-Node speichert nur Prüfsummen, nie die Nummer selbst.")
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            VStack(alignment: .leading, spacing: 8) {
                field("Telefonnummer", text: $phone)
                    .keyboardType(.phonePad)
                    .textContentType(.telephoneNumber)
                    .accessibilityIdentifier("onboarding.phone")
                if phoneError {
                    Text("Keine gültige Telefonnummer. Wenn nötig mit Ländervorwahl (+49 …).").font(.footnote).foregroundStyle(.red)
                }
                field("E-Mail-Adresse (optional)", text: $email)
                    .keyboardType(.emailAddress)
                    .textContentType(.emailAddress)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("onboarding.email")
                if emailError { Text("Keine gültige E-Mail-Adresse.").font(.footnote).foregroundStyle(.red) }
            }
            Label("Nummer und Adresse bleiben auf diesem Handy. Der Mesh-Node bekommt nur langsame Prüfsummen und deinen MeshUp-Schlüssel – so findet dich, wer deine Nummer oder Adresse schon kennt. Ob die Nummer dir gehört, kann er nicht prüfen (keine SMS): Wer eine Nummer zuerst verknüpft, behält sie.", systemImage: "lock")
                .font(.footnote)
                .foregroundStyle(.secondary)
            Spacer()
            Button { done((normalizedPhone, normalizedEmail)) } label: {
                Group {
                    if busy { ProgressView() } else { Text("Verknüpfen") }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 6)
            }
            .prominentButton()
            .disabled(busy || phoneError || emailError || (normalizedPhone == nil && normalizedEmail == nil))
            .accessibilityIdentifier("onboarding.link.save")
            Button("Überspringen") { done((nil, nil)) }
                .disabled(busy)
                .accessibilityIdentifier("onboarding.skip")
        }
    }

    private func field(_ title: LocalizedStringKey, text: Binding<String>) -> some View {
        TextField(title, text: text)
            .padding(12)
            .background(.quaternary, in: RoundedRectangle(cornerRadius: 12))
    }
}
