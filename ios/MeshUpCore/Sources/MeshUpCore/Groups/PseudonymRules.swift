import Foundation

/// Anonyme Gruppen (Pseudonyme) auf allen eigenen Geräten – Regeln ohne Plattform (devices/PseudonymRules.kt der App, Mehrgeräte
/// Phase 7).
///
/// **Ein Pseudonym = ein Schlüssel P auf allen Geräten.** Nach außen bleibt P ein einziger Empfänger: Mitglieder schicken genau
/// einen Umschlag an P, eine Geräteliste von P gibt es nicht (sie verriete mit der Zahl der Geräte einen Fingerabdruck zur Liste
/// des Kontos).
///
/// **Weiterreichen über das Pseudonym selbst.** Das Gerät, das einen Umschlag an P öffnet, reicht den Inhalt an die anderen Geräte
/// mit P weiter („pseudo“), ebenso, was es selbst als P schickt – von P an einen Zustellschlüssel Q je Gerät, den nur die eigenen
/// Geräte kennen (kein Konto-, kein Geräteschlüssel).
///
/// **Den Schlüssel P bekommt ein Gerät nur über eine direkte Verbindung in der Nähe** (WLAN, Bluetooth – nie über einen Mesh-Node,
/// nie in Umschlägen), frühestens [minAgeMs] nach dem Beitritt und nach einer zufälligen Wartezeit ab dem Verbindungsaufbau. Auch
/// das Weiterreichen sammelt und wartet zufällig ([fanoutDelay]).
public enum PseudonymRules {
    /// Frühestens so lange nach dem Beitritt geht ein Pseudonym an ein anderes eigenes Gerät.
    public static let minAgeMs: Int64 = 10 * 60_000

    /// Zufällige Wartezeit nach dem Verbindungsaufbau, bevor ein Pseudonym übergeben wird.
    public static let offerDelayMinMs: Int64 = 30_000
    public static let offerDelayMaxMs: Int64 = 180_000

    /// Kommt in dieser Zeit keine Bestätigung, gilt die Übergabe als gescheitert (neuer Versuch bei der nächsten Verbindung).
    public static let acceptTimeoutMs: Int64 = 120_000

    /// Weiterreichen an die anderen Geräte mit P: so lange sammeln (zufällig).
    public static let fanoutDelayMinMs: Int64 = 5_000
    public static let fanoutDelayMaxMs: Int64 = 45_000

    /// Höchstens so viele Geräte je Pseudonym (wie Handys je Konto).
    public static let maxDevices = 4

    /// Höchstens so viele Einträge eines Abgleichs übernimmt ein Gerät (IncomingHandler.MAX_PSEUDONYM_ITEMS).
    public static let maxItems = 200

    /// Zufällige Wartezeit nach dem Verbindungsaufbau.
    public static func offerDelay<R: RandomNumberGenerator>(using random: inout R) -> Int64 {
        Int64.random(in: offerDelayMinMs...offerDelayMaxMs, using: &random)
    }

    public static func offerDelay() -> Int64 {
        var g = SystemRandomNumberGenerator()
        return offerDelay(using: &g)
    }

    /// Zufällige Sammelzeit vor dem Weiterreichen.
    public static func fanoutDelay<R: RandomNumberGenerator>(using random: inout R) -> Int64 {
        Int64.random(in: fanoutDelayMinMs...fanoutDelayMaxMs, using: &random)
    }

    public static func fanoutDelay() -> Int64 {
        var g = SystemRandomNumberGenerator()
        return fanoutDelay(using: &g)
    }

    /// Wann ein Pseudonym (beigetreten bzw. hier angekommen um [createdAt]) über eine seit [linkUpAt] bestehende Verbindung
    /// frühestens übergeben wird: nicht vor [minAge] nach dem Beitritt und nicht vor der zufälligen Wartezeit [delay].
    public static func offerAt(createdAt: Int64, linkUpAt: Int64, delay: Int64, minAge: Int64 = minAgeMs) -> Int64 {
        max(createdAt + minAge, linkUpAt + delay)
    }

    /// Bekommt das eigene Gerät [peer] das Pseudonym? Nur über eine Verbindung in der Nähe ([nearby]), nur ein anderes Gerät der
    /// eigenen aktuellen Liste ([ownDevice]), das es versteht ([supports], Hello.FEATURE_DEVICE_GROUPS), das P noch nicht hat
    /// ([haveDevices] = Geräte mit Zustellschlüssel für P), solange die Gruppe aktiv ist und noch Platz ist ([maxDevices]).
    public static func mayOffer(peer: String, thisDevice: String, nearby: Bool, ownDevice: Bool, supports: Bool, haveDevices: [String],
                                groupActive: Bool) -> Bool {
        nearby && ownDevice && supports && groupActive && peer != thisDevice && !haveDevices.contains(peer)
            && Set(haveDevices + [thisDevice]).count < maxDevices
    }

