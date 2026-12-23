import MeshUpCore
import SwiftUI

/// Umfrage in der Blase (PollContent der App): oben Art bzw. Stand in der Akzentfarbe, darunter die Frage; je Antwort eine Kachel, die der
/// Anteil der Stimmen füllt; unten die Zahl der Stimmen und „Stimmen ansehen“. Zu Ende sind die Kacheln gesperrt und die führenden
/// Antworten tragen einen Pokal.
struct PollView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let poll: PollInfo
    /// Eigener Schlüssel im Chat (in einer anonymen Gruppe das Pseudonym) – „Du“ in den Stimmen.
    let me: String
    let vote: ([Int]) -> Void
    @State private var showVotes = false
    @State private var now = Store.now()
    @State private var nets = NetPolls.shared

    var body: some View {
        let net = nets.view(message, me: me)
        let voters = net?.total ?? message.votes.values.filter { !$0.choices.isEmpty }.count
        let counts = net?.counts ?? message.voteCounts()
        let mine = net?.mine ?? Set(message.votes[me]?.choices ?? [])
        let ended = PollStatus.ended(message, now: now) || net?.closed == true
        let meta = message.outgoing ? MeshTheme.chat.metaOut : MeshTheme.chat.metaIn
        VStack(alignment: .leading, spacing: 8) {
            VStack(alignment: .leading, spacing: 4) {
                Label(ended ? PollStatus.text(message, now: now) ?? String(localized: "Beendet")
                      : poll.multiple ? String(localized: "Wähle mindestens eine Option aus.") : String(localized: "Wähle eine Option aus."),
                      systemImage: ended ? "lock.fill" : "chart.bar.xaxis")
                    .font(.caption.weight(.medium)).foregroundStyle(MeshTheme.chat.tickRead)
                if !ended, let text = PollStatus.text(message, now: now) {
                    Label(text, systemImage: "clock").font(.caption.weight(.medium)).foregroundStyle(meta)
                }
                Text(message.text).font(.headline).padding(.top, 2)
            }
            .padding(.horizontal, 6)
            VStack(spacing: 6) {
                ForEach(Array(poll.options.enumerated()), id: \.offset) { i, option in
                    let n = counts.indices.contains(i) ? counts[i] : 0
                    PollOptionRow(text: option, selected: mine.contains(i), count: n, share: voters == 0 ? 0 : min(1, Double(n) / Double(voters)),
                                  faces: net == nil ? faces(i) : [], leading: ended && n > 0 && n == counts.max(), meta: meta) {
                        choose(i, mine: mine)
                    }
                    .disabled(ended)
                    .accessibilityIdentifier("poll.option.\(i)")
                }
            }
            HStack(spacing: 8) {
                Text(net == nil ? PollStatus.votes(voters) : String(localized: "Anonym · \(PollStatus.votes(voters))"))
                    .font(.footnote).foregroundStyle(meta).lineLimit(1)
                Spacer(minLength: 0)
                Button { showVotes = true } label: {
                    Text("Stimmen ansehen").font(.footnote.weight(.semibold)).lineLimit(1)
                        .padding(.horizontal, 12).padding(.vertical, 7)
                        .background(MeshTheme.chat.tickRead.opacity(0.14), in: Capsule())
                        .foregroundStyle(MeshTheme.chat.tickRead)
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("poll.votes")
            }
            .padding(.leading, 6)
        }
        .sensoryFeedback(.selection, trigger: mine)
        .sheet(isPresented: $showVotes) { PollVotesSheet(message: message, poll: poll, me: me) }
        .task(id: poll.endsAt) { await clock() }
        // Netze ohne einzelne Stimmen (Telegram): nachfragen, solange die Umfrage zu sehen ist.
        .task(id: message.id) { await nets.watch(message) }
    }

    private func choose(_ i: Int, mine: Set<Int>) {
        let next: Set<Int> = poll.multiple ? mine.symmetricDifference([i]) : (mine == [i] ? [] : [i])
        nets.voted(message, next)
        vote(next.sorted())
    }

    /// Die drei neuesten Stimmen für [option] mit Gesicht; Zählstände aus Ankündigungsgruppen haben keins.
    private func faces(_ option: Int) -> [String] {
        let named = Tallies.voters(message.votes, option: option, me: me).named
        return named.sorted { (message.votes[$0]?.at ?? 0) > (message.votes[$1]?.at ?? 0) }.prefix(3).map { $0 }
    }

    /// Neu zum Ende und um Mitternacht („heute“ wird „morgen“) – so sperrt die Blase pünktlich.
    private func clock() async {
        while !Task.isCancelled, let next = PollStatus.nextChange(message, now: Store.now()) {
            try? await Task.sleep(for: .milliseconds(min(max(next - Store.now(), 1_000), 3_600_000)))
            now = Store.now()
        }
    }
}

