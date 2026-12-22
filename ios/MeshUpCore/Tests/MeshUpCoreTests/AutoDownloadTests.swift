import Foundation
import XCTest
@testable import MeshUpCore

/// Automatisch laden je Netz (AutoDownloadTest der App) – und wie die Einstellung mit den übrigen Regeln zusammenwirkt: Größengrenze
/// (50 MB) und „Medien sofort laden“ für Netz-Chats gelten zusätzlich, nie stattdessen.
final class AutoDownloadTests: XCTestCase {
    private func offer(_ mime: String, size: Int64 = 600_000, videoNote: Bool = false, gif: Bool = false) -> FileOffer {
        let chunk = FileCrypto.chunkSize(for: size)
        var o = FileOffer(fileId: Crypto.randomBytes(16), name: "Datei", mime: mime, size: size, chunkSize: chunk, key: Crypto.randomBytes(32),
                          hashes: Data(count: 32 * FileCrypto.chunkCount(size: size, chunkSize: chunk)))
        o.videoNote = videoNote
        o.gif = gif
        return o
    }

    private func core(metered: Bool) throws -> Messenger {
        var config = MessengerConfiguration(databasePath: nil, nodes: [])
        config.metered = metered
        return try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
    }

    func testKinds() {
        XCTAssertEqual(AutoDownload.kind(mime: "image/jpeg"), .photo)
        XCTAssertEqual(AutoDownload.kind(mime: "video/mp4", gif: true), .photo, "GIF als Video ist ein Foto")
        XCTAssertEqual(AutoDownload.kind(mime: "image/gif"), .photo)
        XCTAssertEqual(AutoDownload.kind(mime: Messenger.lottieMime), .photo, "animierter Sticker")
        XCTAssertEqual(AutoDownload.kind(mime: "audio/ogg"), .audio)
        XCTAssertEqual(AutoDownload.kind(mime: "video/mp4", videoNote: true), .audio, "Videonotiz wie eine Sprachnachricht")
        XCTAssertEqual(AutoDownload.kind(mime: "video/mp4"), .video)
        XCTAssertEqual(AutoDownload.kind(mime: "application/pdf"), .document)
    }

    func testWifiLoadsEverythingMobileOnlyWhatIsAllowed() {
        for k in AutoDownload.Kind.allCases { XCTAssertTrue(AutoDownload.allowed(k, metered: false, mobile: [])) }
        XCTAssertTrue(AutoDownload.allowed(.photo, metered: true, mobile: AutoDownload.mobileDefault))
        XCTAssertTrue(AutoDownload.allowed(.audio, metered: true, mobile: AutoDownload.mobileDefault))
        XCTAssertFalse(AutoDownload.allowed(.video, metered: true, mobile: AutoDownload.mobileDefault))
        XCTAssertFalse(AutoDownload.allowed(.document, metered: true, mobile: AutoDownload.mobileDefault))
    }

    /// Getaktet: Mobilfunk bzw. Hotspot, Datensparmodus – und ganz ohne Netz (Bluetooth), wie isActiveNetworkMetered der App.
    func testWhatCountsAsMetered() {
        XCTAssertFalse(NetworkCost.metered(online: true, expensive: false, constrained: false))
        XCTAssertTrue(NetworkCost.metered(online: true, expensive: true, constrained: false))
        XCTAssertTrue(NetworkCost.metered(online: true, expensive: false, constrained: true))
        XCTAssertTrue(NetworkCost.metered(online: false, expensive: false, constrained: false))
    }

    func testSettingIsStoredAndEmptyMeansNothing() async throws {
        let m = try core(metered: true)
        var kinds = await m.mobileAutoDownload
        XCTAssertEqual(kinds, [.photo, .audio], "Standard")
        await m.setMobileAutoDownload([.video, .document])
        XCTAssertEqual(m.store.setting(Store.mobileAutoKey), "video,document")
        kinds = await m.mobileAutoDownload
        XCTAssertEqual(kinds, [.video, .document])
        await m.setMobileAutoDownload([])
        kinds = await m.mobileAutoDownload
        XCTAssertEqual(kinds, [], "alles aus ist nicht der Standard")
        XCTAssertTrue(PairingArchive.deviceSettings.contains(Store.mobileAutoKey), "gilt nur auf diesem Gerät, geht beim Koppeln nicht mit")
    }

