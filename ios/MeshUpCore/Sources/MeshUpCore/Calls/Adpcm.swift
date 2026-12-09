import Foundation

/// IMA-ADPCM (4 Bit je Abtastwert) für Anrufe und Funkgerät (call/Adpcm.kt): 16 kHz mono ergibt 8 KB/s. Jeder Block trägt
/// Prädiktor und Schrittindex im Kopf und ist einzeln dekodierbar.
///
/// Block: `predictor (i16 LE) | index (u8) | Nibbles` – das erste Sample im unteren Nibble.
public enum Adpcm {
    static let steps: [Int32] = [
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
        253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
        1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
        3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
        12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    ]
    static let indexTable: [Int32] = [-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8]

    public static let header = 3

    /// Zustand des Kodierers über die Blöcke hinweg.
    public struct EncoderState: Sendable {
        public var predictor: Int32 = 0
        public var index: Int32 = 0
        public init() {}
    }

    public static func encode(_ pcm: [Int16], count: Int? = nil, state: inout EncoderState) -> Data {
        let n = count ?? pcm.count
        var out = [UInt8](repeating: 0, count: header + (n + 1) / 2)
        out[0] = UInt8(truncatingIfNeeded: state.predictor)
        out[1] = UInt8(truncatingIfNeeded: state.predictor >> 8)
        out[2] = UInt8(truncatingIfNeeded: state.index)
        var predictor = state.predictor
        var index = state.index
        for i in 0..<n {
            let sample = Int32(pcm[i])
            var step = steps[Int(index)]
            var diff = sample - predictor
            var nibble: Int32 = 0
            if diff < 0 {
                nibble = 8
                diff = -diff
            }
            var delta = step >> 3
            if diff >= step { nibble |= 4; diff -= step; delta += step }
            step >>= 1
            if diff >= step { nibble |= 2; diff -= step; delta += step }
            step >>= 1
            if diff >= step { nibble |= 1; delta += step }
            predictor = nibble & 8 != 0 ? predictor - delta : predictor + delta
            predictor = min(32767, max(-32768, predictor))
            index = min(88, max(0, index + indexTable[Int(nibble)]))
            let pos = header + i / 2
            if i % 2 == 0 {
                out[pos] = UInt8(nibble)
            } else {
                out[pos] |= UInt8(nibble << 4)
            }
        }
        state.predictor = predictor
        state.index = index
        return Data(out)
    }

    /// Dekodiert höchstens [maxSamples] Werte aus [block]; leer, wenn der Kopf fehlt.
    public static func decode(_ block: Data, maxSamples: Int) -> [Int16] {
        guard block.count >= header else { return [] }
        return block.withUnsafeBytes { (raw: UnsafeRawBufferPointer) -> [Int16] in
            let b = raw.bindMemory(to: UInt8.self)
            var predictor = Int32(Int16(bitPattern: UInt16(b[0]) | UInt16(b[1]) << 8))
            var index = min(88, max(0, Int32(b[2])))
            let samples = min(maxSamples, (b.count - header) * 2)
            var out = [Int16](repeating: 0, count: samples)
            for i in 0..<samples {
                let byte = Int32(b[header + i / 2])
                let nibble = i % 2 == 0 ? byte & 0x0f : (byte >> 4) & 0x0f
                let step = steps[Int(index)]
                var delta = step >> 3
                if nibble & 4 != 0 { delta += step }
                if nibble & 2 != 0 { delta += step >> 1 }
                if nibble & 1 != 0 { delta += step >> 2 }
                predictor = nibble & 8 != 0 ? predictor - delta : predictor + delta
                predictor = min(32767, max(-32768, predictor))
                index = min(88, max(0, index + indexTable[Int(nibble)]))
                out[i] = Int16(predictor)
            }
            return out
        }
    }
}

/// Ton eines Anrufs auf dem Draht (CallAudio.kt): 16 kHz mono in Blöcken zu 20 ms, je Paket `seq (u16 BE) | ADPCM-Block`.
/// Stummgeschaltet geht nichts hinaus, die Nummer zählt danach einfach weiter.
public enum CallAudioFormat {
    public static let rate = 16_000
    /// 20 ms.
    public static let frame = 320
    /// seq + Kopf + 160 Byte.
    public static let packetSize = 2 + Adpcm.header + frame / 2

    /// Paket aus Nummer und Block.
    public static func packet(seq: UInt16, block: Data) -> Data {
        var out = Data(capacity: 2 + block.count)
        out.appendBigEndian(seq)
        out.append(block)
        return out
    }

    /// Kodiert einen Block zu 320 Werten als Paket.
    public struct Encoder: Sendable {
        public private(set) var seq: UInt16 = 0
        private var state = Adpcm.EncoderState()

        public init() {}

        public mutating func encode(_ pcm: [Int16]) -> Data {
            let p = CallAudioFormat.packet(seq: seq, block: Adpcm.encode(pcm, count: min(pcm.count, CallAudioFormat.frame), state: &state))
            seq &+= 1
            return p
        }
    }
}