    /// Nimmt dieses Gerät ein angebotenes Pseudonym an? Nur über eine Verbindung in der Nähe von einem Gerät der eigenen aktuellen
    /// Liste – und nur, wenn die Gruppe hier nicht schon unter einer anderen eigenen Identität besteht.
    public static func mayAccept(nearby: Bool, ownDevice: Bool, conflictingGroup: Bool) -> Bool {
        nearby && ownDevice && !conflictingGroup
    }

    /// Zustellschlüssel, an die dieses Gerät ([thisDevice]) weiterreicht: die der anderen eigenen Geräte mit P ([rows]:
    /// Zustellschlüssel → Gerät), ohne widerrufene ([current] = Geräte der eigenen aktuellen Liste).
    public static func fanoutTargets(_ rows: [String: String], thisDevice: String, current: [String]) -> [String] {
        let listed = Set(current)
        return rows.filter { $0.value != thisDevice && listed.contains($0.value) }.keys.sorted()
    }

    /// Reicht dieses Gerät einen Inhalt weiter, den es als P von einem Mitglied bekommen hat? Was die Gruppe betrifft – nicht
    /// Beitrittsanfragen (die entscheidet das Gerät, das sie geöffnet hat) und nichts, was Pseudonyme ohnehin nicht annehmen.
    /// Den Live-Standort („loc“) kennt iOS nicht, reicht ihn aber weiter.
    public static func forwardable(_ content: Payload) -> Bool {
        switch content {
        case .message(let m): return m.groupId != nil
        case .readReceipt, .group(.update), .group(.leave), .delete, .edit, .addLinkPreview, .timer, .reaction, .vote, .pollClose, .pin,
             .media(.opened):
            return true
        case .unknown(let type): return type == locationType
        default: return false
        }
    }

    /// Was dieses Gerät als P geschickt hat und die anderen Geräte mit P übernehmen (wie der Abgleich des Kontos).
    public static func mirrorable(_ content: Payload) -> Bool {
        switch content {
        case .message(let m): return m.groupId != nil
        case .edit, .delete, .reaction, .vote, .pollClose, .addLinkPreview, .pin, .timer, .group(.update), .group(.leave), .readReceipt:
            return true
        case .unknown(let type): return type == locationType
        default: return false
        }
    }

    /// Payload.LocationUpdate der App.
    static let locationType = "loc"

    /// Gruppe, zu der ein Inhalt gehört (PseudonymFanout.enqueue): Inhalte mit Gruppen-ID nur in dieser Gruppe; nil = ohne Bezug.
    static func groupOf(_ content: Payload) -> String?? {
        switch content {
        case .message(let m): return .some(m.groupId)
        case .group(.update(let u)): return .some(u.groupId)
        case .group(.leave(let groupId, _)): return .some(groupId)
        case .timer(let g, _, _), .reaction(_, _, let g, _), .vote(_, _, let g, _), .pollClose(_, let g, _, _), .pin(_, _, let g, _):
            return .some(g)
        default: return .none
        }
    }

    /// Gesammelte Einträge in Umschläge teilen: der Reihe nach, so viele je Umschlag, wie [fits] erlaubt ([sizes] = kodierte Größe
    /// je Eintrag). Ein Eintrag, der allein nicht passt, geht allein (das Versiegeln lehnt ihn dann ab).
    public static func batches(_ sizes: [Int], fits: (Int) -> Bool) -> [Range<Int>] {
        var out = [Range<Int>]()
        var start = 0
        var total = 0
        for i in sizes.indices {
            if i > start && !fits(total + sizes[i]) {
                out.append(start..<i)
                start = i
                total = 0
            }
            total += sizes[i]
        }
        if start < sizes.count { out.append(start..<sizes.count) }
        return out
    }

    /// Passt ein Inhalt dieser Größe versiegelt in einen Umschlag (PayloadBudget.fitsEncoded: 4 KiB Spielraum)?
    static func fitsEncoded(_ size: Int) -> Bool {
        EnvelopeCrypto.sealedSize(size) + 4096 <= Envelope.maxSize
    }
}
