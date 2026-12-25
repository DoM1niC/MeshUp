import AVFoundation
import MeshUpCore
import SwiftUI
import UIKit

/// Funkgerät in der App (RadioUi.kt): Stand je Chat aus dem RadioManager, Knopf halten → [press], loslassen → [release].
@MainActor
@Observable
final class RadioController {
    static let shared = RadioController()

    private(set) var states = [String: RadioChatState]()
    private(set) var enabled = false
    /// Chats, in denen das Funkgerät aufgeklappt ist.
    var open = Set<String>()
    /// Kurzer Hinweis unter dem Knopf (belegt, Mikrofon fehlt …).
    var notice: String?

    @ObservationIgnored private var messenger: Messenger?
    @ObservationIgnored private var audio: RadioAudio?
    @ObservationIgnored private var pressedAt: Date?
    @ObservationIgnored private var pressTask: Task<Void, Never>?
    @ObservationIgnored private var lastResult: TalkResult?
    @ObservationIgnored private var noticeTask: Task<Void, Never>?

    func attach(_ m: Messenger) async {
        messenger = m
        let audio = RadioAudio(media: m.radio.media)
        self.audio = audio
        await m.radio.setAudio(audio)
        enabled = await m.radioEnabled()
        await m.radio.setObserver { states in
            Task { @MainActor in RadioController.shared.states = states }
        }
    }

    func state(_ chat: String) -> RadioChatState { states[chat] ?? RadioChatState() }

    func level() -> Float { messenger?.radio.media.level ?? 0 }

    func setEnabled(_ on: Bool) async {
        enabled = on
        if !on { open.removeAll() }
        await messenger?.setRadioEnabled(on)
    }

    func toggle(_ chat: String) {
        if open.contains(chat) {
            open.remove(chat)
            release()
        } else {
            open.insert(chat)
        }
    }

    // ---------------------------------------------------------------- Knopf

    func press(_ chat: String) {
        guard let m = messenger, pressTask == nil else { return }
        pressedAt = Date()
        lastResult = nil
        switch AVAudioApplication.shared.recordPermission {
        case .undetermined:
            // @Sendable: die Antwort kommt auf einer beliebigen Warteschlange, nicht am Main Actor.
            AVAudioApplication.requestRecordPermission { @Sendable _ in }
            pressedAt = nil
            return
        case .denied:
            show(String(localized: "Für das Funkgerät braucht MeshUp das Mikrofon"))
            lastResult = .noMicrophone
            pressedAt = nil
            return
        default:
            break
        }
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        pressTask = Task {
            let result = await m.radio.press(chat)
            lastResult = result
            switch result {
            case .started:
                break
            case .busy:
                let name = state(chat).speakerName
                show(name.map { String(localized: "Kanal belegt – \($0) spricht") } ?? String(localized: "Kanal belegt"))
            case .inCall:
                show(String(localized: "Während eines Anrufs nicht möglich"))
            case .noMicrophone:
                show(String(localized: "Für das Funkgerät braucht MeshUp das Mikrofon"))
            case .unavailable:
                show(String(localized: "Das Funkgerät geht in diesem Chat nicht"))
            }
            pressTask = nil
        }
    }

    func release() {
        let short = pressedAt.map { Date().timeIntervalSince($0) < 0.4 } ?? false
        pressedAt = nil
        guard let m = messenger else { return }
        let pending = pressTask
        Task {
            // Erst fertig drücken, dann loslassen – sonst bliebe ein schneller Tipp hängen.
            await pending?.value
            await m.radio.release()
        }
        // Nur, wenn wirklich gesendet wurde (bzw. es noch aussteht) – sonst bliebe der eigentliche Grund (Anruf, belegt) nicht stehen.
        if short, lastResult == nil || lastResult == .started { show(String(localized: "Zum Sprechen gedrückt halten")) }
    }

    /// Chat verlassen bzw. App im Hintergrund: Senden endet, Wiedergabe verstummt.
    func leave(_ chat: String) {
        guard let m = messenger else { return }
        Task { await m.radio.chatClosed() }
    }

    private func show(_ text: String) {
        notice = text
        noticeTask?.cancel()
        noticeTask = Task {
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            guard !Task.isCancelled else { return }
            notice = nil
        }
    }
}

/// Knopf in der Leiste des Chats: Funkgerät auf- bzw. zuklappen (nur, wenn es eingeschaltet ist).
struct RadioToolbarButton: View {
    let chat: String
    @State private var radio = RadioController.shared

    var body: some View {
        if radio.enabled {
            Button { radio.toggle(chat) } label: {
                Image(systemName: radio.open.contains(chat) ? "antenna.radiowaves.left.and.right.circle.fill" : "antenna.radiowaves.left.and.right")
            }
            .accessibilityLabel(radio.open.contains(chat) ? "Funkgerät schließen" : "Funkgerät")
            .accessibilityIdentifier("chat.radio")
        }
    }
}

