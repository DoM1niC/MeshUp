import Foundation
import os

/// Zweite Verbindung zum selben Schlüssel, die eine andere Version der Liste ihres Kontos nennt (compareListsThenClose der
/// App): Zwei Geräte haben denselben Schlüssel – ein Hauptgerät wurde ersetzt (übernommen oder Backup wiederhergestellt). Ohne
/// diesen Vergleich erführe das ersetzte nie davon, wenn ein Kontakt schon mit dem neuen verbunden ist: Die überflüssige
/// Verbindung bleibt kurz ([listCheck]) nur für den Abgleich der Gerätelisten offen – keine Umschläge, nicht unter den
/// verbundenen Geräten, Antworten nur auf PING und Gerätelisten –, dann wird sie getrennt.
extension MeshEngine {
    /// LIST_CHECK_MS der App.
    static let listCheck: TimeInterval = 8

    /// Lohnt der Vergleich? Nur, wenn die neue Verbindung Gerätelisten kennt und eine andere Version nennt als die bestehende –
    /// mit nur einem Gerät nennen beide dieselbe, dann bleibt es beim sofortigen Trennen.
    nonisolated static func comparesLists(new: Hello, existing: Hello) -> Bool {
        new.devices != existing.devices && new.features & Messenger.featureDeviceLists != 0
    }

    /// [link] (die überflüssige Verbindung zu [key]) für den Listenvergleich offen halten, dann schließen. Kehrt sofort zurück.
    func compareListsThenClose(_ link: SecureLink, key: String) {
        guard let delegate else {
            link.close()
            return
        }
        Logger(subsystem: "eu.threedns.meshup.ios", category: "Mesh")
            .info("Zweite Verbindung zu \(String(key.prefix(8)), privacy: .public) nennt Liste \(link.remoteHello.devices) – erst die Listen vergleichen")
        Task.detached {
            let send: @Sendable (UInt8, Data) -> Bool = { type, body in (try? link.send(type, body)) != nil }
            let timer = Task {
                try? await Task.sleep(nanoseconds: UInt64(MeshEngine.listCheck * 1_000_000_000))
                link.close()
            }
            await delegate.duplicateLinkUp(key, hello: link.remoteHello, send: send)
            while let frame = try? await link.receive() {
                switch frame.type {
                case FrameType.ping:
                    _ = send(FrameType.pong, Data())
                case Messenger.deviceFrameRequest, Messenger.deviceFrameList:
                    await delegate.duplicateFrame(key, type: frame.type, body: frame.body, send: send)
                default:
                    break
                }
            }
            timer.cancel()
            link.close()
        }
    }
}
