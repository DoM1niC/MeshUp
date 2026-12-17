import Foundation

/// Signierte Gruppenstände prüfen und erzeugen (groups/GroupAuth.kt) – reine Logik.
///
/// Vertrauen kommt allein aus der Gruppen-ID: Sie bindet den Gründer F. Ein Stand gilt, wenn Gründer und Zufall die ID ergeben,
/// der setzende Admin B im Stand Admin ist, B ihn signiert hat und (für Geräte, die die Gruppe noch nicht kennen) eine Kette von
/// Ernennungen B ← X ← … ← F führt.
///
/// Mehrgeräte: Signiert ein Zweitgerät eines Admins (`signer` ≠ `by`), muss eine mitgeschickte, vom Admin signierte Geräteliste
/// (`lists`) das Gerät nennen (Verifier.deviceOf wie in der App). Ein iOS-Zweitgerät signiert ebenso – mit seinem Geräteschlüssel
/// und der eigenen, vom Konto signierten Liste ([Signer]); das Hauptgerät signiert als Konto.
public enum GroupAuth {
    public static let maxCerts = 128
    public static let maxLists = 8
    public static let maxChain = 16
    public static let maxChecks = 64

    public enum Check: Equatable, Sendable {
        /// Gültig, gesetzt von Admin [by] (Hex); [chained] = Kette bis zum Gründer geprüft.
        case valid(by: String, chained: Bool)
        case invalid(String)

        public var isValid: Bool {
            if case .valid = self { return true }
            return false
        }
    }

    /// Prüft Stand [u] einer Gruppe mit signierter ID; [chain] = auch die Kette bis zum Gründer verlangen.
    public static func verify(_ u: GroupUpdate, chain: Bool, isRevokedDevice: @escaping (String) -> Bool = { _ in false }) -> Check {
        guard let a = u.auth else { return .invalid("unsigniert") }
        guard let by = a.by else { return .invalid("ohne Admin") }
        guard a.sig != nil else { return .invalid("ohne Signatur") }
        guard by.count == GroupStateCodec.keySize else { return .invalid("Länge") }
        if let s = a.signer, s.count != GroupStateCodec.keySize { return .invalid("Länge des Geräts") }
        guard GroupStateCodec.isSignedId(u.groupId) else { return .invalid("keine signierte Gruppen-ID") }
        guard GroupStateCodec.binds(u.groupId, founder: a.founder, nonce: a.nonce) else { return .invalid("Gründer passt nicht zur Gruppen-ID") }
        if a.certs.count > maxCerts || a.lists.count > maxLists { return .invalid("zu viele Ernennungen") }
        if let problem = structureProblem(u) { return .invalid(problem) }
        guard u.admins.contains(by) else { return .invalid("kein Admin im eigenen Stand") }
        let verifier = Verifier(groupId: u.groupId, certs: a.certs, budget: maxChecks, lists: a.lists, isRevokedDevice: isRevokedDevice)
        let signer = a.signer.flatMap { $0 == by ? nil : $0 }
        if let signer, !verifier.deviceOf(account: by, device: signer) { return .invalid("Gerät gehört nicht zum Admin") }
        var required: [(Data?, Int)] = [(a.sig, 1)]
        if GroupStateCodec.needsFormat2(u) { required.append((a.sig2, 2)) }
        if GroupStateCodec.needsFormat3(u) { required.append((a.sig3, 3)) }
        if GroupStateCodec.needsFormat4(u) { required.append((a.sig4, 4)) }
        for (sig, format) in required {
            guard let sig else { return .invalid("ohne Signatur (Format \(format))") }
            guard sig.count == XEdDSA.signatureSize else { return .invalid("Länge") }
            guard XEdDSA.verify(publicKey: signer ?? by, message: GroupStateCodec.stateMessage(u, by: by, format: format), signature: sig) else {
                return .invalid("Signatur ungültig")
            }
        }
        if chain && verifier.chain(admin: by, founder: a.founder) == nil { return .invalid("keine Kette von Ernennungen bis zum Gründer") }
        return .valid(by: by.hex, chained: chain)
    }

