// swift-tools-version:5.9
// MyMusic for Mac — a simple native player for the MyMusic Hub on your NAS (SwiftUI + AVFoundation).
import PackageDescription

let package = Package(
    name: "MyMusicMac",
    platforms: [.macOS(.v14)],
    targets: [.executableTarget(name: "MyMusicMac", path: "Sources/MyMusicMac")]
)
