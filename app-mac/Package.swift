// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "Folio",
    platforms: [.macOS(.v15)],
    targets: [
        .executableTarget(name: "Folio", path: "Sources/Folio"),
        .testTarget(name: "FolioTests", dependencies: ["Folio"], path: "Tests/FolioTests"),
    ],
    swiftLanguageModes: [.v5]
)
