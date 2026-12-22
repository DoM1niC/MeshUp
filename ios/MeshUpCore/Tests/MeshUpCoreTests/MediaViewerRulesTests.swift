import Foundation
import XCTest
@testable import MeshUpCore

/// Großansicht der Medien (LightboxRulesTest und SetAsRulesTest der App portiert): was sie zeigt, dass sie nie ein anderes
/// Medium öffnet, und „Festlegen als …“ mit Zielen und Zuschnitt.
final class MediaViewerRulesTests: XCTestCase {
    func testOriginalPhotosAreInTheLightbox() {
        XCTAssertTrue(LightboxRules.shows(hasImage: false, fileMime: "image/jpeg"))
        XCTAssertTrue(LightboxRules.shows(hasImage: false, fileMime: "image/heic"))
        XCTAssertTrue(LightboxRules.shows(hasImage: false, fileMime: "video/mp4"))
        XCTAssertTrue(LightboxRules.shows(hasImage: true, fileMime: nil))
        XCTAssertFalse(LightboxRules.shows(hasImage: false, fileMime: "application/pdf"))
        XCTAssertFalse(LightboxRules.shows(hasImage: false, fileMime: nil))

        var m = ChatMessage(id: "m", chat: "c", outgoing: false, kind: .text, text: "", sentAt: 1, receivedAt: 1, status: .delivered, read: true,
                            replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        m.hasImage = true
        XCTAssertTrue(LightboxRules.shows(m))
        var sticker = m
        sticker.media = MessageMedia()
        sticker.media?.sticker = .init(id: "s")
        XCTAssertFalse(LightboxRules.shows(sticker), "Sticker nicht")
        var note = m
        note.hasImage = false
        note.media = MessageMedia()
        note.media?.file = .init(fileId: "f", name: "n.mp4", mime: "video/mp4", size: 1, videoNote: true)
        XCTAssertFalse(LightboxRules.shows(note), "Videonotizen spielen in der Blase")
        var gone = m
        gone.deleted = true
        XCTAssertFalse(LightboxRules.shows(gone))
    }

    func testNeverOpensAnotherMedium() {
        let ids = ["video-7", "video-8", "foto-1", "foto-2", "foto-3"]
        XCTAssertEqual(LightboxRules.pageOf(ids, "foto-2"), 3)
        XCTAssertEqual(LightboxRules.pageOf(ids, "video-7"), 0)
        XCTAssertNil(LightboxRules.pageOf(ids, "dokument"), "früher Seite 0, also „video-7“")
        XCTAssertNil(LightboxRules.pageOf([], "foto-1"))
    }

    func testOnlyVideosGetThePlayIcon() {
        XCTAssertFalse(LightboxRules.tileIsVideo(isFile: true, fileMime: "image/jpeg", durationMs: 0))
        XCTAssertTrue(LightboxRules.tileIsVideo(isFile: true, fileMime: "video/mp4", durationMs: 5_000))
        XCTAssertFalse(LightboxRules.tileIsVideo(isFile: false, fileMime: nil, durationMs: 0))
        XCTAssertTrue(LightboxRules.tileIsVideo(isFile: true, fileMime: nil, durationMs: 5_000))
        XCTAssertFalse(LightboxRules.tileIsVideo(isFile: true, fileMime: nil, durationMs: 0))
        XCTAssertFalse(LightboxRules.tileIsVideo(isFile: true, fileMime: "image/jpeg", durationMs: 3_000), "bekannter Bild-Typ gewinnt")
    }

    func testSetAsOnlyForStillPhotosThatAreComplete() {
        XCTAssertTrue(SetAsRules.offered(animated: false, viewOnce: false, sticker: false, deleted: false, fileReady: true))
        XCTAssertFalse(SetAsRules.offered(animated: true, viewOnce: false, sticker: false, deleted: false, fileReady: true))
        XCTAssertFalse(SetAsRules.offered(animated: false, viewOnce: true, sticker: false, deleted: false, fileReady: true))
        XCTAssertFalse(SetAsRules.offered(animated: false, viewOnce: false, sticker: true, deleted: false, fileReady: true))
        XCTAssertFalse(SetAsRules.offered(animated: false, viewOnce: false, sticker: false, deleted: true, fileReady: true))
        XCTAssertFalse(SetAsRules.offered(animated: false, viewOnce: false, sticker: false, deleted: false, fileReady: false))
    }

    func testGroupImagesOnlyForAdminsOfActiveMeshUpGroups() {
        XCTAssertTrue(SetAsRules.canEditGroup(group: true, network: false, active: true, admin: true))
        XCTAssertFalse(SetAsRules.canEditGroup(group: true, network: false, active: true, admin: false))
        XCTAssertFalse(SetAsRules.canEditGroup(group: true, network: false, active: false, admin: true))
        XCTAssertFalse(SetAsRules.canEditGroup(group: true, network: true, active: true, admin: true), "Gruppen der Netze")
        XCTAssertFalse(SetAsRules.canEditGroup(group: false, network: false, active: true, admin: true))
    }

    func testTargetsDependOnChatAndRole() {
        XCTAssertEqual(SetAsRules.targets(inChat: true, groupAdmin: false), [.profilePhoto, .profileBanner, .chatWallpaper, .allWallpaper])
        XCTAssertEqual(SetAsRules.targets(inChat: true, groupAdmin: true), SetAsTarget.allCases)
        XCTAssertEqual(SetAsRules.targets(inChat: false, groupAdmin: true), [.profilePhoto, .profileBanner, .allWallpaper])
    }

    func testCropShapeFitsTheTarget() {
        XCTAssertEqual(SetAsTarget.profilePhoto.shape, .avatar)
        XCTAssertEqual(SetAsTarget.groupPhoto.shape, .avatar)
        XCTAssertEqual(SetAsTarget.profileBanner.shape, .banner)
        XCTAssertEqual(SetAsTarget.groupBanner.shape, .banner)
        XCTAssertEqual(SetAsTarget.chatWallpaper.shape, .wallpaper)
        XCTAssertEqual(SetAsTarget.allWallpaper.shape, .wallpaper)
    }
}