/// Über der Eingabe: „Anna spricht …“ und – aufgeklappt – der große Knopf zum Halten.
struct RadioPanel: View {
    let chat: String
    @Environment(AppModel.self) private var model
    @State private var radio = RadioController.shared
    @State private var holding = false
    /// Wer den Funkspruch hören könnte (Gruppe: Mitglieder ohne mich und ohne anonyme, sonst das Gegenüber).
    @State private var audience = Set<String>()

    var body: some View {
        let s = radio.state(chat)
        VStack(spacing: 0) {
            // Nie ganz leer – sonst käme onDisappear womöglich nicht.
            Color.clear.frame(height: 0)
            if let name = s.speakerName ?? s.speaker.map({ String($0.prefix(8)) }), !radio.open.contains(chat) {
                speakingBanner(name, audible: s.audible)
            }
            if radio.enabled && radio.open.contains(chat) {
                panel(s)
                    .task(id: chat) { await loadAudience() }
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.snappy, value: radio.open.contains(chat))
        .onDisappear {
            if holding {
                holding = false
                radio.release()
            }
            radio.leave(chat)
        }
    }

    private func speakingBanner(_ name: String, audible: Bool) -> some View {
        Label(audible ? "\(name) spricht …" : "\(name) spricht … (kommt danach als Sprachnachricht)", systemImage: "antenna.radiowaves.left.and.right")
            .font(.footnote)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .glassSurface(Capsule(), tint: .orange.opacity(0.25))
            .padding(.horizontal, 12)
    }

    private func loadAudience() async {
        guard let m = model.messenger else { return }
        if await m.group(chat) != nil {
            audience = Set(await m.groupMembers(chat).filter { !$0.anonymous && $0.key != m.myKey }.map(\.key))
        } else {
            audience = [chat]
        }
    }

    private var reachable: Int { audience.intersection(model.status.accounts).count }

    private func panel(_ s: RadioChatState) -> some View {
        let busy = s.speaker != nil && !s.talking
        return VStack(spacing: 8) {
            HStack {
                Label("Funkgerät", systemImage: "antenna.radiowaves.left.and.right").font(.subheadline.weight(.semibold))
                Spacer()
                Button { radio.toggle(chat) } label: {
                    Image(systemName: "xmark").font(.footnote.weight(.bold)).foregroundStyle(.secondary).frame(width: 32, height: 32).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Funkgerät schließen")
            }
            TimelineView(.periodic(from: .now, by: 0.2)) { _ in
                Text(radio.notice ?? status(s))
                    .font(.subheadline)
                    .monospacedDigit()
                    .foregroundStyle(busy || s.talking || radio.notice != nil ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
                    .multilineTextAlignment(.center)
                    .lineLimit(2, reservesSpace: false)
                    .frame(maxWidth: .infinity)
            }
            talkButton(s)
            Text("Halten zum Sprechen").font(.caption).foregroundStyle(.secondary)
        }
        .padding(.vertical, 12)
        .padding(.horizontal, 16)
        .glassSurface(RoundedRectangle(cornerRadius: 28, style: .continuous))
        .padding(.horizontal, 10)
    }

    private func status(_ s: RadioChatState) -> String {
        if s.talking {
            let elapsed = max(0, Int((AudioStream.uptimeMs() - s.talkingSince) / 1000))
            let talking = String(localized: "Du sprichst · \(String(format: "%d:%02d", elapsed / 60, elapsed % 60))")
            return s.listeners > 0 ? talking + " · " + String(localized: "\(s.listeners) hören live zu") : talking
        }
        if s.speaker != nil {
            return s.speakerName.map { String(localized: "Kanal belegt – \($0) spricht") } ?? String(localized: "Kanal belegt")
        }
        return reachable > 0 ? String(localized: "Kanal frei · \(reachable) erreichbar")
            : String(localized: "Gerade niemand erreichbar – dein Funkspruch kommt als Sprachnachricht an")
    }

    private func talkButton(_ s: RadioChatState) -> some View {
        let busy = s.speaker != nil && !s.talking
        return TimelineView(.periodic(from: .now, by: 0.05)) { _ in
            let level = CGFloat(s.talking ? radio.level() : 0)
            ZStack {
                Circle()
                    .fill(s.talking ? Color.red.opacity(0.25) : Color.clear)
                    .frame(width: 96 + 40 * level, height: 96 + 40 * level)
                Circle()
                    .fill(s.talking ? Color.red : (busy ? Color.gray : MeshTheme.accent))
                    .frame(width: 84, height: 84)
                Image(systemName: "mic.fill")
                    .font(.system(size: 32, weight: .semibold))
                    .foregroundStyle(.white)
            }
            .frame(width: 136, height: 136)
        }
        .contentShape(Circle())
        .gesture(
            DragGesture(minimumDistance: 0)
                .onChanged { _ in
                    guard !holding else { return }
                    holding = true
                    radio.press(chat)
                }
                .onEnded { _ in
                    holding = false
                    radio.release()
                }
        )
        .accessibilityElement()
        .accessibilityLabel("Halten zum Sprechen")
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("radio.talk")
    }
}
