import Compression
import Foundation

/// ZIP wie java.util.zip (ZipOutputStream/ZipInputStream der App): gestreamt, ohne Zurückspringen. Jeder Eintrag ist DEFLATE mit
/// Datendeskriptor (Bit 3) und UTF-8-Namen (Bit 11); schon komprimierte Dateien gehen als DEFLATE mit „stored“-Blöcken hinein
/// (wie Deflater.NO_COMPRESSION). Über 4 GB bzw. 65 535 Einträgen ZIP64 wie Java.
public enum Zip {
    public struct Failure: Error, Equatable, CustomStringConvertible {
        public var description: String
        init(_ d: String) { description = d }
    }

    static let localSig: UInt32 = 0x0403_4b50
    static let centralSig: UInt32 = 0x0201_4b50
    static let descriptorSig: UInt32 = 0x0807_4b50
    static let endSig: UInt32 = 0x0605_4b50
    static let end64Sig: UInt32 = 0x0606_4b50
    static let locator64Sig: UInt32 = 0x0706_4b50
    static let max32: UInt64 = 0xFFFF_FFFF

    /// Zeit im DOS-Format (Ortszeit, wie ZipEntry.setTime).
    static func dosTime(_ ms: Int64) -> UInt32 {
        let c = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day, .hour, .minute, .second], from: Date(timeIntervalSince1970: Double(ms) / 1000))
        let year = max(1980, c.year ?? 1980)
        if year < 1980 { return 0x0021_0000 }
        let date = UInt32((year - 1980) << 9 | (c.month ?? 1) << 5 | (c.day ?? 1))
        let time = UInt32((c.hour ?? 0) << 11 | (c.minute ?? 0) << 5 | (c.second ?? 0) / 2)
        return date << 16 | time
    }

    static func msTime(_ dos: UInt32) -> Int64 {
        var c = DateComponents()
        c.year = Int(dos >> 25) + 1980
        c.month = Int(dos >> 21 & 0x0F)
        c.day = Int(dos >> 16 & 0x1F)
        c.hour = Int(dos >> 11 & 0x1F)
        c.minute = Int(dos >> 5 & 0x3F)
        c.second = Int(dos & 0x1F) * 2
        return Calendar(identifier: .gregorian).date(from: c).map { Int64($0.timeIntervalSince1970 * 1000) } ?? 0
    }
}

/// CRC-32 (ZIP, Polynom 0xEDB88320), fortlaufend.
public struct CRC32: Sendable {
    public private(set) var value: UInt32 = 0
    private static let table: [UInt32] = (0..<256).map { i -> UInt32 in
        var c = UInt32(i)
        for _ in 0..<8 { c = c & 1 != 0 ? 0xEDB8_8320 ^ (c >> 1) : c >> 1 }
        return c
    }

    public init() {}

    public mutating func update(_ data: Data) {
        var c = ~value
        Self.table.withUnsafeBufferPointer { t in
            data.withUnsafeBytes { (p: UnsafeRawBufferPointer) in
                for b in p { c = t[Int((c ^ UInt32(b)) & 0xFF)] ^ (c >> 8) }
            }
        }
        value = ~c
    }

    public static func of(_ data: Data) -> UInt32 {
        var c = CRC32()
        c.update(data)
        return c.value
    }
}

/// Roh-DEFLATE packen (RFC 1951) über das Compression-Framework (COMPRESSION_ZLIB ist ohne zlib-Kopf). Entpackt wird mit
/// [Inflater] – das Framework sagt nicht, wo ein Strom endet.
final class DeflateStream {
    private var stream = compression_stream(dst_ptr: UnsafeMutablePointer<UInt8>(bitPattern: 1)!, dst_size: 0,
                                            src_ptr: UnsafePointer<UInt8>(bitPattern: 1)!, src_size: 0, state: nil)
    private var open = false
    private static let bufferSize = 64 * 1024

