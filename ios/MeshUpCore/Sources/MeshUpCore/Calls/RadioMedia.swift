import Foundation
import os

/// Ton des Funkgeräts auf dem schnellen Weg (radio/RadioAudio.kt ohne Gerätezugriff): Die App liefert Mikrofon-Abtastwerte
/// ([captured]) und holt Wiedergabe ab ([render]); hier wird kodiert, an die Empfänger geschickt, für die Sprachnachricht
/// danach gesammelt und je Funkspruch ein Jitterpuffer gehalten – mit etwas mehr Vorlauf als im Anruf, Verständlichkeit
/// zählt hier mehr als Verzögerung. Halbduplex: Senden und Wiedergabe laufen nie gleichzeitig (dafür sorgt der
/// RadioManager). Thread-sicher.
public final class RadioMedia: @unchecked Sendable {
    /// Länger wird nicht gesammelt (der Funkspruch endet ohnehin nach einer Minute).
    public static let maxRecordMs = 65_000
    /// 120 ms Vorlauf, bei wackliger Verbindung bis 500 ms.
    static let jitterMinFrames = 6
    static let jitterMaxFrames = 25

    private let lock = OSAllocatedUnfairLock()

    // Senden.
    private var sendId: Data?
    private var links = [SecureLink]()
    private var seq: UInt16 = 0
    private var encoder = Adpcm.EncoderState()
    private var pending = [Int16]()
    private var recorded = [Int16]()
    private var levelValue: Float = 0

    // Wiedergabe.
    private struct Playback {
        let sender: String
        let txId: String
        let stream: AudioStream
        var draining = false
    }

    private var playback: Playback?
    private var leftover = [Int16]()
    private var leftoverAt = 0
    private var finished = [(sender: String, txId: String, played: Int)]()

    public init() {}

    // ---------------------------------------------------------------- Senden (RadioManager)

    /// Eigener Funkspruch [txId] beginnt: Zählung und Sammlung von vorn, Ton an [links].
    func startSending(txId: String, links: [SecureLink]) {
        lock.withLockUnchecked {
            sendId = Data(hex: txId)
            self.links = links
            seq = 0
            encoder = Adpcm.EncoderState()
            pending.removeAll()
            recorded.removeAll()
            levelValue = 0
        }
    }

    /// Empfänger haben sich geändert (neue Verbindung, eine fiel weg).
    func setLinks(_ links: [SecureLink]) {
        lock.withLockUnchecked { if sendId != nil { self.links = links } }
    }

    /// Senden beenden; liefert alles Aufgenommene (16 kHz mono).
    func stopSending() -> [Int16] {
        lock.withLockUnchecked {
            sendId = nil
            links = []
            pending.removeAll()
            levelValue = 0
            let out = recorded
            recorded.removeAll()
            return out
        }
    }

    public var isSending: Bool { lock.withLockUnchecked { sendId != nil } }

    /// Eigener Mikrofonpegel 0..1 beim Sprechen (VoiceWaveform.liveLevel).
    public var level: Float { lock.withLockUnchecked { levelValue } }

    // ---------------------------------------------------------------- Aufnahme (App)

    /// Abtastwerte vom Mikrofon (16 kHz mono, beliebig viele): in 20-ms-Blöcke, kodiert, mit Funkspruch-ID an alle Empfänger.
    public func captured(_ pcm: UnsafeBufferPointer<Int16>) {
        var packets = [Data]()
        let targets: [SecureLink] = lock.withLockUnchecked {
            guard let id = sendId else { return [] }
            pending.append(contentsOf: pcm)
            let maxSamples = RadioMedia.maxRecordMs * CallAudioFormat.rate / 1000
            while pending.count >= CallAudioFormat.frame {
                let frame = Array(pending[0..<CallAudioFormat.frame])
                pending.removeFirst(CallAudioFormat.frame)
                if recorded.count < maxSamples { recorded.append(contentsOf: frame) }
                var peak = 0
                for v in frame { peak = max(peak, abs(Int(v))) }
                levelValue = VoiceWaveform.liveLevel(Float(peak) / 32768)
                packets.append(id + CallAudioFormat.packet(seq: seq, block: Adpcm.encode(frame, state: &encoder)))
                seq &+= 1
            }
            return links
        }
        for link in targets {
            for p in packets {
                do { try link.send(CallFrame.radioAudio, p) } catch { break }
            }
        }
    }

    // ---------------------------------------------------------------- Wiedergabe (RadioManager)

    /// Neuer Funkspruch [txId] von [sender]: Wiedergabe beginnen (eine laufende endet sofort).
    func startPlayback(sender: String, txId: String) {
        lock.withLockUnchecked {
            let jitter = JitterControl(minFrames: RadioMedia.jitterMinFrames, maxFrames: RadioMedia.jitterMaxFrames)
            playback = Playback(sender: sender, txId: txId, stream: AudioStream(jitter: jitter))
            leftover.removeAll()
            leftoverAt = 0
        }
    }

    /// Tonpaket `seq | ADPCM-Block` des Funkspruchs [txId]; false = gerade nicht wiedergegeben.
    func receive(txId: String, _ packet: Data) -> Bool {
        let stream: AudioStream? = lock.withLockUnchecked { playback?.txId == txId ? playback?.stream : nil }
        guard let stream else { return false }
        stream.receive(packet)
        return true
    }

    /// Der Funkspruch [txId] (nil = der laufende) ist zu Ende: Gepuffertes noch ausspielen, dann aufhören.
    func finishPlayback(txId: String? = nil) {
        lock.withLockUnchecked {
            guard var p = playback, txId == nil || p.txId == txId else { return }
            p.stream.draining = true
            p.draining = true
            playback = p
        }
    }

    /// Sofort aufhören (selbst drücken, Anruf …).
    func stopPlayback() {
        lock.withLockUnchecked {
            playback = nil
            leftover.removeAll()
            leftoverAt = 0
        }
    }

    /// Gerade wiedergegebener Absender.
    var playingSender: String? { lock.withLockUnchecked { playback?.sender } }

    /// Ausgespielte Funksprüche seit dem letzten Abruf (Absender, Funkspruch, gespielte Blöcke).
    func takeFinished() -> [(sender: String, txId: String, played: Int)] {
        lock.withLockUnchecked {
            let out = finished
            finished.removeAll()
            return out
        }
    }

    // ---------------------------------------------------------------- Wiedergabe (App)

    /// Für die Wiedergabe: [out] mit Abtastwerten füllen (16 kHz mono); ohne Funkspruch bzw. beim Vorpuffern Stille. Nie
    /// blockierend und ohne Rückruf – das Ende holt der RadioManager mit [takeFinished] ab.
    public func render(into out: UnsafeMutableBufferPointer<Int16>) {
        var filled = 0
        lock.withLockUnchecked {
            guard let p = playback else { return }
            while filled < out.count {
                if leftoverAt >= leftover.count {
                    let next = p.stream.next()
                    if p.draining && p.stream.queued == 0 && (next == nil || AudioStream.isQuiet(next!)) {
                        // Alles ausgespielt.
                        finished.append((p.sender, p.txId, p.stream.played))
                        playback = nil
                        break
                    }
                    guard let next else { break }
                    leftover = next
                    leftoverAt = 0
                }
                let n = min(out.count - filled, leftover.count - leftoverAt)
                for i in 0..<n { out[filled + i] = leftover[leftoverAt + i] }
                filled += n
                leftoverAt += n
            }
        }
        if filled < out.count { for i in filled..<out.count { out[i] = 0 } }
    }
}
