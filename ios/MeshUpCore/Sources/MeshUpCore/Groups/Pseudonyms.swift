import Foundation

/// Anonym beitreten (data/Identities.kt der App): Ein Pseudonym ist ein eigenes Schlüsselpaar für genau eine Gruppe, der man
/// anonym beigetreten ist – die anderen Mitglieder sehen nur diesen Schlüssel und einen Fantasienamen: kein Profilbild, kein
/// Banner, keine Verbindung zur Hauptidentität. Alles in dieser Gruppe geht mit dem Pseudonym hinaus (versiegelt und signiert),
/// nie ins Postfach eines Mesh-Nodes (das Ablage-Token gehört zur Hauptidentität), ohne Profil, Postfach-Hinweis,
/// Tipp-Anzeige oder Online-Status. An das Pseudonym kommt nur, was zu seiner Gruppe gehört ([onPseudonymContent]).
///
/// Abweichung: Die App versiegelt den privaten Schlüssel mit dem Android-Keystore; iOS mit einem aus der eigenen Identität
/// abgeleiteten Schlüssel ([PseudonymSeal]) – im Klartext steht er nie in der Datenbank, und ein Kontoarchiv (Datenbank samt
/// Identität) bringt ihn mit zurück. Auf die anderen eigenen Geräte kommt ein Pseudonym nur über eine direkte Verbindung in der
/// Nähe (Groups/Messenger+PseudonymDevices.swift); danach reichen sie einander weiter, was an P ging bzw. von P kam
/// (Groups/Messenger+PseudonymFanout.swift).
enum PseudonymSeal {
    static let label = "MeshUp-pseudonym-seal/1"
    static let nonceSize = 12

    /// Privater Schlüssel von [keys], versiegelt: Nonce ‖ Chiffretext (ChaCha20-Poly1305, mit dem öffentlichen Schlüssel als AD).
    static func seal(_ keys: KeyPair, identity: KeyPair) throws -> Data {
        let nonce = Crypto.randomBytes(nonceSize)
        return nonce + (try Crypto.aeadEncrypt(key: key(identity), nonce: nonce, ad: keys.publicKey, plaintext: keys.privateKey))
    }

    /// Pseudonym [publicKey] aus [sealed]; nil = nicht lesbar bzw. passt nicht.
    static func open(_ sealed: Data, publicKey: Data, identity: KeyPair) -> KeyPair? {
        guard sealed.count > nonceSize + 16 else { return nil }
        let nonce = sealed.bytes(0..<nonceSize)
        let body = sealed.bytes(nonceSize..<sealed.count)
        guard let raw = try? Crypto.aeadDecrypt(key: key(identity), nonce: nonce, ad: publicKey, ciphertext: body),
              let keys = try? KeyPair.fromPrivate(raw), keys.publicKey == publicKey else { return nil }
        return keys
    }

    private static func key(_ identity: KeyPair) -> Data { Crypto.derive(secret: identity.privateKey, label: label) }
}

/// Ein eigenes Pseudonym, wie es gespeichert ist (IdentityEntity der App).
struct PseudonymRecord: Sendable, Equatable {
    var key: String
    var sealed: Data
    var name: String
    var groupId: String
    var createdAt: Int64
}

extension Store {
    func insertPseudonym(_ p: PseudonymRecord) {
        try? db.execute("INSERT OR REPLACE INTO group_pseudonyms(key, sealed, name, group_id, created_at) VALUES(?, ?, ?, ?, ?)",
                        [.text(p.key), .blob(p.sealed), .text(p.name), .text(p.groupId), .int(p.createdAt)])
    }

    func pseudonyms() -> [PseudonymRecord] {
        ((try? db.query("SELECT * FROM group_pseudonyms ORDER BY created_at")) ?? []).map(Store.pseudonymRecord)
    }

    func pseudonym(_ key: String) -> PseudonymRecord? {
        (try? db.query("SELECT * FROM group_pseudonyms WHERE key = ?", [.text(key)]))?.first.map(Store.pseudonymRecord)
    }

