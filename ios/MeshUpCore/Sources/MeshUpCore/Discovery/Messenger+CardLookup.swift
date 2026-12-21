import Foundation

/// „In MeshUp schreiben“ an einer geteilten Visitenkarte (Discovery.lookup der App): Ist jemand von der Karte bei MeshUp? Nur mit
/// eingeschaltetem Abgleich – dieselbe Einwilligung wie fürs Adressbuch – und nur über Prüfsummen bei den verbundenen Nodes mit
/// Verzeichnis; Nummern und Adressen verlassen das Gerät nicht.
public enum CardLookupRules {
    /// Eine Visitenkarte nachschlagen: höchstens so viele Nummern und Adressen (Prüfsummen kosten Rechenzeit).
    public static let maxInputs = 12

    /// Eindeutiger Treffer oder nil (mehrere Konten bzw. mehrere Treffer: keiner).
    public static func single(_ matches: [DirectoryMatch]) -> DirectoryMatch? {
        guard matches.count == 1, let m = matches.first, !m.ambiguous else { return nil }
        return m
    }
}

extension Messenger {
    /// Treffer zu einer Visitenkarte [entry] (Name, Nummern, Adressen wie auf der Karte); nil = keiner, Abgleich aus, kein
    /// Verzeichnis-Node, zu viele Angaben oder nicht eindeutig.
    public func lookupCard(_ entry: AddressEntry, countryIso: String?) async -> DirectoryMatch? {
        let s = discoverySettings
        guard s.contactSync else { return nil }
        let nodes = await directoryNodes()
        guard !nodes.isEmpty else { return nil }
        let own = Set([s.phone.map(DiscoveryIds.phoneInput), s.email.map(DiscoveryIds.emailInput)].compactMap { $0 })
        let inputs = DirectoryMatching.inputs([entry], countryIso: countryIso, own: own)
        guard !inputs.isEmpty, inputs.count <= CardLookupRules.maxInputs else { return nil }
        let list = inputs.map(\.input)
        let hashed: [String] = await Task.detached(priority: .userInitiated) { list.map(DiscoveryIds.hash) }.value
        let hashes = Dictionary(zip(list, hashed), uniquingKeysWith: { a, _ in a })
        var found: [String: [(key: String, node: String)]] = [:]
        let ids = Array(Set(hashed)).sorted()
        for node in nodes {
            guard let reply = await relay.mailboxCall(node, RelayMessage(["t": "dir-lookup", "ids": ids]), last: "dir-result")?.last else { continue }
            for m in (reply.fields["matches"] as? [[String: Any]]) ?? [] {
                if let id = m["id"] as? String, let key = m["key"] as? String { found[id, default: []].append((key, node)) }
            }
        }
        return CardLookupRules.single(DirectoryMatching.merge([entry], inputs: inputs, hashes: hashes, found: found, myKey: myKey))
    }

    /// „In MeshUp schreiben“: Schon Kontakt – einfach schreiben; sonst wie ein Vorschlag aus dem Adressbuch (Kontaktanfrage,
    /// unverifiziert, mit dem Namen von der Karte). Liefert den Chat.
    public func writeFromCard(_ match: DirectoryMatch, name: String) async throws -> String {
        if store.contact(match.key)?.saved == true { return match.key }
        var m = match
        let clean = DiscoveryIds.javaTrim(name)
        if !clean.isEmpty { m.name = clean }
        return try await addDirectoryMatch(m)
    }
}