    /// Signatur einer Moderations-Aktion: vom Moderator [GroupModeration.by] selbst (Geräte siehe oben).
    public static func verifyModeration(_ m: GroupModeration, isRevokedDevice: @escaping (String) -> Bool = { _ in false }) -> Check {
        guard m.by.count == GroupStateCodec.keySize else { return .invalid("Länge") }
        if let s = m.signer, s.count != GroupStateCodec.keySize { return .invalid("Länge des Geräts") }
        guard m.sig.count == XEdDSA.signatureSize else { return .invalid("Länge der Signatur") }
        guard m.lists.count <= maxLists else { return .invalid("zu viele Gerätelisten") }
        guard GroupStateCodec.isSignedId(m.groupId) else { return .invalid("keine signierte Gruppen-ID") }
        let signer = m.signer.flatMap { $0 == m.by ? nil : $0 }
        if let signer, !Verifier(groupId: m.groupId, certs: [], budget: maxChecks, lists: m.lists, isRevokedDevice: isRevokedDevice)
            .deviceOf(account: m.by, device: signer) { return .invalid("Gerät gehört nicht zum Moderator") }
        guard XEdDSA.verify(publicKey: signer ?? m.by, message: GroupStateCodec.moderationMessage(m), signature: m.sig) else { return .invalid("Signatur ungültig") }
        return .valid(by: m.by.hex, chained: false)
    }

    /// Aktion [m] (Signatur egal) als Moderator [GroupModeration.by] signieren (GroupAuth.signModeration der App) – mit [keys]
    /// (er selbst) bzw. als sein Gerät mit der vom Konto signierten [deviceList], die dann mitgeht. nil = Gerät ohne Liste.
    public static func signModeration(_ m: GroupModeration, keys: KeyPair, deviceList: SignedDeviceList? = nil,
                                      random: Data = Crypto.randomBytes(64)) throws -> GroupModeration? {
        let device = keys.publicKey == m.by ? nil : keys.publicKey
        if device != nil && deviceList == nil { return nil }
        var bare = m
        bare.signer = device
        bare.lists = device != nil ? deviceList.map { [$0] } ?? [] : []
        bare.sig = Data(count: XEdDSA.signatureSize)
        bare.sig = try XEdDSA.sign(privateKey: keys.privateKey, message: GroupStateCodec.moderationMessage(bare), random: random)
        return bare
    }

    /// Aufbau eines signierten Stands: alle Schlüssel 32 Byte, keiner doppelt, Admins, anonyme und Moderatoren sind Mitglieder,
    /// Moderatoren keine Admins; Beschreibung höchstens 2048 Zeichen; Community-ID signiert.
    public static func structureProblem(_ u: GroupUpdate) -> String? {
        let keys = u.members.map(\.key) + u.admins + u.anonymous + u.banned.map(\.key)
        if keys.contains(where: { $0.count != GroupStateCodec.keySize }) { return "Schlüssellänge" }
        let members = Set(u.members.map(\.key.hex))
        if members.count != u.members.count { return "Mitglied doppelt" }
        let admins = u.admins.map(\.hex)
        let anonymous = u.anonymous.map(\.hex)
        if Set(admins).count != admins.count || Set(anonymous).count != anonymous.count { return "Admin doppelt" }
        if Set(u.banned.map(\.key.hex)).count != u.banned.count { return "Sperre doppelt" }
        if !members.isSuperset(of: admins) || !members.isSuperset(of: anonymous) { return "Admin ohne Mitgliedschaft" }
        if let list = u.moderators {
            if list.contains(where: { $0.count != GroupStateCodec.keySize }) { return "Schlüssellänge" }
            let mods = list.map(\.hex)
            if Set(mods).count != mods.count { return "Moderator doppelt" }
            if !members.isSuperset(of: mods) { return "Moderator ohne Mitgliedschaft" }
            if mods.contains(where: { admins.contains($0) }) { return "Moderator ist Admin" }
        }
        if let d = u.description, d.utf16.count > GroupStateCodec.maxDescription { return "Beschreibung zu lang" }
        if let c = u.communityId, !GroupStateCodec.isSignedId(c) { return "Community-ID" }
        return nil
    }

    /// Kürzeste gültige Kette für [admin] bis zum Gründer [founder] (leer für den Gründer); nil = keine. [lists] = Gerätelisten
    /// für Ernennungen, die ein Gerät eines Admins signiert hat.
    public static func chainOf(_ groupId: String, admin: Data, founder: Data, certs: [AdminCert], lists: [SignedDeviceList] = [],
                               isRevokedDevice: @escaping (String) -> Bool = { _ in false }) -> [AdminCert]? {
        Verifier(groupId: groupId, certs: certs, budget: maxChecks, lists: lists, isRevokedDevice: isRevokedDevice).chain(admin: admin, founder: founder)
    }

