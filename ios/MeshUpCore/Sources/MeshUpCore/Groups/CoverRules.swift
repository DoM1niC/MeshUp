import Foundation

/// Was eine Verbindung im Inventar angeboten bekommt (mesh/InventoryRules.kt der App, MeshEngine.onLinkUp, distribute) – reine
/// Logik.
///
/// In der Nähe (WLAN, Bluetooth): eigene Umschläge an alle, fremde (zum Weiterreichen) auch. Über eine Verbindung, die nicht in
/// der Nähe ist (Tunnel am Mesh-Node), nützt der Kopf eines eigenen Umschlags an jemand anderen nur, wenn ihn das Gegenüber
/// öffnen könnte, ohne dass wir es ihm ansehen: an ein Pseudonym (anonymes Mitglied einer Gruppe, sein Gerät kennen wir nicht)
/// oder an ein eigenes Gerät. iOS reicht nichts weiter und hat keine weiteren eigenen Geräte – es bietet darum überall nur an,
/// was an Pseudonyme anderer geht ([PseudonymRouting.offers]).
public enum InventoryRules {
    /// Gehört ein Umschlag ins Inventar für eine Verbindung? [own] = eigener Umschlag, [tag] = sein Empfänger-Tag; [nearby] =
    /// Verbindung in der Nähe, [ownDevice] = Gegenüber ist ein eigenes Gerät, [hiddenTags] = Tags der Pseudonyme (anonyme
    /// Mitglieder), deren Gerät wir nicht kennen. Was direkt an das Gegenüber geht (sein Tag), schickt onLinkUp vorher selbst.
    public static func offer(own: Bool, tag: String, nearby: Bool, ownDevice: Bool, hiddenTags: Set<String>) -> Bool {
        if nearby { return true }
        if !own { return false }
        if ownDevice { return true }
        return hiddenTags.contains(tag)
    }
}

/// Tarnabruf über Verbindungen, die nicht in der Nähe sind (mesh/CoverRules.kt der App) – reine Logik.
///
/// Wer Pseudonyme hat (anonyme Gruppen), fordert aus einem Inventar nicht nur an, was an ihn geht: Sonst sähe der Anbietende an
/// der Auswahl, welche Pseudonym-Tags zu diesem Gerät gehören. Für alles außer dem Tag dieses Geräts ([select], `open`) gilt eine
/// **einheitliche** Regel – sie hängt nie davon ab, ob ein Umschlag uns gehört:
/// - Nennt der Anbietende die Größe (Frame INVENTORY_SIZES): im WLAN alles, im Mobilfunk nur kleine Umschläge (bis
///   [smallBytes] – Text, Reaktionen, Stände). Große an Pseudonyme kommen dann im WLAN bzw. in der Nähe an – auch die eigenen.
/// - Ohne Größe (ältere Versionen): im WLAN alles, im Mobilfunk höchstens [unknownPerInventory] zufällige je Inventar; was zur
///   Tarnung kam und fremd war, wird nie erneut geholt.
/// - Je Tag und Netzart höchstens so viele fremde Bytes ([Budget]); ist es aufgebraucht, holt das Gerät über solche
///   Verbindungen bis zum nächsten Tag nichts mehr für Pseudonyme (auch nichts Eigenes) – lieber später als verraten.
public enum CoverRules {
    /// Bis zu dieser Größe holt das Gerät zur Tarnung auch im Mobilfunk.
    public static let smallBytes = 16 * 1024
    /// Ohne bekannte Größe höchstens so viele je Inventar im Mobilfunk.
    public static let unknownPerInventory = 4
    /// Fremde Bytes je Tag, die der Tarnabruf über den Mobilfunk bzw. sonst kosten darf.
    public static let meteredDaily: Int64 = 4 * 1024 * 1024
    public static let unmeteredDaily: Int64 = 64 * 1024 * 1024
    static let dayMs: Int64 = 24 * 3_600_000

    /// Ein Eintrag im Inventar: ID, Empfänger-Tag und – falls der Anbietende sie nennt – Größe in Byte.
    public struct Offer: Equatable, Sendable {
        public var id: String
        public var tag: String
        public var size: Int?

        public init(id: String, tag: String, size: Int?) {
            self.id = id
            self.tag = tag
            self.size = size
        }
    }

    /// Was aus [offers] angefordert wird: alles an [open] (der eigene Gerätetag), mit [cover] (wir haben Pseudonyme) dazu nach
    /// der einheitlichen Regel – zufällig gemischt, bis höchstens [budgetLeft] Byte (unbekannte Größe zählt wie [smallBytes]).
    public static func select<R: RandomNumberGenerator>(_ offers: [Offer], open: Set<String>, cover: Bool, metered: Bool, budgetLeft: Int64,
                                                        random: inout R) -> [String] {
        var out = offers.filter { open.contains($0.tag) }.map(\.id)
        guard cover, budgetLeft > 0 else { return out }
        var spent: Int64 = 0
        var unknown = 0
        for o in offers.filter({ !open.contains($0.tag) }).shuffled(using: &random) {
            if let size = o.size {
                if metered && size > smallBytes { continue }
            } else if metered && unknown >= unknownPerInventory {
                continue
            }
            let cost = Int64(o.size ?? smallBytes)
            if spent + cost > budgetLeft { continue }
            spent += cost
            if o.size == nil { unknown += 1 }
            out.append(o.id)
        }
        return out
    }

    public static func select(_ offers: [Offer], open: Set<String>, cover: Bool, metered: Bool, budgetLeft: Int64) -> [String] {
        var random = SystemRandomNumberGenerator()
        return select(offers, open: open, cover: cover, metered: metered, budgetLeft: budgetLeft, random: &random)
    }

    /// Fremde Bytes des Tarnabrufs je Tag (UTC) und Netzart – nur im Speicher; nach einem Neustart fängt der Tag neu an.
    public struct Budget: Sendable {
        let meteredDaily: Int64
        let unmeteredDaily: Int64
        private var day: Int64 = -1
        private var metered: Int64 = 0
        private var unmetered: Int64 = 0

        public init(meteredDaily: Int64 = CoverRules.meteredDaily, unmeteredDaily: Int64 = CoverRules.unmeteredDaily) {
            self.meteredDaily = meteredDaily
            self.unmeteredDaily = unmeteredDaily
        }

        public mutating func left(metered isMetered: Bool, now: Int64) -> Int64 {
            roll(now)
            return isMetered ? meteredDaily - metered : unmeteredDaily - unmetered
        }

        public mutating func spend(metered isMetered: Bool, bytes: Int, now: Int64) {
            roll(now)
            if isMetered { metered += Int64(bytes) } else { unmetered += Int64(bytes) }
        }

        private mutating func roll(_ now: Int64) {
            let today = now / CoverRules.dayMs
            guard today != day else { return }
            day = today
            metered = 0
            unmetered = 0
        }
    }
}

/// Reproduzierbarer Zufall für Tests und gemischte Auswahl (SplitMix64).
public struct SeededRandom: RandomNumberGenerator, Sendable {
    private var state: UInt64

    public init(seed: UInt64) { state = seed }

    public mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}
