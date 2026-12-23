import MeshUpCore
import SwiftUI

/// Gruppenanruf im Anrufbildschirm (GroupCallUi der App): Kacheln für alle im Anruf – mit Bild, wo eine Kamera läuft (höchstens
/// vier mit mir), sonst Profilbild; ein Ring zeigt, wer spricht. Darunter, wer noch angerufen wird bzw. nicht dabei ist. Ein Tipp
/// auf eine Kachel mit Bild zeigt sie groß, die anderen klein darunter („Groß anzeigen“, CallSpotlight).
struct GroupCallGrid: View {
    let state: CallState
    let myKey: String
    let myName: String
    @State private var calls = CallController.shared
    @State private var spotlight = CallSpotlight()
    @Environment(\.verticalSizeClass) private var verticalSize

    private var inCall: [CallParticipant] {
        state.participants.filter { $0.state == .joined || $0.state == .reconnecting }
    }

    private var others: [CallParticipant] {
        state.participants.filter { $0.state != .joined && $0.state != .reconnecting }
    }

    var body: some View {
        VStack(spacing: 12) {
            let tiles = inCall
            if let big = spotlighted {
                spotlightLayout(big)
            } else {
                let columns = tiles.count + 1 > 2 ? 2 : 1
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: columns), spacing: 8) {
                    ForEach(tiles) { p in tile(p) }
                    selfTile()
                }
                .padding(.horizontal, 12)
            }
            if !others.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(others) { p in
                        if p.state.inOrRinging {
                            otherRow(p)
                        } else {
                            // Abgelehnt, aufgelegt, keine Antwort: ein Tipp ruft die Person erneut an.
                            Button { Task { await calls.invite([p.key]) } } label: { otherRow(p, again: true) }
                                .buttonStyle(.plain)
                                .accessibilityHint("Erneut anrufen")
                        }
                    }
                }
                .font(.subheadline)
                .padding(12)
                .glassSurface(RoundedRectangle(cornerRadius: 20))
                .padding(.horizontal, 12)
            }
        }
        // Zurück ins Raster, wenn die Person geht, ihre Kamera ausschaltet bzw. ihr Teilen endet.
        .onChange(of: cameras, initial: true) { spotlight.update(cameras: cameras, sharing: sharing) }
        .onChange(of: sharing) { spotlight.update(cameras: cameras, sharing: sharing) }
    }

    private func otherRow(_ p: CallParticipant, again: Bool = false) -> some View {
        HStack(spacing: 10) {
            AvatarView(key: p.key, name: p.name, size: 28)
            Text(p.name).lineLimit(1)
            Spacer()
            Text(CallText.participant(p)).font(.caption).foregroundStyle(.white.opacity(0.7))
            if again { Image(systemName: "phone.arrow.up.right.fill").font(.caption).foregroundStyle(.green) }
        }
        .frame(minHeight: 36)
        .contentShape(Rectangle())
    }

    private var tileHeight: CGFloat { inCall.count + 1 > 2 ? 190 : 240 }

    /// Wer im Anruf ist und ob sein Bild läuft.
    private var cameras: [String: Bool] {
        Dictionary(inCall.map { ($0.key, state.video && $0.camera) }, uniquingKeysWith: { a, _ in a })
    }

    /// Wer gerade seinen Bildschirm teilt (FLAG_SCREEN an seinem Bild).
    private var sharing: Set<String> {
        Set(inCall.filter { p in calls.video.index(of: p.key).flatMap { calls.tileScreens[$0] } == true }.map(\.key))
    }

    /// Groß gezeigt (nur mit Bild und ab drei Kacheln).
    private var spotlighted: CallParticipant? {
        guard let key = spotlight.key, CallSpotlight.available(inCall: inCall.count) else { return nil }
        return inCall.first { $0.key == key && state.video && $0.camera }
    }

    /// Groß oben, die anderen klein in einer Reihe darunter – im Querformat rechts daneben.
    @ViewBuilder
    private func spotlightLayout(_ big: CallParticipant) -> some View {
        let small = inCall.filter { $0.key != big.key }
        if verticalSize == .compact {
            HStack(spacing: 8) {
                tile(big, height: 280)
                ScrollView {
                    VStack(spacing: 8) {
                        ForEach(small) { p in tile(p, height: 100) }
                        selfTile(height: 100)
                    }
                }
                .frame(width: 160, height: 280)
            }
            .padding(.horizontal, 12)
        } else {
            VStack(spacing: 8) {
                tile(big, height: 420)
                ScrollView(.horizontal) {
                    HStack(spacing: 8) {
                        ForEach(small) { p in tile(p, height: 140).frame(width: 110) }
                        selfTile(height: 140).frame(width: 110)
                    }
                }
            }
            .padding(.horizontal, 12)
        }
    }

    private func tile(_ p: CallParticipant, height: CGFloat? = nil) -> some View {
        let index = calls.video.index(of: p.key)
        let showVideo = state.video && p.camera && index.flatMap { calls.tileSizes[$0] } != nil
        let tappable = showVideo && CallSpotlight.available(inCall: inCall.count)
        let big = spotlight.key == p.key
        return ZStack(alignment: .bottomLeading) {
            if showVideo, let index {
                RemoteVideoView(remote: calls.video.remotes[index], size: calls.tileSizes[index], rotation: calls.tileRotations[index] ?? 0)
            } else {
                Color.white.opacity(0.08)
                AvatarView(key: p.key, name: p.name, size: 72)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            HStack(spacing: 4) {
                if p.held { Image(systemName: "pause.circle.fill") }
                if p.state == .reconnecting { ProgressView().controlSize(.mini).tint(.white) }
                Text(p.name).lineLimit(1)
            }
            .font(.caption.weight(.semibold))
            .padding(6)
            .background(.black.opacity(0.35), in: Capsule())
            .padding(6)
        }
        .frame(height: height ?? tileHeight)
        .clipShape(RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(calls.speaking.contains(p.key) ? Color.green : .clear, lineWidth: 3))
        .contentShape(RoundedRectangle(cornerRadius: 16))
        .onTapGesture { if tappable || big { toggleSpotlight(p, picture: showVideo) } }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text("\(p.name), \(CallText.participant(p))"))
        .accessibilityAddTraits(tappable ? .isButton : [])
        .accessibilityHint(tappable && !big ? Text("Groß anzeigen") : Text(""))
        .accessibilityAction { if tappable || big { toggleSpotlight(p, picture: showVideo) } }
    }

    private func toggleSpotlight(_ p: CallParticipant, picture: Bool) {
        withAnimation(.snappy) { spotlight.toggle(p.key, camera: picture, inCall: inCall.count) }
    }

    private func selfTile(height: CGFloat? = nil) -> some View {
        ZStack(alignment: .bottomLeading) {
            if state.screenSharing {
                // Beim Teilen läuft die Kamera nicht: Hinweis statt eigenem Bild.
                Color.white.opacity(0.08)
                Image(systemName: "rectangle.on.rectangle")
                    .font(.system(size: 36))
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .accessibilityLabel("Du teilst deinen Bildschirm")
            } else if state.cameraWanted {
                SelfPreview(session: calls.video.session)
            } else {
                Color.white.opacity(0.08)
                AvatarView(key: myKey, name: myName, size: 72)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            HStack(spacing: 4) {
                if state.muted { Image(systemName: "mic.slash.fill") }
                Text("Du")
            }
            .font(.caption.weight(.semibold))
            .padding(6)
            .background(.black.opacity(0.35), in: Capsule())
            .padding(6)
        }
        .frame(height: height ?? tileHeight)
        .clipShape(RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(calls.speaking.contains(CallMedia.selfKey) ? Color.green : .clear, lineWidth: 3))
    }
}

