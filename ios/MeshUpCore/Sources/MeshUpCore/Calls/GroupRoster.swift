import Foundation

/// Stand eines anderen Teilnehmers im Gruppenanruf – aus meiner Sicht (PeerState der App).
public enum PeerState: Sendable, Equatable, CaseIterable {
    /// Eingeladen, noch keine Antwort.
    case invited
    /// Es klingelt bei ihm.
    case ringing
    /// Laut einem anderen Teilnehmer im Anruf; er selbst hat sich noch nicht gemeldet.
    case connecting
    /// Im Anruf, Ton fließt.
    case joined
    /// Im Anruf, aber die Verbindung zu ihm ist gerade weg.
    case reconnecting
    case declined
    case busy
    case noAnswer
    /// Soll im Anruf sein, meldet sich aber nicht.
    case unreachable
    case left

    /// Im Anruf oder auf dem Weg hinein – wird nicht noch einmal eingeladen (IN_OR_RINGING).
    public var inOrRinging: Bool { [.invited, .ringing, .connecting, .joined, .reconnecting].contains(self) }
    /// Abgeschlossen – ein ausdrücklich erneutes Einladen klingelt wieder.
    var closed: Bool { [.declined, .busy, .noAnswer, .unreachable, .left].contains(self) }
}

/// Wer in einem Gruppenanruf ist (call/GroupRoster.kt). Was ein Teilnehmer selbst meldet (JOIN, PRESENT, LEAVE, RINGING, REJECT),
/// zählt; Listen anderer (CallSignal.members) sind nur Hinweise (.connecting), bis er sich selbst meldet. Reihenfolge wie
/// eingetragen. Nicht thread-sicher.
struct GroupRoster: Sendable {
    private struct Entry: Sendable {
        var state: PeerState
        var since: Int64
    }

    private let now: @Sendable () -> Int64
    private var order = [String]()
    private var entries = [String: Entry]()

    init(now: @escaping @Sendable () -> Int64 = { Store.now() }) {
        self.now = now
    }

    var keys: [String] { order }

    func state(_ key: String) -> PeerState? { entries[key]?.state }

    /// Alle in der Reihenfolge des Eintragens.
    func states() -> [(key: String, state: PeerState)] { order.compactMap { k in entries[k].map { (k, $0.state) } } }

    private mutating func set(_ key: String, _ state: PeerState) {
        if let e = entries[key] {
            if e.state != state { entries[key] = Entry(state: state, since: now()) }
        } else {
            order.append(key)
            entries[key] = Entry(state: state, since: now())
        }
    }

    /// Eingeladen. [again] = ausdrücklich erneut (auch nach Ablehnen oder Verlassen).
    mutating func invite(_ key: String, again: Bool = false) {
        let s = entries[key]?.state
        if s == nil || (again && s!.closed) { set(key, .invited) }
    }

    /// Laut einem anderen Teilnehmer im Anruf. Überschreibt nichts, was er selbst gemeldet hat.
    mutating func hint(_ key: String) {
        let s = entries[key]?.state
        if s == nil || s == .invited || s == .ringing || s == .noAnswer { set(key, .connecting) }
    }

    mutating func ringing(_ key: String) {
        let s = entries[key]?.state
        if s == nil || s == .invited || s == .noAnswer { set(key, .ringing) }
    }

    /// JOIN oder PRESENT von ihm selbst.
    mutating func joined(_ key: String) { set(key, .joined) }

    mutating func left(_ key: String) {
        if entries[key] != nil { set(key, .left) }
    }

    /// Abgelehnt bzw. besetzt – gilt nicht mehr, wenn er längst drin ist (verspätetes Signal).
    mutating func rejected(_ key: String, busy: Bool) {
        let s = entries[key]?.state
        if s != .joined && s != .reconnecting { set(key, busy ? .busy : .declined) }
    }

    mutating func linkLost(_ key: String) {
        if entries[key]?.state == .joined { set(key, .reconnecting) }
    }

    /// Verbindung wieder da – ob er noch im Anruf ist, klärt das PRESENT, das wir ihm dann schicken.
    mutating func linkBack(_ key: String) {
        if entries[key]?.state == .reconnecting { set(key, .joined) }
    }

    /// Fristen: Wer nicht abnimmt, gilt nach [ringMs] als „keine Antwort“; wer laut anderen drin ist, sich aber nicht meldet,
    /// nach [confirmMs] als nicht erreichbar; eine abgerissene Verbindung nach [graceMs] als verlassen. true = etwas geändert.
    mutating func expire(ringMs: Int64, confirmMs: Int64, graceMs: Int64) -> Bool {
        let t = now()
        var changed = false
        for key in order {
            guard let e = entries[key] else { continue }
            let next: PeerState?
            switch e.state {
            case .invited, .ringing: next = t - e.since >= ringMs ? .noAnswer : nil
            case .connecting: next = t - e.since >= confirmMs ? .unreachable : nil
            case .reconnecting: next = t - e.since >= graceMs ? .left : nil
            default: next = nil
            }
            guard let next else { continue }
            entries[key] = Entry(state: next, since: t)
            changed = true
        }
        return changed
    }

    /// An sie geht mein Ton.
    func audioTargets() -> Set<String> { keys(in: [.joined, .reconnecting]) }

    /// Mit ihnen läuft etwas: Verbindungen bevorzugt halten bzw. aufbauen.
    func watched() -> Set<String> { keys(in: [.invited, .ringing, .connecting, .joined, .reconnecting]) }

    /// Klingelt noch irgendwo (oder ist auf dem Weg dorthin)?
    func anyPending() -> Bool { entries.values.contains { [.invited, .ringing, .connecting].contains($0.state) } }

    func anyJoined() -> Bool { entries.values.contains { $0.state == .joined } }

    /// Im Anruf, auch wenn die Verbindung gerade weg ist.
    func anyActive() -> Bool { entries.values.contains { $0.state == .joined || $0.state == .reconnecting } }

    private func keys(in states: Set<PeerState>) -> Set<String> {
        Set(entries.filter { states.contains($0.value.state) }.keys)
    }
}
