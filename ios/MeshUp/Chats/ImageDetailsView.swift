import ImageIO
import MapKit
import MeshUpCore
import SwiftUI

/// Lesbare Angaben zu einem Foto oder Video (ImageDetails.kt): Kameradaten aus EXIF, Datei und Aufnahmeort.
struct MediaDetails: Identifiable {
    struct Row: Identifiable {
        let title: String
        let value: String
        var id: String { title }
    }

    let id: String
    var isVideo = false
    var camera = [Row]()
    var file = [Row]()
    var place: CLLocationCoordinate2D?
    var altitude: Double?
}

extension GalleryMedia {
    static func details(_ m: ChatMessage) async -> MediaDetails {
        var out = MediaDetails(id: m.id, isVideo: isVideo(m))
        func add(_ title: LocalizedStringResource, _ value: String?) {
            guard let v = value?.trimmingCharacters(in: .whitespacesAndNewlines), !v.isEmpty else { return }
            out.camera.append(.init(title: String(localized: title), value: v))
        }
        func addFile(_ title: LocalizedStringResource, _ value: String) { out.file.append(.init(title: String(localized: title), value: value)) }

        addFile("Gesendet", Date(timeIntervalSince1970: Double(m.sentAt) / 1000).formatted(date: .abbreviated, time: .shortened))
        let info = m.media?.file
        if let info { addFile("Datei", info.name) }
        var size = (width: info?.width ?? m.imageWidth, height: info?.height ?? m.imageHeight)
        var bytes = info?.size
        var format = info.flatMap { $0.mime.split(separator: "/").last.map { $0.uppercased() } }
        if let duration = info?.durationMs, duration > 0 { addFile("Dauer", MessageMedia.duration(Int64(duration))) }

        if !out.isVideo, let data = await imageData(m), let source = CGImageSourceCreateWithData(data as CFData, nil),
           let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any] {
            bytes = Int64(data.count)
            if let type = CGImageSourceGetType(source) as String?, let ending = type.split(separator: ".").last { format = ending.uppercased() }
            if let w = props[kCGImagePropertyPixelWidth] as? Int, let h = props[kCGImagePropertyPixelHeight] as? Int {
                // Wie angezeigt: ein gedrehtes Hochformat ist 3000 × 4000, nicht 4000 × 3000.
                let turned = (props[kCGImagePropertyOrientation] as? Int ?? 1) >= 5
                size = turned ? (h, w) : (w, h)
            }
            let exif = props[kCGImagePropertyExifDictionary] as? [CFString: Any] ?? [:]
            let tiff = props[kCGImagePropertyTIFFDictionary] as? [CFString: Any] ?? [:]
            add("Aufgenommen", (exif[kCGImagePropertyExifDateTimeOriginal] as? String).map { ExifText.date($0) ?? $0 })
            add("Kamera", ExifText.camera(tiff[kCGImagePropertyTIFFMake] as? String, tiff[kCGImagePropertyTIFFModel] as? String))
            add("Objektiv", exif[kCGImagePropertyExifLensModel] as? String)
            add("Belichtungszeit", positive(exif[kCGImagePropertyExifExposureTime]).map(ExifText.exposure))
            add("Blende", positive(exif[kCGImagePropertyExifFNumber]).map { "f/" + ExifText.number($0) })
            add("ISO", (exif[kCGImagePropertyExifISOSpeedRatings] as? [Int])?.first.flatMap { $0 > 0 ? String($0) : nil })
            add("Brennweite", positive(exif[kCGImagePropertyExifFocalLength]).map { mm in
                let text = ExifText.number(mm) + " mm"
                guard let small = exif[kCGImagePropertyExifFocalLenIn35mmFilm] as? Int, small > 0 else { return text }
                return String(localized: "\(text) (entspricht \(small) mm)")
            })
            add("Belichtungskorrektur", (exif[kCGImagePropertyExifExposureBiasValue] as? Double).flatMap { $0 == 0 ? nil : ExifText.bias($0) })
            add("Blitz", (exif[kCGImagePropertyExifFlash] as? Int).map { $0 & 1 == 1 ? String(localized: "Ausgelöst") : String(localized: "Nicht ausgelöst") })
            add("Weißabgleich", (exif[kCGImagePropertyExifWhiteBalance] as? Int).map { $0 == 1 ? String(localized: "Manuell") : String(localized: "Automatisch") })
            add("Software", tiff[kCGImagePropertyTIFFSoftware] as? String)
            add("Urheber", tiff[kCGImagePropertyTIFFArtist] as? String)
            add("Copyright", tiff[kCGImagePropertyTIFFCopyright] as? String)
            add("Beschreibung", tiff[kCGImagePropertyTIFFImageDescription] as? String)
            if let gps = props[kCGImagePropertyGPSDictionary] as? [CFString: Any],
               let lat = gps[kCGImagePropertyGPSLatitude] as? Double, let lon = gps[kCGImagePropertyGPSLongitude] as? Double, lat != 0 || lon != 0 {
                let south = gps[kCGImagePropertyGPSLatitudeRef] as? String == "S", west = gps[kCGImagePropertyGPSLongitudeRef] as? String == "W"
                let place = CLLocationCoordinate2D(latitude: south ? -lat : lat, longitude: west ? -lon : lon)
                if CLLocationCoordinate2DIsValid(place) { out.place = place }
                out.altitude = (gps[kCGImagePropertyGPSAltitude] as? Double).map { gps[kCGImagePropertyGPSAltitudeRef] as? Int == 1 ? -$0 : $0 }
            }
        }
        if size.width > 0, size.height > 0 { addFile("Auflösung", ExifText.resolution(size.width, size.height)) }
        if let bytes { addFile("Dateigröße", ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)) }
        if let format { addFile("Format", format) }
        return out
    }

    private static func positive(_ v: Any?) -> Double? { (v as? Double).flatMap { $0 > 0 ? $0 : nil } }
}