/// Im laufenden Gruppenanruf weitere Mitglieder anrufen bzw. erneut die, die nicht abgenommen, abgelehnt oder aufgelegt haben
/// (GroupInviteSheet der App): je Person der Stand („Klingelt …“) und ein Hörer; das Blatt bleibt offen und läuft mit.
struct GroupInviteSheet: View {
    let state: CallState
    @Environment(\.dismiss) private var dismiss
    @State private var calls = CallController.shared
    @State private var members: [GroupCallMember]?

    private func current(_ key: String) -> CallParticipant? { state.participants.first { $0.key == key } }
    private func calling(_ key: String) -> Bool { current(key)?.state.inOrRinging == true }

    /// Alle, die nicht im Anruf sind – wen man noch anrufen kann, zuerst.
    private var rows: [GroupCallMember] {
        (members ?? []).filter { ![.joined, .reconnecting].contains(current($0.key)?.state) }
            .sorted { a, b in
                let x = calling(a.key), y = calling(b.key)
                return x != y ? !x : a.name.localizedCaseInsensitiveCompare(b.name) == .orderedAscending
            }
    }

    var body: some View {
        let rows = rows, callable = rows.filter { !calling($0.key) }
        NavigationStack {
            List(rows, id: \.key) { m in
                let p = current(m.key), busy = calling(m.key)
                HStack(spacing: 14) {
                    AvatarView(key: m.key, name: m.name, size: 40)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(m.name).lineLimit(1)
                        Text(p.map(CallText.participant) ?? String(localized: "Noch nicht angerufen")).font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 8)
                    if busy {
                        ProgressView().frame(width: 40, height: 40)
                    } else {
                        Button { Task { await calls.invite([m.key]) } } label: { Image(systemName: "phone.fill").frame(width: 24, height: 24) }
                            .buttonStyle(.bordered)
                            .buttonBorderShape(.circle)
                            .accessibilityLabel("\(m.name) anrufen")
                    }
                }
            }
            .overlay {
                if members == nil {
                    ProgressView()
                } else if rows.isEmpty {
                    ContentUnavailableView("Alle Mitglieder sind schon im Anruf.", systemImage: "person.3.fill")
                }
            }
            .animation(.default, value: rows.map(\.key))
            .navigationTitle("Zum Anruf einladen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Fertig") { dismiss() } }
                if callable.count > 1 {
                    ToolbarItem(placement: .confirmationAction) { Button("Alle anrufen") { Task { await calls.invite(callable.map(\.key)) } } }
                }
            }
            .task { members = await calls.groupMembers() }
        }
    }
}

