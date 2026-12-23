import Foundation

/// Profilbild, Banner und Info – eigenes Profil bearbeiten, nach Datenschutz weitergeben (Hello, LinkProfile, Profil-Umschlag,
/// ABOUT) und das der Kontakte übernehmen. Wie IncomingHandler, Outbox und ChatRepository der App.
extension Messenger {
    // ---------------------------------------------------------------- eigenes Profil

    public var profileAbout: String { store.setting("profile.about") ?? "" }

    /// Wer das Profilbild (samt Banner) sieht.
    public var photoVisibility: ProfileVisibility { visibility("privacy.photo") }

    /// Wer die Info sieht.
    public var aboutVisibility: ProfileVisibility { visibility("privacy.about") }

    private func visibility(_ key: String) -> ProfileVisibility {
        store.setting(key).flatMap { Int($0) }.flatMap { ProfileVisibility(rawValue: $0) } ?? .everyone
    }

    public func ownAvatar() -> Data? { store.avatar(of: myKey) }

    public func ownBanner() -> Data? { store.banner(of: myKey) }

    /// Profil eines Kontakts (Info, Prüfsummen der Bilder, Push-Adresse); die Bilder einzeln über [avatar(of:)].
    public func peerProfile(_ key: String) -> PeerProfile { store.peerProfile(key) }

    public func peerProfiles() -> [String: PeerProfile] { store.peerProfiles() }

    public func avatar(of key: String) -> Data? { store.avatar(of: key) }

    public func banner(of key: String) -> Data? { store.banner(of: key) }