    /// Wer signiert (GroupAuth.Signer der App): Admin [by] (Konto bzw. Pseudonym) mit [keys] – by selbst oder ein Gerät von by mit
    /// der vom Konto signierten [deviceList], die es nennt.
    public struct Signer: Sendable {
        public let by: Data
        public let keys: KeyPair
        public let deviceList: SignedDeviceList?

        public init(by: Data, keys: KeyPair, deviceList: SignedDeviceList? = nil) {
            self.by = by
            self.keys = keys
            self.deviceList = deviceList
        }

        /// Als Konto selbst (Hauptgerät, Pseudonym).
        public init(keys: KeyPair) { self.init(by: keys.publicKey, keys: keys) }

        /// Der Geräteschlüssel, wenn ein Gerät für [by] signiert; nil = by selbst.
        public var device: Data? { keys.publicKey == by ? nil : keys.publicKey }
    }

    /// Ergebnis von [sign]: [update] mit Signaturen; [certs] und [lists] = was dieses Gerät danach weiß (neue Ernennungen dazu);
    /// [unchained] = Admins ohne Kette bis zum Gründer (Neulinge nähmen ihre Stände nicht an).
    public struct Signed: Sendable {
        public var update: GroupUpdate
        public var certs: [AdminCert]
        public var lists: [SignedDeviceList]
        public var unchained: [String]
    }

    /// Stand [u] als Admin signieren – wie GroupAuth.sign der App: Für jeden Admin geht eine Kette bis zum Gründer mit; fehlt einem
    /// eine, ernennt ihn der Signierende (sofern er selbst eine hat), dann sig…sig4. Signiert das Hauptgerät als Konto, ersetzt
    /// es Ernennungen, die ein Gerät des Kontos ausgestellt hat, durch eigene; ein Gerät legt seine Liste bei (und die Listen der
    /// Geräte in den Ketten). nil = keine signierte Gruppe, Gründer passt nicht, [signer] ist im Stand kein Admin oder ein Gerät
    /// ohne Liste. [random] liefert je Signatur 64 Byte Zufall (Tests: fest).
    public static func sign(_ u: GroupUpdate, founder: Data, nonce: Data, signer: Signer, known: [AdminCert], lists: [SignedDeviceList],
                            isRevokedDevice: @escaping (String) -> Bool = { _ in false },
                            random: () -> Data = { Crypto.randomBytes(64) }) throws -> Signed? {
        guard GroupStateCodec.isSignedId(u.groupId) else { return nil }
        guard let parts = try signCore(.group, id: u.groupId, admins: u.admins, founder: founder, nonce: nonce, signer: signer, known: known,
                                       lists: lists, isRevokedDevice: isRevokedDevice, random: random) else { return nil }
        // Format 1 für ältere Versionen, 2 (Beschreibung, „nur Admins senden“, Community), 3 („Gruppenanrufe“) und 4 (Moderatoren).
        var bare = u
        bare.auth = nil
        var auth = parts.auth
        auth.sig = try GroupStateCodec.signState(bare, by: signer.by, keys: signer.keys, format: 1, random: random())
        auth.sig2 = try GroupStateCodec.signState(bare, by: signer.by, keys: signer.keys, format: 2, random: random())
        auth.sig3 = try GroupStateCodec.signState(bare, by: signer.by, keys: signer.keys, format: 3, random: random())
        auth.sig4 = try GroupStateCodec.signState(bare, by: signer.by, keys: signer.keys, format: 4, random: random())
        var signed = u
        signed.auth = auth
        return Signed(update: signed, certs: parts.certs, lists: parts.lists, unchained: parts.unchained)
    }

    /// Als Konto [keys] signieren (Hauptgerät, Pseudonym) – ohne Gerätelisten.
    public static func sign(_ u: GroupUpdate, founder: Data, nonce: Data, keys: KeyPair, known: [AdminCert],
                            random: () -> Data = { Crypto.randomBytes(64) }) throws -> Signed? {
        try sign(u, founder: founder, nonce: nonce, signer: Signer(keys: keys), known: known, lists: [], random: random)
    }