    init() throws {
        guard compression_stream_init(&stream, COMPRESSION_STREAM_ENCODE, COMPRESSION_ZLIB) == COMPRESSION_STATUS_OK else {
            throw Zip.Failure("DEFLATE nicht verfügbar")
        }
        open = true
    }

    deinit {
        if open { compression_stream_destroy(&stream) }
    }

    /// Packt [input]; mit [final] auch den Rest und das Ende des Stroms.
    func process(_ input: Data, final: Bool = false) throws -> Data {
        var output = Data()
        let buffer = UnsafeMutablePointer<UInt8>.allocate(capacity: Self.bufferSize)
        defer { buffer.deallocate() }
        try input.withUnsafeBytes { (src: UnsafeRawBufferPointer) in
            stream.src_ptr = src.bindMemory(to: UInt8.self).baseAddress ?? UnsafePointer<UInt8>(bitPattern: 1)!
            stream.src_size = input.count
            while true {
                stream.dst_ptr = buffer
                stream.dst_size = Self.bufferSize
                let status = compression_stream_process(&stream, final ? Int32(COMPRESSION_STREAM_FINALIZE.rawValue) : 0)
                let produced = Self.bufferSize - stream.dst_size
                if produced > 0 { output.append(buffer, count: produced) }
                switch status {
                case COMPRESSION_STATUS_END: return
                case COMPRESSION_STATUS_OK: if stream.src_size == 0 && stream.dst_size > 0 && !final { return }
                default: throw Zip.Failure("DEFLATE fehlgeschlagen")
                }
            }
        }
        return output
    }
}

/// Schreibt ein ZIP in [sink] (etwa eine Datei oder den Verschlüsseler eines Backups).
public final class ZipWriter {
    private struct Central {
        var name: Data
        var crc: UInt32
        var compressed: UInt64
        var size: UInt64
        var offset: UInt64
        var time: UInt32
    }

    private let sink: (Data) throws -> Void
    private var offset: UInt64 = 0
    private var entries: [Central] = []
    private var finished = false

    public init(sink: @escaping (Data) throws -> Void) {
        self.sink = sink
    }

    /// Endungen, die schon komprimiert sind (ExportArchive.COMPRESSED der App) – gehen ungepackt hinein.
    public static let compressedExtensions: Set<String> = [
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "mp4", "m4v", "mov", "webm", "mkv", "3gp", "ogg", "opus", "oga",
        "mp3", "m4a", "aac", "flac", "zip", "7z", "rar", "gz", "xz", "bz2", "apk", "pdf", "docx", "xlsx", "pptx", "odt", "ods", "odp",
    ]

    public static func isCompressed(_ name: String) -> Bool {
        guard let dot = name.lastIndex(of: ".") else { return false }
        return compressedExtensions.contains(name[name.index(after: dot)...].lowercased())
    }

    private func emit(_ data: Data) throws {
        try sink(data)
        offset += UInt64(data.count)
    }

    /// Ein Eintrag aus Bytes.
    public func add(_ name: String, data: Data, time: Int64, compress: Bool = true) throws {
        try add(name, time: time, compress: compress) { write in try write(data) }
    }