    /// Profil bearbeiten (ChatRepository.updateProfile): Name, Info und Bilder – schon kodiert, Profilbild 384 × 384 bis 56 KiB,
    /// Banner 1200 × 400 bis 120 KiB. Danach eine neue Version und das Profil an alle direkt verbundenen Geräte
    /// (broadcastProfile); Kontakte ohne Verbindung bekommen es mit dem nächsten Umschlag (profileIfNeeded) bzw. fragen beim
    /// Verbinden selbst nach (andere Prüfsumme im Hello).
    public func updateProfile(name: String, about: String, avatar: ProfileImageChange = .keep, banner: ProfileImageChange = .keep) async {
        var changed = false
        let cleanName = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxName))
        if !cleanName.isEmpty && cleanName != profileName {
            store.setSetting("profile.name", cleanName)
            changed = true
        }
        let cleanAbout = ProfileRules.about(about.trimmingCharacters(in: .whitespacesAndNewlines))
        if cleanAbout != profileAbout {
            store.setSetting("profile.about", cleanAbout.nilIfEmpty)
            changed = true
        }
        switch avatar {
        case .keep: break
        case .remove: changed = store.setAvatar(myKey, nil) || changed
        case .set(let jpeg): changed = store.setAvatar(myKey, jpeg) || changed
        }
        switch banner {
        case .keep: break
        case .remove: changed = store.setBanner(myKey, nil) || changed
        case .set(let jpeg): changed = store.setBanner(myKey, jpeg) || changed
        }
        guard changed else { return }
        bumpProfileVersion()
        await engine.broadcastProfile()
        emit(.changed(chat: nil))
    }

    /// Sichtbarkeit von Profilbild bzw. Info (onProfilePrivacyChanged): neue Version; direkt Verbundene bekommen das Profil
    /// sofort, wer etwas nicht mehr sehen darf, das eingeschränkte zusätzlich als Umschlag – nicht erst mit der nächsten Nachricht.
    public func setProfileVisibility(photo: ProfileVisibility, about: ProfileVisibility) async {
        guard photo != photoVisibility || about != aboutVisibility else { return }
        store.setSetting("privacy.photo", String(photo.rawValue))
        store.setSetting("privacy.about", String(about.rawValue))
        syncChangedSettings() // Abgleich eigener Geräte (Devices/Messenger+OwnSyncSend.swift)
        bumpProfileVersion()
        await engine.broadcastProfile()
        var ids = [String]()
        for c in store.contacts() where !c.blocked && c.profileSentVersion > 0 {
            if ProfileRules.visible(to: c, photo) && ProfileRules.visible(to: c, about) { continue }
            if let more = try? await profileIfNeeded(c.key) { ids += more }
        }
        await engine.announce(ids)
        await refreshWanted()
        emit(.changed(chat: nil))
    }

    /// Neue Profilversion wie SettingsRepository: max(jetzt, alte + 1) – Empfänger übernehmen nur größere.
    func bumpProfileVersion() {
        store.setSetting("profile.version", String(max(Store.now(), profileVersion + 1)))
        Task { await self.syncOwnProfile() } // an die anderen eigenen Geräte (Devices/Messenger+OwnSyncSend.swift)
    }

    // ---------------------------------------------------------------- weitergeben

    /// Hello (IncomingHandler.currentHello): Die Info nur, wenn alle sie sehen dürfen – sonst „verborgen“, und wer darf, bekommt
    /// sie per ABOUT. Die Prüfsummen der Bilder außer bei „Niemand“: Dann fehlen sie, und Gegenstellen löschen ein altes Bild
    /// schon beim Verbinden; bei „Meine Kontakte“ fragen sie nach und bekommen es nur, wenn sie dürfen.
    func profileHello() -> Hello {
        var hello = Hello(name: profileName, relay: store.relayEnabled, features: Messenger.helloFeatures | Messenger.netHelloFeatures)
        if aboutVisibility == .everyone {
            hello.about = profileAbout
        } else {
            hello.aboutHidden = true
        }
        if photoVisibility != .nobody {
            let own = store.peerProfile(myKey)
            hello.avatarHash = own.avatarHash.flatMap { Data(hex: $0) }
            hello.bannerHash = own.bannerHash.flatMap { Data(hex: $0) }
        }
        return hello
    }

    /// Profil über die Verbindung (linkProfile): Info und Bilder nach Datenschutz, die Push-Adresse nur an bekannte, nicht
    /// blockierte Kontakte – nicht an jedes Gerät in Reichweite.
    func ownLinkProfile(for key: String) -> LinkProfile {
        let c = store.contact(store.accountOf(key))
        let photo = ProfileRules.visible(to: c, photoVisibility)
        return LinkProfile(
            name: profileName,
            about: ProfileRules.visible(to: c, aboutVisibility) ? profileAbout : "",
            avatar: photo ? store.avatar(of: myKey) : nil,
            banner: photo ? store.banner(of: myKey) : nil,
            pushEndpoint: c.map { !$0.blocked } == true ? pushEndpoint : nil
        )
    }

    /// Info für eine Gegenstelle, als Antwortender nach dem Handshake (MeshEngineDelegate, aboutFor).
    func aboutFor(_ key: String) async -> AboutSignal {
        ProfileRules.visible(to: store.contact(store.accountOf(key)), aboutVisibility) ? AboutSignal(about: profileAbout) : AboutSignal(hidden: true)
    }

    /// Profil-Umschlag an [recipient] (Outbox.profilePayload): Info und Bilder nach Datenschutz; Blockierte bekommen weder
    /// Push-Adresse noch Nodes.
    func fillProfile(_ p: inout ProfilePayload, for recipient: String) {
        let c = store.contact(recipient)
        p.about = ProfileRules.visible(to: c, aboutVisibility) ? profileAbout : ""
        let photo = ProfileRules.visible(to: c, photoVisibility)
        p.avatar = photo ? store.avatar(of: myKey) : nil
        p.banner = photo ? store.banner(of: myKey) : nil
        if c?.blocked == true {
            p.pushEndpoint = nil
            p.nodes = []
        }
    }

    /// Eben blockiert (MeshEngine.shutOut): Profil und Online-Status, wie er sie jetzt sehen darf (ohne Bild und Info, offline),
    /// damit seine App löscht, was sie bisher zeigte – dann trennen.
    func shutOut(_ key: String) async {
        await engine.shutOut(key, profile: ownLinkProfile(for: key))
    }

    // ---------------------------------------------------------------- übernehmen

    /// Info und Bilder aus dem Hello eines Kontakts (onPeerConnected): Info übernehmen, außer sie ist „verborgen“; fehlt eine
    /// Prüfsumme, hat er das Bild entfernt bzw. wir dürfen es nicht mehr sehen. true = etwas geändert.
    func applyHelloProfile(_ key: String, _ hello: Hello) -> Bool {
        var changed = false
        if !hello.aboutHidden { changed = store.setAbout(key, ProfileRules.about(hello.about)) || changed }
        if hello.avatarHash == nil { changed = store.setAvatar(key, nil) || changed }
        if hello.bannerHash == nil { changed = store.setBanner(key, nil) || changed }
        return changed
    }

    /// Profil samt Bildern anfragen (PROFILE_REQUEST)? Nur bei Kontakten, deren Prüfsumme im Hello eine andere ist als die
    /// des gespeicherten Bilds (MeshEngineDelegate, needsProfileMedia).
    func needsProfileMedia(_ key: String, avatarHash: Data?, bannerHash: Data?) async -> Bool {
        let key = store.accountOf(key)
        guard store.contact(key) != nil else { return false }
        let p = store.peerProfile(key)
        if let avatarHash, p.avatarHash != avatarHash.hex { return true }
        if let bannerHash, p.bannerHash != bannerHash.hex { return true }
        return false
    }

    /// Profil über die Verbindung (onPeerProfile): immer vollständig und schon gefiltert – fehlt ein Bild, ist es weg bzw.
    /// nicht (mehr) sichtbar. Dazu die Push-Adresse. true = etwas geändert.
    func applyLinkProfile(_ key: String, _ p: LinkProfile, primary: Bool = true) -> Bool {
        guard store.contact(key) != nil else { return false }
        let changed = applyProfileContent(key, about: p.about, avatar: p.avatar, banner: p.banner, complete: true)
        // Die Push-Adresse gilt je Gerät; am Kontakt steht die seines Hauptgeräts.
        if primary { store.setPushEndpoint(key, ProfileRules.validPushEndpoint(p.pushEndpoint)) }
        return changed
    }

    /// Profil-Umschlag mit neuerer Version (onProfile → applyProfile): vollständig, samt Push-Adresse.
    func applyProfilePayload(_ sender: String, _ p: ProfilePayload) {
        _ = applyProfileContent(sender, about: p.about, avatar: p.avatar, banner: p.banner, complete: true)
        store.setPushEndpoint(sender, ProfileRules.validPushEndpoint(p.pushEndpoint))
    }

    /// ABOUT der Gegenseite (MeshEngineDelegate, onPeerAbout): nur von Kontakten, die nicht blockiert sind; „verborgen“ lässt
    /// die gespeicherte Info stehen.
    func peerAbout(_ key: String, _ signal: AboutSignal) async {
        let key = store.accountOf(key)
        guard !signal.hidden, let c = store.contact(key), !c.blocked else { return }
        if store.setAbout(key, ProfileRules.about(signal.about)) { emit(.changed(chat: key)) }
    }

    /// IncomingHandler.applyProfile: Info übernehmen; ein Bild nur bis zur doppelten eigenen Grenze (zu große bleiben, wie sie
    /// waren), ein fehlendes in einem vollständigen Profil löschen.
    private func applyProfileContent(_ key: String, about: String, avatar: Data?, banner: Data?, complete: Bool) -> Bool {
        var changed = store.setAbout(key, ProfileRules.about(about))
        if let avatar {
            if avatar.count <= ProfileRules.maxReceivedAvatar { changed = store.setAvatar(key, avatar) || changed }
        } else if complete {
            changed = store.setAvatar(key, nil) || changed
        }
        if let banner {
            if banner.count <= ProfileRules.maxReceivedBanner { changed = store.setBanner(key, banner) || changed }
        } else if complete {
            changed = store.setBanner(key, nil) || changed
        }
        return changed
    }
}
