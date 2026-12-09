import MeshUpCore
import SwiftUI

/// Schalter „Auch als WhatsApp-Status“ in den Status-Editoren (NetStatusToggle der App) – nur, wenn eine eigene Bridge Status
/// senden darf. Wer ihn dort sieht, bestimmt die Status-Privatsphäre des Netzes, nicht die MeshUp-Auswahl.
struct NetStatusToggle: View {
    @Binding var on: Bool
    @State private var nets = NetworksModel.shared

    var body: some View {
        if let name = nets.statusTargetName {
            VStack(alignment: .leading, spacing: 4) {
                Toggle(isOn: $on) {
                    Label(String(localized: "Auch als \(name)-Status"), systemImage: "circle.dashed")
                        .font(.subheadline.weight(.semibold))
                }
                .tint(.green)
                .accessibilityIdentifier("story.composer.alsoNet")
                if on {
                    Text("Wer ihn in \(name) sieht, bestimmt deine Status-Privatsphäre in \(name). Deine MeshUp-Auswahl gilt nur in MeshUp.")
                        .font(.caption)
                        .opacity(0.8)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(.black.opacity(0.35), in: RoundedRectangle(cornerRadius: 16))
            .padding(.horizontal)
        }
    }
}

/// Hinweise zu eigenen Status im Netz (nicht gesendet bzw. nicht gelöscht) im Status-Tab.
struct NetStatusAdditions: ViewModifier {
    @State private var nets = NetworksModel.shared

    func body(content: Content) -> some View {
        content.alert(String(localized: "Status im Netz"), isPresented: Binding(
            get: { !nets.statusProblems.isEmpty },
            set: { if !$0, !nets.statusProblems.isEmpty { nets.statusProblems.removeFirst() } }
        )) {
            Button("OK") {}
        } message: {
            if let p = nets.statusProblems.first { Text(NetworksModel.statusProblemText(p)) }
        }
    }
}

/// Einstellung „Status standardmäßig auch an WhatsApp“ (Verbundene Netze) – nur, wenn eine Bridge Status senden darf.
struct NetStatusDefaultSection: View {
    @State private var nets = NetworksModel.shared

    var body: some View {
        if let name = nets.statusTargetName {
            Section {
                Toggle(String(localized: "Status standardmäßig auch an \(name)"), isOn: $nets.statusDefault)
                    .accessibilityIdentifier("networks.statusDefault")
            } footer: {
                Text("Neue Status haben „Auch als \(name)-Status“ schon eingeschaltet. Wer sie dort sieht, bestimmt deine Status-Privatsphäre in \(name).")
            }
        }
    }
}
