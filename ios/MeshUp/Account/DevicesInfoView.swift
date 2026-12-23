import MeshUpCore
import SwiftUI

/// Einstellungen → Verknüpfte Geräte: die eigenen Geräte – umbenennen (nur hier), „Abgleich jetzt“ (Lückenfüller mit einem
/// verbundenen Gerät); am Hauptgerät (signiert die Geräteliste) „Gerät hinzufügen“ (Account/PairAddView.swift) und entfernen
/// (neue Liste mit Widerruf), an einem Zweitgerät das Hauptgerät, „Fotos in voller Größe laden“ und „Abmelden“. Dazu, was die
/// iOS-App mit Kontakten mit mehreren Geräten tut.
struct DevicesInfoView: View {
    @Environment(AppModel.self) private var model
    @State private var lists: [String: [ListedDevice]] = [:]
    @State private var own: [Messenger.OwnDevice] = []
    @State private var primary = true
    @State private var renaming: Messenger.OwnDevice?
    @State private var newName = ""
    @State private var removing: Messenger.OwnDevice?
    @State private var notice: String?
    /// Angetipptes Gerät: Einzelheiten (DeviceSheet der App).
    @State private var shown: Messenger.OwnDevice?
    @State private var leaveAsked = false
    @State private var leaveUnconfirmed = false
    @State private var pair = PairModel.shared
    /// Fehlende Fotos und Sprachnachrichten in voller Größe (Account/FetchMediaSection.swift).
    @State private var fetchMedia = FetchMediaState()

