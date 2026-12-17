import Foundation

/// Eigenes Profil und Konto-Einstellungen der App (data.AccountSettings) aus diesem iPhone: für account/settings.json der
/// Kopplungsdatei ([json]) und den DataStore beim Umzug. Die Werte haben die Bedeutung der App (über die Namen des Abgleichs,
/// [AccountSync]); was iOS nicht kennt (Standard-Nachrichtendauer, Linkvorschauen, Filter-Chips), fehlt – die App nimmt ihre
/// Vorgabe.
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
    var mapPreviews = true
    var storyPrivacy = 0
    var storyExcept: [String] = []
    var storyOnly: [String] = []
    var storyAllowSave = true
    var storyMuted: [String] = []
    /// Push-Adresse dieses Geräts, wie Kontakte sie kennen (ein Android-Zweitgerät nennt sie weiter).
    var pushEndpoint: String?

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
        add("mapPreviews", .bool(mapPreviews), unless: mapPreviews)
        add("storyPrivacy", .int(storyPrivacy), unless: storyPrivacy == 0)
        add("storyExcept", .strings(storyExcept), unless: storyExcept.isEmpty)
        add("storyOnly", .strings(storyOnly), unless: storyOnly.isEmpty)
        add("storyAllowSave", .bool(storyAllowSave), unless: storyAllowSave)
        add("storyMuted", .strings(storyMuted), unless: storyMuted.isEmpty)
        add("pushEndpoint", .string(pushEndpoint ?? ""), unless: pushEndpoint == nil)
        return RoomExport.json(f)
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
        a.mapPreviews = flag(AccountSync.mapPreviews)
        a.storyPrivacy = number(AccountSync.storyPrivacy)
        a.storyExcept = keys(AccountSync.storyExcept)
        a.storyOnly = keys(AccountSync.storyOnly)
        a.storyAllowSave = flag(AccountSync.storyAllowSave)
        a.storyMuted = store.mutedStoryAuthors().filter(\.isMeshKey).sorted()
        a.pushEndpoint = store.setting("push.endpoint").flatMap { $0.isEmpty ? nil : $0 }
        return a
    }
}