    /// Ein Eintrag gestreamt: [body] ruft das übergebene write beliebig oft auf.
    public func add(_ name: String, time: Int64, compress: Bool = true, body: ((Data) throws -> Void) throws -> Void) throws {
        precondition(!finished)
        let nameBytes = Data(name.utf8)
        let start = offset
        let dos = Zip.dosTime(time)
        var header = ByteWriter()
        header.u32(Zip.localSig)
        header.u16(20)
        header.u16(0x0808)
        header.u16(8)
        header.u32(dos)
        header.u32(0)
        header.u32(0)
        header.u32(0)
        header.u16(UInt16(nameBytes.count))
        header.u16(0)
        header.bytes(nameBytes)
        try emit(header.data)

        var crc = CRC32()
        var size: UInt64 = 0
        var compressed: UInt64 = 0
        if compress {
            let deflater = try DeflateStream()
            try body { chunk in
                crc.update(chunk)
                size += UInt64(chunk.count)
                let out = try deflater.process(chunk)
                compressed += UInt64(out.count)
                if !out.isEmpty { try self.emit(out) }
            }
            let tail = try deflater.process(Data(), final: true)
            compressed += UInt64(tail.count)
            try emit(tail)
        } else {
            // DEFLATE mit „stored“-Blöcken (je höchstens 65 535 Bytes), dann ein leerer letzter Block.
            try body { chunk in
                crc.update(chunk)
                size += UInt64(chunk.count)
                var i = chunk.startIndex
                while i < chunk.endIndex {
                    let n = min(65_535, chunk.endIndex - i)
                    var block = ByteWriter()
                    block.u8(0)
                    block.u16(UInt16(n))
                    block.u16(~UInt16(n))
                    block.bytes(chunk[i..<(i + n)])
                    try self.emit(block.data)
                    compressed += UInt64(5 + n)
                    i += n
                }
            }
            try emit(Data([1, 0, 0, 0xFF, 0xFF]))
            compressed += 5
        }
        var descriptor = ByteWriter()
        descriptor.u32(Zip.descriptorSig)
        descriptor.u32(crc.value)
        if size >= Zip.max32 || compressed >= Zip.max32 {
            descriptor.u64(compressed)
            descriptor.u64(size)
        } else {
            descriptor.u32(UInt32(compressed))
            descriptor.u32(UInt32(size))
        }
        try emit(descriptor.data)
        entries.append(Central(name: nameBytes, crc: crc.value, compressed: compressed, size: size, offset: start, time: dos))
    }

    /// Zentralverzeichnis und Ende schreiben.
    public func finish() throws {
        guard !finished else { return }
        finished = true
        let cdStart = offset
        for e in entries {
            let zip64 = e.size >= Zip.max32 || e.compressed >= Zip.max32 || e.offset >= Zip.max32
            var extra = ByteWriter()
            if zip64 {
                extra.u16(1)
                var fields = ByteWriter()
                if e.size >= Zip.max32 { fields.u64(e.size) }
                if e.compressed >= Zip.max32 { fields.u64(e.compressed) }
                if e.offset >= Zip.max32 { fields.u64(e.offset) }
                extra.u16(UInt16(fields.data.count))
                extra.bytes(fields.data)
            }
            var c = ByteWriter()
            c.u32(Zip.centralSig)
            c.u16(zip64 ? 45 : 20)
            c.u16(zip64 ? 45 : 20)
            c.u16(0x0808)
            c.u16(8)
            c.u32(e.time)
            c.u32(e.crc)
            c.u32(UInt32(min(e.compressed, Zip.max32)))
            c.u32(UInt32(min(e.size, Zip.max32)))
            c.u16(UInt16(e.name.count))
            c.u16(UInt16(extra.data.count))
            c.u16(0)
            c.u16(0)
            c.u16(0)
            c.u32(0)
            c.u32(UInt32(min(e.offset, Zip.max32)))
            c.bytes(e.name)
            c.bytes(extra.data)
            try emit(c.data)
        }
        let cdSize = offset - cdStart
        let count = UInt64(entries.count)
        if count >= 0xFFFF || cdSize >= Zip.max32 || cdStart >= Zip.max32 {
            let end64 = offset
            var z = ByteWriter()
            z.u32(Zip.end64Sig)
            z.u64(44)
            z.u16(45)
            z.u16(45)
            z.u32(0)
            z.u32(0)
            z.u64(count)
            z.u64(count)
            z.u64(cdSize)
            z.u64(cdStart)
            z.u32(Zip.locator64Sig)
            z.u32(0)
            z.u64(end64)
            z.u32(1)
            try emit(z.data)
        }
        var end = ByteWriter()
        end.u32(Zip.endSig)
        end.u16(0)
        end.u16(0)
        end.u16(UInt16(min(count, 0xFFFF)))
        end.u16(UInt16(min(count, 0xFFFF)))
        end.u32(UInt32(min(cdSize, Zip.max32)))
        end.u32(UInt32(min(cdStart, Zip.max32)))
        end.u16(0)
        try emit(end.data)
    }
}