    /// Ist [key] ein eigenes Pseudonym?
    func isPseudonym(_ key: String) -> Bool {
        !((try? db.query("SELECT 1 AS x FROM group_pseudonyms WHERE key = ?", [.text(key)])) ?? []).isEmpty
    }

    /// Schlüssel anonymer Mitglieder aller Gruppen (GroupDao.anonymousMemberKeys).
    func anonymousMemberKeys() -> Set<String> {
        Set(((try? db.query("SELECT DISTINCT key FROM group_members WHERE anonymous = 1")) ?? []).compactMap { $0.text("key") })
    }

    private static func pseudonymRecord(_ r: SQLiteDatabase.Row) -> PseudonymRecord {
        PseudonymRecord(key: r.text("key") ?? "", sealed: r.blob("sealed") ?? Data(), name: r.text("name") ?? "", groupId: r.text("group_id") ?? "",
                        createdAt: r.int("created_at"))
    }
}

extension Messenger {
    // ---------------------------------------------------------------- Eigene Identitäten

    /// Neues Pseudonym [name] für Gruppe [groupId] (Identities.createPseudonym) – die Engine öffnet ab jetzt Umschläge daran.
    func createPseudonym(name: String, groupId: String) async throws -> KeyPair {
        let keys = KeyPair.generate()
        store.insertPseudonym(PseudonymRecord(key: keys.publicKey.hex, sealed: try PseudonymSeal.seal(keys, identity: identity), name: name,
                                              groupId: groupId, createdAt: Store.now()))
        await engine.addIdentity(keys)
        return keys
    }

    /// Schlüsselpaar des eigenen Pseudonyms [key]; nil = keins bzw. nicht lesbar.
    func pseudonymKeys(_ key: String) -> KeyPair? {
        guard let p = store.pseudonym(key), let publicKey = Data(hex: key) else { return nil }
        let keys = PseudonymSeal.open(p.sealed, publicKey: publicKey, identity: identity)
        if keys == nil { log.error("Pseudonym \(String(key.prefix(8)), privacy: .public) nicht lesbar") }
        return keys
    }

    /// Beim Start: alle eigenen Pseudonyme der Engine melden.
    func startPseudonyms() async {
        for p in store.pseudonyms() {
            if let keys = pseudonymKeys(p.key) { await engine.addIdentity(keys) }
        }
        // Zustellschlüssel und Weiterreichen für die anderen eigenen Geräte mit einem Pseudonym.
        await startPseudonymDevices()
    }

    /// Eigener Schlüssel – die Hauptidentität oder ein eigenes Pseudonym (Identities.isMine).
    func isMine(_ key: String?) -> Bool {
        guard let key else { return false }
        return key == myKey || store.isPseudonym(key)
    }

    // ---------------------------------------------------------------- Eigene Identität je Gruppe

    /// Unter welcher Identität bin ich in [g] (ChatRepository.selfOf): das Pseudonym bzw. die Hauptidentität.
    func selfKey(of g: GroupInfo) -> String { g.selfKey ?? myKey }

    func selfKey(in groupId: String) -> String { store.group(groupId)?.selfKey ?? myKey }

    /// Schlüssel, mit denen in [g] versiegelt und signiert wird (ChatRepository.senderOf). nil = das Pseudonym fehlt – dann geht
    /// nichts hinaus, niemals still mit der Hauptidentität (das deckte die anonyme Gruppe auf).
    func senderKeys(of g: GroupInfo) -> KeyPair? {
        guard let key = g.selfKey else { return identity }
        return pseudonymKeys(key)
    }

    func senderKeys(in groupId: String) -> KeyPair? {
        store.group(groupId).flatMap { senderKeys(of: $0) }
    }