    /// Wofür signiert wird: Gruppen und Communitys haben eigene Etiketten für ID und Ernennungen (GroupAuth.Domain der App).
    enum Domain {
        case group, community

        var label: Data { self == .group ? GroupStateCodec.adminLabel : CommunityCodec.adminLabel }

        func binds(_ id: String, founder: Data?, nonce: Data?) -> Bool {
            self == .group ? GroupStateCodec.binds(id, founder: founder, nonce: nonce) : CommunityCodec.binds(id, founder: founder, nonce: nonce)
        }

        func cert(_ id: String, admin: Data, by: Data, keys: KeyPair, random: Data) throws -> AdminCert {
            self == .group ? try GroupStateCodec.cert(id, admin: admin, by: by, keys: keys, random: random)
                : try CommunityCodec.cert(id, admin: admin, by: by, keys: keys, random: random)
        }
    }

    /// Gemeinsames Ergebnis beim Signieren: Vertrauensdaten (ohne Signatur des Stands) und was das Gerät danach weiß.
    struct Parts {
        var auth: GroupAuthInfo
        var certs: [AdminCert]
        var lists: [SignedDeviceList]
        var unchained: [String]
    }

    /// signCore der App – für Gruppen und Communitys.
    static func signCore(_ domain: Domain, id: String, admins: [Data], founder: Data, nonce: Data, signer: Signer, known: [AdminCert],
                         lists: [SignedDeviceList], isRevokedDevice: @escaping (String) -> Bool, random: () -> Data) throws -> Parts? {
        guard domain.binds(id, founder: founder, nonce: nonce) else { return nil }
        let by = signer.by
        guard admins.contains(by) else { return nil }
        let device = signer.device
        if device != nil && signer.deviceList == nil { return nil }
        var allLists = [SignedDeviceList]()
        var seenLists = Set<Data>()
        for l in (signer.deviceList.map { [$0] } ?? []) + lists where seenLists.insert(l.sig).inserted { allLists.append(l) }
        // Als Konto signiert: Ernennungen, die ein Gerät dieses Kontos ausgestellt hat, durch eigene ersetzen (sie hingen sonst an
        // einer Geräteliste – ein später widerrufenes Gerät nähme sie mit).
        var certs = [AdminCert]()
        var seen = Set<Data>()
        for c in known {
            let cert = device == nil && c.by == by && c.signer != nil ? try domain.cert(id, admin: c.admin, by: by, keys: signer.keys, random: random()) : c
            if seen.insert(cert.sig).inserted { certs.append(cert) }
        }
        // Beim Signieren ohne Obergrenze: Die Ernennungen kennt dieses Gerät schon, jede wird höchstens einmal geprüft.
        let verifier = Verifier(groupId: id, certs: certs, budget: Int.max, label: domain.label, lists: allLists, isRevokedDevice: isRevokedDevice)
        let own = verifier.chain(admin: by, founder: founder)
        var chains = [(String, AdminCert)]()
        var unchained = [String]()
        for admin in admins.sorted(by: GroupStateCodec.less) {
            var chain = verifier.chain(admin: admin, founder: founder)
            if chain == nil, let own, admin != by {
                let issued = try domain.cert(id, admin: admin, by: by, keys: signer.keys, random: random())
                certs.append(issued)
                verifier.trust(issued)
                chain = [issued] + own
            }
            if let chain {
                for c in chain where !chains.contains(where: { $0.0 == c.sig.hex }) { chains.append((c.sig.hex, c)) }
            } else {
                unchained.append(admin.hex)
            }
        }
        let included = chains.map(\.1)
        // Gerätelisten nur, soweit Geräte signiert haben: dieses selbst und Geräte in den Ketten.
        var devices = included.compactMap { c in c.signer.map { (c.by, $0) } }
        if let device { devices.append((by, device)) }
        devices = devices.filter { $0.0 != $0.1 }
        let used = allLists.filter { list in
            guard let body = try? DeviceListBody.decode(list.body) else { return false }
            return devices.contains { account, key in body.account == account && body.devices.contains { $0.key == key } }
        }
        let auth = GroupAuthInfo(founder: founder, nonce: nonce, by: by, signer: device, certs: Array(included.prefix(maxCerts)),
                                 lists: Array(used.prefix(maxLists)))
        return Parts(auth: auth, certs: certs, lists: allLists, unchained: unchained)
    }

