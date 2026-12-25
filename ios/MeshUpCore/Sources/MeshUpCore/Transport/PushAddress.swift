import Foundation

/// Eigene Push-Adresse (APNs) aus dem Geräte-Token: https://<APNs-Name eines eigenen Nodes>/apns/<Token>.
enum PushAddress {
    /// Welche Adresse ab jetzt gilt. [current]: die gespeicherte; [offered]: APNs-Namen der gerade verbundenen eigenen Nodes;
    /// [allConnected]: alle eingestellten Nodes sind verbunden – erst dann heißt ein fehlender Name „bietet kein APNs an“.
    ///
    /// Beim Start liefert iOS das Token meist, bevor der Node verbunden ist. Die bekannte Adresse bleibt dann stehen, sonst ginge
    /// bei jedem Start zweimal ein neues Profil an alle Kontakte (Adresse weg, Adresse wieder da).
    static func next(current: String?, token: String?, offered: [String], allConnected: Bool) -> String? {
        guard let token else { return nil }
        let candidates = offered.map { "https://\($0)/apns/\(token)" }
        if let current, candidates.contains(current) { return current }
        if allConnected { return candidates.first }
        // Der Node der bekannten Adresse kommt vielleicht noch.
        if let current, current.hasSuffix("/apns/\(token)") { return current }
        return candidates.first ?? current
    }
}