/// Eine Antwort: Der Anteil füllt die Kachel von links; rechts die Wählenden und ihre Zahl, zu Ende bei den meisten ein Pokal.
private struct PollOptionRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let text: String
    let selected: Bool
    let count: Int
    let share: Double
    let faces: [String]
    let leading: Bool
    let meta: Color
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(selected ? MeshTheme.accent : meta)
                    .contentTransition(.symbolEffect(.replace))
                Text(text).font(.subheadline.weight(selected ? .semibold : .regular)).frame(maxWidth: .infinity, alignment: .leading)
                if !faces.isEmpty {
                    HStack(spacing: -8) {
                        ForEach(Array(faces.enumerated()), id: \.element) { i, key in
                            AvatarView(key: key, name: model.name(of: key), size: 20)
                                .overlay(Circle().stroke(MeshTheme.chat.wallpaper, lineWidth: 1.5))
                                .zIndex(Double(-i))
                        }
                    }
                }
                if leading { Image(systemName: "trophy.fill").font(.caption).foregroundStyle(MeshTheme.chat.tickRead) }
                Text("\(count)").font(.subheadline.weight(.medium)).monospacedDigit().contentTransition(.numericText())
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 10)
            .frame(minHeight: 46)
            .background(alignment: .leading) {
                GeometryReader { g in
                    MeshTheme.chat.unreadBadge.opacity(selected ? 0.34 : 0.16).frame(width: g.size.width * share)
                }
            }
            .background(MeshTheme.chat.wallpaper)
            .clipShape(RoundedRectangle(cornerRadius: BubbleMetrics.inner - 4, style: .continuous))
            .contentShape(Rectangle())
            .animation(reduceMotion ? nil : .spring(duration: 0.4), value: share)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(text)
        .accessibilityValue(leading ? String(localized: "\(PollStatus.votes(count)), meiste Stimmen") : PollStatus.votes(count))
        .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
    }
}

/// Laufzeit einer Umfrage in Worten (PollStatus der App).
enum PollStatus {
    static func ended(_ m: ChatMessage, now: Int64) -> Bool { m.pollEnded(now: now) }

    /// „Endet heute um 18:00“, „Endet morgen um 9:00“, „Endet in 2 Tagen“, „Beendet“, „Endergebnis“; ohne Laufzeit und offen nichts.
    static func text(_ m: ChatMessage, now: Int64) -> String? {
        if m.pollClosed { return String(localized: "Endergebnis") }
        guard let end = m.poll?.endsAt, end > 0 else { return nil }
        if end <= now { return String(localized: "Beendet") }
        let time = date(end).formatted(date: .omitted, time: .shortened)
        switch Scheduling.daysFromToday(end, now: now) {
        case ...0: return String(localized: "Endet heute um \(time)")
        case 1: return String(localized: "Endet morgen um \(time)")
        case let days: return String(localized: "Endet in \(days) Tagen")
        }
    }

    /// In den Details: „Beendet am …“ bzw. „Endet am …“.
    static func endLine(_ m: ChatMessage, now: Int64) -> String? {
        if m.pollClosedAt > 1 { return String(localized: "Beendet am \(dateTime(m.pollClosedAt))") }
        if m.pollClosed { return String(localized: "Beendet") }
        guard let end = m.poll?.endsAt, end > 0 else { return nil }
        return end <= now ? String(localized: "Beendet am \(dateTime(end))") : String(localized: "Endet am \(dateTime(end))")
    }

    /// Nächster Zeitpunkt, an dem sich die Zeile ändert: das Ende oder die nächste Mitternacht; nil = nie mehr.
    static func nextChange(_ m: ChatMessage, now: Int64) -> Int64? {
        guard !m.pollClosed, let end = m.poll?.endsAt, end > now else { return nil }
        let midnight = Calendar.current.startOfDay(for: date(now).addingTimeInterval(86_400))
        return min(end, Int64(midnight.timeIntervalSince1970 * 1000))
    }

    static func votes(_ n: Int) -> String { n == 1 ? String(localized: "1 Stimme") : String(localized: "\(n) Stimmen") }

    private static func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }

    private static func dateTime(_ ms: Int64) -> String { date(ms).formatted(date: .abbreviated, time: .shortened) }
}

/// Ergebnisse der Umfragen, deren Stimmen nicht einzeln kommen (Telegram; Networks/NetPollResults.swift im Kern) – nur im Speicher.
@MainActor
@Observable
final class NetPolls {
    static let shared = NetPolls()