/// Liest ein ZIP der Reihe nach wie ZipInputStream: lokale Köpfe, Daten bis zum Ende des DEFLATE-Stroms, Datendeskriptor.
/// [source] liefert bis zu n Bytes (leer = Ende).
public final class ZipReader {
    public struct Entry: Sendable {
        public var name: String
        public var time: Int64
        public var isDirectory: Bool { name.hasSuffix("/") }
    }

    private let source: (Int) throws -> Data
    private var buffer = Data()
    private var current: (method: UInt16, flags: UInt16, crc: UInt32, compressed: UInt64, size: UInt64, zip64: Bool)?
    private var consumed = true

    public init(source: @escaping (Int) throws -> Data) {
        self.source = source
    }

    /// ZIP aus Bytes im Speicher.
    public convenience init(data: Data) {
        var rest = data
        self.init { n in
            let part = rest.prefix(n)
            rest = rest.dropFirst(part.count)
            return Data(part)
        }
    }

    private func fill(_ n: Int) throws -> Bool {
        while buffer.count < n {
            let more = try source(max(64 * 1024, n - buffer.count))
            if more.isEmpty { return false }
            buffer.append(more)
        }
        return true
    }

    private func take(_ n: Int) throws -> Data {
        guard try fill(n) else { throw Zip.Failure("ZIP endet zu früh") }
        let out = buffer.prefix(n)
        buffer.removeFirst(n)
        return Data(out)
    }

    /// Nächster Eintrag; nil am Zentralverzeichnis bzw. Ende. Der Rest des vorigen Eintrags wird übersprungen.
    public func next() throws -> Entry? {
        if !consumed { try read { _ in } }
        guard try fill(4) else { return nil }
        var r = ByteReader(try take(4))
        let sig = try r.u32()
        guard sig == Zip.localSig else {
            if sig == Zip.centralSig || sig == Zip.endSig || sig == Zip.end64Sig { return nil }
            throw Zip.Failure("kein ZIP-Eintrag")
        }
        var h = ByteReader(try take(26))
        _ = try h.u16()
        let flags = try h.u16()
        let method = try h.u16()
        let time = try h.u32()
        let crc = try h.u32()
        var compressed = UInt64(try h.u32())
        var size = UInt64(try h.u32())
        let nameLength = Int(try h.u16())
        let extraLength = Int(try h.u16())
        let nameBytes = try take(nameLength)
        let extra = try take(extraLength)
        var zip64 = false
        var e = ByteReader(extra)
        while e.remaining >= 4 {
            let id = try e.u16()
            let len = Int(try e.u16())
            let body = try e.bytes(min(len, e.remaining))
            if id == 1 {
                zip64 = true
                var z = ByteReader(body)
                if size == Zip.max32, z.remaining >= 8 { size = try z.u64() }
                if compressed == Zip.max32, z.remaining >= 8 { compressed = try z.u64() }
            }
        }
        guard method == 0 || method == 8 else { throw Zip.Failure("ZIP-Verfahren \(method) nicht unterstützt") }
        if method == 0 && flags & 8 != 0 { throw Zip.Failure("„stored“ mit Datendeskriptor") }
        current = (method, flags, crc, compressed, size, zip64)
        consumed = false
        let name = String(decoding: nameBytes, as: UTF8.self)
        guard !name.hasPrefix("/"), !name.split(separator: "/").contains("..") else { throw Zip.Failure("unsicherer Name im ZIP: \(name)") }
        return Entry(name: name, time: Zip.msTime(time))
    }

