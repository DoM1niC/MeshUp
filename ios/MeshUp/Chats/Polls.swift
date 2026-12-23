import MeshUpCore
import SwiftUI

/// Umfrage in der Blase wie bei WhatsApp: Auswahlkreise, Balken (eigene Wahl in der Akzentfarbe), Zahl der Stimmen, „Endet …“
/// bzw. „Umfrage beendet“, „Stimmen ansehen“ mit den Wählenden je Antwort.
struct PollView: View {
    let question: String
    let poll: PollInfo
    let counts: [Int]
    let mine: [Int]
    let closed: Bool
    let vote: ([Int]) -> Void
    var votes: [String: ChatMessage.Vote] = [:]
    var outgoing = false
    /// Eigener Schlüssel im Chat (in einer anonymen Gruppe das Pseudonym) – „Du“ in den Stimmen.
    var me = ""
    @State private var showVotes = false

    var body: some View {
        let total = max(1, counts.reduce(0, +))
        VStack(alignment: .leading, spacing: 8) {
            Text(question).font(.headline)
            Text(subtitle).font(.caption).foregroundStyle(.secondary)
            ForEach(Array(poll.options.enumerated()), id: \.offset) { i, option in
                let n = counts.indices.contains(i) ? counts[i] : 0
                Button {
                    guard !closed else { return }
                    if poll.multiple {
                        vote(mine.contains(i) ? mine.filter { $0 != i } : mine + [i])
                    } else {
                        vote(mine == [i] ? [] : [i])
                    }
                } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        HStack {
                            Image(systemName: mine.contains(i) ? "checkmark.circle.fill" : "circle")
                            Text(option)
                            Spacer()
                            if closed && n > 0 && n == counts.max() { Image(systemName: "trophy.fill").font(.caption2).foregroundStyle(.yellow) }
                            Text("\(n)").foregroundStyle(.secondary)
                        }
                        ProgressView(value: Double(n), total: Double(total))
                            .tint(mine.contains(i) ? MeshTheme.accent : .secondary)
                    }
                    .contentShape(Rectangle())   // auch der Leerraum der Zeile stimmt ab
                }
                .buttonStyle(.plain)
                .disabled(closed)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(option)
                .accessibilityValue("\(n)")
                .accessibilityAddTraits(mine.contains(i) ? [.isButton, .isSelected] : .isButton)
                .accessibilityIdentifier("poll.option.\(i)")
            }
            if !votes.isEmpty {
                Divider()
                Button("Stimmen ansehen") { showVotes = true }
                    .font(.subheadline.weight(.medium))
                    .frame(maxWidth: .infinity)
                    .accessibilityIdentifier("poll.votes")
            }
        }
        .frame(minWidth: 220)
        .sheet(isPresented: $showVotes) {
            PollVotesSheet(question: question, poll: poll, counts: counts, votes: votes, closed: closed, me: me)
        }
    }

    private var subtitle: String {
        if closed { return String(localized: "Umfrage beendet") }
        let kind = poll.multiple ? String(localized: "Mehrere Antworten möglich") : String(localized: "Eine Antwort")
        guard let end = poll.endsAt, end > 0 else { return kind }
        let date = Date(timeIntervalSince1970: Double(end) / 1000)
        return kind + " · " + String(localized: "Endet \(date.formatted(date: .abbreviated, time: .shortened))")
    }
}

/// Abstimmungsdetails: je Antwort die Wählenden mit Zeitpunkt, Stern bei den meisten Stimmen.
struct PollVotesSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let question: String
    let poll: PollInfo
    let counts: [Int]
    let votes: [String: ChatMessage.Vote]
    let closed: Bool
    var me = ""

    var body: some View {
        NavigationStack {
            List {
                Section { Text(question).font(.headline) }
                ForEach(Array(poll.options.enumerated()), id: \.offset) { i, option in
                    // In Ankündigungsgruppen kommen die Stimmen der anderen nur als Zähler (Community/Tallies.swift).
                    let me = me.isEmpty ? model.myKey : me
                    let split = Tallies.voters(votes, option: i, me: me)
                    Section {
                        if split.named.isEmpty && split.others == 0 {
                            Text("Keine Stimmen").foregroundStyle(.secondary)
                        }
                        ForEach(split.named, id: \.self) { key in
                            HStack {
                                AvatarView(key: key, name: model.name(of: key), size: 32)
                                Text(key == me ? String(localized: "Du") : model.name(of: key))
                                Spacer()
                                if let v = votes[key] {
                                    Text(Date(timeIntervalSince1970: Double(v.at) / 1000), format: .relative(presentation: .named))
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }
                        if split.others > 0 {
                            HStack(spacing: 12) {
                                OthersBadge(size: 32)
                                Text(MessageDetails.others(split.others))
                            }
                            .accessibilityElement(children: .combine)
                            .accessibilityIdentifier("votes.others")
                        }
                    } header: {
                        HStack {
                            Text(option)
                            if counts.indices.contains(i), counts[i] > 0, counts[i] == counts.max() { Image(systemName: "trophy.fill").foregroundStyle(.yellow) }
                            Spacer()
                            Text("\(split.named.count + split.others)")
                        }
                    }
                }
            }
            .navigationTitle(closed ? "Endergebnis" : "Abstimmungsdetails")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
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
            .navigationTitle("Umfrage")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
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
