import SwiftUI

/// Sicherheitsnummer mit einem Kontakt: 60 Ziffern in 12 Fünfergruppen, auf beiden Geräten gleich (auch in der Android-App).
/// Stimmt sie beim Vergleich (nebeneinander oder am Telefon), sitzt niemand dazwischen.
struct SafetyNumberView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let key: String
    let name: String
    @State private var groups: [String] = []

    var body: some View {
        NavigationStack {
            VStack(spacing: 24) {
                Image(systemName: "lock.shield.fill")
                    .font(.system(size: 48))
                    .foregroundStyle(.tint)
                Text("Vergleicht diese Nummer mit der in der App von \(name). Stimmt sie überein, ist eure Verbindung Ende-zu-Ende geschützt.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 4), spacing: 14) {
                    ForEach(Array(groups.enumerated()), id: \.offset) { _, g in
                        Text(g).font(.system(.title3, design: .monospaced))
                    }
                }
                .padding()
                .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 16))
                .accessibilityElement(children: .combine)
                Button {
                    Task {
                        await model.markVerified(key)
                        dismiss()
                    }
                } label: {
                    Label("Als bestätigt markieren", systemImage: "checkmark.seal")
                }
                .buttonStyle(.borderedProminent)
                Spacer()
            }
            .padding(24)
            .navigationTitle("Sicherheitsnummer")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Fertig") { dismiss() }
                }
            }
            .task { groups = await model.safetyNumber(with: key) }
        }
    }
}
