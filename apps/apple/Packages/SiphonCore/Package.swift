// swift-tools-version:5.9
// SiphonCore: the platform-free part of Siphon (models, the playback checks, download plans and size
// estimates, the Plex client and the offline store). It builds and tests on Linux too, so CI runs it
// against the shared spec in ../../../../spec on every platform.
import PackageDescription

let package = Package(
    name: "SiphonCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "SiphonCore", targets: ["SiphonCore"])],
    targets: [
        .target(name: "SiphonCore", path: "Sources/SiphonCore"),
        .testTarget(name: "SiphonCoreTests", dependencies: ["SiphonCore"], path: "Tests/SiphonCoreTests"),
    ],
    swiftLanguageVersions: [.v5]
)
