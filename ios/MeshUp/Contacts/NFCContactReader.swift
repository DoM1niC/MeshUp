import CoreNFC
import SwiftUI

/// Kontaktkarte per NFC lesen: Android zeigt unter „Mein Code“ seine Karte als NFC-Forum-Type-4-Tag (ContactCardApduService,
/// NdefTag – NDEF-Applikation D2760000850101) mit dem Link `meshup://add?…`. Das iPhone liest ihn mit Core NFC; umgekehrt geht
/// es nicht – iOS kann keinen Tag nachbilden. Wie ein gescannter QR-Code gilt das als persönlich ausgetauscht.
final class NFCContactReader: NSObject, NFCNDEFReaderSessionDelegate, @unchecked Sendable {
    static var available: Bool { NFCNDEFReaderSession.readingAvailable }

    private var session: NFCNDEFReaderSession?
    private var completion: (@MainActor (String?) -> Void)?
    private var delivered = false

    /// Startet das Lesen; [completion] bekommt den ersten Link bzw. Text aus dem Tag (nil = abgebrochen, nichts gefunden).
    @MainActor
    func scan(_ completion: @escaping @MainActor (String?) -> Void) {
        guard NFCContactReader.available else { return completion(nil) }
        self.completion = completion
        delivered = false
        let session = NFCNDEFReaderSession(delegate: self, queue: nil, invalidateAfterFirstRead: true)
        session.alertMessage = String(localized: "Halte dein iPhone an ein anderes Handy, auf dem „Mein Code“ geöffnet ist.")
        self.session = session
        session.begin()
    }

    func readerSession(_ session: NFCNDEFReaderSession, didDetectNDEFs messages: [NFCNDEFMessage]) {
        let text = messages.lazy.flatMap(\.records).compactMap(NFCContactReader.text).first
        if text == nil { session.alertMessage = String(localized: "Kein MeshUp-Kontakt auf diesem Gerät.") }
        finish(text)
    }

    func readerSession(_ session: NFCNDEFReaderSession, didInvalidateWithError error: Error) {
        finish(nil)
    }

    private func finish(_ text: String?) {
        Task { @MainActor in
            guard !self.delivered else { return }
            self.delivered = true
            self.session = nil
            self.completion?(text)
            self.completion = nil
        }
    }

    /// Link (URI-Record) bzw. Text aus einem Record.
    private static func text(_ record: NFCNDEFPayload) -> String? {
        if let url = record.wellKnownTypeURIPayload() { return url.absoluteString }
        let (text, _) = record.wellKnownTypeTextPayload()
        return text
    }
}
