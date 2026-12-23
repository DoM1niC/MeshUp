import Foundation

/// Eigenes Profil und Konto-Einstellungen der App (data.AccountSettings) aus diesem iPhone: für account/settings.json der
/// Kopplungsdatei ([json]) und den DataStore beim Umzug. Die Werte haben die Bedeutung der App (über die Namen des Abgleichs,
/// [AccountSync]); was iOS nicht kennt, fehlt – die App nimmt ihre Vorgabe.
struct RoomAccount: Sendable, Equatable {
    var name = ""
    var about = ""
    /// Pfade im App-Ordner ([RoomExportOptions.filesDir]) – das Zielgerät schreibt sie auf seinen um.
    var avatarPath: String?
    var avatarHash: String?
    var bannerPath: String?
    var bannerHash: String?
    var profileVersion: Int64 = 0
    var readReceipts = true
    var typingIndicators = true
    var profilePhotoVisibility = 0
    var aboutVisibility = 0
    var lastSeenVisibility = 0
    var onlineVisibility = 0
    var groupsAddPolicy = 0
    var silenceUnknownCallers = false
    /// Standard-Nachrichtendauer neuer Chats (ms, 0 = aus).
    var defaultDisappearingMs: Int64 = 0
    var linkPreviews = true
    var mapPreviews = true
    var storyPrivacy = 0
    var storyExcept: [String] = []
    var storyOnly: [String] = []
    var storyAllowSave = true
    var storyMuted: [String] = []
    /// Push-Adresse dieses Geräts, wie Kontakte sie kennen (ein Android-Zweitgerät nennt sie weiter).
    var pushEndpoint: String?
    /// Filter-Chips der Chatliste (ChatFilterOrder): Zahl je Chip und ausgeblendete.
    var chatFilterPositions: [String: Int64] = [:]
    var chatFiltersHidden: [String] = []

    /// JSON wie kotlinx (AccountBackup.json der App: Felder in der Reihenfolge von AccountSettings, Vorgabewerte weggelassen).
    var json: String {
        var f: [(String, RoomExport.JSONValue)] = []
        func add(_ name: String, _ value: RoomExport.JSONValue, unless isDefault: Bool) { if !isDefault { f.append((name, value)) } }
        add("name", .string(name), unless: name.isEmpty)
        add("about", .string(about), unless: about.isEmpty)
        add("avatarPath", .string(avatarPath ?? ""), unless: avatarPath == nil)
        add("avatarHash", .string(avatarHash ?? ""), unless: avatarHash == nil)
        add("bannerPath", .string(bannerPath ?? ""), unless: bannerPath == nil)
        add("bannerHash", .string(bannerHash ?? ""), unless: bannerHash == nil)
        add("profileVersion", .int(Int(profileVersion)), unless: profileVersion == 0)
        add("readReceipts", .bool(readReceipts), unless: readReceipts)
        add("typingIndicators", .bool(typingIndicators), unless: typingIndicators)
        add("profilePhotoVisibility", .int(profilePhotoVisibility), unless: profilePhotoVisibility == 0)
        add("aboutVisibility", .int(aboutVisibility), unless: aboutVisibility == 0)
        add("lastSeenVisibility", .int(lastSeenVisibility), unless: lastSeenVisibility == 0)
        add("onlineVisibility", .int(onlineVisibility), unless: onlineVisibility == 0)
        add("groupsAddPolicy", .int(groupsAddPolicy), unless: groupsAddPolicy == 0)
        add("silenceUnknownCallers", .bool(silenceUnknownCallers), unless: !silenceUnknownCallers)
        add("defaultDisappearingMs", .int(Int(defaultDisappearingMs)), unless: defaultDisappearingMs == 0)
        add("linkPreviews", .bool(linkPreviews), unless: linkPreviews)
        add("mapPreviews", .bool(mapPreviews), unless: mapPreviews)
        add("storyPrivacy", .int(storyPrivacy), unless: storyPrivacy == 0)
        add("storyExcept", .strings(storyExcept), unless: storyExcept.isEmpty)
        add("storyOnly", .strings(storyOnly), unless: storyOnly.isEmpty)
        add("storyAllowSave", .bool(storyAllowSave), unless: storyAllowSave)
        add("storyMuted", .strings(storyMuted), unless: storyMuted.isEmpty)
        add("pushEndpoint", .string(pushEndpoint ?? ""), unless: pushEndpoint == nil)
        add("chatFilterPositions", .raw(RoomExport.json(chatFilterPositions.sorted { $0.key < $1.key }.map { ($0.key, .int(Int($0.value))) })),
            unless: chatFilterPositions.isEmpty)
        add("chatFiltersHidden", .strings(chatFiltersHidden), unless: chatFiltersHidden.isEmpty)
        return RoomExport.json(f)
    }
}

extension RoomAccount {
    /// Namen im DataStore der App (SettingsRepository.Keys).
    enum Key {
        static let name = "profile_name"
        static let about = "profile_about"
        static let avatarPath = "profile_avatar_path"
        static let avatarHash = "profile_avatar_hash"
        static let bannerPath = "profile_banner_path"
        static let bannerHash = "profile_banner_hash"
        static let version = "profile_version"
        static let onboarded = "onboarded"
        static let readReceipts = "read_receipts"
        static let typing = "privacy_typing"
        static let photo = "privacy_photo"
        static let aboutVisibility = "privacy_about"
        static let lastSeen = "privacy_last_seen"
        static let online = "privacy_online"
        static let groups = "privacy_groups"
        static let silenceUnknown = "privacy_silence_unknown"
        static let defaultTimer = "privacy_default_timer"
        static let linkPreviews = "privacy_link_previews"
        static let mapPreviews = "privacy_map_previews"
        static let storyPrivacy = "story_privacy"
        static let storyExcept = "story_except"
        static let storyOnly = "story_only"
        static let storyAllowSave = "story_allow_save"
        static let storyMuted = "story_muted"
        static let chatFilterPositions = "chat_filter_positions"
        static let chatFiltersHidden = "chat_filters_hidden"
        static let sosEnabled = "sos_enabled"
        static let sosContacts = "sos_contacts"
        static let sosNearbyDefault = "sos_nearby_default"
        static let sosReceiveNearby = "sos_receive_nearby"
        static let sosRelay = "sos_relay"
    }