    /// Prüft Ernennungen eines Stands; merkt sich Ergebnisse, zählt Signaturprüfungen bis [budget].
    final class Verifier {
        private let groupId: String
        private var certs: [AdminCert]
        private var valid = [Int: Bool]()
        private var checks = 0
        private let budget: Int
        /// Etikett der Ernennungen: Gruppen bzw. Communitys (CommunityCodec.adminLabel) – eine taugt nie für das andere.
        private let label: Data
        /// Mitgeschickte Gerätelisten (Zweitgeräte von Admins) und gesperrte Geräte (DeviceLists.isRevokedDevice).
        private let lists: [SignedDeviceList]
        private let isRevokedDevice: (String) -> Bool
        private var devices = [String: Bool]()

        init(groupId: String, certs: [AdminCert], budget: Int, label: Data = GroupStateCodec.adminLabel, lists: [SignedDeviceList] = [],
             isRevokedDevice: @escaping (String) -> Bool = { _ in false }) {
            self.groupId = groupId
            self.certs = certs
            self.budget = budget
            self.label = label
            self.lists = lists
            self.isRevokedDevice = isRevokedDevice
        }

        /// Selbst eben ausgestellt – gilt ohne Prüfung.
        func trust(_ cert: AdminCert) {
            certs.append(cert)
            valid[certs.count - 1] = true
        }

        private func spend() -> Bool {
            defer { checks += 1 }
            return checks < budget
        }

        /// Gehört Gerät [device] laut einer mitgeschickten, von [account] signierten Liste zu [account]? (Verifier.deviceOf der App)
        func deviceOf(account: Data, device: Data) -> Bool {
            let id = account.hex + "/" + device.hex
            if let known = devices[id] { return known }
            var ok = false
            if !isRevokedDevice(device.hex) {
                for list in lists {
                    // Erst billig vorsortieren: nur Listen dieses Kontos, die das Gerät nennen.
                    guard let body = try? DeviceListBody.decode(list.body), body.account == account,
                          body.devices.contains(where: { $0.key == device }), spend(),
                          case .success(let checked) = DeviceListRules.check(account: account.hex, body: list.body, sig: list.sig) else { continue }
                    if checked.devices.contains(where: { $0.key == device.hex }) && !checked.revoked.contains(device.hex) {
                        ok = true
                        break
                    }
                }
            }
            devices[id] = ok
            return ok
        }

        private func isValid(_ i: Int) -> Bool {
            if let v = valid[i] { return v }
            let c = certs[i]
            var ok = c.admin.count == GroupStateCodec.keySize && c.by.count == GroupStateCodec.keySize && c.sig.count == XEdDSA.signatureSize
            let signer = c.signer.flatMap { $0 == c.by ? nil : $0 }
            if ok, let signer, signer.count != GroupStateCodec.keySize || !deviceOf(account: c.by, device: signer) { ok = false }
            if ok {
                ok = spend() && XEdDSA.verify(publicKey: signer ?? c.by, message: label + GroupStateCodec.idBytes(groupId) + c.admin + c.by, signature: c.sig)
            }
            valid[i] = ok
            return ok
        }

        /// Kürzeste Kette für [admin] bis [founder] (Breitensuche rückwärts); nil = keine.
        func chain(admin: Data, founder: Data) -> [AdminCert]? {
            let founderHex = founder.hex
            let start = admin.hex
            if start == founderHex { return [] }
            var byAdmin = [String: [Int]]()
            for i in certs.indices { byAdmin[certs[i].admin.hex, default: []].append(i) }
            var visited: Set<String> = [start]
            var queue: [(String, [Int])] = [(start, [])]
            var head = 0
            while head < queue.count {
                let (key, path) = queue[head]
                head += 1
                if path.count >= maxChain { continue }
                for i in byAdmin[key] ?? [] {
                    let next = certs[i].by.hex
                    if visited.contains(next) || !isValid(i) { continue }
                    let longer = path + [i]
                    if next == founderHex { return longer.map { certs[$0] } }
                    visited.insert(next)
                    queue.append((next, longer))
                }
            }
            return nil
        }
    }
}
