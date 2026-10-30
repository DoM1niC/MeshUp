// swift-tools-version: 6.0
//
// MeshUpCore: das MeshUp-Protokoll in Swift – Krypto (Noise, XEdDSA, Sicherheitsnummer), Umschläge und Inhalte (CBOR wie
// kotlinx), SecureLink, Mesh-Node samt Postfach, Speicher und die Logik für Einzelchats. Ohne Fremdabhängigkeiten: CryptoKit,
// Network.framework und SQLite bringt das System mit. Auf macOS mit `swift test` prüfbar (Vektoren aus der Android-App,
// Gegenstelle aus relay/).
import PackageDescription

let package = Package(
    name: "MeshUpCore",
    defaultLocalization: "de",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "MeshUpCore", targets: ["MeshUpCore"]),
    ],
    targets: [
        .target(
            name: "MeshUpCore",
            linkerSettings: [.linkedLibrary("sqlite3")]
        ),
        .testTarget(
            name: "MeshUpCoreTests",
            dependencies: ["MeshUpCore"],
            // Die Tests lesen die Vektoren über den Pfad im Repo (wie die Kotlin- und JS-Tests), nicht als Ressource.
            exclude: ["Vectors"]
        ),
    ]
)