    /// Daten des aktuellen Eintrags in Stücken, entpackt; prüft CRC und Größe.
    public func read(_ body: (Data) throws -> Void) throws {
        guard let c = current, !consumed else { return }
        consumed = true
        var crc = CRC32()
        var size: UInt64 = 0
        var compressed: UInt64 = 0
        if c.method == 0 {
            var left = c.size
            while left > 0 {
                let part = try take(Int(min(left, 64 * 1024)))
                crc.update(part)
                try body(part)
                left -= UInt64(part.count)
                size += UInt64(part.count)
            }
            compressed = size
        } else {
            var given: UInt64 = 0
            let rest = try Inflater.inflate(more: {
                let part = buffer.isEmpty ? try source(64 * 1024) : buffer
                buffer = Data()
                given += UInt64(part.count)
                return part.isEmpty ? nil : part
            }, emit: { out in
                crc.update(out)
                size += UInt64(out.count)
                try body(out)
            })
            buffer = Data(rest)
            compressed = given - UInt64(rest.count)
        }
        var expectedCrc = c.crc
        var expectedSize = c.size
        var expectedCompressed = c.compressed
        if c.flags & 8 != 0 {
            guard try fill(4) else { throw Zip.Failure("Datendeskriptor fehlt") }
            var r = ByteReader(buffer.prefix(4))
            if try r.u32() == Zip.descriptorSig { _ = try take(4) }
            var d = ByteReader(try take(4))
            expectedCrc = try d.u32()
            if c.zip64 || size >= Zip.max32 || compressed >= Zip.max32 {
                var z = ByteReader(try take(16))
                expectedCompressed = try z.u64()
                expectedSize = try z.u64()
            } else {
                var z = ByteReader(try take(8))
                expectedCompressed = UInt64(try z.u32())
                expectedSize = UInt64(try z.u32())
            }
        }
        guard crc.value == expectedCrc, size == expectedSize, compressed == expectedCompressed else {
            throw Zip.Failure("ZIP-Eintrag beschädigt (CRC bzw. Größe)")
        }
    }

    /// Der ganze Eintrag (für kleine Einträge wie manifest.json).
    public func readAll(limit: Int = 64 * 1024 * 1024) throws -> Data {
        var out = Data()
        try read { part in
            out.append(part)
            if out.count > limit { throw Zip.Failure("ZIP-Eintrag zu groß") }
        }
        return out
    }
}

/// Little-Endian schreiben.
struct ByteWriter {
    var data = Data()
    mutating func u8(_ v: UInt8) { data.append(v) }
    mutating func u16(_ v: UInt16) { withUnsafeBytes(of: v.littleEndian) { data.append(contentsOf: $0) } }
    mutating func u32(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { data.append(contentsOf: $0) } }
    mutating func u64(_ v: UInt64) { withUnsafeBytes(of: v.littleEndian) { data.append(contentsOf: $0) } }
    mutating func bytes(_ d: Data) { data.append(d) }
}

/// Little-Endian lesen.
struct ByteReader {
    private let data: Data
    private var index: Int

    init(_ data: Data) {
        self.data = Data(data)
        index = 0
    }

    var remaining: Int { data.count - index }

    mutating func bytes(_ n: Int) throws -> Data {
        guard n <= remaining else { throw Zip.Failure("zu kurz") }
        defer { index += n }
        return data.subdata(in: index..<(index + n))
    }

    mutating func u8() throws -> UInt8 { try bytes(1)[0] }

    mutating func u16() throws -> UInt16 {
        let b = try bytes(2)
        return UInt16(b[0]) | UInt16(b[1]) << 8
    }

    mutating func u32() throws -> UInt32 {
        let b = try bytes(4)
        return b.enumerated().reduce(0) { $0 | UInt32($1.element) << (8 * $1.offset) }
    }

    mutating func u64() throws -> UInt64 {
        let b = try bytes(8)
        return b.enumerated().reduce(0) { $0 | UInt64($1.element) << (8 * $1.offset) }
    }
}