    private var results = [String: NetPollResult]()
    /// Eigene Stimme von eben; eine zurückgezogene steht nicht mehr an der Nachricht.
    private var own = [String: ChatMessage.Vote]()

    func view(_ m: ChatMessage, me: String) -> NetPollView? {
        guard m.chat.isNetChat, let r = results[m.id] else { return nil }
        let latest = [m.votes[me], own[m.id]].compactMap { $0 }.max { $0.at < $1.at }
        return NetPollResults.view(r, local: latest.map { Set($0.choices) }, localAt: latest?.at ?? 0)
    }

    func refresh(_ m: ChatMessage, force: Bool = false) async {
        guard m.chat.isNetChat, let r = await AppModel.shared.messenger?.netPollResult(m.id, in: m.chat, force: force), results[m.id] != r else { return }
        results[m.id] = r
    }

    /// Solange die Umfrage zu sehen ist: gleich, dann alle 30 s.
    func watch(_ m: ChatMessage) async {
        guard m.chat.isNetChat, await AppModel.shared.messenger?.hasNetPollResults(m.chat) == true else { return }
        while !Task.isCancelled {
            await refresh(m)
            try? await Task.sleep(for: .milliseconds(NetPollResults.refreshMs))
        }
    }

    /// Eigene Stimme: gleich mitzählen, kurz danach neu fragen – sie muss erst im Netz ankommen.
    func voted(_ m: ChatMessage, _ choices: Set<Int>) {
        guard m.chat.isNetChat else { return }
        own[m.id] = .init(choices: choices.sorted(), at: Store.now())
        Task {
            try? await Task.sleep(for: .milliseconds(NetPollResults.afterVoteMs))
            await refresh(m, force: true)
        }
    }
}

/// Abstimmungsdetails: je Antwort die Wählenden mit Zeitpunkt, Pokal bei den meisten Stimmen; eigene, noch offene lassen sich beenden.
struct PollVotesSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    let poll: PollInfo
    var me = ""
    @State private var nets = NetPolls.shared
    @State private var confirmClose = false

    var body: some View {
        // Läuft mit, solange das Blatt offen ist.
        let m = model.message(message.id) ?? message
        let net = nets.view(m, me: me)
        let counts = net?.counts ?? m.voteCounts()
        NavigationStack {
            List {
                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(m.text).font(.title3.weight(.semibold))
                        if let line = PollStatus.endLine(m, now: Store.now()) ?? (net?.closed == true ? String(localized: "Beendet") : nil) {
                            Text(line).font(.subheadline).foregroundStyle(.secondary)
                        }
                        if let net {
                            Text("Anonym · \(PollStatus.votes(net.total))").font(.subheadline).foregroundStyle(.secondary)
                            Text("Das Netz nennt nur, wie viele abgestimmt haben – nicht, wer was gewählt hat.").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    .padding(.vertical, 2)
                }
                ForEach(Array(poll.options.enumerated()), id: \.offset) { i, option in
                    let n = counts.indices.contains(i) ? counts[i] : 0
                    Section {
                        if net == nil { voters(m, option: i) }
                    } header: {
                        HStack(spacing: 6) {
                            Text(option).textCase(nil).font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
                            if n > 0, n == counts.max() { Image(systemName: "trophy.fill").foregroundStyle(MeshTheme.accent).accessibilityLabel("Meiste Stimmen") }
                            Spacer()
                            Text(PollStatus.votes(n)).textCase(nil)
                        }
                    }
                }
                if model.openAbilities.pollEnd, m.outgoing, !m.pollClosed, !m.deleted {
                    Section { Button("Umfrage beenden", role: .destructive) { confirmClose = true } }
                }
            }
            .navigationTitle("Abstimmungsdetails")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .alert("Umfrage beenden?", isPresented: $confirmClose) {
                Button("Abbrechen", role: .cancel) {}
                Button("Beenden", role: .destructive) { Task { await model.closePoll(m) } }
            } message: { Text("Danach kann niemand mehr abstimmen.") }
            .task { await nets.refresh(m, force: true) }
        }
        .presentationDetents([.medium, .large])
    }

    /// In Ankündigungsgruppen kommen die Stimmen der anderen nur als Zähler (Community/Tallies.swift).
    @ViewBuilder
    private func voters(_ m: ChatMessage, option: Int) -> some View {
        let split = Tallies.voters(m.votes, option: option, me: me)
        if split.named.isEmpty && split.others == 0 { Text("Keine Stimmen").foregroundStyle(.secondary) }
        ForEach(split.named, id: \.self) { key in
            HStack {
                AvatarView(key: key, name: model.name(of: key), size: 32)
                Text(key == me ? String(localized: "Du") : model.name(of: key))
                Spacer()
                if let v = m.votes[key] { Text(InfoTime.text(v.at)).font(.caption).foregroundStyle(.secondary) }
            }
            .accessibilityElement(children: .combine)
        }
        if split.others > 0 {
            HStack(spacing: 12) {
                OthersBadge(size: 32)
                Text(MessageDetails.others(split.others))
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("votes.others")
        }
    }
}

