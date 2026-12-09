import MeshUpCore
import SwiftUI

/// Einstellungen → Verknüpfte Geräte: was die iOS-App bei mehreren Geräten kann. Dieses iPhone ist immer das einzige Gerät
/// seines Kontos (Hauptgerät, mit eigener signierter Geräteliste); Kontakte mit mehreren Geräten erreicht es auf jedem Gerät
/// direkt, und ihre Zweitgeräte schreiben ihm direkt.
struct DevicesInfoView: View {
    @Environment(AppModel.self) private var model
    @State private var lists: [String: [ListedDevice]] = [:]

    var body: some View {
        Form {
            Section {
                Label("Dieses iPhone", systemImage: "iphone")
                Text("Dein Konto läuft nur auf diesem iPhone – es ist das Hauptgerät deines Kontos. Weitere Handys, Tablets oder einen Computer mit diesem Konto zu verknüpfen, geht in der iOS-App noch nicht; ein Umzug auf ein anderes Gerät geht mit „Konto übertragen“.")
                    .foregroundStyle(.secondary)
            } header: {
                Text("Handys und Tablets")
            }
            Section {
                Text("MeshUp am Computer und im Browser spiegelt ein Handy, das dafür ständig erreichbar sein muss. iOS hält im Hintergrund keine Verbindung offen – darum gibt es das für das iPhone nicht.")
                    .foregroundStyle(.secondary)
            } header: {
                Text("Computer")
            }
            Section {
                if lists.isEmpty {
                    Text("Keiner deiner Kontakte nutzt bekanntermaßen mehrere Geräte.").foregroundStyle(.secondary)
                }
                ForEach(lists.keys.sorted { model.name(of: $0) < model.name(of: $1) }, id: \.self) { key in
                    let devices = lists[key] ?? []
                    HStack(spacing: 12) {
                        AvatarView(key: key, name: model.name(of: key), size: 32)
                        Text(model.name(of: key))
                        Spacer()
                        Text(devicesText(devices)).foregroundStyle(.secondary)
                    }
                }
            } header: {
                Text("Kontakte mit mehreren Geräten")
            } footer: {
                Text("Nachrichten an sie gehen an jedes ihrer Geräte einzeln; ihre Zweitgeräte schreiben dir direkt. Die Gerätelisten sind vom Konto signiert und hier geprüft – ein entferntes Gerät schreibt nicht mehr in ihrem Namen.")
            }
        }
        .navigationTitle("Verknüpfte Geräte")
        .task { lists = (await model.messenger?.contactDeviceLists() ?? [:]).filter { $0.value.count > 1 } }
    }

    private func devicesText(_ devices: [ListedDevice]) -> String {
        let desktops = devices.filter(\.desktop).count
        let handhelds = devices.count - desktops
        if desktops == 0 { return String(localized: "\(handhelds) Geräte") }
        return String(localized: "\(handhelds) Handys/Tablets, \(desktops) Computer")
    }
}