    var body: some View {
        Form {
            Section {
                ForEach(own) { device in
                    deviceRow(device)
                }
            } header: {
                Text("Handys und Tablets")
            } footer: {
                if !primary {
                    Text("Dieses Gerät ist ein Zweitgerät deines Kontos. Weitere Geräte fügst du am Hauptgerät hinzu. Was ältere Versionen von MeshUp nur dem Hauptgerät schicken, reicht es hierher weiter; was du an sie schreibst, geht über das Hauptgerät.")
                } else {
                    Text(own.count > 1
                         ? "Nachrichten, Gelesen, Kontakte, Chats, Einstellungen und Anrufliste gleichen sich zwischen deinen Geräten ab. Was nur dieses iPhone erreicht, reicht es an die anderen weiter; verbundene Geräte füllen Lücken (bis 90 Tage) selbst."
                         : "Dein Konto läuft nur auf diesem iPhone – es ist das Hauptgerät deines Kontos. Ein Umzug auf ein anderes Gerät geht mit „Konto übertragen“.")
                }
            }
            // Hauptgerät übertragen, übernehmen, ersetzt (Account/HandoverViews.swift).
            HandoverDevicesSection(own: own)
            if primary {
                Section {
                    NavigationLink {
                        PairAddView()
                    } label: {
                        Label("Gerät hinzufügen", systemImage: "plus.circle")
                    }
                    .accessibilityIdentifier("devices.add")
                } footer: {
                    Text("Neues iPhone oder iPad: Dort MeshUp installieren, bei der Einrichtung „Mit bestehendem Konto verknüpfen“ wählen und den angezeigten QR-Code mit „Gerät hinzufügen“ scannen.")
                }
            } else {
                // Fotos und Sprachnachrichten in voller Größe vom Hauptgerät laden (Account/FetchMediaSection.swift).
                FetchMediaSection(state: fetchMedia)
                Section {
                    Button(role: .destructive) {
                        leaveAsked = true
                    } label: {
                        if pair.leaving {
                            HStack { ProgressView(); Text("Melde beim Hauptgerät ab …") }
                        } else {
                            Label("Abmelden", systemImage: "rectangle.portrait.and.arrow.right")
                        }
                    }
                    .disabled(pair.leaving)
                    .accessibilityIdentifier("devices.leave")
                }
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
        .modifier(FetchMediaWatch(state: fetchMedia, active: !primary))
        .navigationTitle("Verknüpfte Geräte")
        .sheet(item: $shown) { device in details(device) }
        .task { await reload() }
        .refreshable { await reload() }
        .alert("Gerät umbenennen", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("Name", text: $newName)
            Button("Abbrechen", role: .cancel) { renaming = nil }
            Button("Sichern") {
                guard let device = renaming else { return }
                renaming = nil
                Task {
                    await model.messenger?.renameOwnDevice(device.key, newName)
                    await reload()
                }
            }
        } message: {
            Text("Der Name gilt nur auf diesem iPhone. Leer zeigt wieder den Namen, den das Gerät selbst meldet.")
        }
        .confirmationDialog("Gerät entfernen?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible) {
            Button("Entfernen", role: .destructive) {
                guard let device = removing else { return }
                removing = nil
                Task {
                    let ok = await model.messenger?.unlinkDevice(device.key) ?? false
                    notice = ok ? nil : String(localized: "Das Gerät ließ sich nicht entfernen.")
                    await reload()
                }
            }
            Button("Abbrechen", role: .cancel) { removing = nil }
        } message: {
            Text("Es erhält keine Nachrichten mehr und kann nicht mehr in deinem Namen schreiben. Deine Kontakte erfahren es mit der neuen, signierten Geräteliste.")
        }
        .confirmationDialog("Dieses Gerät abmelden?", isPresented: $leaveAsked, titleVisibility: .visible) {
            Button("Abmelden", role: .destructive) {
                Task { leaveUnconfirmed = !(await pair.leave()) }
            }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("Chats, Kontakte und Einstellungen werden von diesem Gerät gelöscht, danach beginnt die Einrichtung neu. Auf deinen anderen Geräten bleibt alles erhalten.")
        }
        .alert("Verknüpfte Geräte", isPresented: $leaveUnconfirmed) {
            // Gelöscht wird trotzdem – am Hauptgerät lässt sich das Gerät auch von Hand entfernen.
            Button("OK") { Task { await pair.reset() } }
        } message: {
            Text("Das Hauptgerät war nicht erreichbar. Entferne dieses Gerät dort unter Verknüpfte Geräte.")
        }
        .alert("Verknüpfte Geräte", isPresented: Binding(get: { notice != nil }, set: { if !$0 { notice = nil } })) {
            Button("OK", role: .cancel) { notice = nil }
        } message: {
            Text(notice ?? "")
        }
    }

    @ViewBuilder
    private func deviceRow(_ device: Messenger.OwnDevice) -> some View {
        Button { shown = device } label: {
            HStack(spacing: 12) {
                Image(systemName: device.kind == 2 ? "ipad" : "iphone")
                    .font(.title2)
                    .foregroundStyle(device.online || device.isThis ? MeshTheme.accent : .secondary)
                    .frame(width: 32)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title(device))
                    Text(subtitle(device)).font(.footnote).foregroundStyle(.secondary)
                }
                Spacer()
                Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .contentShape(Rectangle())
        }
        .foregroundStyle(Color.primary)
        .accessibilityIdentifier("devices.row")
        .contextMenu {
            if !device.isThis { actions(device) }
        }
        .swipeActions {
            if !device.isThis && primary {
                Button("Entfernen", role: .destructive) { removing = device }
            }
            if !device.isThis {
                Button("Umbenennen") {
                    newName = device.name
                    renaming = device
                }
            }
        }
        if !device.isThis {
            Button {
                Task {
                    let started = await model.messenger?.syncOwnDeviceNow(device.key) ?? false
                    notice = started ? String(localized: "Abgleich mit „\(title(device))“ läuft.")
                        : String(localized: "Abgleich geht gerade nicht – das Gerät ist nicht verbunden oder gleicht schon ab.")
                }
            } label: {
                Label("Abgleich jetzt", systemImage: "arrow.triangle.2.circlepath")
            }
            .disabled(!device.online)
        }
    }

    @ViewBuilder
    private func actions(_ device: Messenger.OwnDevice) -> some View {
        Button {
            newName = device.name
            renaming = device
        } label: {
            Label("Umbenennen", systemImage: "pencil")
        }
        if primary {
            Button(role: .destructive) { removing = device } label: {
                Label("Entfernen", systemImage: "trash")
            }
        }
    }

    /// Einzelheiten eines Geräts: Rolle, gemeldeter Name, verknüpft am, Geräte-ID.
    private func details(_ device: Messenger.OwnDevice) -> some View {
        NavigationStack {
            List {
                VStack(spacing: 8) {
                    Image(systemName: device.kind == 2 ? "ipad" : "iphone").font(.system(size: 54, weight: .light)).foregroundStyle(MeshTheme.accent)
                    Text(title(device)).font(.title2.bold())
                    Text(subtitle(device)).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity)
                .listRowBackground(Color.clear)
                Section {
                    if !device.reportedName.isEmpty, device.reportedName != title(device) {
                        LabeledContent("Gemeldeter Name", value: device.reportedName)
                    }
                    if device.addedAt > 0 {
                        LabeledContent("Verknüpft am", value: Date(timeIntervalSince1970: Double(device.addedAt) / 1000).dayAndClock())
                    }
                    LabeledContent("Geräte-ID") {
                        Text(Self.deviceId(device.key)).font(.system(.footnote, design: .monospaced)).textSelection(.enabled)
                    }
                }
                if !device.isThis {
                    Section {
                        Button {
                            ChatJump.after({ shown = nil }) {
                                newName = device.name
                                renaming = device
                            }
                        } label: { Label("Umbenennen", systemImage: "pencil") }
                        if primary {
                            Button(role: .destructive) { ChatJump.after({ shown = nil }) { removing = device } } label: { Label("Entfernen", systemImage: "trash") }
                        }
                    }
                }
            }
            .navigationTitle("Gerät")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { shown = nil } } }
        }
        .presentationDetents([.medium, .large])
    }

    /// Anfang des Geräteschlüssels in Vierergruppen, wie auf Android.
    private static func deviceId(_ key: String) -> String {
        let id = Array(key.prefix(16).uppercased())
        return stride(from: 0, to: id.count, by: 4).map { String(id[$0..<min($0 + 4, id.count)]) }.joined(separator: " ")
    }

    private func title(_ device: Messenger.OwnDevice) -> String {
        if device.isThis { return UIDevice.current.userInterfaceIdiom == .pad ? String(localized: "Dieses iPad") : String(localized: "Dieses iPhone") }
        if !device.name.isEmpty { return device.name }
        return device.kind == 2 ? String(localized: "Tablet") : String(localized: "Handy")
    }

    private func subtitle(_ device: Messenger.OwnDevice) -> String {
        if device.isThis { return device.primary ? String(localized: "Hauptgerät") : String(localized: "Zweitgerät") }
        var state = device.online ? String(localized: "verbunden") : String(localized: "nicht verbunden")
        if device.primary { state = String(localized: "Hauptgerät · \(state)") }
        guard device.lastSync > 0 else { return state }
        let when = Date(timeIntervalSince1970: TimeInterval(device.lastSync) / 1000).formatted(.relative(presentation: .named))
        return String(localized: "\(state) · Abgleich \(when)")
    }

    private func reload() async {
        guard let messenger = model.messenger else { return }
        own = await messenger.ownDevices()
        primary = await messenger.isPrimaryDevice
        lists = (await messenger.contactDeviceLists()).filter { $0.value.count > 1 }
    }

    private func devicesText(_ devices: [ListedDevice]) -> String {
        let desktops = devices.filter(\.desktop).count
        let handhelds = devices.count - desktops
        if desktops == 0 { return String(localized: "\(handhelds) Geräte") }
        let computers = String(localized: "\(desktops) Computer")
        if handhelds == 0 { return computers }
        return (handhelds == 1 ? String(localized: "1 Handy/Tablet") : String(localized: "\(handhelds) Handys/Tablets")) + ", " + computers
    }
}