    /// Bin ich in [chat] (Gruppe) unter einem Pseudonym? Öffentlich für die Oberfläche: Pseudonym-Chats erscheinen nie in
    /// Kurzbefehlen, beim Teilen oder in Widgets, Status lassen sich dorthin nicht teilen, Kontaktanfragen gehen von dort nicht.
    public nonisolated func isPseudonymChat(_ chat: String) -> Bool {
        GroupStateCodec.isValidGroupId(chat) && store.group(chat)?.selfKey != nil
    }

    /// Eigener Schlüssel im Chat [chat]: in einer anonymen Gruppe das Pseudonym, sonst die Hauptidentität – für eigene
    /// Reaktionen, Stimmen und Erwähnungen.
    public nonisolated func chatSelfKey(_ chat: String) -> String {
        GroupStateCodec.isValidGroupId(chat) ? (store.group(chat)?.selfKey ?? myKey) : myKey
    }

    /// Fantasiename, unter dem man in [chat] anonym ist (wie ihn die Gruppe kennt, vor der Aufnahme der beim Beitritt gewählte);
    /// nil = nicht anonym. Für den Hinweis „Du bist hier anonym als …“.
    public nonisolated func anonymousName(_ chat: String) -> String? {
        guard GroupStateCodec.isValidGroupId(chat), let key = store.group(chat)?.selfKey else { return nil }
        let name = store.groupMembers(chat).first { $0.key == key }?.name.nilIfEmpty ?? store.pseudonym(key)?.name.nilIfEmpty
        return name ?? String(localized: "Anonym")
    }

    // ---------------------------------------------------------------- Engine

    /// Schlüssel anonymer Mitglieder, deren Gerät wir nicht kennen (MeshCallbacks.hiddenRecipients): Umschläge an sie bietet das
    /// Inventar jeder Verbindung an.
    func hiddenRecipients() async -> Set<String> {
        store.anonymousMemberKeys()
    }

    // ---------------------------------------------------------------- Eingang an ein Pseudonym

    /// Umschlag an das eigene Pseudonym [recipient] (IncomingHandler.dispatch mit pseudonym = true): nur, was zu dessen Gruppe
    /// gehört. Direktnachrichten, Profile, Postfach-Hinweise, Status, Anrufe, Communitys, Feed, Netze und Mehrgeräte-Hüllen
    /// würden die anonyme Identität mit einer echten verknüpfen – sie fallen still weg (und werden quittiert). Was zur Gruppe
    /// gehört, geht danach an die anderen eigenen Geräte mit dem Pseudonym ([raw] = die Bytes, wie sie kamen).
    func onPseudonymContent(_ sender: String, _ content: Payload, recipient: String, arrival: EnvelopeArrival, raw: Data? = nil) async throws {
        // An den Zustellschlüssel eines eigenen Pseudonyms: nur der Abgleich zwischen den Geräten mit P.
        if let p = store.pseudonymOfDelivery(recipient) { return try await onPseudonymSync(p, sender: sender, content, arrival: arrival) }
        guard store.pseudonym(recipient) != nil, !isMine(sender) else { return }
        if store.contact(sender)?.blocked == true { return }
        try await pseudonymDispatch(sender, content, recipient: recipient, arrival: arrival)
        // An die anderen eigenen Geräte mit diesem Pseudonym (gesammelt, zeitlich entkoppelt).
        pseudonymForward(recipient, from: sender, content, raw: raw)
    }

    /// Inhalt von [sender] an das eigene Pseudonym [recipient] verarbeiten (IncomingHandler.dispatch mit pseudonym = true).
    func pseudonymDispatch(_ sender: String, _ content: Payload, recipient: String, arrival: EnvelopeArrival) async throws {
        switch content {
        case .group(let p):
            try await onGroupPayload(sender, p, arrival: arrival, me: recipient)
        case .message, .reaction, .vote, .pollClose, .timer, .pin, .delete, .edit, .readReceipt, .media(.locationUpdate), .media(.opened):
            _ = try await groupContent(sender, content, me: recipient)
        default:
            log.debug("Inhalt an Pseudonym \(String(recipient.prefix(8)), privacy: .public) verworfen (keine Gruppe)")
        }
    }
}