    private func wanted(_ m: Messenger, _ o: FileOffer, auto: Bool = true) async throws -> Bool {
        let id = await m.files.registerIncoming(o, chat: "c", messageId: "m", autoDownload: auto)
        return try XCTUnwrap(m.store.file(try XCTUnwrap(id))).wanted
    }

    func testMobileLoadsOnlyTheChosenKinds() async throws {
        let mobile = try core(metered: true)
        var got = [Bool]()
        for o in [offer("image/jpeg"), offer("audio/mpeg"), offer("video/mp4", videoNote: true), offer("video/mp4", gif: true), offer("video/mp4"), offer("application/pdf")] {
            got.append(try await wanted(mobile, o))
        }
        XCTAssertEqual(got, [true, true, true, true, false, false])
        await mobile.setMobileAutoDownload([.video])
        got = []
        for o in [offer("image/jpeg"), offer("video/mp4")] { got.append(try await wanted(mobile, o)) }
        XCTAssertEqual(got, [false, true])
        // Wer nicht von selbst laden soll (Größe, Netz-Chat), lädt auch mit erlaubter Art nicht.
        let refused = try await wanted(mobile, offer("video/mp4"), auto: false)
        XCTAssertFalse(refused)

        let wifi = try core(metered: false)
        await wifi.setMobileAutoDownload([])
        got = []
        for o in [offer("image/jpeg"), offer("video/mp4"), offer("application/pdf")] { got.append(try await wanted(wifi, o)) }
        XCTAssertEqual(got, [true, true, true], "im WLAN alles")
    }

    /// Nachricht im Chat: 50 MB, der Schalter für Netz-Chats und die Arten im Mobilfunk gelten zusammen.
    func testCombinesWithSizeLimitAndNetworkSwitch() async throws {
        func arrives(_ m: Messenger, _ o: FileOffer, net: Bool = false) async throws -> Bool {
            var p = MessagePayload(id: UUID().uuidString.lowercased(), sentAt: Store.now(), text: "")
            p.file = o
            let auto: Bool? = net ? await m.netMediaAuto : nil
            let incoming = await m.incomingMedia("c", p, now: Store.now(), verifyByKey: net, autoDownload: auto)
            XCTAssertNotNil(incoming)
            return try XCTUnwrap(m.store.file(o.idHex)).wanted
        }
        let limit = FileTransfers.autoDownloadBytes
        let mobile = try core(metered: true)
        await mobile.setMobileAutoDownload([.video])
        var r = try await arrives(mobile, offer("video/mp4", size: limit))
        XCTAssertTrue(r, "erlaubte Art bis 50 MB")
        r = try await arrives(mobile, offer("video/mp4", size: limit + 1))
        XCTAssertFalse(r, "darüber nie von selbst")
        r = try await arrives(mobile, offer("image/jpeg"))
        XCTAssertFalse(r, "Art nicht erlaubt")
        r = try await arrives(mobile, offer("video/mp4"), net: true)
        XCTAssertTrue(r, "Netz-Chat, Medien sofort laden an")
        r = try await arrives(mobile, offer("image/jpeg"), net: true)
        XCTAssertFalse(r, "auch dort nur die erlaubten Arten")
        await mobile.setNetMediaAuto(false)
        r = try await arrives(mobile, offer("video/mp4"), net: true)
        XCTAssertFalse(r, "Medien sofort laden aus")
        r = try await arrives(mobile, offer("video/mp4"))
        XCTAssertTrue(r, "der Schalter gilt nur für Netz-Chats")

        let wifi = try core(metered: false)
        r = try await arrives(wifi, offer("video/mp4", size: limit))
        XCTAssertTrue(r)
        r = try await arrives(wifi, offer("video/mp4", size: limit + 1))
        XCTAssertFalse(r)
        await wifi.setNetMediaAuto(false)
        r = try await arrives(wifi, offer("image/jpeg"), net: true)
        XCTAssertFalse(r)
    }
}
