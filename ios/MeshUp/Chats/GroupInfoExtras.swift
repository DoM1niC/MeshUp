import MeshUpCore
import SwiftUI

/// Schalter „Gruppenanrufe“ für Admins in der Gruppeninfo (GroupScreens der App, Format 3): aus gilt auch für Admins; in
/// Ankündigungsgruppen zunächst aus. Bis der neue Stand signiert und verteilt ist, zeigt der Schalter die gewählte Stellung.
struct GroupCallsToggle: View {
    let group: GroupInfo
    @State private var pending: Bool?

    var body: some View {
        Toggle(isOn: Binding(get: { pending ?? !group.callsOff }, set: { on in
            pending = on
            Task {
                await AppModel.shared.messenger?.setGroupCalls(group.id, allowed: on)
                await AppModel.shared.refresh()
                pending = nil
            }
        })) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Gruppenanrufe")
                Text("Alle in der Gruppe können Gruppenanrufe starten").font(.caption).foregroundStyle(.secondary)
            }
        }
        .accessibilityIdentifier("group.calls")
    }
}

/// Für Nicht-Admins: Gruppenanrufe sind von den Admins ausgeschaltet (statt nur am fehlenden Knopf).
struct GroupCallsOffInfo: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Label("Gruppenanrufe", systemImage: "phone.down")
            Text("Von den Admins ausgeschaltet").font(.caption).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("group.callsOff")
    }
}
