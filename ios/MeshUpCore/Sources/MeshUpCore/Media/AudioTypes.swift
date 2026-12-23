import Foundation

/// Tondateien beschriften (AudioFiles.kt der App): „MP3 · 4,2 MB“ klein unter der Blase.
public enum AudioTypes {
    private static let byMime = [
        "audio/mpeg": "MP3", "audio/mp3": "MP3", "audio/mpeg3": "MP3", "audio/x-mpeg": "MP3",
        "audio/x-wav": "WAV", "audio/wav": "WAV", "audio/wave": "WAV", "audio/vnd.wave": "WAV",
        "audio/mp4": "M4A", "audio/x-m4a": "M4A", "audio/m4a": "M4A",
        "audio/aac": "AAC", "audio/x-aac": "AAC", "audio/aac-adts": "AAC",
        "audio/ogg": "OGG", "application/ogg": "OGG", "audio/vorbis": "OGG", "audio/opus": "OPUS",
        "audio/flac": "FLAC", "audio/x-flac": "FLAC",
        "audio/amr": "AMR", "audio/amr-wb": "AMR", "audio/3gpp": "3GP",
        "audio/webm": "WEBM", "audio/x-matroska": "MKA", "audio/aiff": "AIFF", "audio/x-aiff": "AIFF",
    ]

    /// Kurzer Typ: „MP3“, „WAV“, „FLAC“ … – nach der Endung, sonst nach dem MIME-Typ.
    public static func label(name: String, mime: String) -> String {
        let ext = (name as NSString).pathExtension.lowercased()
        if MessageMedia.FileRef.audioExtensions.contains(ext) { return ext.uppercased() }
        let type = mime.lowercased().split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces) } ?? ""
        if let known = byMime[type] { return known }
        return !ext.isEmpty && ext.count <= 5 ? ext.uppercased() : "AUDIO"
    }
}
