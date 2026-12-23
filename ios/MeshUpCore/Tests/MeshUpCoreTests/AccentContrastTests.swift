import XCTest
@testable import MeshUpCore

/// Schrift bleibt mit jeder Akzentfarbe lesbar (WCAG AA, 4,5:1) – Fälle aus ThemeContrastTest der App.
final class AccentContrastTests: XCTestCase {
    /// Voreinstellungen (ChatPreferences.accents) und frei gewählte Farben.
    private let colors: [UInt32] = [
        0xFF00_78D4, 0xFF00_897B, 0xFF2E_7D32, 0xFF7C_B342, 0xFFF9_A825, 0xFFEF_6C00, 0xFFD3_2F2F, 0xFFD8_1B60, 0xFF7B_1FA2, 0xFF39_49AB, 0xFF54_6E7A,
        0xFFFF_FF00, 0xFF00_E5FF, 0xFFFF_FFFF, 0xFF00_0000, 0xFF9E_9E9E, 0xFFFF_80AB,
    ]

    func testReadableOnWhiteAndUnderWhiteText() {
        for c in colors {
            let text = AccentContrast.onLight(c)
            XCTAssertGreaterThanOrEqual(AccentContrast.contrast(text, 0xFFFF_FFFF), 4.5, String(c, radix: 16))
            XCTAssertEqual(text >> 24, 0xFF)
        }
    }

    func testSymbolOnTheColourItself() {
        for c in colors { XCTAssertGreaterThanOrEqual(AccentContrast.contrast(AccentContrast.on(c), c), 4.5, String(c, radix: 16)) }
        XCTAssertEqual(AccentContrast.on(0xFFF9_A825), 0xFF11_1B21, "Gelb: dunkles Häkchen")
        XCTAssertEqual(AccentContrast.on(0xFFD3_2F2F), 0xFFFF_FFFF, "Rot: weißes")
    }

    /// Dunkle Farben bleiben, helle werden nur so weit dunkler wie nötig.
    func testOnlyBrightColoursChange() {
        for c: UInt32 in [0xFF2E_7D32, 0xFFD3_2F2F, 0xFFD8_1B60, 0xFF7B_1FA2, 0xFF39_49AB, 0xFF54_6E7A] { XCTAssertEqual(AccentContrast.onLight(c), c) }
        let yellow = AccentContrast.onLight(0xFFF9_A825)
        XCTAssertNotEqual(yellow, 0xFFF9_A825)
        XCTAssertLessThan(AccentContrast.contrast(yellow, 0xFFFF_FFFF), 5)
    }
}
