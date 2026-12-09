import Foundation

/// Wofür die App als Gast an fremde Mesh-Nodes geht (mesh.GuestNodes in der App, „Nodes von Kontakten nutzen“): Gegenüber, die
/// gerade gebraucht werden und mit denen sie keinen eigenen Node teilt. Gebraucht wird ein Gerät
///  - im laufenden Anruf,
///  - im gerade offenen Chat (Online-Status, Tippen),
///  - mit wartenden Nachrichten: [hold] lang nach der neuesten, [wakeHold] nach einem Weckruf (bis es sich melden kann) und danach
///    alle [retryEvery] für [retryWindow] – so steht keine Gastverbindung tagelang offen, nur weil jemand sein Handy aus hat.
/// Bloße Bestätigungen öffnen keinen Gast-Node, gehen aber mit, wenn dort ohnehin einer offen ist. Je Gerät gilt der erste seiner
/// Nodes, der nicht gerade ausfällt; höchstens [maxNodes] Gast-Nodes, Wichtigeres zuerst.
public enum GuestNodes {
    public static let maxNodes = 6
    /// Millisekunden, wie in der App.
    public static let hold: Int64 = 10 * 60_000
    public static let wakeHold: Int64 = 3 * 60_000
    public static let retryEvery: Int64 = 30 * 60_000
    public static let retryWindow: Int64 = 2 * 60_000

    /// [own] = eigene Nodes (vereinheitlicht); [calls] = Gegenüber eines Anrufs; [focus] = offener Chat; [pending] = Gerät →
    /// neuester wartender Inhalt (ms, 0 = nur Bestätigungen); [woken] = Gerät → letzter Weckruf; [linked] = schon direkt verbunden;
    /// [down] = Gast-Nodes, die gerade nicht erreichbar sind.
    public struct Inputs: Sendable {
        public var own: Set<String>
        public var calls: Set<String> = []
        public var focus: Set<String> = []
        public var pending: [String: Int64] = [:]
        public var woken: [String: Int64] = [:]
        public var linked: Set<String> = []
        public var down: Set<String> = []
        public var now: Int64

        public init(own: Set<String>, calls: Set<String> = [], focus: Set<String> = [], pending: [String: Int64] = [:], woken: [String: Int64] = [:],
                    linked: Set<String> = [], down: Set<String> = [], now: Int64) {
            self.own = own
            self.calls = calls
            self.focus = focus
            self.pending = pending
            self.woken = woken
            self.linked = linked
            self.down = down
            self.now = now
        }
    }

    /// Gast-Node → Geräte, für die die App dort ist. [nodesOf] = bekannte Nodes eines Geräts (vereinheitlicht).
    public static func plan(_ inputs: Inputs, nodesOf: (String) -> [String]) -> [String: Set<String>] {
        var plan = [String: Set<String>]()
        func place(_ key: String, open: Bool) {
            if inputs.linked.contains(key) { return }
            let nodes = nodesOf(key)
            guard let first = nodes.first, !nodes.contains(where: inputs.own.contains) else { return }
            let node = nodes.first { plan[$0] != nil } ?? nodes.first { !inputs.down.contains($0) } ?? first
            if plan[node] != nil {
                plan[node]?.insert(key)
            } else if open && plan.count < maxNodes {
                plan[node] = [key]
            }
        }
        // Feste Reihenfolge (die App nimmt Mengen in Einfügereihenfolge): sortiert, damit der Plan bei gleichen Eingaben gleich ist.
        for key in inputs.calls.sorted() { place(key, open: true) }
        for key in inputs.focus.sorted() { place(key, open: true) }
        let content = inputs.pending.filter { $0.value > 0 }.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }
        for (key, latest) in content where wanted(latest, woken: inputs.woken[key], now: inputs.now) { place(key, open: true) }
        // Was gerade nicht dran ist bzw. nur Bestätigungen: mit, wo ohnehin ein Gast-Node offen ist.
        for key in inputs.pending.keys.sorted() { place(key, open: false) }
        return plan
    }

    /// Wartender Inhalt seit [latest], zuletzt geweckt [woken]: jetzt als Gast hingehen?
    public static func wanted(_ latest: Int64, woken: Int64?, now: Int64) -> Bool {
        let age = now - latest
        if age < hold { return true }
        if let woken, now - woken < wakeHold { return true }
        return age % retryEvery < retryWindow
    }
}