/// Neue Umfrage: Frage, 2–12 Antworten (umsortierbar), eine oder mehrere wählbar, Laufzeit („Endet“).
struct PollComposer: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Netz-Chats: weniger bzw. kürzere Antworten, ohne Laufzeit (Networks/NetCaps.swift im Kern).
    var abilities = ChatAbilities()
    @State private var question = ""
    @State private var options: [Option] = [Option(), Option()]
    @State private var multiple = false
    @State private var duration: Duration = .never
    @State private var custom = Date().addingTimeInterval(86_400)
    @State private var confirmDiscard = false

    struct Option: Identifiable {
        let id = UUID()
        var text = ""
    }

    enum Duration: Hashable, CaseIterable {
        case never, hour, day, threeDays, week, custom

        var title: LocalizedStringKey {
            switch self {
            case .never: return "Nie"
            case .hour: return "1 Stunde"
            case .day: return "1 Tag"
            case .threeDays: return "3 Tage"
            case .week: return "1 Woche"
            case .custom: return "Eigenes Datum"
            }
        }

        var ms: Int64? {
            switch self {
            case .never, .custom: return nil
            case .hour: return 3_600_000
            case .day: return 86_400_000
            case .threeDays: return 3 * 86_400_000
            case .week: return 7 * 86_400_000
            }
        }
    }

    private var hasInput: Bool { !question.trimmingCharacters(in: .whitespaces).isEmpty || !clean.isEmpty }

    private var clean: [String] { options.map { $0.text.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty } }

    var body: some View {
        NavigationStack {
            Form {
                Section("Frage") { TextField("Frage", text: $question) }
                Section("Antworten") {
                    ForEach(Array(options.enumerated()), id: \.element.id) { i, _ in
                        TextField("Antwort \(i + 1)", text: $options[i].text)
                            .onChange(of: options[i].text) { _, text in
                                if text.count > abilities.pollOptionMaxLength { options[i].text = String(text.prefix(abilities.pollOptionMaxLength)) }
                            }
                    }
                    .onMove { options.move(fromOffsets: $0, toOffset: $1) }
                    .onDelete { if options.count > 2 { options.remove(atOffsets: $0) } }
                    if options.count < abilities.pollMaxOptions { Button("Antwort hinzufügen") { options.append(Option()) } }
                }
                Toggle("Mehrere Antworten erlauben", isOn: $multiple)
                if abilities.pollEnd {
                    Section {
                        Picker("Endet", selection: $duration) {
                            ForEach(Duration.allCases, id: \.self) { d in Text(d.title).tag(d) }
                        }
                        if duration == .custom {
                            DatePicker("Endet am", selection: $custom, in: Date().addingTimeInterval(300)...)
                        }
                    } footer: {
                        Text("Ab dem Ende kann niemand mehr abstimmen; dein Gerät schickt dann das Endergebnis.")
                    }
                }
            }
            .environment(\.editMode, .constant(.active))
            // Mit Eingabe erst nachfragen – auch beim Herunterwischen.
            .interactiveDismissDisabled(hasInput)
            .confirmationDialog("Umfrage verwerfen?", isPresented: $confirmDiscard, titleVisibility: .visible) {
                Button("Verwerfen", role: .destructive) { dismiss() }
                Button("Abbrechen", role: .cancel) {}
            }
            .navigationTitle("Umfrage")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { if hasInput { confirmDiscard = true } else { dismiss() } } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Senden") {
                        let endsAt: Int64? = duration == .custom ? Int64(custom.timeIntervalSince1970 * 1000) : duration.ms.map { Store.now() + $0 }
                        let q = question.trimmingCharacters(in: .whitespaces)
                        let opts = clean
                        let multi = multiple
                        Task {
                            if let m = model.messenger, let chat = model.openChat {
                                let root = ChatsModel.shared.openThread
                                _ = try? await m.send(OutgoingMessage(text: q, replyTo: root, thread: root,
                                                                      poll: PollInfo(options: opts, multiple: multi, endsAt: endsAt)), to: chat)
                            }
                            dismiss()
                        }
                    }
                    .disabled(question.trimmingCharacters(in: .whitespaces).isEmpty || clean.count < 2)
                }
            }
        }
    }
}