/// Kameradaten wie in der Fotos-App, Zahlen in der Sprache des Geräts (ExifFormat der App).
enum ExifText {
    static func number(_ v: Double) -> String { v.formatted(.number.precision(.fractionLength(0...1))) }

    static func exposure(_ seconds: Double) -> String { seconds >= 1 ? number(seconds) + " s" : "1/\(Int((1 / seconds).rounded())) s" }

    static func bias(_ ev: Double) -> String { (ev > 0 ? "+" : "−") + number(abs(ev)) + " EV" }

    static func resolution(_ w: Int, _ h: Int) -> String { "\(w) × \(h) (\(number(Double(w) * Double(h) / 1_000_000)) MP)" }

    /// „samsung“ und „SM-S918B“ werden „samsung SM-S918B“; steht der Hersteller schon im Modell, nur das Modell.
    static func camera(_ make: String?, _ model: String?) -> String? {
        let make = make?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "", model = model?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if model.isEmpty { return make.isEmpty ? nil : make }
        return make.isEmpty || model.lowercased().hasPrefix(make.lowercased()) ? model : make + " " + model
    }

    /// EXIF „2026:10:01 16:21:05“ → Datum in der Sprache des Geräts.
    static func date(_ raw: String) -> String? {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy:MM:dd HH:mm:ss"
        return f.date(from: raw.trimmingCharacters(in: .whitespaces))?.formatted(date: .abbreviated, time: .shortened)
    }
}

/// „Details“ in der Großansicht: Aufnahmeort auf der Karte, Kamera, Datei.
struct MediaDetailsView: View {
    @Environment(\.dismiss) private var dismiss
    let details: MediaDetails

    var body: some View {
        NavigationStack {
            List {
                if let place = details.place {
                    Section("Aufnahmeort") {
                        Map(initialPosition: .region(MKCoordinateRegion(center: place, latitudinalMeters: 1500, longitudinalMeters: 1500)), interactionModes: []) {
                            Marker("Aufnahmeort", coordinate: place)
                        }
                        .frame(height: 160)
                        .listRowInsets(EdgeInsets())
                        .allowsHitTesting(false)
                        Button { open(place) } label: {
                            Label {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("In Karten öffnen")
                                    Text(coordinates(place)).font(.caption).foregroundStyle(.secondary)
                                }
                            } icon: { Image(systemName: "map") }
                        }
                        .accessibilityIdentifier("details.maps")
                    }
                }
                if !details.camera.isEmpty { Section("Kamera") { rows(details.camera) } }
                Section {
                    rows(details.file)
                } header: {
                    Text("Datei")
                } footer: {
                    if details.camera.isEmpty && !details.isVideo {
                        Text("Keine Kameradaten (EXIF) im Bild. Komprimierte Fotos tragen nur Kamera, Belichtung und Aufnahmezeit — Standort und Seriennummern entfernt MeshUp vor dem Senden.")
                    }
                }
            }
            .navigationTitle("Details")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }

    private func rows(_ rows: [MediaDetails.Row]) -> some View {
        ForEach(rows) { r in LabeledContent(r.title) { Text(r.value).textSelection(.enabled) } }
    }

    private func coordinates(_ p: CLLocationCoordinate2D) -> String {
        let text = String(format: "%.5f, %.5f", p.latitude, p.longitude)
        return details.altitude.map { "\(text) · \(Int($0.rounded())) m" } ?? text
    }

    private func open(_ p: CLLocationCoordinate2D) {
        let item = MKMapItem(placemark: MKPlacemark(coordinate: p))
        item.name = String(localized: "Aufnahmeort")
        item.openInMaps()
    }
}