/// „Gruppenanruf starten“ (GroupCallDialog): wen anrufen – vorausgewählt alle, höchstens sieben; „Videoanruf“ nur bis drei.
struct GroupCallStartSheet: View {
    let groupId: String
    @Environment(\.dismiss) private var dismiss
    @State private var calls = CallController.shared
    @State private var members: [GroupMemberInfo] = []
    @State private var selected = Set<String>()

    private let limit = CallLimits.maxGroupCall - 1
    private let videoLimit = CallLimits.maxGroupVideo - 1

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(members) { m in
                        Button {
                            if selected.contains(m.key) { selected.remove(m.key) } else if selected.count < limit { selected.insert(m.key) }
                        } label: {
                            HStack(spacing: 12) {
                                AvatarView(key: m.key, name: m.name, size: 36)
                                Text(m.name).foregroundStyle(Color.primary)
                                Spacer()
                                Image(systemName: selected.contains(m.key) ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(selected.contains(m.key) ? MeshTheme.accent : .secondary)
                            }
                        }
                        .accessibilityAddTraits(selected.contains(m.key) ? .isSelected : [])
                    }
                } header: {
                    Text("Wer soll angerufen werden? Höchstens \(limit) Personen.")
                } footer: {
                    Text("Videoanrufe mit höchstens \(CallLimits.maxGroupVideo) Personen")
                }
                Section {
                    Button { start(video: false) } label: { Label("Sprachanruf", systemImage: "phone") }
                        .disabled(selected.isEmpty)
                    Button { start(video: true) } label: { Label("Videoanruf", systemImage: "video") }
                        .disabled(selected.isEmpty || selected.count > videoLimit)
                }
            }
            .navigationTitle("Gruppenanruf starten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
            }
            .task {
                guard let m = AppModel.shared.messenger else { return }
                let all = await m.groupMembers(groupId).filter { $0.key != m.myKey && !$0.anonymous }
                var named = [GroupMemberInfo]()
                for var g in all {
                    if let c = await m.contact(g.key), !c.displayName.isEmpty { g.name = c.displayName }
                    if g.name.isEmpty { g.name = String(g.key.prefix(8)) }
                    named.append(g)
                }
                members = named
                selected = Set(named.prefix(limit).map(\.key))
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func start(video: Bool) {
        let chosen = Array(selected)
        dismiss()
        Task { await calls.startGroup(groupId, members: chosen, video: video) }
    }
}

/// Im Gruppenchat: „Gruppenanruf läuft · N Personen“ mit „Beitreten“ – solange jemand anderes in der Gruppe telefoniert.
struct OngoingGroupCallBanner: View {
    let groupId: String
    @State private var calls = CallController.shared

    var body: some View {
        if let call = calls.ongoing[groupId], calls.state?.callId != call.callId {
            HStack(spacing: 10) {
                Image(systemName: call.video ? "video.fill" : "phone.fill")
                Text(call.video ? "Gruppen-Videoanruf läuft · \(call.participants.count) Personen" : "Gruppenanruf läuft · \(call.participants.count) Personen")
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                Spacer()
                Button("Beitreten") { Task { await calls.join(groupId) } }
                    .buttonStyle(.borderedProminent)
                    .tint(.green)
                    .controlSize(.small)
                    .disabled(calls.state != nil)
            }
            .padding(.leading, 16)
            .padding(.trailing, 8)
            .padding(.vertical, 8)
            .glassSurface(Capsule())
            .padding(.horizontal, 12)
            .padding(.vertical, 4)
        }
    }
}