    /// Einträge für den DataStore der App beim Umzug (statt account/settings.json): Profil, Konto-Einstellungen und „eingerichtet“.
    /// Die Push-Adresse bleibt weg – das neue Handy meldet seine eigene an.
    var preferences: [(String, DataStorePreferences.Value)] {
        var p: [(String, DataStorePreferences.Value)] = [(Key.onboarded, .bool(true)), (Key.name, .string(name)), (Key.about, .string(about))]
        if let avatarPath, let avatarHash {
            p += [(Key.avatarPath, .string(avatarPath)), (Key.avatarHash, .string(avatarHash))]
        }
        if let bannerPath, let bannerHash {
            p += [(Key.bannerPath, .string(bannerPath)), (Key.bannerHash, .string(bannerHash))]
        }
        p += [(Key.version, .long(profileVersion)), (Key.readReceipts, .bool(readReceipts)), (Key.typing, .bool(typingIndicators)),
              (Key.photo, .int(Int32(profilePhotoVisibility))), (Key.aboutVisibility, .int(Int32(aboutVisibility))),
              (Key.lastSeen, .int(Int32(lastSeenVisibility))), (Key.online, .int(Int32(onlineVisibility))), (Key.groups, .int(Int32(groupsAddPolicy))),
              (Key.silenceUnknown, .bool(silenceUnknownCallers)), (Key.linkPreviews, .bool(linkPreviews)),
              (Key.mapPreviews, .bool(mapPreviews)), (Key.storyPrivacy, .int(Int32(storyPrivacy))),
              (Key.storyExcept, .strings(storyExcept)), (Key.storyOnly, .strings(storyOnly)), (Key.storyAllowSave, .bool(storyAllowSave)),
              (Key.storyMuted, .strings(storyMuted))]
        // Standard-Nachrichtendauer nur, wenn gesetzt (fehlt = aus, wie die Vorgabe der App).
        if defaultDisappearingMs > 0 { p.append((Key.defaultTimer, .long(defaultDisappearingMs))) }
        if !chatFilterPositions.isEmpty { p.append((Key.chatFilterPositions, .strings(ChatFilterOrder.encodePositions(chatFilterPositions).sorted()))) }
        if !chatFiltersHidden.isEmpty { p.append((Key.chatFiltersHidden, .strings(chatFiltersHidden))) }
        return p
    }
}

extension Messenger {
    /// Eigenes Profil (Bilder als avatars/me_… bzw. banners/me_… wie MediaFiles der App) und Konto-Einstellungen.
    func roomAccount(_ sink: RoomSink) throws -> RoomAccount {
        var a = RoomAccount()
        a.name = store.setting("profile.name") ?? ""
        a.about = store.setting("profile.about") ?? ""
        a.profileVersion = Int64(store.setting("profile.version") ?? "") ?? 0
        if let avatar = try sink.image("avatars", owner: "me", store.avatar(of: myKey)) {
            a.avatarPath = avatar.path
            a.avatarHash = avatar.hash
        }
        if let banner = try sink.image("banners", owner: "me", store.banner(of: myKey)) {
            a.bannerPath = banner.path
            a.bannerHash = banner.hash
        }
        func flag(_ key: String) -> Bool { AccountSync.encode(store, key) == "1" }
        func number(_ key: String) -> Int { Int(AccountSync.encode(store, key) ?? "") ?? 0 }
        func keys(_ key: String) -> [String] { (AccountSync.encode(store, key) ?? "").split(separator: ",").map(String.init) }
        a.readReceipts = flag(AccountSync.readReceipts)
        a.typingIndicators = flag(AccountSync.typing)
        a.profilePhotoVisibility = number(AccountSync.photoVisibility)
        a.aboutVisibility = number(AccountSync.aboutVisibility)
        a.lastSeenVisibility = number(AccountSync.lastSeenVisibility)
        a.onlineVisibility = number(AccountSync.onlineVisibility)
        a.groupsAddPolicy = number(AccountSync.groupsAdd)
        a.silenceUnknownCallers = flag(AccountSync.silenceUnknown)
        a.defaultDisappearingMs = Int64(AccountSync.encode(store, AccountSync.defaultTimer) ?? "") ?? 0
        a.linkPreviews = flag(AccountSync.linkPreviews)
        a.mapPreviews = flag(AccountSync.mapPreviews)
        a.storyPrivacy = number(AccountSync.storyPrivacy)
        a.storyExcept = keys(AccountSync.storyExcept)
        a.storyOnly = keys(AccountSync.storyOnly)
        a.storyAllowSave = flag(AccountSync.storyAllowSave)
        a.storyMuted = store.mutedStoryAuthors().filter(\.isMeshKey).sorted()
        let chips = store.chatFilterSettings()
        a.chatFilterPositions = chips.positions
        a.chatFiltersHidden = ChatFilterOrder.cleanHidden(chips.hidden).sorted()
        a.pushEndpoint = store.setting("push.endpoint").flatMap { $0.isEmpty ? nil : $0 }
        return a
    }
}
